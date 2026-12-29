package top.fuxicun.xiaozhou.speedtest

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** 固定简体中文，不跟随系统语言；安装全局崩溃日志捕获 */
class SpeedApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(wrapChinese(base))
    }

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { AppLog.crash(throwable, "线程${thread.name}") }
            // 交回系统处理（弹窗/退出），不吞崩溃
            previous?.uncaughtException(thread, throwable)
        }
        AppLog.run("APP启动 v${runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrDefault("?")}")
    }

    companion object {
        fun wrapChinese(context: Context): Context {
            val locale = Locale.SIMPLIFIED_CHINESE
            Locale.setDefault(locale)
            val config = Configuration(context.resources.configuration)
            config.setLocale(locale)
            return context.createConfigurationContext(config)
        }
    }
}
