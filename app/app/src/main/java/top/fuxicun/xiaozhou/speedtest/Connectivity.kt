package top.fuxicun.xiaozhou.speedtest

import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 连通性状态：0 未测，1 通，2 不通 */
object PingStatus {
    const val UNKNOWN = 0
    const val OK = 1
    const val FAIL = 2
}

/** 纯逻辑：延迟分级/筛选/排序（可单元测试） */
object ConnectivityLogic {
    /** 延迟颜色分级：0 未测 1 优秀(<150) 2 良好(<400) 3 较慢(<1000) 4 很慢 5 不通 */
    fun grade(status: Int, ms: Long): Int = when {
        status == PingStatus.FAIL -> 5
        status != PingStatus.OK || ms < 0 -> 0
        ms < 150 -> 1
        ms < 400 -> 2
        ms < 1000 -> 3
        else -> 4
    }

    fun gradeText(status: Int, ms: Long): String = when (grade(status, ms)) {
        5 -> "不通"
        0 -> "未测"
        else -> "${ms}ms"
    }

    fun onlyOk(nodes: List<Node>): List<Node> = nodes.filter { it.pingStatus == PingStatus.OK }

    /** 按真连接延迟升序，未测/不通排最后 */
    fun sortByPing(nodes: List<Node>): List<Node> = nodes.sortedWith(
        compareBy(
            { if (it.pingStatus == PingStatus.OK) 0 else if (it.pingStatus == PingStatus.UNKNOWN) 1 else 2 },
            { if (it.httpPingMs > 0) it.httpPingMs else if (it.tcpPingMs > 0) it.tcpPingMs else Long.MAX_VALUE }
        )
    )

    /**
     * 批量测速队列过滤：测过连通性的节点里只留通的；
     * 全部未测则原样返回（调用方提示先测连通性）。
     * 返回 (可测队列, 跳过的不通数量, 是否有未测节点混入)
     */
    fun speedQueue(nodes: List<Node>): Triple<List<Node>, Int, Boolean> {
        val anyTested = nodes.any { it.pingStatus != PingStatus.UNKNOWN }
        if (!anyTested) return Triple(nodes, 0, true)
        val ok = nodes.filter { it.pingStatus == PingStatus.OK }
        val untested = nodes.filter { it.pingStatus == PingStatus.UNKNOWN }
        val skipped = nodes.count { it.pingStatus == PingStatus.FAIL }
        return Triple(ok + untested, skipped, untested.isNotEmpty())
    }
}

data class ConnectivityResult(
    val nodeId: String,
    val tcpMs: Long,      // -1 不通/未测
    val httpMs: Long,     // 真连接延迟，-1 不通/未测
    val exitIp: String,
    val error: String
) {
    val ok: Boolean get() = httpMs > 0 || tcpMs > 0
}

/**
 * 批量连通性测试：
 * - TCP Ping：直连 address:port 测建连耗时，可高并发，先筛掉死 IP。
 * - 真连接（HTTP Ping）：逐个起核心经节点请求轻量地址，测真实可用延迟与出口。
 *   核心是单例，逐个串行并在每个节点后停核心+短暂间隔，避开 stopLoop 泄漏竞态。
 */
class ConnectivityTester {
    private val stopFlag = AtomicBoolean(false)
    fun stop() = stopFlag.set(true)

    fun tcpPing(node: Node, timeoutMs: Int = 3000): Long = tcpPingReason(node, timeoutMs).first

    /** TCP Ping 并给出失败原因简述（超时/拒绝/DNS失败） */
    fun tcpPingReason(node: Node, timeoutMs: Int = 3000): Pair<Long, String> {
        val start = System.nanoTime()
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(node.address, node.port), timeoutMs)
            }
            (System.nanoTime() - start) / 1_000_000 to ""
        } catch (e: Throwable) {
            -1L to classify(e, "TCP")
        }
    }

    private fun classify(e: Throwable, prefix: String): String {
        val name = e.javaClass.simpleName
        val msg = (e.message ?: "").lowercase()
        return when {
            name.contains("Timeout") || msg.contains("timed out") -> "$prefix 超时"
            name.contains("ConnectException") || msg.contains("refused") -> "$prefix 拒绝"
            name.contains("UnknownHost") -> "DNS 失败"
            name.contains("SSL") || msg.contains("handshake") -> "握手失败"
            else -> "$prefix 不通"
        }
    }

    @Volatile var lastHttpError: String = ""
        private set

    /** 真连接测试单个节点（阻塞，须后台线程）。成功返回 (延迟ms, 出口IP) */
    fun httpPing(node: Node, fragmentOn: Boolean, echOn: Boolean): Pair<Long, String> {
        var port = 0
        try {
            port = Core.start(node, fragmentOn, echOn)
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
            // 先请求 generate_204 测真连接延迟（响应极小）
            val start = System.nanoTime()
            val code = requestViaProxy(proxy, "https://www.gstatic.com/generate_204", 8000)
            if (code !in 200..399) {
                // 兜底再试 Cloudflare trace
                val code2 = requestViaProxy(proxy, "https://www.cloudflare.com/cdn-cgi/trace", 8000)
                if (code2 !in 200..399) {
                    lastHttpError = "握手/请求失败"
                    return -1L to ""
                }
            }
            val ms = (System.nanoTime() - start) / 1_000_000
            val exit = fetchExitIp(proxy)
            return ms to exit
        } catch (e: Throwable) {
            lastHttpError = classify(e, "真连接")
            AppLog.run("真连接测试失败 ${node.title()} ${node.endpoint()}：${e.message?.take(120)}")
            return -1L to ""
        } finally {
            Core.stop()
        }
    }

    private fun requestViaProxy(proxy: Proxy, url: String, timeoutMs: Int): Int {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection(proxy) as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "xiaozhou-speedtest/1.0")
            val code = conn.responseCode
            runCatching {
                conn.inputStream.use { input ->
                    val buf = ByteArray(4096)
                    var total = 0
                    while (total < 16384) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                    }
                }
            }
            code
        } catch (e: Throwable) {
            -1
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun fetchExitIp(proxy: Proxy): String {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL("https://www.cloudflare.com/cdn-cgi/trace").openConnection(proxy)
                as HttpURLConnection
            conn.connectTimeout = 6000
            conn.readTimeout = 6000
            conn.useCaches = false
            val text = conn.inputStream.use { input ->
                val buf = ByteArray(4096)
                val sb = StringBuilder()
                var total = 0
                while (total < 16384) {
                    val n = input.read(buf)
                    if (n < 0) break
                    sb.append(String(buf, 0, n, Charsets.UTF_8))
                    total += n
                }
                sb.toString()
            }
            text.lines().firstOrNull { it.startsWith("ip=") }?.substringAfter('=') ?: ""
        } catch (e: Throwable) {
            ""
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /**
     * 批量测试（阻塞，须后台线程）。
     * mode: 0=TCP+真连接 1=仅TCP 2=仅真连接
     * onProgress(done, total, node, result)
     */
    fun batch(
        nodes: List<Node>,
        mode: Int,
        fragmentMode: Int,
        echMode: Int,
        onProgress: (Int, Int, Node, ConnectivityResult) -> Unit,
        onStart: (Int, Int, Node) -> Unit = { _, _, _ -> }
    ): List<ConnectivityResult> {
        stopFlag.set(false)
        val results = mutableListOf<ConnectivityResult>()
        val tcpResults = mutableMapOf<String, Long>()
        val tcpErrors = mutableMapOf<String, String>()

        if (mode != 2) {
            // TCP 阶段并发 16
            val pool = Executors.newFixedThreadPool(16)
            val futures = nodes.map { node ->
                pool.submit<Pair<Long, String>> {
                    if (stopFlag.get()) -1L to "已停止" else tcpPingReason(node)
                }
            }
            nodes.forEachIndexed { i, node ->
                val (ms, err) = runCatching { futures[i].get(6, TimeUnit.SECONDS) }
                    .getOrDefault(-1L to "TCP 超时")
                tcpResults[node.id] = ms
                tcpErrors[node.id] = err
            }
            pool.shutdownNow()
            AppLog.run("批量TCP Ping完成：${nodes.size}个，通${tcpResults.values.count { it > 0 }}个")
            if (mode == 1) {
                nodes.forEachIndexed { i, node ->
                    val tcp = tcpResults[node.id] ?: -1
                    onStart(i + 1, nodes.size, node)
                    val result = ConnectivityResult(
                        node.id, tcp, -1, "",
                        if (tcp > 0) "" else (tcpErrors[node.id] ?: "TCP 不通")
                    )
                    results.add(result)
                    onProgress(i + 1, nodes.size, node, result)
                }
                return results
            }
        }

        // 真连接阶段串行（核心单例）；TCP 不通的直接判不通不再起核心，省时间
        var done = 0
        for (node in nodes) {
            if (stopFlag.get()) break
            done++
            onStart(done, nodes.size, node)
            val tcp = tcpResults[node.id] ?: -1
            val result = if (mode == 0 && tcp <= 0) {
                ConnectivityResult(node.id, tcp, -1, "", tcpErrors[node.id] ?: "TCP 不通")
            } else {
                val fragmentOn = XrayConfig.fragmentEnabled(node, fragmentMode)
                val echOn = XrayConfig.echEnabled(node, echMode)
                val (httpMs, exitIp) = httpPing(node, fragmentOn, echOn)
                // 核心重启间隔，避开 stopLoop socket 泄漏竞态
                Thread.sleep(250)
                ConnectivityResult(
                    node.id, tcp, httpMs, exitIp,
                    if (httpMs > 0) "" else lastHttpError.ifBlank { "真连接不通" }
                )
            }
            results.add(result)
            onProgress(done, nodes.size, node, result)
        }
        AppLog.run(
            "批量连通性完成：${results.size}个，通${results.count { it.ok }}个" +
                if (stopFlag.get()) "（已停止）" else ""
        )
        return results
    }
}
