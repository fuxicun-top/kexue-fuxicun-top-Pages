package top.fuxicun.xiaozhou.speedtest

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/** 本地持久化：节点/订阅/历史/设置，全部存 APP 私有 SharedPreferences */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("xiaozhou_speedtest", Context.MODE_PRIVATE)
    private val gson = Gson()

    var nodes: MutableList<Node>
        get() = load("nodes", object : TypeToken<MutableList<Node>>() {})
        set(v) = save("nodes", v)

    var subscriptions: MutableList<Subscription>
        get() = load("subscriptions", object : TypeToken<MutableList<Subscription>>() {})
        set(v) = save("subscriptions", v)

    var history: MutableList<HistoryRecord>
        get() = load("history", object : TypeToken<MutableList<HistoryRecord>>() {})
        set(v) = save("history", v)

    var settings: AppSettings
        get() {
            val json = prefs.getString("settings", null) ?: return AppSettings()
            return runCatching { gson.fromJson(json, AppSettings::class.java) }
                .getOrNull() ?: AppSettings()
        }
        set(v) = save("settings", v)

    private fun <T> load(key: String, type: TypeToken<T>): T {
        val json = prefs.getString(key, null)
        if (json.isNullOrBlank()) {
            @Suppress("UNCHECKED_CAST")
            return mutableListOf<Any>() as T
        }
        return runCatching { gson.fromJson<T>(json, type.type) }.getOrNull()
            ?: run {
                @Suppress("UNCHECKED_CAST")
                mutableListOf<Any>() as T
            }
    }

    private fun save(key: String, value: Any) {
        prefs.edit().putString(key, gson.toJson(value)).apply()
    }
}
