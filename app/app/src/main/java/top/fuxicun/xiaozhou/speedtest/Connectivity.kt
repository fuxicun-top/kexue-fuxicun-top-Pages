package top.fuxicun.xiaozhou.speedtest

import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
 * - 真连接（HTTP Ping）：单核心多出站并发（每节点一个出站+一个本地入站，
 *   routing 一一对应），分批并发请求轻量地址，97 个节点约 1 分钟内测完。
 *   旧版逐个串行起停核心+8 秒超时+出口查询，几十个节点要几分钟（v1.0.6 已改）。
 */
class ConnectivityTester {
    private val stopFlag = AtomicBoolean(false)
    fun stop() = stopFlag.set(true)

    fun tcpPing(node: Node, timeoutMs: Int = 2000): Long = tcpPingReason(node, timeoutMs).first

    /** TCP Ping 并给出失败原因简述（超时/拒绝/DNS失败） */
    fun tcpPingReason(node: Node, timeoutMs: Int = 2000): Pair<Long, String> {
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
        return try {
            val port = Core.start(node, fragmentOn, echOn)
            val (ms, exit, err) = httpPingViaProxy(node, port)
            lastHttpError = err
            ms to exit
        } catch (e: Throwable) {
            lastHttpError = classify(e, "真连接")
            AppLog.run("真连接测试失败 ${node.title()} ${node.endpoint()}：${e.message?.take(120)}")
            -1L to ""
        } finally {
            Core.stop()
        }
    }

    /**
     * 经已启动核心的某个入站端口测真连接（批量并发共用）。
     * 总预算约 6 秒封顶：generate_204 主测（5 秒超时），快速失败才用剩余预算试 trace；
     * 成功后出口 IP 查询 3 秒超时，不拖长尾。
     */
    fun httpPingViaProxy(node: Node, socksPort: Int): Triple<Long, String, String> {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
        val start = System.nanoTime()
        val code = requestViaProxy(proxy, "https://www.gstatic.com/generate_204", 5000)
        if (code !in 200..399) {
            val elapsedMs = (System.nanoTime() - start) / 1_000_000
            val remain = (6000 - elapsedMs).toInt()
            if (remain < 800) {
                return Triple(-1L, "", "真连接超时")
            }
            val code2 = requestViaProxy(proxy, "https://www.cloudflare.com/cdn-cgi/trace", remain)
            if (code2 !in 200..399) {
                return Triple(-1L, "", "握手/请求失败")
            }
        }
        val ms = (System.nanoTime() - start) / 1_000_000
        val exit = fetchExitIp(proxy)
        return Triple(ms, exit, "")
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
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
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
     * 真连接并发：单核心多出站，每批 concurrency 个节点并发，批间重启核心。
     * onStart 在每个节点开始测时回调（并发下多节点同时测试中），
     * onProgress(done,total,node,result) 每完成一个立刻回调。
     */
    fun batch(
        nodes: List<Node>,
        mode: Int,
        fragmentMode: Int,
        echMode: Int,
        concurrency: Int = 16,
        onProgress: (Int, Int, Node, ConnectivityResult) -> Unit,
        onStart: (Int, Int, Node) -> Unit = { _, _, _ -> }
    ): List<ConnectivityResult> {
        stopFlag.set(false)
        val total = nodes.size
        val results = java.util.Collections.synchronizedList(mutableListOf<ConnectivityResult>())
        val doneCount = AtomicInteger(0)
        val tcpResults = java.util.concurrent.ConcurrentHashMap<String, Long>()
        val tcpErrors = java.util.concurrent.ConcurrentHashMap<String, String>()

        fun emit(node: Node, result: ConnectivityResult) {
            results.add(result)
            onProgress(doneCount.incrementAndGet(), total, node, result)
        }

        if (mode != 2) {
            // TCP 阶段 32 并发、2 秒超时，先筛死 IP；完成一个报一个（仅TCP模式）
            val pool = Executors.newFixedThreadPool(32)
            val completion = ExecutorCompletionService<Pair<Node, Pair<Long, String>>>(pool)
            nodes.forEach { node ->
                completion.submit {
                    node to if (stopFlag.get()) (-1L to "已停止") else tcpPingReason(node, 2000)
                }
            }
            repeat(total) {
                val (node, pair) = runCatching {
                    completion.take().get(4, TimeUnit.SECONDS)
                }.getOrNull() ?: return@repeat
                tcpResults[node.id] = pair.first
                tcpErrors[node.id] = pair.second
                if (mode == 1) {
                    onStart(doneCount.get() + 1, total, node)
                    emit(node, ConnectivityResult(node.id, pair.first, -1, "",
                        if (pair.first > 0) "" else pair.second.ifBlank { "TCP 不通" }))
                }
            }
            pool.shutdownNow()
            AppLog.run("批量TCP Ping完成：${total}个，通${tcpResults.values.count { it > 0 }}个")
            if (mode == 1) return results
        }

        // TCP 不通的直接判不通，不进真连接队列
        val queue = mutableListOf<Node>()
        for (node in nodes) {
            if (mode == 0 && (tcpResults[node.id] ?: -1) <= 0) {
                emit(node, ConnectivityResult(node.id, tcpResults[node.id] ?: -1, -1, "",
                    tcpErrors[node.id] ?: "TCP 不通"))
            } else queue.add(node)
        }

        // 真连接：分批单核心多出站并发
        val batchSize = concurrency.coerceIn(1, 32)
        var index = 0
        while (index < queue.size && !stopFlag.get()) {
            val chunk = queue.subList(index, minOf(index + batchSize, queue.size))
            index += chunk.size
            val ports = Core.freePorts(chunk.size)
            val entries = chunk.mapIndexed { i, node ->
                XrayConfig.BatchEntry(
                    node, ports[i],
                    XrayConfig.fragmentEnabled(node, fragmentMode),
                    XrayConfig.echEnabled(node, echMode)
                )
            }
            try {
                Core.startBatch(entries)
            } catch (e: Throwable) {
                AppLog.run("批量核心启动失败：${e.message?.take(160)}")
                chunk.forEach { node ->
                    emit(node, ConnectivityResult(node.id, tcpResults[node.id] ?: -1, -1, "",
                        "核心启动失败"))
                }
                continue
            }
            val pool = Executors.newFixedThreadPool(chunk.size)
            val completion = ExecutorCompletionService<Pair<Node, ConnectivityResult>>(pool)
            chunk.forEachIndexed { i, node ->
                completion.submit {
                    onStart(doneCount.get() + 1, total, node)
                    val tcp = tcpResults[node.id] ?: -1
                    val result = if (stopFlag.get()) {
                        ConnectivityResult(node.id, tcp, -1, "", "已停止")
                    } else {
                        val (httpMs, exitIp, err) = runCatching {
                            httpPingViaProxy(node, ports[i])
                        }.getOrDefault(Triple(-1L, "", "真连接不通"))
                        ConnectivityResult(node.id, tcp, httpMs, exitIp,
                            if (httpMs > 0) "" else err.ifBlank { "真连接不通" })
                    }
                    node to result
                }
            }
            repeat(chunk.size) {
                val pair = runCatching {
                    completion.take().get(12, TimeUnit.SECONDS)
                }.getOrNull()
                if (pair != null) emit(pair.first, pair.second)
            }
            pool.shutdownNow()
            Core.stop()
        }
        AppLog.run(
            "批量连通性完成：${results.size}个，通${results.count { it.ok }}个" +
                if (stopFlag.get()) "（已停止）" else ""
        )
        return results
    }
}
