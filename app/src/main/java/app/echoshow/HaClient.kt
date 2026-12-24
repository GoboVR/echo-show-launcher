package app.echoshow

import android.content.Context
import app.echoshow.assist.VoiceSatellite
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class CalEvent(val title: String, val start: java.time.ZonedDateTime, val end: java.time.ZonedDateTime, val allDay: Boolean, val location: String?)

data class TeamGame(
    val entityId: String, val league: String, val state: String,
    val team: String, val opponent: String, val teamAbbr: String, val oppAbbr: String,
    val teamScore: String?, val oppScore: String?, val teamLogo: String?, val oppLogo: String?,
    val clock: String?, val period: Int, val dateIso: String?, val kickoffIn: String?,
    val homeAway: String?, val venue: String?, val network: String?,
    val teamRecord: String?, val oppRecord: String?, val winner: Boolean?,
    val title: String, val teamId: String?, val leaguePath: String?,
)

/**
 * Home Assistant link. Config (url + long-lived token) lives in private prefs; it is imported once from
 * /sdcard/Android/data/app.echoshow/files/ha.json (pushed over adb, then deleted) so the token never goes in the repo.
 *  - REST: ESPN Team Tracker sensors (any sensor with attribution "Data provided by ESPN" and a team_abbr).
 *  - WebSocket: listens for echoshow_* events so HA automations/voice can set timers and alarms.
 */
object HaClient {
    private lateinit var app: Context
    private val http = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()
    private val prefs get() = app.getSharedPreferences("ha", Context.MODE_PRIVATE)
    @Volatile private var ws: WebSocket? = null
    @Volatile private var started = false
    val configuredFlow = kotlinx.coroutines.flow.MutableStateFlow(false)

    @Synchronized
    fun init(ctx: Context) {
        if (this::app.isInitialized) return
        app = ctx.applicationContext
        importConfigFile()
        configuredFlow.value = configured
    }

    /** Save the Home Assistant address + token (from the web setup page) and (re)connect the event listener. */
    @Synchronized
    fun setConfig(url: String, token: String) {
        prefs.edit().putString("url", url.trim().trimEnd('/')).putString("token", token.trim()).remove("lat").remove("lon").apply()
        ws?.close(1000, null); ws = null; started = false
        configuredFlow.value = configured
        startListening()
    }

    /** Returns HA's version string if the url + token work, else throws. */
    fun test(url: String, token: String): String {
        val req = Request.Builder().url(url.trim().trimEnd('/') + "/api/config").header("Authorization", "Bearer " + token.trim()).build()
        return http.newBuilder().readTimeout(8, TimeUnit.SECONDS).build().newCall(req).execute().use {
            if (!it.isSuccessful) error("HTTP " + it.code)
            JSONObject(it.body!!.string()).optString("version", "?")
        }
    }

    val haUrl get() = prefs.getString("url", "") ?: ""

    /** Controllable entities and calendars, for the web setup page. */
    fun listEntities(): JSONObject {
        val req = Request.Builder().url("$baseUrl/api/states").header("Authorization", "Bearer $token").build()
        val arr = http.newBuilder().readTimeout(15, TimeUnit.SECONDS).build().newCall(req).execute().use { JSONArray(it.body!!.string()) }
        val toggles = JSONArray(); val cals = JSONArray()
        val cameras = JSONArray(); val buttons = JSONArray(); val doorbells = JSONArray(); val motions = JSONArray(); val activities = JSONArray()
        val ok = setOf("light", "switch", "scene", "script", "input_boolean", "fan", "cover")
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i); val id = o.getString("entity_id"); val d = id.substringBefore('.')
            val a = o.getJSONObject("attributes")
            val name = a.optString("friendly_name", id)
            if (d in ok) toggles.put(JSONObject().put("id", id).put("name", name).put("domain", d))
            if (d == "calendar") cals.put(JSONObject().put("id", id).put("name", name))
            if (d == "camera") cameras.put(JSONObject().put("id", id).put("name", name))
            if (d == "button") buttons.put(JSONObject().put("id", id).put("name", name))
            if (d == "event" && a.optString("device_class") == "doorbell") doorbells.put(JSONObject().put("id", id).put("name", name))
            if (d == "binary_sensor" && (id.contains("ding") || name.lowercase().contains("ding") || a.optString("device_class") == "doorbell"))
                doorbells.put(JSONObject().put("id", id).put("name", name))
            if ((d == "binary_sensor" || d == "event") && (a.optString("device_class") == "motion" || id.contains("motion") || name.lowercase().contains("motion")))
                motions.put(JSONObject().put("id", id).put("name", name))
            if (d == "sensor" && a.optString("device_class") == "timestamp" && (id.contains("activity") || name.lowercase().contains("activity")))
                activities.put(JSONObject().put("id", id).put("name", name))
        }
        return JSONObject().put("toggles", toggles).put("calendars", cals)
            .put("cameras", cameras).put("buttons", buttons).put("doorbells", doorbells).put("motions", motions).put("activities", activities)
    }

    /** Current state object of one entity, or null. */
    fun entityState(entity: String): JSONObject? {
        if (!configured || entity.isBlank()) return null
        return runCatching {
            val req = Request.Builder().url("$baseUrl/api/states/$entity").header("Authorization", "Bearer $token").build()
            http.newBuilder().readTimeout(10, TimeUnit.SECONDS).build().newCall(req).execute().use {
                if (!it.isSuccessful) null else JSONObject(it.body!!.string())
            }
        }.getOrNull()
    }

    /** One JPEG frame from a camera entity's proxy image (camera.front_door_camera_snapshot, or the live camera). */
    fun cameraSnapshot(entity: String): ByteArray? {
        if (!configured || entity.isBlank()) return null
        return runCatching {
            val req = Request.Builder().url("$baseUrl/api/camera_proxy/$entity").header("Authorization", "Bearer $token").build()
            http.newBuilder().readTimeout(12, TimeUnit.SECONDS).build().newCall(req).execute().use {
                if (!it.isSuccessful) null else it.body?.bytes()
            }
        }.getOrNull()
    }

    /** Ask Home Assistant to refresh an entity (used before reading a new snapshot). */
    fun updateEntity(entity: String) {
        if (!configured || entity.isBlank()) return
        runCatching { callService("homeassistant", "update_entity", JSONObject().put("entity_id", entity)) }
    }

    fun pressButton(entity: String) {
        if (!configured || entity.isBlank()) return
        runCatching { callService("button", "press", JSONObject().put("entity_id", entity)) }
    }

    /** Small JSON for the Ring View WebView player: WebSocket URL, token and live camera entity. Never logged. */
    fun ringConfigJson(): String {
        val wsUrl = baseUrl.replaceFirst("http", "ws") + "/api/websocket"
        return JSONObject().put("ws", wsUrl).put("token", token)
            .put("live", ConfigStore.config.value.ringLiveEntity).toString()
    }


    private fun importConfigFile() {
        val f = File(app.getExternalFilesDir(null), "ha.json")
        if (!f.exists()) return
        runCatching {
            val j = JSONObject(f.readText())
            prefs.edit().putString("url", j.getString("url").trimEnd('/')).putString("token", j.getString("token")).apply()
        }
        f.delete()
    }

    val configured get() = !prefs.getString("url", null).isNullOrBlank() && !prefs.getString("token", null).isNullOrBlank()
    private val baseUrl get() = prefs.getString("url", "")!!
    private val token get() = prefs.getString("token", "")!!

    /** Home location (zone.home) from Home Assistant, cached so weather works even if HA is briefly down. */
    fun homeLocation(): Pair<Double, Double>? {
        if (configured) runCatching {
            val req = Request.Builder().url("$baseUrl/api/states/zone.home").header("Authorization", "Bearer $token").build()
            val a = http.newBuilder().readTimeout(10, TimeUnit.SECONDS).build().newCall(req).execute().use { JSONObject(it.body!!.string()).getJSONObject("attributes") }
            prefs.edit().putFloat("lat", a.getDouble("latitude").toFloat()).putFloat("lon", a.getDouble("longitude").toFloat()).apply()
        }
        return if (prefs.contains("lat")) prefs.getFloat("lat", 0f).toDouble() to prefs.getFloat("lon", 0f).toDouble() else null
    }

    /** state + brightness (0-255, or -1) for each entity, in one request via a template. */
    fun entityStates(ids: List<String>): Map<String, Pair<String, Int>> {
        val tpl = "{% for e in " + ids.joinToString(",", "[", "]") { "'$it'" } + " %}{{ e }}|{{ states(e) }}|{{ state_attr(e,'brightness') if state_attr(e,'brightness') is not none else -1 }}\n{% endfor %}"
        val body = JSONObject().put("template", tpl).toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("$baseUrl/api/template").header("Authorization", "Bearer $token").post(body).build()
        val text = http.newBuilder().readTimeout(10, TimeUnit.SECONDS).build().newCall(req).execute().use { it.body!!.string() }
        return text.lines().filter { it.count { c -> c == '|' } == 2 }.associate { l ->
            val (e, st, br) = l.split("|"); e.trim() to (st.trim() to (br.trim().toIntOrNull() ?: -1))
        }
    }

    fun callService(domain: String, service: String, data: JSONObject) {
        val body = data.toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("$baseUrl/api/services/$domain/$service").header("Authorization", "Bearer $token").post(body).build()
        http.newBuilder().readTimeout(10, TimeUnit.SECONDS).build().newCall(req).execute().close()
    }

    /** Fire a Home Assistant event (POST /api/events/<type>) with [data]; true when HA accepted it. */
    fun fireEvent(type: String, data: JSONObject): Boolean {
        if (!configured) return false
        return runCatching {
            val body = data.toString().toRequestBody("application/json".toMediaType())
            val req = Request.Builder().url("$baseUrl/api/events/$type").header("Authorization", "Bearer $token").post(body).build()
            http.newBuilder().readTimeout(10, TimeUnit.SECONDS).build().newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    /** Events from the given Home Assistant calendars for the next [days] days, merged. */
    fun calendarEvents(entities: List<String>, days: Int = 30): List<CalEvent> {
        val auth = { b: Request.Builder -> b.header("Authorization", "Bearer $token") }
        val c = http.newBuilder().readTimeout(15, TimeUnit.SECONDS).build()
        val zone = java.time.ZoneId.systemDefault()
        val from = java.time.LocalDate.now(zone).atStartOfDay(zone)
        val fmt = java.time.format.DateTimeFormatter.ISO_INSTANT
        val out = ArrayList<CalEvent>()
        for (entity in entities) {
        val url = "$baseUrl/api/calendars/$entity?start=${fmt.format(from.toInstant())}&end=${fmt.format(from.plusDays(days.toLong()).toInstant())}"
        val arr = c.newCall(auth(Request.Builder().url(url)).build()).execute().use { JSONArray(it.body!!.string()) }
        fun parse(o: JSONObject): Pair<java.time.ZonedDateTime, Boolean> =
            if (o.has("date")) java.time.LocalDate.parse(o.getString("date")).atStartOfDay(zone) to true
            else java.time.OffsetDateTime.parse(o.getString("dateTime")).atZoneSameInstant(zone) to false
        out += (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
            val (st, allDay) = parse(o.getJSONObject("start")); val (en, _) = parse(o.getJSONObject("end"))
            CalEvent(o.optString("summary", "(no title)").trim(), st, en, allDay, o.optString("location").takeIf { it.isNotBlank() && it != "null" })
        }
        }
        val sorted = out.sortedWith(compareBy<CalEvent> { it.start.toLocalDate() }.thenBy { !it.allDay }.thenBy { it.start })
        DiskCache.put("calendar", JSONArray().also { a -> sorted.forEach { e ->
            a.put(JSONObject().put("t", e.title).put("s", e.start.toString()).put("e", e.end.toString()).put("a", e.allDay).put("l", e.location ?: JSONObject.NULL))
        } }.toString())
        return sorted
    }

    /** The last calendar events seen, from disk (empty if none). */
    fun cachedCalendar(): List<CalEvent> {
        val t = DiskCache.get("calendar") ?: return emptyList()
        return runCatching {
            val a = JSONArray(t)
            (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                CalEvent(o.getString("t"), java.time.ZonedDateTime.parse(o.getString("s")), java.time.ZonedDateTime.parse(o.getString("e")), o.getBoolean("a"),
                    if (o.isNull("l")) null else o.getString("l"))
            }
        }.getOrDefault(emptyList())
    }

    /** All ESPN Team Tracker games, live ones first, then by kickoff. */
    fun teamGames(): List<TeamGame> {
        if (!configured) return emptyList()
        val req = Request.Builder().url("$baseUrl/api/states").header("Authorization", "Bearer $token").build()
        val all = http.newBuilder().readTimeout(15, TimeUnit.SECONDS).build().newCall(req).execute().use { JSONArray(it.body!!.string()) }
        val keep = JSONArray()
        for (i in 0 until all.length()) {
            val o = all.getJSONObject(i); val a = o.getJSONObject("attributes")
            if (o.getString("entity_id").startsWith("sensor.") && a.optString("attribution") == "Data provided by ESPN" && a.has("team_abbr")) keep.put(o)
        }
        DiskCache.put("teamgames", keep.toString())
        return parseTeamGames(keep)
    }

    /** The last scores seen, from disk (empty if none). */
    fun cachedTeamGames(): List<TeamGame> {
        val t = DiskCache.get("teamgames") ?: return emptyList()
        return runCatching { parseTeamGames(JSONArray(t)) }.getOrDefault(emptyList())
    }

    private fun parseTeamGames(arr: JSONArray): List<TeamGame> {
        val out = ArrayList<TeamGame>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i); val a = o.getJSONObject("attributes")
            if (!o.getString("entity_id").startsWith("sensor.") || a.optString("attribution") != "Data provided by ESPN" || !a.has("team_abbr")) continue
            fun s(k: String) = a.optString(k, "").takeIf { it.isNotBlank() && it != "null" }
            out += TeamGame(
                o.getString("entity_id"), s("league") ?: "", o.getString("state"),
                s("team_name") ?: s("team_abbr") ?: "", s("opponent_name") ?: s("opponent_abbr") ?: "",
                s("team_abbr") ?: "", s("opponent_abbr") ?: "", s("team_score"), s("opponent_score"),
                s("team_logo"), s("opponent_logo"), s("clock"), a.optInt("quarter", 0), s("date"), s("kickoff_in"),
                s("team_homeaway"), s("venue"), s("tv_network"), s("team_record"), s("opponent_record"),
                if (a.isNull("team_winner")) null else a.optBoolean("team_winner"),
                (a.optString("friendly_name").substringAfter(" - ", a.optString("friendly_name"))).ifBlank { s("team_abbr") ?: "" },
                s("team_id"), s("league_path"),
            )
        }
        val rank = { g: TeamGame -> when (g.state) { "IN" -> 0; "PRE" -> 1; "POST" -> 2; else -> 3 } }
        return out.sortedWith(compareBy<TeamGame> { rank(it) }.thenBy { it.dateIso ?: "9" })
    }

    /** Text command: ask Home Assistant's default conversation agent and return its spoken reply as text. */
    fun converse(text: String): String {
        if (!configured) error("Home Assistant isn't set up on this Echo yet")
        val q = text.trim(); if (q.isEmpty()) return ""
        val body = JSONObject().put("text", q).toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("$baseUrl/api/conversation/process").header("Authorization", "Bearer $token").post(body).build()
        val raw = http.newBuilder().readTimeout(30, TimeUnit.SECONDS).build().newCall(req).execute().use {
            val s = it.body?.string() ?: ""
            if (!it.isSuccessful) error("Home Assistant error ${it.code}")
            s
        }
        val r = JSONObject(raw).optJSONObject("response") ?: return ""
        val speech = r.optJSONObject("speech")
        return speech?.optJSONObject("plain")?.optString("speech")?.takeIf { it.isNotBlank() && it != "null" }
            ?: speech?.optString("speech")?.takeIf { it.isNotBlank() && it != "null" }
            ?: r.optString("text").takeIf { it.isNotBlank() && it != "null" }
            ?: ""
    }

    // ---- Wake arbitration: another Assist satellite (e.g. the EchoMuse Echo Dot) started a turn ----
    @Volatile private var lastOtherSatelliteAt = 0L

    /** True if any Assist satellite changed to listening/processing within [withinMs] (monotonic clock). */
    fun otherSatelliteActiveSince(withinMs: Int): Boolean {
        val t = lastOtherSatelliteAt
        return t != 0L && System.nanoTime() - t < withinMs.toLong() * 1_000_000L
    }

    // ---- WebSocket: echoshow_* events (and ad-hoc subscriptions such as the Assist pipeline) ----
    @Volatile private var authed = false
    private val subs = java.util.concurrent.ConcurrentHashMap<Int, (JSONObject) -> Unit>()
    private val nextId = java.util.concurrent.atomic.AtomicInteger(100)


    @Synchronized
    fun startListening() {
        if (!configured || started) return
        started = true; connect()
    }

    private fun connect() {
        val wsUrl = baseUrl.replaceFirst("http", "ws") + "/api/websocket"
        ws = http.newWebSocket(Request.Builder().url(wsUrl).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val m = JSONObject(text)
                when (m.optString("type")) {
                    "auth_required" -> webSocket.send(JSONObject().put("type", "auth").put("access_token", token).toString())
                    "auth_ok" -> { authed = true; listOf("echoshow_timer", "echoshow_timer_cancel", "echoshow_alarm", "echoshow_stop", "echoshow_alarm_cancel").forEachIndexed { i, ev ->
                        webSocket.send(JSONObject().put("id", i + 1).put("type", "subscribe_events").put("event_type", ev).toString())
                    }; webSocket.send(JSONObject().put("id", 6).put("type", "subscribe_events").put("event_type", "state_changed").toString())
                        webSocket.send(JSONObject().put("id", 7).put("type", "subscribe_events").put("event_type", "echoshow_doorbell").toString())
                        webSocket.send(JSONObject().put("id", 8).put("type", "subscribe_events").put("event_type", "echoshow_page").toString()) }
                    "event" -> {
                        val cb = subs[m.optInt("id")]
                        if (cb != null) runCatching { cb(m.getJSONObject("event")) } else runCatching { handle(m.getJSONObject("event")) }
                    }
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { authed = false; retry() }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { authed = false; retry() }
        })
    }

    private fun retry() { Thread { Thread.sleep(10_000); connect() }.apply { isDaemon = true; start() } }

    private fun handle(e: JSONObject) {
        val d = e.optJSONObject("data") ?: JSONObject()
        if (e.optString("event_type") == "state_changed") {
            val entity = d.optString("entity_id")
            val newState = d.optJSONObject("new_state") ?: return
            val st = newState.optString("state")
            // Doorbell ding: binary_sensor turns on, or an event entity changes to a new timestamp.
            val rc = ConfigStore.config.value
            if (rc.ringDingEntity.isNotBlank() && entity == rc.ringDingEntity) {
                val old = d.optJSONObject("old_state")?.optString("state")
                val ding = when (entity.substringBefore('.')) {
                    "binary_sensor" -> st == "on" && old != "on"
                    "event" -> st != old && st.isNotBlank() && st !in setOf("unknown", "unavailable")
                    else -> false
                }
                if (ding) Doorbell.trigger(app)
            }
            // Motion (someone at the door, for example going out): optional second trigger.
            if (rc.ringMotionEntity.isNotBlank() && entity == rc.ringMotionEntity) {
                val old = d.optJSONObject("old_state")?.optString("state")
                val motion = when (entity.substringBefore('.')) {
                    "binary_sensor" -> st == "on" && old != "on"
                    "event" -> st != old && st.isNotBlank() && st !in setOf("unknown", "unavailable")
                    else -> false
                }
                if (motion) Doorbell.trigger(app)
            }
            // Ignore our own turn: while it runs, the Show's own assist_satellite entity changes state too.
            if (VoiceSatellite.instance.value?.turnActive == true) return
            if (entity.startsWith("assist_satellite.") && st in setOf("listening", "processing", "responding", "recognizing")) {
                lastOtherSatelliteAt = System.nanoTime()
            }
            return
        }
        when (e.getString("event_type")) {
            "echoshow_timer" -> {
                val secs = d.optInt("seconds", 0).takeIf { it > 0 } ?: (d.optDouble("minutes", 0.0) * 60).toInt()
                if (secs in 1..86_400) Timekeeper.addTimer(secs, d.optString("label", ""))
            }
            "echoshow_timer_cancel" -> Timekeeper.cancelAllTimers()
            "echoshow_alarm" -> {
                val (h, m) = d.getString("time").split(":").map { it.trim().toInt() }
                Timekeeper.addAlarm(h, m, d.optInt("days", 0), d.optString("label", ""))
            }
            "echoshow_stop" -> RingService.send(app, RingService.ACTION_STOP)
            "echoshow_doorbell" -> Doorbell.trigger(app)
            "echoshow_page" -> {
                val name = d.optString("page").ifBlank { d.optString("name") }
                if (name.isNotBlank()) PageNav.open(app, name)
            }
            "echoshow_alarm_cancel" -> Timekeeper.cancelAllAlarms()
        }
    }
}
