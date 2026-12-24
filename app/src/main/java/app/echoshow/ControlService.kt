package app.echoshow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * Tiny LAN HTTP server (port 8929) so Home Assistant or any other device on the LAN can set timers and alarms:
 *   GET /timer?seconds=300&label=pasta     GET /timer/cancel?id=<id>|all
 *   GET /alarm?time=07:30&days=mon,tue&label=work   (days optional = once)
 *   GET /alarm/delete?id=<id>   GET /alarm/enable?id=&on=true|false   GET /status
 * No authentication: anyone on the LAN can use it (acceptable for a home network; do not expose it to the internet).
 */
class ControlService : Service() {
    @Volatile private var server: ServerSocket? = null
    private var voice: app.echoshow.assist.VoiceSatellite? = null
    private var sendspin: app.echoshow.sendspin.SendspinPlayer? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Timekeeper.init(this)
        ConfigStore.init(this)
        VolumeControl.init(this)
        HaClient.init(this)
        HistoryStore.init(this)
        Presence.start(this)
        if (sendspin == null) sendspin = app.echoshow.sendspin.SendspinPlayer(applicationContext, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.e("Sendspin", "failed", e) })).also { it.start() }
        if (voice == null) voice = app.echoshow.assist.VoiceSatellite(applicationContext, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.e("VoiceSatellite", "failed", e) })).also { app.echoshow.assist.VoiceSatellite.instance.value = it; it.start() }
        HaClient.startListening()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("ctl", "Timer control", NotificationManager.IMPORTANCE_MIN))
        startForeground(78, Notification.Builder(this, "ctl").setSmallIcon(android.R.drawable.ic_lock_idle_alarm).setContentTitle("Timers ready").build())
        if (server == null) Thread { serve() }.apply { isDaemon = true; start() }
        return START_STICKY
    }

    private fun serve() {
        try {
            val s = ServerSocket(PORT, 8, null as InetAddress?).also { server = it }
            while (true) { val c = s.accept(); Thread { handle(c) }.apply { isDaemon = true; start() } }
        } catch (_: Exception) { server = null }
    }

    private fun readLine(i: java.io.InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val ch = i.read(); if (ch < 0) return if (sb.isEmpty()) null else sb.toString()
            if (ch == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8192) return null
            sb.append(ch.toChar())
        }
    }

    private fun handle(c: Socket): Unit = c.use {
        c.soTimeout = 8000
        val inp = java.io.BufferedInputStream(c.getInputStream())
        val line = readLine(inp) ?: return
        val parts = line.split(" ")
        val method = parts[0]; val target = parts.getOrNull(1) ?: return
        val headers = HashMap<String, String>()
        while (true) { val h = readLine(inp) ?: break; if (h.isEmpty()) break; headers[h.substringBefore(':').trim().lowercase()] = h.substringAfter(':').trim() }
        val len = (headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 65_536)
        val body = ByteArray(len).also { var n = 0; while (n < len) { val r = inp.read(it, n, len - n); if (r < 0) break; n += r } }
        val path = target.substringBefore('?')
        val q = target.substringAfter('?', "").split('&').filter { it.contains('=') }
            .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        var type = "application/json"
        val (code, out) = runCatching {
            when {
                path == "/" || path == "/setup" -> { type = "text/html; charset=utf-8"; 200 to assets.open("setup.html").bufferedReader().readText() }
                path.startsWith("/api/") -> {
                    if (headers["x-setup-code"] != ConfigStore.pairCode()) 401 to JSONObject().put("error", "wrong or missing setup code").toString()
                    else api(method, path, String(body))
                }
                else -> route(path, q).let { it.first to it.second.toString() }
            }
        }.getOrElse { 400 to JSONObject().put("error", it.message ?: "bad request").toString() }
        val bytes = out.toByteArray()
        c.getOutputStream().apply {
            write("HTTP/1.1 $code OK\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
            write(bytes); flush()
        }
        Unit
    }

    /** Setup API used by the web page (all calls need the pairing code shown on the Echo). */
    private fun api(method: String, path: String, body: String): Pair<Int, String> = when (path) {
        "/api/config" -> if (method == "POST") {
            ConfigStore.update(ConfigStore.fromJson(JSONObject(body))); 200 to JSONObject().put("ok", true).toString()
        } else 200 to JSONObject().put("config", ConfigStore.toJson(ConfigStore.config.value))
            .put("ha", JSONObject().put("url", HaClient.haUrl).put("connected", HaClient.configured))
            .put("pages", JSONArray().also { a -> Page.values().forEach { a.put(JSONObject().put("id", it.id).put("label", it.label)) } }).toString()
        "/api/ha" -> {
            val j = JSONObject(body)
            val version = HaClient.test(j.getString("url"), j.getString("token"))
            HaClient.setConfig(j.getString("url"), j.getString("token"))
            200 to JSONObject().put("ok", true).put("version", version).toString()
        }
        "/api/ha/entities" -> 200 to HaClient.listEntities().toString()
        "/api/presence" -> 200 to Presence.diagJson().toString()
        "/api/apps" -> {
            val pm = packageManager
            val l = pm.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER), 0)
                .filter { it.activityInfo.packageName != packageName }
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }.distinctBy { it.first }.sortedBy { it.second.lowercase() }
            200 to JSONArray().also { a -> l.forEach { a.put(JSONObject().put("pkg", it.first).put("label", it.second)) } }.toString()
        }
        "/api/assist" -> { assistTrigger(); 200 to JSONObject().put("ok", true).toString() }
        "/api/miclevel" -> 200 to micLevels()
        "/api/wakelevel" -> 200 to (app.echoshow.assist.VoiceSatellite.instance.value?.diagJson() ?: JSONObject().put("watching", false)).toString()
        "/api/newcode" -> { ConfigStore.newPairCode(); 200 to JSONObject().put("ok", true).toString() }
        else -> 404 to JSONObject().put("error", "not found").toString()
    }

    /** Diagnostic: plays a tone and records 1.2 s from each microphone source, so we can see which source hears the room. */
    private fun micLevels(): String {
        val out = JSONObject()
        val tone = android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 100)
        for ((name, src) in listOf("default" to 0, "mic" to 1, "camcorder" to 5, "voice_recognition" to 6, "voice_communication" to 7, "unprocessed" to 9)) {
            try {
                val rate = 16000; val min = android.media.AudioRecord.getMinBufferSize(rate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
                val rec = android.media.AudioRecord(src, rate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8192))
                if (rec.state != android.media.AudioRecord.STATE_INITIALIZED) { out.put(name, "not available"); rec.release(); continue }
                rec.startRecording(); tone.startTone(android.media.ToneGenerator.TONE_DTMF_1, 900)
                val buf = ShortArray(1600); var peak = 0; val end = System.currentTimeMillis() + 1200
                while (System.currentTimeMillis() < end) { val n = rec.read(buf, 0, buf.size); for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(buf[i].toInt())) }
                rec.stop(); rec.release(); tone.stopTone()
                out.put(name, "%.4f".format(peak / 32768.0))
            } catch (e: Exception) { out.put(name, "error: " + e.message) }
        }
        tone.release()
        return out.toString()
    }

    private fun assistTrigger() { app.echoshow.assist.VoiceSatellite.instance.value?.trigger() }

    private fun route(path: String, q: Map<String, String>): Pair<Int, JSONObject> = when (path) {
        "/timer" -> {
            val secs = q["seconds"]?.toIntOrNull() ?: ((q["minutes"]?.toDoubleOrNull() ?: error("seconds or minutes required")) * 60).toInt()
            require(secs in 1..86_400) { "seconds must be 1..86400" }
            val t = Timekeeper.addTimer(secs, q["label"] ?: "")
            200 to JSONObject().put("ok", true).put("id", t.id).put("endsAt", t.endAt)
        }
        "/timer/cancel" -> {
            if (q["id"] == "all") 200 to JSONObject().put("ok", true).put("cancelled", Timekeeper.cancelAllTimers())
            else { Timekeeper.cancelTimer(q["id"]!!.toLong()); 200 to JSONObject().put("ok", true) }
        }
        "/alarm" -> {
            val (h, m) = (q["time"] ?: error("time=HH:MM required")).split(":").map { it.trim().toInt() }
            require(h in 0..23 && m in 0..59) { "bad time" }
            val names = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")
            var days = 0
            q["days"]?.lowercase()?.split(",")?.forEach { d ->
                when (d.trim()) {
                    "daily", "everyday" -> days = 127
                    "weekdays" -> days = days or 31
                    "weekends" -> days = days or 96
                    "" -> {}
                    else -> { val i = names.indexOf(d.trim().take(3)); require(i >= 0) { "bad day $d" }; days = days or (1 shl i) }
                }
            }
            val a = Timekeeper.addAlarm(h, m, days, q["label"] ?: "")
            200 to JSONObject().put("ok", true).put("id", a.id).put("next", Timekeeper.nextTrigger(a))
        }
        "/alarm/delete" -> { Timekeeper.deleteAlarm(q["id"]!!.toLong()); 200 to JSONObject().put("ok", true) }
        "/alarm/enable" -> { Timekeeper.setAlarmEnabled(q["id"]!!.toLong(), q["on"] != "false"); 200 to JSONObject().put("ok", true) }
        "/status" -> {
            val now = System.currentTimeMillis()
            200 to JSONObject()
                .put("timers", JSONArray().also { a -> Timekeeper.timers.value.forEach { a.put(JSONObject().put("id", it.id).put("label", it.label).put("remainingSeconds", ((it.endAt - now) / 1000).coerceAtLeast(0))) } })
                .put("alarms", JSONArray().also { a -> Timekeeper.alarms.value.forEach { a.put(JSONObject().put("id", it.id).put("time", "%02d:%02d".format(it.hour, it.minute)).put("days", it.days).put("label", it.label).put("enabled", it.enabled)) } })
                .put("ringing", RingService.ringing.value?.text ?: JSONObject.NULL)
                .put("presence", Presence.diagJson())
        }
        "/stop" -> { RingService.send(this, RingService.ACTION_STOP); 200 to JSONObject().put("ok", true) }
        "/doorbell" -> { Doorbell.trigger(this); 200 to JSONObject().put("ok", true) }
        "/page", "/open" -> {
            val name = q["name"] ?: q["page"] ?: q["id"] ?: error("name required (for example /page?name=ring)")
            val p = PageNav.open(this, name)
            if (p != null) 200 to JSONObject().put("ok", true).put("page", p.id).put("label", p.label)
            else 404 to JSONObject().put("ok", false).put("error", "unknown page: $name")
        }
        else -> 404 to JSONObject().put("error", "not found")
    }

    override fun onDestroy() { runCatching { server?.close() }; server = null; super.onDestroy() }

    companion object {
        const val PORT = 8929
        fun start(ctx: Context) { runCatching { ctx.startForegroundService(Intent(ctx, ControlService::class.java)) } }
    }
}
