package top.fuxicun.xiaozhou.speedtest

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.yaml.snakeyaml.Yaml
import java.net.URLDecoder
import java.util.Base64
import java.util.UUID

data class ParseResult(val nodes: List<Node>, val failed: Int, val format: String)

object Parsers {

    fun newId(): String = UUID.randomUUID().toString()

    /** 自动识别：Clash YAML / sing-box JSON / base64 订阅 / 多行节点链接 */
    fun parseAny(raw: String, source: String): ParseResult {
        val text = raw.trim()
        if (text.isEmpty()) return ParseResult(emptyList(), 0, "空")
        // sing-box JSON
        if (text.startsWith("{") && text.contains("\"outbounds\"")) {
            val nodes = runCatching { parseSingBox(text, source) }.getOrDefault(emptyList())
            if (nodes.isNotEmpty()) return ParseResult(nodes, 0, "sing-box JSON")
        }
        // Clash YAML
        if (text.contains("proxies:") || text.contains("proxy-providers:")) {
            val nodes = runCatching { parseClash(text, source) }.getOrDefault(emptyList())
            if (nodes.isNotEmpty()) return ParseResult(nodes, 0, "Clash YAML")
        }
        // 整段 base64 订阅
        if (!text.contains("://")) {
            val decoded = decodeBase64Loose(text.replace("\\s".toRegex(), ""))
            if (decoded != null && decoded.contains("://")) {
                val r = parseLines(decoded, source)
                return ParseResult(r.nodes, r.failed, "base64 订阅")
            }
        }
        val r = parseLines(text, source)
        return ParseResult(r.nodes, r.failed, "节点链接")
    }

    fun parseLines(text: String, source: String): ParseResult {
        val nodes = mutableListOf<Node>()
        var failed = 0
        for (line in text.lines()) {
            val s = line.trim()
            if (s.isEmpty() || !s.contains("://")) continue
            val node = runCatching { parseLink(s, source) }.getOrNull()
            if (node != null) nodes.add(node) else failed++
        }
        return ParseResult(nodes, failed, "节点链接")
    }

    fun parseLink(link: String, source: String): Node? {
        val scheme = link.substringBefore("://").lowercase()
        return when (scheme) {
            "vless" -> parseUrlStyle(link, "vless", source)
            "trojan" -> parseUrlStyle(link, "trojan", source)
            "ss" -> parseSs(link, source)
            "vmess" -> parseVmess(link, source)
            "wireguard", "wg" -> parseWireGuard(link, source)
            "socks", "socks5", "socks4" -> parseUrlStyle(link, "socks", source)
            "http", "https" -> parseUrlStyle(link, "http", source)
            else -> null
        }
    }

    // ---------- 通用 URL 风格链接 vless/trojan/socks/http ----------
    private fun parseUrlStyle(link: String, protocol: String, source: String): Node? {
        var rest = link.substringAfter("://")
        var name = ""
        val hashIdx = rest.indexOf('#')
        if (hashIdx >= 0) {
            name = urlDecode(rest.substring(hashIdx + 1))
            rest = rest.substring(0, hashIdx)
        }
        var query = ""
        val qIdx = rest.indexOf('?')
        if (qIdx >= 0) {
            query = rest.substring(qIdx + 1)
            rest = rest.substring(0, qIdx)
        }
        val params = parseQuery(query)
        val atIdx = rest.lastIndexOf('@')
        if (atIdx < 0) return null
        var userInfo = rest.substring(0, atIdx)
        val hostPort = rest.substring(atIdx + 1).substringBefore('/')
        val (host, port) = splitHostPort(hostPort) ?: return null

        val node = Node(
            id = newId(), name = name, protocol = protocol,
            address = host, port = port, source = source
        )
        userInfo = urlDecode(userInfo)
        when (protocol) {
            "vless", "trojan" -> node.secret = userInfo
            "socks", "http" -> {
                // user:pass 或 base64(user:pass)
                val decoded = if (!userInfo.contains(':')) decodeBase64Loose(userInfo) else null
                val cred = decoded ?: userInfo
                node.username = cred.substringBefore(':', "")
                node.secret = cred.substringAfter(':', "")
            }
        }
        applyParams(node, params)
        if (node.name.isBlank()) node.name = "$host:$port"
        return node
    }

    private fun applyParams(node: Node, p: Map<String, String>) {
        node.network = normalizeNetwork(p["type"] ?: p["network"] ?: node.network)
        node.security = (p["security"] ?: if (node.protocol == "trojan") "tls" else node.security).lowercase()
        p["sni"]?.let { node.sni = it } ?: p["peer"]?.let { node.sni = it }
        p["host"]?.let { node.host = it }
        p["path"]?.let { node.path = it }
        node.grpcServiceName = p["serviceName"] ?: ""
        node.alpn = p["alpn"] ?: ""
        node.fingerprint = p["fp"] ?: p["fingerprint"] ?: ""
        node.ech = p["ech"] ?: ""
        node.flow = p["flow"] ?: ""
        node.allowInsecure = p["allowInsecure"] == "1" || p["allowInsecure"] == "true" ||
            p["insecure"] == "1" || p["skip-cert-verify"] == "true"
        node.realityPublicKey = p["pbk"] ?: ""
        node.realityShortId = p["sid"] ?: ""
        node.xhttpMode = p["mode"] ?: ""
        node.xmux = p["xmux"] ?: ""
        p["fragment"]?.let { node.fragment = parseFragment(it) }
        if (node.network == "grpc" && node.grpcServiceName.isBlank()) {
            node.grpcServiceName = p["path"]?.trim('/') ?: ""
        }
    }

    fun normalizeNetwork(n: String): String = when (n.lowercase()) {
        "ws", "websocket" -> "ws"
        "xhttp", "splithttp" -> "xhttp"
        "grpc" -> "grpc"
        "httpupgrade" -> "httpupgrade"
        "tcp", "raw", "none", "" -> "tcp"
        else -> n.lowercase()
    }

    /**
     * 解析订阅 fragment 参数，兼容三种格式：
     * - 面板 Shadowrocket 档：1,40-60,30-50,tlshello
     * - Happ 档：3,1,tlshello（无长度/间隔，用默认 40-60/30-50）
     * - Xray 风格：tlshello,100-200,10-20
     */
    fun parseFragment(raw: String): FragmentSpec {
        val tokens = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val spec = FragmentSpec()
        if (tokens.isEmpty()) return spec
        when {
            tokens.size >= 4 && tokens.last() == "tlshello" -> {
                spec.packets = "tlshello"
                spec.length = tokens[1]
                spec.interval = tokens[2]
            }
            tokens.first() == "tlshello" && tokens.size >= 3 -> {
                spec.packets = "tlshello"
                spec.length = tokens[1]
                spec.interval = tokens[2]
            }
            tokens.last() == "tlshello" -> {
                spec.packets = "tlshello" // Happ 格式，长度/间隔用默认
            }
            else -> {
                // 兜底：找形如 a-b 的长度与间隔
                val ranges = tokens.filter { it.contains('-') }
                if (ranges.isNotEmpty()) spec.length = ranges[0]
                if (ranges.size > 1) spec.interval = ranges[1]
            }
        }
        return spec
    }

    // ---------- Shadowsocks ----------
    private fun parseSs(link: String, source: String): Node? {
        var rest = link.substringAfter("://")
        var name = ""
        val hashIdx = rest.indexOf('#')
        if (hashIdx >= 0) {
            name = urlDecode(rest.substring(hashIdx + 1))
            rest = rest.substring(0, hashIdx)
        }
        var query = ""
        val qIdx = rest.indexOf('?')
        if (qIdx >= 0) {
            query = rest.substring(qIdx + 1)
            rest = rest.substring(0, qIdx)
        }
        val params = parseQuery(query)
        val node = Node(id = newId(), name = name, protocol = "ss", source = source, security = "none")
        if (rest.contains('@')) {
            val userInfo = rest.substringBeforeLast('@')
            val hostPort = rest.substringAfterLast('@').substringBefore('/')
            val (host, port) = splitHostPort(hostPort) ?: return null
            node.address = host; node.port = port
            val decoded = decodeBase64Loose(urlDecode(userInfo)) ?: urlDecode(userInfo)
            node.method = decoded.substringBefore(':', "")
            node.secret = decoded.substringAfter(':', "")
        } else {
            // 旧格式：整段 base64(method:password@host:port)
            val decoded = decodeBase64Loose(rest) ?: return null
            val cred = decoded.substringBeforeLast('@')
            val hostPort = decoded.substringAfterLast('@')
            val (host, port) = splitHostPort(hostPort) ?: return null
            node.address = host; node.port = port
            node.method = cred.substringBefore(':', "")
            node.secret = cred.substringAfter(':', "")
        }
        // v2ray-plugin（面板 SS+WS 形式）
        val plugin = params["plugin"] ?: ""
        if (plugin.contains("v2ray-plugin") || plugin.contains("mode=websocket")) {
            node.network = "ws"
            val pluginParams = plugin.split(';').mapNotNull {
                val kv = it.split('=', limit = 2)
                if (kv.size == 2) kv[0] to kv[1] else null
            }.toMap()
            node.host = pluginParams["host"] ?: ""
            node.path = pluginParams["path"] ?: ""
            if (plugin.contains("tls")) {
                node.security = "tls"
                node.sni = node.host
            }
        }
        applyParams(node, params.filterKeys { it != "plugin" })
        if (node.name.isBlank()) node.name = "${node.address}:${node.port}"
        return node
    }

    // ---------- VMess ----------
    private fun parseVmess(link: String, source: String): Node? {
        val body = link.substringAfter("://").substringBefore('#').substringBefore('?')
        val jsonText = decodeBase64Loose(body) ?: return null
        val o = JsonParser.parseString(jsonText).asJsonObject
        fun s(k: String) = o.get(k)?.takeIf { !it.isJsonNull }?.asString ?: ""
        val node = Node(
            id = newId(), protocol = "vmess", source = source,
            name = s("ps"), address = s("add"),
            port = s("port").toIntOrNull() ?: 443,
            secret = s("id"), alterId = s("aid").toIntOrNull() ?: 0,
            method = s("scy").ifBlank { "auto" },
            network = normalizeNetwork(s("net").ifBlank { "tcp" }),
            security = if (s("tls") == "tls") "tls" else "none",
            host = s("host"), path = s("path"),
            sni = s("sni"), alpn = s("alpn"), fingerprint = s("fp"),
            ech = s("ech")
        )
        if (node.network == "grpc") node.grpcServiceName = node.path.trim('/')
        if (node.name.isBlank()) node.name = "${node.address}:${node.port}"
        return if (node.address.isBlank()) null else node
    }

    // ---------- WireGuard / Warp ----------
    private fun parseWireGuard(link: String, source: String): Node? {
        var rest = link.substringAfter("://")
        var name = ""
        val hashIdx = rest.indexOf('#')
        if (hashIdx >= 0) {
            name = urlDecode(rest.substring(hashIdx + 1))
            rest = rest.substring(0, hashIdx)
        }
        var query = ""
        val qIdx = rest.indexOf('?')
        if (qIdx >= 0) {
            query = rest.substring(qIdx + 1)
            rest = rest.substring(0, qIdx)
        }
        val params = parseQuery(query)
        val atIdx = rest.lastIndexOf('@')
        if (atIdx < 0) return null
        val privateKey = urlDecode(rest.substring(0, atIdx))
        val hostPort = rest.substring(atIdx + 1).substringBefore('/')
        val (host, port) = splitHostPort(hostPort) ?: return null
        val node = Node(
            id = newId(), name = name, protocol = "wireguard", source = source,
            address = host, port = port, network = "udp", security = "none",
            wgPrivateKey = privateKey,
            wgPublicKey = params["publickey"] ?: params["publicKey"] ?: "",
            wgAddress = params["address"] ?: params["ip"] ?: "172.16.0.2/32",
            wgMtu = params["mtu"]?.toIntOrNull() ?: 1280,
            wgReserved = params["reserved"] ?: ""
        )
        if (node.name.isBlank()) node.name = "Warp $host:$port"
        return node
    }

    // ---------- Clash YAML ----------
    fun parseClash(text: String, source: String): List<Node> {
        val root = Yaml().load<Any>(text) as? Map<*, *> ?: return emptyList()
        val proxies = root["proxies"] as? List<*> ?: return emptyList()
        val result = mutableListOf<Node>()
        for (item in proxies) {
            val m = item as? Map<*, *> ?: continue
            val node = clashNode(m, source) ?: continue
            result.add(node)
        }
        return result
    }

    private fun clashNode(m: Map<*, *>, source: String): Node? {
        fun s(k: String): String = m[k]?.toString() ?: ""
        fun sub(k: String): Map<*, *>? = m[k] as? Map<*, *>
        val type = s("type").lowercase()
        val protocol = when (type) {
            "vless" -> "vless"; "trojan" -> "trojan"; "ss" -> "ss"
            "vmess" -> "vmess"; "wireguard" -> "wireguard"
            "socks5", "socks" -> "socks"; "http" -> "http"
            else -> return null
        }
        val node = Node(
            id = newId(), protocol = protocol, source = source,
            name = s("name"), address = s("server"),
            port = s("port").toIntOrNull() ?: 443,
            network = normalizeNetwork(s("network").ifBlank { "tcp" }),
            security = if (s("tls") == "true" || protocol == "trojan") "tls" else "none",
            sni = s("servername").ifBlank { s("sni") },
            fingerprint = s("client-fingerprint"),
            flow = s("flow"),
            allowInsecure = s("skip-cert-verify") == "true"
        )
        when (protocol) {
            "vless", "vmess" -> {
                node.secret = s("uuid")
                node.alterId = s("alterId").toIntOrNull() ?: 0
                node.method = s("cipher").ifBlank { "auto" }
            }
            "trojan", "ss" -> {
                node.secret = s("password")
                node.method = s("cipher")
            }
            "socks", "http" -> {
                node.username = s("username")
                node.secret = s("password")
            }
            "wireguard" -> {
                node.network = "udp"; node.security = "none"
                node.wgPrivateKey = s("private-key")
                node.wgPublicKey = s("public-key")
                val ips = listOf(s("ip"), s("ipv6")).filter { it.isNotBlank() }
                node.wgAddress = ips.joinToString(",").ifBlank { "172.16.0.2/32" }
                node.wgMtu = s("mtu").toIntOrNull() ?: 1280
                val reserved = m["reserved"]
                node.wgReserved = when (reserved) {
                    is List<*> -> reserved.joinToString(",")
                    else -> reserved?.toString() ?: ""
                }
            }
        }
        // ALPN 可能是列表
        val alpn = m["alpn"]
        node.alpn = when (alpn) {
            is List<*> -> alpn.joinToString(",")
            else -> alpn?.toString() ?: ""
        }
        sub("ws-opts")?.let { ws ->
            node.network = "ws"
            node.path = ws["path"]?.toString() ?: ""
            (ws["headers"] as? Map<*, *>)?.let { h ->
                node.host = h["Host"]?.toString() ?: h["host"]?.toString() ?: ""
            }
        }
        sub("grpc-opts")?.let { g ->
            node.network = "grpc"
            node.grpcServiceName = g["grpc-service-name"]?.toString() ?: ""
        }
        sub("xhttp-opts")?.let { x ->
            node.network = "xhttp"
            node.path = x["path"]?.toString() ?: ""
            node.host = x["host"]?.toString() ?: node.host
            node.xhttpMode = x["mode"]?.toString() ?: ""
        }
        sub("reality-opts")?.let { r ->
            node.security = "reality"
            node.realityPublicKey = r["public-key"]?.toString() ?: ""
            node.realityShortId = r["short-id"]?.toString() ?: ""
        }
        sub("ech-opts")?.let { e ->
            if (e["enable"]?.toString() == "true") {
                val config = e["config"]?.toString() ?: ""
                val qsn = e["query-server-name"]?.toString() ?: ""
                node.ech = when {
                    config.isNotBlank() -> config
                    qsn.isNotBlank() -> "$qsn+https://dns.alidns.com/dns-query"
                    else -> "cloudflare-ech.com+https://dns.alidns.com/dns-query"
                }
            }
        }
        if (node.name.isBlank()) node.name = "${node.address}:${node.port}"
        return if (node.address.isBlank()) null else node
    }

    // ---------- sing-box JSON ----------
    fun parseSingBox(text: String, source: String): List<Node> {
        val root = JsonParser.parseString(text).asJsonObject
        val outbounds = root.getAsJsonArray("outbounds") ?: return emptyList()
        val result = mutableListOf<Node>()
        for (el in outbounds) {
            val o = el.asJsonObject
            val node = singBoxNode(o, source) ?: continue
            result.add(node)
        }
        return result
    }

    private fun singBoxNode(o: JsonObject, source: String): Node? {
        fun s(obj: JsonObject?, k: String): String =
            obj?.get(k)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString ?: ""
        val type = s(o, "type").lowercase()
        val protocol = when (type) {
            "vless" -> "vless"; "trojan" -> "trojan"; "shadowsocks" -> "ss"
            "vmess" -> "vmess"; "wireguard" -> "wireguard"
            "socks" -> "socks"; "http" -> "http"
            else -> return null
        }
        val node = Node(
            id = newId(), protocol = protocol, source = source,
            name = s(o, "tag"), address = s(o, "server"),
            port = o.get("server_port")?.asInt ?: 443,
            flow = s(o, "flow")
        )
        when (protocol) {
            "vless", "vmess" -> {
                node.secret = s(o, "uuid")
                node.method = s(o, "security").ifBlank { "auto" }
                node.alterId = o.get("alter_id")?.asInt ?: 0
            }
            "trojan", "ss" -> {
                node.secret = s(o, "password")
                node.method = s(o, "method")
            }
            "socks", "http" -> {
                node.username = s(o, "username")
                node.secret = s(o, "password")
            }
            "wireguard" -> {
                node.network = "udp"; node.security = "none"
                node.wgPrivateKey = s(o, "private_key")
                node.wgPublicKey = s(o, "peer_public_key")
                val local = o.getAsJsonArray("local_address")
                node.wgAddress = local?.joinToString(",") { it.asString } ?: "172.16.0.2/32"
                node.wgMtu = o.get("mtu")?.asInt ?: 1280
                val reserved = o.getAsJsonArray("reserved")
                node.wgReserved = reserved?.joinToString(",") { it.asString } ?: ""
            }
        }
        o.getAsJsonObject("transport")?.let { t ->
            node.network = normalizeNetwork(s(t, "type").ifBlank { "tcp" })
            node.path = s(t, "path")
            node.grpcServiceName = s(t, "service_name")
            node.xhttpMode = s(t, "mode")
            t.getAsJsonObject("headers")?.let { h ->
                node.host = s(h, "Host").ifBlank { s(h, "host") }
            }
            if (node.host.isBlank()) node.host = s(t, "host")
        }
        o.getAsJsonObject("tls")?.let { tls ->
            if (tls.get("enabled")?.asBoolean == true) node.security = "tls"
            node.sni = s(tls, "server_name")
            node.allowInsecure = tls.get("insecure")?.asBoolean == true
            val alpnArr = tls.getAsJsonArray("alpn")
            node.alpn = alpnArr?.joinToString(",") { it.asString } ?: ""
            tls.getAsJsonObject("utls")?.let { node.fingerprint = s(it, "fingerprint") }
            tls.getAsJsonObject("reality")?.let { r ->
                if (r.get("enabled")?.asBoolean == true) {
                    node.security = "reality"
                    node.realityPublicKey = s(r, "public_key")
                    node.realityShortId = s(r, "short_id")
                }
            }
            tls.getAsJsonObject("ech")?.let { e ->
                if (e.get("enabled")?.asBoolean == true) {
                    val config = s(e, "config")
                    val qsn = s(e, "query_server_name")
                    node.ech = when {
                        config.isNotBlank() -> config
                        qsn.isNotBlank() -> "$qsn+https://dns.alidns.com/dns-query"
                        else -> "cloudflare-ech.com+https://dns.alidns.com/dns-query"
                    }
                }
            }
        }
        if (node.name.isBlank()) node.name = "${node.address}:${node.port}"
        return if (node.address.isBlank()) null else node
    }

    // ---------- 工具 ----------
    fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull {
            val kv = it.split('=', limit = 2)
            if (kv.size == 2) kv[0] to urlDecode(kv[1]) else kv[0] to ""
        }.toMap()
    }

    fun splitHostPort(hostPort: String): Pair<String, Int>? {
        val s = hostPort.trim()
        if (s.startsWith("[")) {
            val end = s.indexOf(']')
            if (end < 0) return null
            val host = s.substring(1, end)
            val port = s.substring(end + 1).removePrefix(":").toIntOrNull() ?: 443
            return host to port
        }
        val idx = s.lastIndexOf(':')
        if (idx < 0) return s to 443
        val host = s.substring(0, idx)
        val port = s.substring(idx + 1).toIntOrNull() ?: return null
        return host to port
    }

    fun urlDecode(s: String): String =
        runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    fun decodeBase64Loose(s: String): String? {
        val cleaned = s.trim().replace('-', '+').replace('_', '/')
        if (cleaned.isEmpty()) return null
        val padded = cleaned + "=".repeat((4 - cleaned.length % 4) % 4)
        return runCatching {
            String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
        }.getOrNull()
    }
}
