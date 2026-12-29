package top.fuxicun.xiaozhou.speedtest

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.Executors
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
    val error: String
)

/**
 * 测速引擎：核心起本地 SOCKS 后，APP 用带代理的 HTTP 客户端流式下载逐块计数。
 * 最大速度用 1 秒滑动窗口，稳定平均剔除前 2 秒爬坡。
 */
class Engine {
    private val stopFlag = AtomicBoolean(false)

    fun stop() = stopFlag.set(true)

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
        try {
            onPhase("正在连接节点 ${node.endpoint()} …")
            val port = Core.start(node, fragmentOn, echOn)
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))

            onPhase("探测延迟与出口 …")
            val latencies = mutableListOf<Long>()
            // 预热 1 次 + 正式 5 次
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

            onPhase("下载测速中 …")
            val result = download(proxy, source, durationSec, connections, capMB, onLive)
            return TestOutcome(
                maxMBps = result[0], stableMBps = result[1], avgMBps = result[2],
                downloadedMB = result[3], durationSec = result[4],
                latencyMinMs = latencyMin, latencyMedianMs = latencyMedian,
                exitIp = exitIp, exitLoc = exitLoc, exitColo = exitColo, error = ""
            )
        } catch (e: Exception) {
            return TestOutcome(
                0.0, 0.0, 0.0, 0.0, 0.0,
                latencyMin, latencyMedian, exitIp, exitLoc, exitColo,
                error = friendlyError(e)
            )
        } finally {
            Core.stop()
        }
    }

    private fun friendlyError(e: Exception): String {
        val msg = e.message ?: e.javaClass.simpleName
        return when {
            msg.contains("config error") -> "节点配置被核心拒绝：${msg.take(160)}"
            msg.contains("startup failed") -> "核心启动失败：${msg.take(160)}"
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
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "xiaozhou-speedtest/1.0")
        conn.setRequestProperty("Cache-Control", "no-cache")
        return conn
    }

    private fun measureLatency(proxy: Proxy): Long {
        val start = System.nanoTime()
        return try {
            val conn = openViaProxy(proxy, "https://www.cloudflare.com/cdn-cgi/trace", 8000)
            conn.requestMethod = "GET"
            val code = conn.responseCode
            conn.inputStream.use { it.readBytes() }
            conn.disconnect()
            if (code in 200..399) (System.nanoTime() - start) / 1_000_000 else -1
        } catch (e: Exception) {
            -1
        }
    }

    private fun fetchExitInfo(proxy: Proxy): Triple<String, String, String> {
        repeat(2) {
            try {
                val conn = openViaProxy(proxy, "https://www.cloudflare.com/cdn-cgi/trace", 8000)
                val text = conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
                conn.disconnect()
                val map = text.lines().mapNotNull {
                    val kv = it.split('=', limit = 2)
                    if (kv.size == 2) kv[0] to kv[1] else null
                }.toMap()
                if (!map["ip"].isNullOrBlank()) {
                    return Triple(map["ip"] ?: "", map["loc"] ?: "", map["colo"] ?: "")
                }
            } catch (e: Exception) {
                // 重试一次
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
        val totalBytes = AtomicLong(0)
        val capBytes = capMB.toLong() * 1024 * 1024
        val deadline = System.currentTimeMillis() + durationSec * 1000L
        val pool = Executors.newFixedThreadPool(max(1, connections))
        val errors = AtomicLong(0)

        repeat(max(1, connections)) {
            pool.execute {
                val buffer = ByteArray(64 * 1024)
                while (!stopFlag.get() && System.currentTimeMillis() < deadline &&
                    totalBytes.get() < capBytes
                ) {
                    try {
                        val url = source.url + (if (source.url.contains('?')) "&" else "?") +
                            "r=" + System.nanoTime()
                        val conn = openViaProxy(proxy, url, 15000)
                        conn.readTimeout = 15000
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            errors.incrementAndGet()
                            conn.disconnect()
                            Thread.sleep(300)
                            continue
                        }
                        val input: InputStream = conn.inputStream
                        while (!stopFlag.get() && System.currentTimeMillis() < deadline &&
                            totalBytes.get() < capBytes
                        ) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            totalBytes.addAndGet(n.toLong())
                        }
                        runCatching { input.close() }
                        conn.disconnect()
                    } catch (e: Exception) {
                        errors.incrementAndGet()
                        if (!stopFlag.get()) Thread.sleep(300)
                    }
                }
            }
        }

        // 采样：250ms 一次，1 秒滑动窗口算当前/最大速度
        val startMs = System.currentTimeMillis()
        val samples = mutableListOf<Pair<Long, Long>>() // (timeMs, cumulativeBytes)
        samples.add(startMs to 0L)
        var maxMBps = 0.0
        val curve = mutableListOf<Double>()
        var bytesAt2s = -1L
        while (System.currentTimeMillis() < deadline && totalBytes.get() < capBytes &&
            !stopFlag.get()
        ) {
            Thread.sleep(250)
            val now = System.currentTimeMillis()
            val bytes = totalBytes.get()
            samples.add(now to bytes)
            if (bytesAt2s < 0 && now - startMs >= 2000) bytesAt2s = bytes
            // 找约 1 秒前的样本
            val windowStart = samples.lastOrNull { it.first <= now - 1000 } ?: samples.first()
            val dt = (now - windowStart.first) / 1000.0
            val current = if (dt > 0) (bytes - windowStart.second) / dt / 1048576.0 else 0.0
            if (current > maxMBps) maxMBps = current
            curve.add(current)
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
        pool.shutdownNow()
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
