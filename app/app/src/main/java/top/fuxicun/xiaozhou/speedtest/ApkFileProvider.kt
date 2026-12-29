package top.fuxicun.xiaozhou.speedtest

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * 更新 APK 的只读文件提供者（替代 AndroidX FileProvider，避免引入 AndroidX）。
 * 只允许读取 cacheDir/update 目录下的 .apk 文件。
 */
class ApkFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("无上下文")
        val name = uri.lastPathSegment ?: throw FileNotFoundException("无文件名")
        if (!name.endsWith(".apk") || name.contains('/') || name.contains("..")) {
            throw FileNotFoundException("非法文件")
        }
        val file = File(File(ctx.cacheDir, "update"), name)
        if (!file.exists()) throw FileNotFoundException("文件不存在")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "application/vnd.android.package-archive"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = 0

    companion object {
        fun uriFor(fileName: String): Uri =
            Uri.parse("content://top.fuxicun.xiaozhou.speedtest.fileprovider/$fileName")
    }
}
