package top.fuxicun.xiaozhou.speedtest

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.google.gson.JsonParser
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val releaseUrl: String
)

/** APP 内更新：查 GitHub Releases 中 app-vX.Y.Z 最新版，下载 APK 调起系统安装 */
object Updater {
    private const val REPO = "fuxicun-top/kexue-fuxicun-top-Pages"

    fun currentVersion(context: Context): String =
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrDefault("1.0.0") ?: "1.0.0"

    /** 后台线程调用。无新版返回 null */
    fun check(context: Context): UpdateInfo? {
        val conn = URL("https://api.github.com/repos/$REPO/releases?per_page=30")
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "xiaozhou-speedtest")
        val text = conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        conn.disconnect()
        val releases = JsonParser.parseString(text).asJsonArray
        val current = currentVersion(context)
        var best: UpdateInfo? = null
        for (el in releases) {
            val r = el.asJsonObject
            if (r.get("draft")?.asBoolean == true) continue
            val tag = r.get("tag_name")?.asString ?: continue
            if (!tag.startsWith("app-v")) continue
            val version = tag.removePrefix("app-v")
            if (compareAppVersion(version, current) <= 0) continue
            if (best != null && compareAppVersion(version, best.version) <= 0) continue
            var apkUrl = ""
            var apkSize = 0L
            val assets = r.getAsJsonArray("assets")
            if (assets != null) {
                for (a in assets) {
                    val asset = a.asJsonObject
                    val name = asset.get("name")?.asString ?: ""
                    if (name.endsWith(".apk")) {
                        apkUrl = asset.get("browser_download_url")?.asString ?: ""
                        apkSize = asset.get("size")?.asLong ?: 0L
                        break
                    }
                }
            }
            if (apkUrl.isBlank()) continue
            best = UpdateInfo(
                version = version,
                notes = r.get("body")?.asString ?: "",
                apkUrl = apkUrl,
                apkSize = apkSize,
                releaseUrl = r.get("html_url")?.asString ?: ""
            )
        }
        return best
    }


    /** 后台线程下载 APK 到 cache/update，返回文件 */
    fun downloadApk(context: Context, info: UpdateInfo, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "update").apply { mkdirs() }
        val file = File(dir, "xiaozhou-speedtest-v${info.version}.apk")
        val conn = URL(info.apkUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "xiaozhou-speedtest")
        val total = if (info.apkSize > 0) info.apkSize else conn.contentLengthLong
        conn.inputStream.use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    done += n
                    if (total > 0) onProgress((done * 100 / total).toInt())
                }
            }
        }
        conn.disconnect()
        return file
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()

    fun requestInstallPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + context.packageName)
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    fun installApk(context: Context, file: File) {
        val uri = ApkFileProvider.uriFor(file.name)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
