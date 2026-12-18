package app.echoshow

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

data class TimerItem(val id: Long, val label: String, val endAt: Long)

/** days: bit0 = Monday ... bit6 = Sunday; 0 = one-shot (next occurrence only). sound: ringtone URI, null = the default alarm sound. */
data class AlarmItem(val id: Long, val hour: Int, val minute: Int, val days: Int, val label: String, val enabled: Boolean, val sound: String? = null)

/**
 * Timers and alarms: stored in SharedPreferences, scheduled with AlarmManager.setAlarmClock (exact, survives Doze),
 * exposed as flows for the UI. Used by the touch UI, the local HTTP control server and the receivers.
 */
object Timekeeper {
    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences("timekeeper", Context.MODE_PRIVATE)
    private val _timers = MutableStateFlow<List<TimerItem>>(emptyList())
    private val _alarms = MutableStateFlow<List<AlarmItem>>(emptyList())
    val timers: StateFlow<List<TimerItem>> = _timers
    val alarms: StateFlow<List<AlarmItem>> = _alarms

    @Synchronized
    fun init(ctx: Context) {
        if (this::app.isInitialized) return
        app = ctx.applicationContext
        _timers.value = readTimers()
        _alarms.value = readAlarms()
        rescheduleAll()
    }

    // ---- timers ----
    @Synchronized
    fun addTimer(seconds: Int, label: String): TimerItem {
        val t = TimerItem(System.currentTimeMillis(), label.trim(), System.currentTimeMillis() + seconds * 1000L)
        _timers.value = _timers.value + t
        saveTimers(); schedule(KIND_TIMER, t.id, t.endAt)
        return t
    }

    @Synchronized
    fun cancelTimer(id: Long) {
        cancelSchedule(KIND_TIMER, id)
        _timers.value = _timers.value.filter { it.id != id }; saveTimers()
    }

    @Synchronized
    fun cancelAllTimers(): Int {
        val n = _timers.value.size
        _timers.value.forEach { cancelSchedule(KIND_TIMER, it.id) }
        _timers.value = emptyList(); saveTimers(); return n
    }

    // ---- alarms ----
    @Synchronized
    fun addAlarm(hour: Int, minute: Int, days: Int, label: String, sound: String? = null): AlarmItem {
        val a = AlarmItem(System.currentTimeMillis(), hour, minute, days, label.trim(), true, sound)
        _alarms.value = _alarms.value + a
        saveAlarms(); schedule(KIND_ALARM, a.id, nextTrigger(a))
        return a
    }

    @Synchronized
    fun setAlarmEnabled(id: Long, on: Boolean) {
        val a = _alarms.value.firstOrNull { it.id == id } ?: return
        _alarms.value = _alarms.value.map { if (it.id == id) it.copy(enabled = on) else it }; saveAlarms()
        if (on) schedule(KIND_ALARM, id, nextTrigger(a)) else cancelSchedule(KIND_ALARM, id)
    }

    @Synchronized
    fun deleteAlarm(id: Long) {
        cancelSchedule(KIND_ALARM, id)
        _alarms.value = _alarms.value.filter { it.id != id }; saveAlarms()
    }

    /** Disable every alarm (cancel them by voice). Returns how many were on. */
    @Synchronized
    fun cancelAllAlarms(): Int {
        val n = _alarms.value.count { it.enabled }
        _alarms.value = _alarms.value.map { if (it.enabled) it.copy(enabled = false) else it }
        _alarms.value.forEach { cancelSchedule(KIND_ALARM, it.id) }
        saveAlarms(); return n
    }

    fun nextAlarmAt(): Long? = _alarms.value.filter { it.enabled }.minOfOrNull { nextTrigger(it) }

    fun nextTrigger(a: AlarmItem, from: Long = System.currentTimeMillis()): Long {
        for (offset in 0..7) {
            val c = Calendar.getInstance().apply {
                timeInMillis = from
                add(Calendar.DAY_OF_YEAR, offset)
                set(Calendar.HOUR_OF_DAY, a.hour); set(Calendar.MINUTE, a.minute); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            val dayBit = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7 // Mon=0 .. Sun=6
            if (c.timeInMillis > from && (a.days == 0 || a.days and (1 shl dayBit) != 0)) return c.timeInMillis
        }
        return from + 24 * 3600_000L
    }

    // ---- firing (called from AlarmReceiver) ----
    @Synchronized
    fun fired(kind: String, id: Long) {
        if (kind == KIND_TIMER) {
            val t = _timers.value.firstOrNull { it.id == id } ?: return
            _timers.value = _timers.value.filter { it.id != id }; saveTimers()
            RingService.start(app, if (t.label.isBlank()) "Timer done" else "${t.label}: time's up", snoozeSeconds = 0)
        } else {
            val a = _alarms.value.firstOrNull { it.id == id } ?: return
            if (a.days == 0) {
                _alarms.value = _alarms.value.map { if (it.id == id) it.copy(enabled = false) else it }; saveAlarms()
            } else schedule(KIND_ALARM, id, nextTrigger(a, System.currentTimeMillis() + 60_000L))
            RingService.start(app, a.label.ifBlank { "Alarm" }, snoozeSeconds = 9 * 60, sound = a.sound)
        }
    }

    @Synchronized
    fun rescheduleAll() {
        val now = System.currentTimeMillis()
        _timers.value = _timers.value.filter { it.endAt > now }; saveTimers()
        _timers.value.forEach { schedule(KIND_TIMER, it.id, it.endAt) }
        _alarms.value.filter { it.enabled }.forEach { schedule(KIND_ALARM, it.id, nextTrigger(it)) }
    }

    // ---- plumbing ----
    private fun pi(kind: String, id: Long): PendingIntent =
        PendingIntent.getBroadcast(
            app, (id xor kind.hashCode().toLong()).toInt(),
            Intent(app, AlarmReceiver::class.java).putExtra("kind", kind).putExtra("id", id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun schedule(kind: String, id: Long, at: Long) {
        val am = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val show = PendingIntent.getActivity(app, 1, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi(kind, id))
    }

    private fun cancelSchedule(kind: String, id: Long) {
        (app.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi(kind, id))
    }

    private fun saveTimers() = prefs.edit().putString("timers", JSONArray().also { arr ->
        _timers.value.forEach { arr.put(JSONObject().put("id", it.id).put("label", it.label).put("endAt", it.endAt)) }
    }.toString()).apply()

    private fun saveAlarms() = prefs.edit().putString("alarms", JSONArray().also { arr ->
        _alarms.value.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("h", it.hour).put("m", it.minute).put("days", it.days)
                    .put("label", it.label).put("on", it.enabled).put("sound", it.sound ?: JSONObject.NULL),
            )
        }
    }.toString()).apply()

    private fun readTimers(): List<TimerItem> = runCatching {
        val arr = JSONArray(prefs.getString("timers", "[]"))
        List(arr.length()) { i -> arr.getJSONObject(i).let { TimerItem(it.getLong("id"), it.getString("label"), it.getLong("endAt")) } }
    }.getOrDefault(emptyList())

    private fun readAlarms(): List<AlarmItem> = runCatching {
        val arr = JSONArray(prefs.getString("alarms", "[]"))
        List(arr.length()) { i ->
            arr.getJSONObject(i).let {
                AlarmItem(
                    it.getLong("id"), it.getInt("h"), it.getInt("m"), it.getInt("days"), it.getString("label"), it.getBoolean("on"),
                    sound = if (it.has("sound") && !it.isNull("sound")) it.getString("sound") else null,
                )
            }
        }
    }.getOrDefault(emptyList())

    const val KIND_TIMER = "timer"
    const val KIND_ALARM = "alarm"
}
