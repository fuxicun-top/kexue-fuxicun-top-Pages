package top.fuxicun.xiaozhou.speedtest

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

data class UpdateInfo(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val releaseUrl: String
)

/** 更新检查三态结果：失败绝不能误报成「已是最新版」 */
sealed class UpdateCheckResult {
    data class Available(val info: UpdateInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class Failed(val reason: String) : UpdateCheckResult()
}

class UpdateCheckException(message: String) : IOException(message)

private const val UPDATE_REPO = "fuxicun-top/kexue-fuxicun-top-Pages"

/** 从 releases/latest 的重定向 Location 里解析 app-vX.Y.Z 的版本号，解析不出返回 null */
fun parseLatestRedirectVersion(location: String?): String? {
    if (location.isNullOrBlank()) return null
    val tag = location.substringAfterLast("/tag/", "").substringBefore("?")
        .substringBefore("#").trim()
    if (!tag.startsWith("app-v")) return null
    val version = tag.removePrefix("app-v")
    return version.takeIf { it.matches(Regex("""\d+(\.\d+)*""")) }
}

/** 按命名规律拼备用通道的更新信息（无更新说明与大小） */
fun updateInfoFromVersion(version: String): UpdateInfo = UpdateInfo(
    version = version,
    notes = "",
    apkUrl = "https://github.com/$UPDATE_REPO/releases/download/" +
        "app-v$version/xiaozhou-speedtest-v$version.apk",
    apkSize = 0L,
    releaseUrl = "https://github.com/$UPDATE_REPO/releases/tag/app-v$version"
)

/** 已知最新版本号时判定结果：高于当前=有新版，否则=已是最新版 */
fun decideUpdateResult(latestVersion: String, currentVersion: String): UpdateCheckResult =
    if (compareAppVersion(latestVersion, currentVersion) > 0) {
        UpdateCheckResult.Available(updateInfoFromVersion(latestVersion))
    } else {
        UpdateCheckResult.UpToDate(currentVersion)
    }

/** 解析 GitHub Releases API 返回，挑出高于当前版本的最新 app-v 版；没有返回 null */
fun parseReleasesForUpdate(text: String, current: String): UpdateInfo? {
    val releases = try {
        JsonParser.parseString(text).asJsonArray
    } catch (e: Exception) {
        throw UpdateCheckException("GitHub 返回数据解析失败")
    }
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

/** 把异常翻成用户能看懂的失败原因 */
fun describeUpdateError(e: Throwable): String = when (e) {
    is UpdateCheckException -> e.message ?: "检查失败"
    is SocketTimeoutException -> "连接 GitHub 超时（网络慢或线路不通）"
    is UnknownHostException -> "无法解析 GitHub 域名（网络不通）"
    else -> e.message?.take(100)?.takeIf { it.isNotBlank() } ?: "网络错误"
}

/** APP 内更新：查 GitHub Releases 中 app-vX.Y.Z 最新版，下载 APK 调起系统安装 */
object Updater {
    private const val REPO = UPDATE_REPO

    fun currentVersion(context: Context): String =
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrDefault("1.0.0") ?: "1.0.0"

    /**
     * 后台线程调用。主通道 GitHub API（失败重试一次），再走 releases/latest
     * 重定向备用通道；两条都失败才返回 Failed，绝不误报已是最新版。
     * onStage 在后台线程回调阶段文案，供界面实时显示。
     */
    fun check(context: Context, onStage: (String) -> Unit = {}): UpdateCheckResult {
        val current = currentVersion(context)
        var lastError: Throwable? = null
        for (attempt in 1..2) {
            try {
                onStage(
                    if (attempt == 1) "正在连接 GitHub 检查新版 …"
                    else "连接失败，正在重试 …"
                )
                val info = checkViaApi(current)
                return if (info != null) UpdateCheckResult.Available(info)
                else UpdateCheckResult.UpToDate(current)
            } catch (e: Throwable) {
                lastError = e
                AppLog.run("更新检查主通道失败(第${attempt}次): ${describeUpdateError(e)}")
            }
        }
        return try {
            onStage("接口不通，切换备用通道检查 …")
            val latest = checkViaLatestRedirect()
                ?: throw UpdateCheckException("备用通道未解析到版本号")
            decideUpdateResult(latest, current)
        } catch (e: Throwable) {
            AppLog.run("更新检查备用通道失败: ${describeUpdateError(e)}")
            val mainReason = lastError?.let { describeUpdateError(it) }
            val backupReason = describeUpdateError(e)
            UpdateCheckResult.Failed(
                if (mainReason == null || mainReason == backupReason) backupReason
                else "$mainReason；备用通道：$backupReason"
            )
        }
    }

    private fun checkViaApi(current: String): UpdateInfo? {
        val conn = URL("https://api.github.com/repos/$REPO/releases?per_page=30")
            .openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "xiaozhou-speedtest")
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw UpdateCheckException(
                    when (code) {
                        403, 429 -> "GitHub 接口返回 HTTP $code（可能被限流）"
                        else -> "GitHub 接口返回 HTTP $code"
                    }
                )
            }
            val text = conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            return parseReleasesForUpdate(text, current)
        } finally {
            conn.disconnect()
        }
    }

    /** 备用通道：releases/latest 不跟随重定向，读 Location 里的 tag */
    private fun checkViaLatestRedirect(): String? {
        val conn = URL("https://github.com/$REPO/releases/latest")
            .openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "xiaozhou-speedtest")
            val code = conn.responseCode
            val location = conn.getHeaderField("Location")
            if (code in 300..399) return parseLatestRedirectVersion(location)
            throw UpdateCheckException("备用通道返回 HTTP $code")
        } finally {
            conn.disconnect()
        }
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
