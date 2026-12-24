package app.echoshow

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Locale

data class TileCfg(val entity: String, val label: String, val emoji: String)

/** Everything a user can configure. It lives only on the device (SharedPreferences); nothing personal is in the code. */
data class AppConfig(
    /** Enabled page ids; null = all that can work. */
    val pages: List<String>? = null,
    /** Page ids in the order chosen on the setup page; null = default order. */
    val pageOrder: List<String>? = null,
    val tiles: List<TileCfg> = emptyList(),
    /** Home Assistant calendar entity ids to show. */
    val calendars: List<String> = emptyList(),
    val tempF: Boolean = Locale.getDefault().country == "US",
    /** Manual weather location; null = use Home Assistant's home zone. */
    val lat: Double? = null,
    val lon: Double? = null,
    val hiddenApps: Set<String> = DEFAULT_HIDDEN_APPS,
    val closeOtherApps: Boolean = true,
    /** Act as a Sendspin speaker (shows up as a player in Music Assistant). */
    val sendspin: Boolean = true,
    /** Name shown in Music Assistant; blank = "Echo Show". */
    val speakerName: String = "",
    val sendspinDelayMs: Int = 0,
    val voiceAssist: Boolean = false,
    val wakeWord: String = "hey_jarvis",
    val wakeWordThreshold: Float = 0.5f,
    val micGain: Int = 4,
    val followUp: Boolean = false,
    /** Stay quiet when another Assist satellite (for example an EchoMuse Echo Dot) heard the same wake word. */
    val yieldToOthers: Boolean = true,
    // Ring View (all entity ids are set on the device only; see the setup page).
    val ringLiveEntity: String = "",
    val ringSnapshotEntity: String = "",
    val ringSnapshotButton: String = "",
    val ringDingEntity: String = "",
    /** Motion entity that also opens the door view (optional; blank = doorbell ding only). */
    val ringMotionEntity: String = "",
    val ringLastActivityEntity: String = "",
    val ringTalk: Boolean = true,
    /** Show a full-screen door view when the doorbell rings. */
    val ringDoorbellPopup: Boolean = true,
    /** Say "Someone is at the front door" when the doorbell rings. */
    val ringDoorbellAnnounce: Boolean = true,
    // Phone presence: BLE iBeacon scan (the beacon comes from the Home Assistant companion app's BLE transmitter).
    val presenceEnabled: Boolean = true,
    /** Room name sent to Home Assistant in the echoshow_presence event. */
    val presenceRoom: String = "gobo",
    val presenceUuid: String = "a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d",
    val presenceMajor: Int = 1,
    val presenceMinor: Int = 1,
    /** Smoothed RSSI (in dBm) must be at or above this (stronger) level to enter "present". */
    val presenceEnterThreshold: Int = -58,
    /** Smoothed RSSI (in dBm) at or below this (weaker) level leaves "present". Must be lower than the enter level. */
    val presenceLeaveThreshold: Int = -68,
    /** Rolling average window for RSSI readings, in seconds. */
    val presenceSmoothSeconds: Int = 2,
    /** Smoothed signal must stay above the enter level this long before "present" is reported. */
    val presenceOnSeconds: Int = 1,
    /** Smoothed signal at or below the leave level for this long before "not present" is reported. */
    val presenceLeaveHoldSeconds: Int = 5,
    /** With no beacon seen, report "not present" after this long. */
    val presenceOffSeconds: Int = 10,
)

/** Stock system apps that are rarely useful on a Show (hidden from the Apps page, not uninstalled). */
val DEFAULT_HIDDEN_APPS = setOf(
    "com.android.contacts", "com.android.documentsui", "com.android.gallery3d",
    "org.lineageos.audiofx", "org.lineageos.eleven", "org.lineageos.etar", "org.lineageos.recorder",
)

enum class Page(val id: String, val label: String) {
    // Default order: the pages people look at most come right after the clock.
    HOME("home", "Home (clock)"), WEATHER("weather", "Weather"),
    CALENDAR("calendar", "Calendar (needs Home Assistant)"), CONTROLS("controls", "Controls (needs Home Assistant)"),
    RING("ring", "Ring View (needs Home Assistant)"),
    TIMERS("timers", "Timers & alarms"), SCORES("scores", "Sports scores (needs Home Assistant)"), CALC("calc", "Calculator"),
    APPS("apps", "Apps"),
    // BROWSER comes last: the browser page turns swiping off, so a page after it is out of reach.
    BROWSER("browser", "Browser"),
}

/** Pages that are enabled and can actually work with the current setup, in the user's order (Home first, Browser last). */
fun pagesFor(c: AppConfig, haConfigured: Boolean): List<Page> {
    val enabled = Page.values().filter { p ->
        p == Page.HOME || ((c.pages == null || p.id in c.pages) && when (p) {
            Page.SCORES, Page.CALENDAR, Page.CONTROLS, Page.RING -> haConfigured
            Page.WEATHER -> haConfigured || c.lat != null
            else -> true
        })
    }
    val order = c.pageOrder.orEmpty()
    return enabled.sortedBy { p ->
        when (p) {
            Page.HOME -> -1
            Page.BROWSER -> Int.MAX_VALUE
            else -> order.indexOf(p.id).let { if (it >= 0) it else 1000 + Page.values().indexOf(p) }
        }
    }
}

/** Opens a named page of the app from the Internet (HTTP server) or Home Assistant (echoshow_page event). */
object PageNav {
    fun find(name: String): Page? {
        val n = name.trim().lowercase()
        if (n.isEmpty()) return null
        return Page.values().firstOrNull {
            it.id == n || it.label.lowercase() == n || it.label.substringBefore(" (").lowercase() == n
        }
    }

    /** Bring the launcher up on [name]; Ring View starts its live connection when opened this way. */
    fun open(ctx: Context, name: String): Page? {
        val p = find(name) ?: return null
        val i = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("open_page", p.id)
        if (p == Page.RING) i.putExtra("start_ring", true)
        runCatching { ctx.startActivity(i) }
        return p
    }
}

object ConfigStore {
    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences("config", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(AppConfig())
    val config: StateFlow<AppConfig> = _config

    @Synchronized
    fun init(ctx: Context) {
        if (this::app.isInitialized) return
        app = ctx.applicationContext
        _config.value = prefs.getString("json", null)?.let { runCatching { fromJson(JSONObject(it)) }.getOrNull() } ?: AppConfig()
    }

    @Synchronized
    fun update(c: AppConfig) { _config.value = c; prefs.edit().putString("json", toJson(c).toString()).apply() }

    /** 6-digit code shown on the Echo; the web setup page needs it so strangers on the LAN cannot change settings. */
    @Synchronized
    fun pairCode(): String = prefs.getString("pair", null) ?: newPairCode()

    @Synchronized
    fun newPairCode(): String = "%06d".format(SecureRandom().nextInt(1_000_000)).also { prefs.edit().putString("pair", it).apply() }

    fun toJson(c: AppConfig): JSONObject = JSONObject()
        .put("pages", c.pages?.let { JSONArray(it) } ?: JSONObject.NULL)
        .put("pageOrder", c.pageOrder?.let { JSONArray(it) } ?: JSONObject.NULL)
        .put("tiles", JSONArray().also { a -> c.tiles.forEach { a.put(JSONObject().put("entity", it.entity).put("label", it.label).put("emoji", it.emoji)) } })
        .put("calendars", JSONArray(c.calendars))
        .put("tempF", c.tempF)
        .put("lat", c.lat ?: JSONObject.NULL).put("lon", c.lon ?: JSONObject.NULL)
        .put("hiddenApps", JSONArray(c.hiddenApps.toList()))
        .put("closeOtherApps", c.closeOtherApps)
        .put("sendspin", c.sendspin).put("speakerName", c.speakerName).put("sendspinDelayMs", c.sendspinDelayMs)
        .put("voiceAssist", c.voiceAssist).put("wakeWord", c.wakeWord).put("wakeWordThreshold", c.wakeWordThreshold.toDouble()).put("micGain", c.micGain).put("followUp", c.followUp)
        .put("yieldToOthers", c.yieldToOthers)
        .put("ringLiveEntity", c.ringLiveEntity).put("ringSnapshotEntity", c.ringSnapshotEntity)
        .put("ringSnapshotButton", c.ringSnapshotButton).put("ringDingEntity", c.ringDingEntity)
        .put("ringMotionEntity", c.ringMotionEntity)
        .put("ringLastActivityEntity", c.ringLastActivityEntity)
        .put("ringTalk", c.ringTalk).put("ringDoorbellPopup", c.ringDoorbellPopup).put("ringDoorbellAnnounce", c.ringDoorbellAnnounce)
        .put("presenceEnabled", c.presenceEnabled).put("presenceRoom", c.presenceRoom).put("presenceUuid", c.presenceUuid)
        .put("presenceMajor", c.presenceMajor).put("presenceMinor", c.presenceMinor)
        .put("presenceEnterThreshold", c.presenceEnterThreshold).put("presenceLeaveThreshold", c.presenceLeaveThreshold)
        .put("presenceSmoothSeconds", c.presenceSmoothSeconds)
        .put("presenceOnSeconds", c.presenceOnSeconds).put("presenceLeaveHoldSeconds", c.presenceLeaveHoldSeconds)
        .put("presenceOffSeconds", c.presenceOffSeconds)

    fun fromJson(j: JSONObject): AppConfig {
        fun strs(a: JSONArray?) = a?.let { (0 until it.length()).map { i -> it.getString(i) } }
        return AppConfig(
            pages = if (j.isNull("pages")) null else strs(j.optJSONArray("pages")),
            pageOrder = if (j.isNull("pageOrder")) null else strs(j.optJSONArray("pageOrder")),
            tiles = j.optJSONArray("tiles")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { TileCfg(it.getString("entity"), it.optString("label"), it.optString("emoji", "▫️")) } } ?: emptyList(),
            calendars = strs(j.optJSONArray("calendars")) ?: emptyList(),
            tempF = j.optBoolean("tempF", Locale.getDefault().country == "US"),
            lat = if (j.isNull("lat") || !j.has("lat")) null else j.getDouble("lat"),
            lon = if (j.isNull("lon") || !j.has("lon")) null else j.getDouble("lon"),
            hiddenApps = strs(j.optJSONArray("hiddenApps"))?.toSet() ?: DEFAULT_HIDDEN_APPS,
            closeOtherApps = j.optBoolean("closeOtherApps", true),
            sendspin = j.optBoolean("sendspin", true),
            speakerName = j.optString("speakerName", ""),
            sendspinDelayMs = j.optInt("sendspinDelayMs", 0),
            voiceAssist = j.optBoolean("voiceAssist", false),
            wakeWord = j.optString("wakeWord", "hey_jarvis"),
            wakeWordThreshold = j.optDouble("wakeWordThreshold", 0.5).toFloat(),
            micGain = j.optInt("micGain", 4),
            followUp = j.optBoolean("followUp", false),
            yieldToOthers = j.optBoolean("yieldToOthers", true),
            ringLiveEntity = j.optString("ringLiveEntity", ""),
            ringSnapshotEntity = j.optString("ringSnapshotEntity", ""),
            ringSnapshotButton = j.optString("ringSnapshotButton", ""),
            ringDingEntity = j.optString("ringDingEntity", ""),
            ringMotionEntity = j.optString("ringMotionEntity", ""),
            ringLastActivityEntity = j.optString("ringLastActivityEntity", ""),
            ringTalk = j.optBoolean("ringTalk", true),
            ringDoorbellPopup = j.optBoolean("ringDoorbellPopup", true),
            ringDoorbellAnnounce = j.optBoolean("ringDoorbellAnnounce", true),
            presenceEnabled = j.optBoolean("presenceEnabled", true),
            presenceRoom = j.optString("presenceRoom", "gobo"),
            presenceUuid = j.optString("presenceUuid", "a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d"),
            presenceMajor = j.optInt("presenceMajor", 1),
            presenceMinor = j.optInt("presenceMinor", 1),
            presenceEnterThreshold = j.optInt("presenceEnterThreshold", -58),
            presenceLeaveThreshold = j.optInt("presenceLeaveThreshold", -68),
            presenceSmoothSeconds = j.optInt("presenceSmoothSeconds", 2),
            presenceOnSeconds = j.optInt("presenceOnSeconds", 1),
            presenceLeaveHoldSeconds = j.optInt("presenceLeaveHoldSeconds", 5),
            presenceOffSeconds = j.optInt("presenceOffSeconds", 10),
        )
    }
}
