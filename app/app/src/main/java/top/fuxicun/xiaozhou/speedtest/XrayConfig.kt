package top.fuxicun.xiaozhou.speedtest

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 生成 Xray 核心配置：本地 SOCKS 入站（仅 APP 自己用）+ 节点出站。
 * 出站 settings 使用 v26.12.22 的扁平格式（旧 vnext/servers 嵌套已被核心移除）。
 */
object XrayConfig {

    fun build(node: Node, socksPort: Int, fragmentOn: Boolean, echOn: Boolean): String {
        val root = JsonObject()
        root.add("log", JsonObject().apply { addProperty("loglevel", "warning") })
        root.add("stats", JsonObject())
        root.add("policy", JsonObject().apply {
            add("system", JsonObject().apply {
                addProperty("statsOutboundUplink", true)
                addProperty("statsOutboundDownlink", true)
            })
        })
        root.add("dns", JsonObject().apply {
            addProperty("queryStrategy", "UseIPv4")
            add("servers", JsonArray().apply { add("223.5.5.5"); add("8.8.8.8") })
        })

        val inbound = JsonObject().apply {
            addProperty("tag", "socks-in")
            addProperty("listen", "127.0.0.1")
            addProperty("port", socksPort)
            addProperty("protocol", "socks")
            add("settings", JsonObject().apply {
                addProperty("auth", "noauth")
                addProperty("udp", true)
            })
            add("sniffing", JsonObject().apply {
                addProperty("enabled", true)
                add("destOverride", JsonArray().apply { add("http"); add("tls") })
            })
        }
        root.add("inbounds", JsonArray().apply { add(inbound) })

        val outbounds = JsonArray()
        outbounds.add(proxyOutbound(node, fragmentOn, echOn))
        outbounds.add(JsonObject().apply {
            addProperty("tag", "direct"); addProperty("protocol", "freedom")
            add("settings", JsonObject())
        })
        outbounds.add(JsonObject().apply {
            addProperty("tag", "block"); addProperty("protocol", "blackhole")
            add("settings", JsonObject())
        })
        root.add("outbounds", outbounds)

        root.add("routing", JsonObject().apply {
            addProperty("domainStrategy", "AsIs")
            add("rules", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("type", "field")
                    add("ip", JsonArray().apply { add("127.0.0.0/8") })
                    addProperty("outboundTag", "direct")
                })
            })
        })
        return Gson().toJson(root)
    }


    /** 批量真连接：一个核心多入站多出站，routing 入站->出站一一对应，批内并发 */
    data class BatchEntry(val node: Node, val socksPort: Int, val fragmentOn: Boolean, val echOn: Boolean)

    fun buildBatch(entries: List<BatchEntry>): String {
        val root = JsonObject()
        root.add("log", JsonObject().apply { addProperty("loglevel", "warning") })
        root.add("dns", JsonObject().apply {
            addProperty("queryStrategy", "UseIPv4")
            add("servers", JsonArray().apply { add("223.5.5.5"); add("8.8.8.8") })
        })
        val inbounds = JsonArray()
        val outbounds = JsonArray()
        val rules = JsonArray()
        entries.forEachIndexed { i, e ->
            inbounds.add(JsonObject().apply {
                addProperty("tag", "in-$i")
                addProperty("listen", "127.0.0.1")
                addProperty("port", e.socksPort)
                addProperty("protocol", "socks")
                add("settings", JsonObject().apply {
                    addProperty("auth", "noauth"); addProperty("udp", false)
                })
            })
            outbounds.add(proxyOutbound(e.node, e.fragmentOn, e.echOn, "proxy-$i"))
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add("in-$i") })
                addProperty("outboundTag", "proxy-$i")
            })
        }
        outbounds.add(JsonObject().apply {
            addProperty("tag", "direct"); addProperty("protocol", "freedom")
            add("settings", JsonObject())
        })
        outbounds.add(JsonObject().apply {
            addProperty("tag", "block"); addProperty("protocol", "blackhole")
            add("settings", JsonObject())
        })
        root.add("inbounds", inbounds)
        root.add("outbounds", outbounds)
        root.add("routing", JsonObject().apply {
            addProperty("domainStrategy", "AsIs")
            add("rules", rules)
        })
        return Gson().toJson(root)
    }

    private fun proxyOutbound(node: Node, fragmentOn: Boolean, echOn: Boolean, tag: String = "proxy"): JsonObject {
        val out = JsonObject()
        out.addProperty("tag", tag)
        val settings = JsonObject()
        when (node.protocol) {
            "vless" -> {
                out.addProperty("protocol", "vless")
                settings.addProperty("address", node.address)
                settings.addProperty("port", node.port)
                settings.addProperty("id", node.secret)
                settings.addProperty("encryption", "none")
                if (node.flow.isNotBlank()) settings.addProperty("flow", node.flow)
            }
            "vmess" -> {
                out.addProperty("protocol", "vmess")
                settings.addProperty("address", node.address)
                settings.addProperty("port", node.port)
                settings.addProperty("id", node.secret)
                settings.addProperty("alterId", node.alterId)
                settings.addProperty("security", node.method.ifBlank { "auto" })
            }
            "trojan" -> {
                out.addProperty("protocol", "trojan")
                settings.addProperty("address", node.address)
                settings.addProperty("port", node.port)
                settings.addProperty("password", node.secret)
            }
            "ss" -> {
                out.addProperty("protocol", "shadowsocks")
                settings.addProperty("address", node.address)
                settings.addProperty("port", node.port)
                settings.addProperty("method", node.method.ifBlank { "aes-256-gcm" })
                settings.addProperty("password", node.secret)
            }
            "socks" -> {
                out.addProperty("protocol", "socks")
                settings.addProperty("address", node.address)
                settings.addProperty("port", node.port)
                if (node.username.isNotBlank()) {
                    settings.addProperty("user", node.username)
                    settings.addProperty("pass", node.secret)
                }
            }
            "http" -> {
                out.addProperty("protocol", "http")
                settings.addProperty("address", node.address)
                settings.addProperty("port", node.port)
                if (node.username.isNotBlank()) {
                    settings.addProperty("user", node.username)
                    settings.addProperty("pass", node.secret)
                }
            }
            "wireguard" -> {
                out.addProperty("protocol", "wireguard")
                settings.addProperty("secretKey", node.wgPrivateKey)
                settings.add("address", JsonArray().apply {
                    node.wgAddress.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        .forEach { add(it) }
                })
                settings.addProperty("mtu", node.wgMtu)
                val peer = JsonObject().apply {
                    addProperty("publicKey", node.wgPublicKey)
                    addProperty("endpoint", endpointOf(node.address, node.port))
                    add("allowedIPs", JsonArray().apply { add("0.0.0.0/0"); add("::/0") })
                    addProperty("keepAlive", 25)
                    val reserved = node.wgReserved.split(',').mapNotNull { it.trim().toIntOrNull() }
                    if (reserved.isNotEmpty()) {
                        add("reserved", JsonArray().apply { reserved.forEach { add(it) } })
                    }
                }
                settings.add("peers", JsonArray().apply { add(peer) })
            }
            else -> {
                out.addProperty("protocol", "freedom")
            }
        }
        out.add("settings", settings)
        if (node.protocol != "wireguard") {
            out.add("streamSettings", streamSettings(node, fragmentOn, echOn))
        }
        return out
    }

    private fun endpointOf(address: String, port: Int): String =
        if (address.contains(':') && !address.startsWith("[")) "[$address]:$port" else "$address:$port"

    private fun streamSettings(node: Node, fragmentOn: Boolean, echOn: Boolean): JsonObject {
        val ss = JsonObject()
        val network = when (node.network) {
            "ws" -> "ws"; "xhttp" -> "xhttp"; "grpc" -> "grpc"
            "httpupgrade" -> "httpupgrade"; else -> "tcp"
        }
        ss.addProperty("network", network)
        val security = when (node.security.lowercase()) {
            "tls" -> "tls"; "reality" -> "reality"; else -> "none"
        }
        ss.addProperty("security", security)

        if (security == "tls") {
            val tls = JsonObject()
            val serverName = node.sni.ifBlank { node.host }
            if (serverName.isNotBlank()) tls.addProperty("serverName", serverName)
            if (node.fingerprint.isNotBlank()) tls.addProperty("fingerprint", node.fingerprint)
            if (node.alpn.isNotBlank()) {
                tls.add("alpn", JsonArray().apply {
                    node.alpn.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it) }
                })
            }
            if (echOn && node.ech.isNotBlank()) {
                tls.addProperty("echConfigList", node.ech)
            }
            ss.add("tlsSettings", tls)
        }
        if (security == "reality") {
            val reality = JsonObject()
            reality.addProperty("serverName", node.sni)
            reality.addProperty("fingerprint", node.fingerprint.ifBlank { "chrome" })
            reality.addProperty("publicKey", node.realityPublicKey)
            reality.addProperty("shortId", node.realityShortId)
            reality.addProperty("spiderX", "")
            ss.add("realitySettings", reality)
        }

        when (network) {
            "ws" -> ss.add("wsSettings", JsonObject().apply {
                addProperty("path", node.path.ifBlank { "/" })
                if (node.host.isNotBlank()) {
                    add("headers", JsonObject().apply { addProperty("Host", node.host) })
                }
            })
            "xhttp" -> ss.add("xhttpSettings", JsonObject().apply {
                addProperty("path", node.path.ifBlank { "/" })
                if (node.host.isNotBlank()) addProperty("host", node.host)
                if (node.xhttpMode.isNotBlank()) addProperty("mode", node.xhttpMode)
                if (node.xmux.isNotBlank()) {
                    runCatching { JsonParser.parseString(node.xmux) }.getOrNull()
                        ?.let { add("xmux", it) }
                }
            })
            "grpc" -> ss.add("grpcSettings", JsonObject().apply {
                addProperty("serviceName", node.grpcServiceName)
                addProperty("multiMode", false)
            })
            "httpupgrade" -> ss.add("httpupgradeSettings", JsonObject().apply {
                addProperty("path", node.path.ifBlank { "/" })
                if (node.host.isNotBlank()) addProperty("host", node.host)
            })
        }

        if (fragmentOn) {
            val spec = node.fragment ?: FragmentSpec()
            // 新版核心 finalmask fragment：packets/lengths/delays
            val fragment = JsonObject().apply {
                addProperty("type", "fragment")
                add("settings", JsonObject().apply {
                    addProperty("packets", spec.packets)
                    add("lengths", JsonArray().apply { add(spec.length) })
                    add("delays", JsonArray().apply { add(spec.interval) })
                })
            }
            ss.add("finalmask", JsonObject().apply {
                add("tcp", JsonArray().apply { add(fragment) })
            })
        }
        return ss
    }

    /** 按设置决定分片/ECH 是否开启 */
    fun fragmentEnabled(node: Node, mode: Int): Boolean = when (mode) {
        1 -> true
        2 -> false
        else -> node.fragment != null
    }

    fun echEnabled(node: Node, mode: Int): Boolean = mode != 1 && node.ech.isNotBlank()
}
