package app.echoshow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class HistoryItem(val q: String, val a: String)

/** The last few voice or typed questions and answers, kept on the Echo only. */
object HistoryStore {
    private const val MAX = 5
    private lateinit var app: Context

    @Synchronized
    fun init(ctx: Context) {
        if (!this::app.isInitialized) app = ctx.applicationContext
    }

    private val prefs get() = app.getSharedPreferences("history", Context.MODE_PRIVATE)

    @Synchronized
    fun add(q: String, a: String) {
        val qq = q.trim(); val aa = a.trim()
        if (qq.isEmpty() || aa.isEmpty() || !this::app.isInitialized) return
        val list = list().filter { it.q != qq }.toMutableList()
        list.add(0, HistoryItem(qq, aa))
        val arr = JSONArray()
        list.take(MAX).forEach { arr.put(JSONObject().put("q", it.q).put("a", it.a)) }
        prefs.edit().putString("items", arr.toString()).apply()
    }

    @Synchronized
    fun list(): List<HistoryItem> {
        if (!this::app.isInitialized) return emptyList()
        return runCatching {
            val arr = JSONArray(prefs.getString("items", "[]"))
            (0 until arr.length()).map { i -> arr.getJSONObject(i).let { HistoryItem(it.optString("q"), it.optString("a")) } }
        }.getOrDefault(emptyList())
    }
}
