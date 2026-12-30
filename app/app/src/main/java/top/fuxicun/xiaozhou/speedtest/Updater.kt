package top.fuxicun.xiaozhou.speedtest

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.content.pm.PackageManager
import android.provider.Settings
import java.security.MessageDigest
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
    val releaseUrl: String,
    /** Release 资产 SHA-256（小写 hex），备用通道拿不到时为空，靠签名证书校验兜底 */
    val apkSha256: String = ""
)

data class DownloadSource(val name: String, val url: String)

data class DownloadProgress(
    val sourceName: String,
    val percent: Int,
    val doneBytes: Long,
    val totalBytes: Long,
    val speedBps: Long,
    val stage: String
)

/**
 * 下载源列表：GitHub 直连在大陆常被 release-assets 域名卡住，
 * 失败/过慢自动切公开加速镜像（2026-12-30 实测可用）。
 * 镜像只转发公开 Release 文件，下载后强制哈希/签名校验，篡改装不上。
 */
val DOWNLOAD_MIRRORS = listOf(
    "gh-proxy 镜像" to "https://gh-proxy.com/",
    "fastgit 镜像" to "https://fastgit.cc/",
    "tvv 镜像" to "https://tvv.tw/",
    "ghproxy 镜像" to "https://ghproxy.net/"
)

fun buildDownloadSources(info: UpdateInfo): List<DownloadSource> =
    listOf(DownloadSource("GitHub 直连", info.apkUrl)) +
        DOWNLOAD_MIRRORS.map { (name, prefix) -> DownloadSource(name, prefix + info.apkUrl) }

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

fun sha256Hex(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

/** 校验下载文件：有 digest 必须哈希一致；无 digest 返回 true 交签名校验兜底 */
fun verifyApkHash(file: File, expectedSha256: String): Boolean =
    expectedSha256.isBlank() || sha256Hex(file).equals(expectedSha256, ignoreCase = true)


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
        var apkSha256 = ""
        val assets = r.getAsJsonArray("assets")
        if (assets != null) {
            for (a in assets) {
                val asset = a.asJsonObject
                val name = asset.get("name")?.asString ?: ""
                if (name.endsWith(".apk")) {
                    apkUrl = asset.get("browser_download_url")?.asString ?: ""
                    apkSize = asset.get("size")?.asLong ?: 0L
                    apkSha256 = (asset.get("digest")?.asString ?: "")
                        .removePrefix("sha256:").trim().lowercase()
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
            releaseUrl = r.get("html_url")?.asString ?: "",
            apkSha256 = apkSha256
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

    /**
     * 后台线程多源下载 APK：直连失败/超时/速度过低自动切镜像源逐个尝试，
     * 每源下载后校验 SHA-256（有 digest 时）+ 签名证书与当前 APP 一致，
     * 全部失败抛异常并列明每源原因。onProgress 后台线程回调实时进度。
     */
    fun downloadApk(
        context: Context,
        info: UpdateInfo,
        onProgress: (DownloadProgress) -> Unit
    ): File {
        val dir = File(context.cacheDir, "update").apply { mkdirs() }
        val file = File(dir, "xiaozhou-speedtest-v${info.version}.apk")
        val failures = mutableListOf<String>()
        for (source in buildDownloadSources(info)) {
            try {
                onProgress(DownloadProgress(source.name, 0, 0, info.apkSize, 0,
                    "正在连接${source.name} …"))
                downloadFrom(source, file, info.apkSize, onProgress)
                if (file.length() <= 0) throw IOException("下载文件为空")
                if (info.apkSize > 0 && file.length() != info.apkSize) {
                    throw IOException("文件大小不符（${file.length()}/${info.apkSize}）")
                }
                onProgress(DownloadProgress(source.name, 100, file.length(),
                    file.length(), 0, "下载完成，正在校验完整性 …"))
                if (!verifyApkHash(file, info.apkSha256)) {
                    throw IOException("SHA-256 校验不通过，文件可能被篡改")
                }
                if (!verifyApkSignature(context, file)) {
                    throw IOException("签名证书与当前 APP 不一致，拒绝安装")
                }
                AppLog.run("更新下载成功：源=${source.name} 大小=${file.length()}")
                return file
            } catch (e: Throwable) {
                val reason = describeUpdateError(e)
                failures += "${source.name}：$reason"
                AppLog.run("更新下载源失败 ${source.name}: $reason")
                runCatching { file.delete() }
                onProgress(DownloadProgress(source.name, 0, 0, info.apkSize, 0,
                    "${source.name}失败（$reason），切换下一源 …"))
            }
        }
        throw IOException("全部下载源失败：\n" + failures.joinToString("\n"))
    }

    private fun downloadFrom(
        source: DownloadSource,
        file: File,
        expectedSize: Long,
        onProgress: (DownloadProgress) -> Unit
    ) {
        val conn = URL(source.url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "xiaozhou-speedtest")
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IOException("HTTP $code")
            }
            val total = if (expectedSize > 0) expectedSize else conn.contentLengthLong
            val start = System.currentTimeMillis()
            var lastReport = 0L
            conn.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        val elapsed = System.currentTimeMillis() - start
                        // 速度过低判定：20 秒后平均 <30KB/s 切源，避免无限慢等
                        if (elapsed > 20000 && done * 1000 / elapsed < 30 * 1024) {
                            throw IOException("下载速度过低，切换源")
                        }
                        if (elapsed - lastReport >= 500) {
                            lastReport = elapsed
                            val speed = if (elapsed > 0) done * 1000 / elapsed else 0
                            onProgress(DownloadProgress(
                                source.name,
                                if (total > 0) (done * 100 / total).toInt() else 0,
                                done, total, speed,
                                "正在从${source.name}下载"
                            ))
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /** APK 签名证书指纹集合（SHA-256 hex） */
    @Suppress("DEPRECATION")
    private fun certFingerprints(context: Context, apkPath: String?): Set<String> {
        val pm = context.packageManager
        val info = if (apkPath == null) {
            pm.getPackageInfo(context.packageName,
                if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
                else PackageManager.GET_SIGNATURES)
        } else {
            pm.getPackageArchiveInfo(apkPath,
                if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
                else PackageManager.GET_SIGNATURES)
        } ?: return emptySet()
        val certs: List<ByteArray> = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners?.map { it.toByteArray() } ?: emptyList()
        } else {
            info.signatures?.map { it.toByteArray() } ?: emptyList()
        }
        return certs.map { sha256Hex(it) }.toSet()
    }

    fun verifyApkSignature(context: Context, file: File): Boolean {
        val mine = certFingerprints(context, null)
        val theirs = certFingerprints(context, file.absolutePath)
        return mine.isNotEmpty() && theirs.isNotEmpty() && mine.intersect(theirs).isNotEmpty()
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
