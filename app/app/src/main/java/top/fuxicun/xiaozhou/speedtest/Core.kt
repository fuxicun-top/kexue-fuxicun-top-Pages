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
        controller = Libv2ray.newCoreController(object : CoreCallbackHandler {
            override fun startup(): Long = 0
            override fun shutdown(): Long = 0
            override fun onEmitStatus(l: Long, s: String?): Long = 0
        })
    }

    fun version(): String = runCatching { Libv2ray.checkVersionX() }.getOrDefault("未知")

    val isRunning: Boolean
        get() = runCatching { controller?.isRunning == true }.getOrDefault(false)

    /** 启动核心（阻塞，须在后台线程调用）。返回 SOCKS 端口 */
    @Synchronized
    fun start(node: Node, fragmentOn: Boolean, echOn: Boolean): Int {
        stop()
        val port = freePort()
        val config = XrayConfig.build(node, port, fragmentOn, echOn)
        val ctl = controller ?: throw IllegalStateException("核心未初始化")
        ctl.startLoop(config, 0) // 0 = 无 TUN，仅本地 SOCKS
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

    @Synchronized
    fun stop() {
        runCatching { if (controller?.isRunning == true) controller?.stopLoop() }
        socksPort = 0
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }
}
