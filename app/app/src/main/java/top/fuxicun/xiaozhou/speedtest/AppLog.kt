package top.fuxicun.xiaozhou.speedtest

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 本地日志：运行日志 + 崩溃日志，存 APP 私有目录，设置页可查看/复制/清空。
 * 只记节点名/address/速度等非凭据信息，绝不写 UUID/密码/订阅链接。
 */
object AppLog {
    private const val MAX_BYTES = 256 * 1024
    @Volatile private var dir: File? = null
    private val lock = Any()
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.CHINA)

    fun init(context: Context) {
        dir = File(context.applicationContext.filesDir, "logs").apply { mkdirs() }
    }

    private fun file(name: String): File? = dir?.let { File(it, name) }

    fun run(message: String) = append("run.log", message)

    fun crash(throwable: Throwable, where: String) {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        append("crash.log", "崩溃[$where] ${throwable.javaClass.name}: ${throwable.message}\n$sw")
        append("run.log", "崩溃[$where] ${throwable.javaClass.name}: ${throwable.message}")
    }

    private fun append(name: String, message: String) {
        val f = file(name) ?: return
        synchronized(lock) {
            runCatching {
                if (f.exists() && f.length() > MAX_BYTES) {
                    // 只保留后半段，防止日志无限增长
                    val bytes = f.readBytes()
                    f.writeBytes(bytes.copyOfRange(bytes.size / 2, bytes.size))
                }
                f.appendText("${fmt.format(Date())} $message\n", Charsets.UTF_8)
            }
        }
    }

    fun readRun(): String = read("run.log")
    fun readCrash(): String = read("crash.log")

    private fun read(name: String): String {
        val f = file(name) ?: return "（日志未初始化）"
        if (!f.exists() || f.length() == 0L) return "（暂无日志）"
        return runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("（日志读取失败）")
    }

    fun clearAll() {
        synchronized(lock) {
            runCatching { file("run.log")?.delete() }
            runCatching { file("crash.log")?.delete() }
        }
    }

    fun hasCrash(): Boolean {
        val f = file("crash.log") ?: return false
        return f.exists() && f.length() > 0
    }
}
