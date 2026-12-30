package top.fuxicun.xiaozhou.speedtest

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

data class SpeedSource(val name: String, val url: String)

object Sources {
    val cloudflare = SpeedSource(
        "Cloudflare",
        "https://speed.cloudflare.com/__down?bytes=25000000"
    )
    val tokyo = SpeedSource(
        "东京 LibreSpeed",
        "https://librespeed.a573.net/backend/garbage.php?ckSize=100&cors=true"
    )
    fun byIndex(index: Int, customUrl: String): SpeedSource = when (index) {
        1 -> tokyo
        2 -> SpeedSource("自定义", customUrl)
        else -> cloudflare
    }
}

data class LiveStats(
    val currentMBps: Double,
    val maxMBps: Double,
    val downloadedMB: Double,
    val elapsedSec: Double,
    val curve: List<Double>
)

data class TestOutcome(
    val maxMBps: Double,
    val stableMBps: Double,
    val avgMBps: Double,
    val downloadedMB: Double,
    val durationSec: Double,
    val latencyMinMs: Long,
    val latencyMedianMs: Long,
    val exitIp: String,
    val exitLoc: String,
    val exitColo: String,
    val error: String,
    val stopReason: String = ""
)

/**
 * 测速引擎：核心起本地 SOCKS 后，APP 用带代理的 HTTP 客户端流式下载逐块计数。
 * 最大速度用 1 秒滑动窗口，稳定平均剔除前 2 秒爬坡。
 *
 * v1.0.1 防闪退加固：
 * - 下载数据读后即弃、固定 32KB 缓冲，绝不累积内存；
 * - 结束时先断开全部连接并等下载线程真正退出，再停核心，
 *   避免 stopLoop 时仍有 socket 在用导致 native 竞态崩溃；
 * - 采样 500ms 一次、样本与曲线都有上限，UI 回调不刷爆主线程；
 * - 全路径 catch Throwable 并写运行日志，异常只报失败不闪退。
 */
class Engine {
    private val stopFlag = AtomicBoolean(false)
    @Volatile private var lastStopReason: String = ""
    private val activeConns: MutableSet<HttpURLConnection> =
        Collections.synchronizedSet(mutableSetOf())

    fun stop() {
        stopFlag.set(true)
        disconnectAll()
    }

    private fun disconnectAll() {
        synchronized(activeConns) {
            activeConns.forEach { runCatching { it.disconnect() } }
            activeConns.clear()
        }
    }

    fun runTest(
        node: Node,
        source: SpeedSource,
        durationSec: Int,
        connections: Int,
        capMB: Int,
        fragmentOn: Boolean,
        echOn: Boolean,
        onLive: (LiveStats) -> Unit,
        onPhase: (String) -> Unit
    ): TestOutcome {
        stopFlag.set(false)
        var latencyMin = -1L
        var latencyMedian = -1L
        var exitIp = ""; var exitLoc = ""; var exitColo = ""
        AppLog.run(
            "测速开始 ${node.title()} ${node.endpoint()} 源=${source.name}" +
                " 时长=${durationSec}s 连接=$connections 上限=${capMB}MB"
        )
        try {
            onPhase("正在连接节点 ${node.endpoint()} …")
            val port = Core.start(node, fragmentOn, echOn)
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))

            onPhase("探测延迟与出口 …")
            val latencies = mutableListOf<Long>()
            for (i in 0 until 6) {
                if (stopFlag.get()) break
                val t = measureLatency(proxy)
                if (i > 0 && t > 0) latencies.add(t)
            }
            if (latencies.isNotEmpty()) {
                latencies.sort()
                latencyMin = latencies.first()
                latencyMedian = latencies[latencies.size / 2]
            }
            val exit = fetchExitInfo(proxy)
            exitIp = exit.first; exitLoc = exit.second; exitColo = exit.third
            AppLog.run("延迟最小=${latencyMin}ms 中位=${latencyMedian}ms 出口=$exitIp $exitLoc $exitColo")

            onPhase("下载测速中（时长 ${durationSec}秒 · $connections 连接 · 上限 ${capMB}MB）…")
            val result = download(proxy, source, durationSec, connections, capMB, onLive)
            AppLog.run(
                "测速完成 最大=${"%.2f".format(result[0])} 稳定=${"%.2f".format(result[1])}" +
                    " 平均=${"%.2f".format(result[2])} MB/s 下载=${"%.1f".format(result[3])}MB"
            )
            return TestOutcome(
                maxMBps = result[0], stableMBps = result[1], avgMBps = result[2],
                downloadedMB = result[3], durationSec = result[4],
                latencyMinMs = latencyMin, latencyMedianMs = latencyMedian,
                exitIp = exitIp, exitLoc = exitLoc, exitColo = exitColo, error = "",
                stopReason = lastStopReason
            )
        } catch (e: Throwable) {
            AppLog.run("测速失败 ${node.title()}：${e.javaClass.simpleName} ${e.message?.take(160)}")
            return TestOutcome(
                0.0, 0.0, 0.0, 0.0, 0.0,
                latencyMin, latencyMedian, exitIp, exitLoc, exitColo,
                error = friendlyError(e)
            )
        } finally {
            disconnectAll()
            Core.stop()
        }
    }

    private fun friendlyError(e: Throwable): String {
        val msg = e.message ?: e.javaClass.simpleName
        return when {
            msg.contains("config error") -> "节点配置被核心拒绝：${msg.take(160)}"
            msg.contains("startup failed") || msg.contains("核心启动") ->
                "核心启动失败：${msg.take(160)}"
            msg.contains("timed out", true) || msg.contains("timeout", true) ->
                "连接超时（节点不通或被限速）"
            msg.contains("403") -> "测速源拒绝请求（403），换测速源试试"
            else -> msg.take(200)
        }
    }

    private fun openViaProxy(proxy: Proxy, url: String, timeoutMs: Int): HttpURLConnection {
        val conn = URL(url).openConnection(proxy) as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.useCaches = false
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "xiaozhou-speedtest/1.0")
        conn.setRequestProperty("Cache-Control", "no-cache")
        activeConns.add(conn)
        return conn
    }

    /** 只读前 16KB，防异常响应把内存吃满 */
    private fun readLimited(input: InputStream, maxBytes: Int = 16384): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (total < maxBytes) {
            val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun measureLatency(proxy: Proxy): Long {
        val start = System.nanoTime()
        var conn: HttpURLConnection? = null
        return try {
            conn = openViaProxy(proxy, "https://www.cloudflare.com/cdn-cgi/trace", 8000)
            conn.requestMethod = "GET"
            val code = conn.responseCode
            conn.inputStream.use { readLimited(it) }
            if (code in 200..399) (System.nanoTime() - start) / 1_000_000 else -1
        } catch (e: Throwable) {
            -1
        } finally {
            conn?.let { activeConns.remove(it); runCatching { it.disconnect() } }
        }
    }

    private fun fetchExitInfo(proxy: Proxy): Triple<String, String, String> {
        repeat(2) {
            var conn: HttpURLConnection? = null
            try {
                conn = openViaProxy(proxy, "https://www.cloudflare.com/cdn-cgi/trace", 8000)
                val text = conn.inputStream.use { String(readLimited(it), Charsets.UTF_8) }
                val map = text.lines().mapNotNull {
                    val kv = it.split('=', limit = 2)
                    if (kv.size == 2) kv[0] to kv[1] else null
                }.toMap()
                if (!map["ip"].isNullOrBlank()) {
                    return Triple(map["ip"] ?: "", map["loc"] ?: "", map["colo"] ?: "")
                }
            } catch (e: Throwable) {
                // 重试一次
            } finally {
                conn?.let { activeConns.remove(it); runCatching { it.disconnect() } }
            }
        }
        return Triple("", "", "")
    }

    /** 返回 [max, stable, avg, downloadedMB, durationSec] */
    private fun download(
        proxy: Proxy,
        source: SpeedSource,
        durationSec: Int,
        connections: Int,
        capMB: Int,
        onLive: (LiveStats) -> Unit
    ): DoubleArray {
        val connCount = connections.coerceIn(1, 16)
        val totalBytes = AtomicLong(0)
        val capBytes = capMB.toLong() * 1024 * 1024
        val deadline = System.currentTimeMillis() + durationSec * 1000L
        val pool = Executors.newFixedThreadPool(connCount)
        val errors = AtomicLong(0)
        val firstByteLogged = AtomicBoolean(false)
        val finishedThreads = AtomicLong(0)

        repeat(connCount) {
            pool.execute {
                val buffer = ByteArray(32 * 1024)
                while (!stopFlag.get() && System.currentTimeMillis() < deadline &&
                    totalBytes.get() < capBytes
                ) {
                    var conn: HttpURLConnection? = null
                    try {
                        val url = source.url + (if (source.url.contains('?')) "&" else "?") +
                            "r=" + System.nanoTime()
                        conn = openViaProxy(proxy, url, 15000)
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            errors.incrementAndGet()
                            if (!stopFlag.get()) Thread.sleep(300)
                            continue
                        }
                        val input: InputStream = conn.inputStream
                        while (!stopFlag.get() && System.currentTimeMillis() < deadline &&
                            totalBytes.get() < capBytes
                        ) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            // 读后即弃，只计数，绝不保存数据
                            totalBytes.addAndGet(n.toLong())
                            if (firstByteLogged.compareAndSet(false, true)) {
                                AppLog.run("下载首字节到达")
                            }
                        }
                        runCatching { input.close() }
                    } catch (e: Throwable) {
                        errors.incrementAndGet()
                        if (!stopFlag.get() &&
                            System.currentTimeMillis() < deadline
                        ) {
                            runCatching { Thread.sleep(300) }
                        }
                    } finally {
                        conn?.let {
                            activeConns.remove(it)
                            runCatching { it.disconnect() }
                        }
                    }
                }
                finishedThreads.incrementAndGet()
            }
        }

        // 采样：500ms 一次，1 秒滑动窗口算当前/最大速度；样本只留最近 3 秒
        val startMs = System.currentTimeMillis()
        val samples = ArrayDeque<Pair<Long, Long>>()
        samples.addLast(startMs to 0L)
        var maxMBps = 0.0
        val curve = mutableListOf<Double>()
        var bytesAt2s = -1L
        var lastLogSec = 0L
        while (System.currentTimeMillis() < deadline && totalBytes.get() < capBytes &&
            !stopFlag.get() && finishedThreads.get() < connCount
        ) {
            Thread.sleep(500)
            val now = System.currentTimeMillis()
            val bytes = totalBytes.get()
            samples.addLast(now to bytes)
            while (samples.size > 2 && samples.first().first < now - 3000) {
                samples.removeFirst()
            }
            if (bytesAt2s < 0 && now - startMs >= 2000) bytesAt2s = bytes
            val windowStart = samples.lastOrNull { it.first <= now - 1000 } ?: samples.first()
            val dt = (now - windowStart.first) / 1000.0
            val current = if (dt > 0) (bytes - windowStart.second) / dt / 1048576.0 else 0.0
            if (current > maxMBps) maxMBps = current
            curve.add(current)
            if (curve.size > 240) curve.removeAt(0)
            val elapsedSec = (now - startMs) / 1000
            if (elapsedSec > lastLogSec) {
                lastLogSec = elapsedSec
                AppLog.run(
                    "测速中 ${elapsedSec}s 当前=${"%.2f".format(current)} MB/s" +
                        " 已下载=${"%.1f".format(bytes / 1048576.0)}MB"
                )
            }
            runCatching {
                onLive(
                    LiveStats(
                        currentMBps = current,
                        maxMBps = maxMBps,
                        downloadedMB = bytes / 1048576.0,
                        elapsedSec = (now - startMs) / 1000.0,
                        curve = curve.toList()
                    )
                )
            }
        }
        val stopReason = when {
            stopFlag.get() -> "用户停止"
            totalBytes.get() >= capBytes -> "达到流量上限 ${capMB}MB"
            System.currentTimeMillis() >= deadline -> "达到时长 ${durationSec}秒"
            finishedThreads.get() >= connCount && totalBytes.get() > 0 ->
                "测速源文件下载完成（源站不再返回数据）"
            else -> "连接结束"
        }
        lastStopReason = stopReason
        AppLog.run("下载结束：$stopReason")
        // 先断开全部连接，再等下载线程真正退出，最后才允许停核心
        disconnectAll()
        pool.shutdownNow()
        runCatching { pool.awaitTermination(5, TimeUnit.SECONDS) }

        val endMs = System.currentTimeMillis()
        val totalSec = max(0.1, (endMs - startMs) / 1000.0)
        val downloaded = totalBytes.get()
        if (downloaded == 0L) {
            throw IllegalStateException(
                if (errors.get() > 0) "下载失败：测速源无数据（节点不通或源被拦截），换源或换节点试试"
                else "下载失败：未收到数据"
            )
        }
        val avg = downloaded / totalSec / 1048576.0
        val stable = if (bytesAt2s >= 0 && totalSec > 2.2) {
            (downloaded - bytesAt2s) / (totalSec - 2.0) / 1048576.0
        } else avg
        return doubleArrayOf(maxMBps, stable, avg, downloaded / 1048576.0, totalSec)
    }
}
