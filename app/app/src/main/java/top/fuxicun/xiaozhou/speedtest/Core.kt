package top.fuxicun.xiaozhou.speedtest

import android.content.Context
import go.Seq
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Xray 核心封装（2dust/AndroidLibXrayLite libv2ray.aar v26.12.22）。
 * 只开本地 SOCKS 入站给 APP 自己用，不开 VPN、不影响其他应用。
 */
object Core {
    private val inited = AtomicBoolean(false)
    private var controller: CoreController? = null
    @Volatile var socksPort: Int = 0
        private set

    fun init(context: Context) {
        if (!inited.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        Seq.setContext(appCtx)
        // 把 AAR 合并进 APK 的 geo 数据拷到私有目录供核心读取
        val assetDir = File(appCtx.filesDir, "xray-assets").apply { mkdirs() }
        val marker = File(assetDir, "core-version.txt")
        val version = runCatching { Libv2ray.checkVersionX() }.getOrDefault("unknown")
        val needCopy = !marker.exists() || marker.readText() != version
        if (needCopy) {
            for (name in listOf("geoip.dat", "geosite.dat", "geoip-only-cn-private.dat")) {
                runCatching {
                    appCtx.assets.open(name).use { input ->
                        File(assetDir, name).outputStream().use { input.copyTo(it) }
                    }
                }
            }
            runCatching { marker.writeText(version) }
        }
        Libv2ray.initCoreEnv(assetDir.absolutePath, "")
        controller = newController()
    }

    private fun newController(): CoreController =
        Libv2ray.newCoreController(object : CoreCallbackHandler {
            override fun startup(): Long = 0
            override fun shutdown(): Long = 0
            override fun onEmitStatus(l: Long, s: String?): Long {
                // 核心回调在 Go 线程，只写日志，绝不碰 UI
                if (!s.isNullOrBlank()) AppLog.run("核心状态[$l] ${s.take(200)}")
                return 0
            }
        })

    fun version(): String = runCatching { Libv2ray.checkVersionX() }.getOrDefault("未知")

    val isRunning: Boolean
        get() = runCatching { controller?.isRunning == true }.getOrDefault(false)

    @Volatile private var lastStopAt = 0L

    /** 启动核心（阻塞，须在后台线程调用）。返回 SOCKS 端口 */
    @Synchronized
    fun start(node: Node, fragmentOn: Boolean, echOn: Boolean): Int {
        stop()
        // stopLoop 后上游有 socket 泄漏/未完全释放的已知问题，
        // 重启前留间隔，避免新旧核心端口与连接竞态导致 native 崩溃
        val sinceStop = System.currentTimeMillis() - lastStopAt
        if (lastStopAt > 0 && sinceStop < 400) Thread.sleep(400 - sinceStop)
        val port = freePort()
        val config = XrayConfig.build(node, port, fragmentOn, echOn)
        val ctl = controller ?: throw IllegalStateException("核心未初始化")
        AppLog.run("核心启动 ${node.title()} ${node.endpoint()} ${node.protocol}+${node.network}" +
            " 分片${if (fragmentOn) "开" else "关"} ECH${if (echOn) "开" else "关"} socks=$port")
        try {
            ctl.startLoop(config, 0) // 0 = 无 TUN，仅本地 SOCKS
        } catch (e: Throwable) {
            AppLog.run("核心startLoop异常：${e.javaClass.simpleName} ${e.message?.take(160)}")
            // 控制器状态可能已损坏，重建一个再抛错，下次可重试
            runCatching { controller = newController() }
            throw IllegalStateException("核心启动失败：${e.message?.take(160)}")
        }
        socksPort = port
        // 等 SOCKS 端口可连
        val deadline = System.currentTimeMillis() + 8000
        while (System.currentTimeMillis() < deadline) {
            if (runCatching {
                    Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) }
                    true
                }.getOrDefault(false)
            ) return port
            Thread.sleep(150)
        }
        throw IllegalStateException("核心启动超时，SOCKS 端口未就绪")
    }


    /** 批量真连接：单核心多出站并发。返回每节点对应的 SOCKS 端口列表 */
    @Synchronized
    fun startBatch(entries: List<XrayConfig.BatchEntry>): List<Int> {
        stop()
        val sinceStop = System.currentTimeMillis() - lastStopAt
        if (lastStopAt > 0 && sinceStop < 400) Thread.sleep(400 - sinceStop)
        val config = XrayConfig.buildBatch(entries)
        val ctl = controller ?: throw IllegalStateException("核心未初始化")
        AppLog.run("核心批量启动：${entries.size}个出站并发")
        try {
            ctl.startLoop(config, 0)
        } catch (e: Throwable) {
            AppLog.run("核心批量startLoop异常：${e.javaClass.simpleName} ${e.message?.take(160)}")
            runCatching { controller = newController() }
            throw IllegalStateException("核心启动失败：${e.message?.take(160)}")
        }
        val ports = entries.map { it.socksPort }
        socksPort = ports.firstOrNull() ?: 0
        val deadline = System.currentTimeMillis() + 8000
        val pending = ports.toMutableSet()
        while (pending.isNotEmpty() && System.currentTimeMillis() < deadline) {
            val it = pending.iterator()
            while (it.hasNext()) {
                val port = it.next()
                if (runCatching {
                        Socket().use { s -> s.connect(InetSocketAddress("127.0.0.1", port), 300) }
                        true
                    }.getOrDefault(false)
                ) it.remove()
            }
            if (pending.isNotEmpty()) Thread.sleep(100)
        }
        if (pending.isNotEmpty()) throw IllegalStateException("核心批量启动超时，${pending.size}个入站未就绪")
        return ports
    }

    fun freePorts(count: Int): List<Int> {
        val ports = linkedSetOf<Int>()
        while (ports.size < count) ports.add(freePort())
        return ports.toList()
    }

    @Synchronized
    fun stop() {
        val wasRunning = runCatching { controller?.isRunning == true }.getOrDefault(false)
        if (wasRunning) {
            runCatching { controller?.stopLoop() }
                .onFailure { AppLog.run("核心stopLoop异常：${it.message?.take(120)}") }
            AppLog.run("核心已停止")
            lastStopAt = System.currentTimeMillis()
        }
        socksPort = 0
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }
}
