package top.fuxicun.xiaozhou.speedtest

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** 固定简体中文，不跟随系统语言 */
class SpeedApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(wrapChinese(base))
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
