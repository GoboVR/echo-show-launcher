package app.echoshow.assist

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket

/**
 * The Echo as an ESPHome device: a plain-text ESPHome native API server (port 6053) announced over mDNS, so Home
 * Assistant discovers it like an ESP32 voice satellite. Only what a voice satellite needs is implemented.
 */
class EsphomeServer(
    private val context: Context,
    private val name: () -> String,
    private val friendlyName: () -> String,
    private val mac: String,
    private val flags: Int,
    private val handler: Handler,
) {
    interface Handler {
        fun onConnected(connected: Boolean)
        fun onMessage(type: Int, payload: ByteArray)
        /** Current media volume (0..1) and mute state, shown to Home Assistant as a media player. */
        fun volume(): Pair<Float, Boolean>
    }

    @Volatile private var server: ServerSocket? = null
    @Volatile private var conn: Socket? = null
    @Volatile var subscribed = false
    private val sendLock = Any()
    private var nsd: NsdManager? = null
    private var reg: NsdManager.RegistrationListener? = null
    private var lock: WifiManager.MulticastLock? = null

    val connected get() = conn?.isClosed == false && subscribed

    fun start() {
        if (server != null) return
        val ss = ServerSocket(PORT).also { it.reuseAddress = true; server = it }
        Thread({ acceptLoop(ss) }, "esphome-accept").apply { isDaemon = true; start() }
        register()
    }

    fun stop() {
        runCatching { server?.close() }; server = null
        runCatching { conn?.close() }; conn = null
        unregister()
    }

    private fun register() {
        runCatching {
            lock = context.getSystemService(WifiManager::class.java).createMulticastLock("esphome").apply { setReferenceCounted(false); acquire() }
            val n = context.getSystemService(NsdManager::class.java); nsd = n
            val info = NsdServiceInfo().apply {
                serviceName = name(); serviceType = "_esphomelib._tcp."; port = PORT
                setAttribute("mac", mac.replace(":", "").lowercase()); setAttribute("version", VERSION)
                setAttribute("board", "echo-show-5-gen2"); setAttribute("platform", "ESP32"); setAttribute("network", "wifi")
                setAttribute("friendly_name", friendlyName())
            }
            val l = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(s: NsdServiceInfo) { Log.i(TAG, "registered ${s.serviceName}") }
                override fun onRegistrationFailed(s: NsdServiceInfo, code: Int) { Log.w(TAG, "mdns failed $code") }
                override fun onServiceUnregistered(s: NsdServiceInfo) {}
                override fun onUnregistrationFailed(s: NsdServiceInfo, code: Int) {}
            }
            reg = l; n.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
        }.onFailure { Log.w(TAG, "mdns", it) }
    }

    private fun unregister() {
        runCatching { reg?.let { nsd?.unregisterService(it) } }; reg = null
        runCatching { lock?.release() }; lock = null
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val s = try { ss.accept() } catch (e: Exception) { break }
            // One Home Assistant at a time: a new connection replaces the old one.
            runCatching { conn?.close() }
            conn = s; subscribed = false
            Thread({ serve(s) }, "esphome-conn").apply { isDaemon = true; start() }
        }
    }

    private fun serve(s: Socket) {
        s.tcpNoDelay = true
        handler.onConnected(true)
        try {
            val inp = BufferedInputStream(s.getInputStream())
            while (true) {
                val pre = inp.read(); if (pre < 0) break
                if (pre != 0) { Log.w(TAG, "encrypted API not supported"); break }
                val len = readVarint(inp).toInt(); val type = readVarint(inp).toInt()
                val buf = ByteArray(len); var off = 0
                while (off < len) { val n = inp.read(buf, off, len - off); if (n < 0) return; off += n }
                try { dispatch(type, buf) } catch (e: Exception) { Log.w(TAG, "msg $type", e) }
            }
        } catch (e: Exception) {
        } finally {
            runCatching { s.close() }
            if (conn === s) { conn = null; subscribed = false; handler.onConnected(false) }
        }
    }

    private fun dispatch(type: Int, p: ByteArray) {
        when (type) {
            1 -> send(2, PbWriter().varint(1, 1).varint(2, 10).str(3, "echoshow").str(4, name()))               // Hello
            3 -> send(4, PbWriter())                                                                              // Auth (legacy): accept
            5 -> { send(6, PbWriter()); runCatching { conn?.close() } }                                           // Disconnect
            7 -> send(8, PbWriter())                                                                              // Ping
            9 -> send(10, PbWriter().str(2, name()).str(3, mac).str(4, VERSION).str(5, "Dec 05 2026, 00:00:00").str(6, "Echo Show 5 (2nd Gen)")
                .str(12, "Amazon").str(13, friendlyName()).varint(17, flags.toLong()))                            // DeviceInfo
            11 -> {                                                                                               // ListEntities: one media player (volume)
                send(63, PbWriter().str(1, "speaker").fixed32(2, MEDIA_KEY).str(3, "Speaker").varint(11, 12))     // 12 = VOLUME_SET | VOLUME_MUTE
                send(19, PbWriter())
            }
            20 -> pushMediaState()                                                                                // SubscribeStates
            89 -> { subscribed = PbReader(p).let { r -> var v = true; while (r.next()) if (r.field == 1) v = r.varint != 0L; v } }
            else -> {}
        }
        handler.onMessage(type, p)
    }

    /** Tell Home Assistant the current volume. */
    fun pushMediaState() {
        val (vol, muted) = handler.volume()
        send(64, PbWriter().fixed32(1, MEDIA_KEY).varint(2, 1).float32(3, vol).bool(4, muted))   // state 1 = idle
    }

    fun send(type: Int, w: PbWriter) {
        val s = conn ?: return
        val body = w.toByteArray()
        val frame = ByteArrayOutputStream(body.size + 8)
        frame.write(0); writeVarint(frame, body.size.toLong()); writeVarint(frame, type.toLong()); frame.write(body)
        synchronized(sendLock) { try { s.getOutputStream().apply { write(frame.toByteArray()); flush() } } catch (e: Exception) { runCatching { s.close() } } }
    }

    private fun readVarint(i: java.io.InputStream): Long { var r = 0L; var sh = 0; while (true) { val c = i.read(); if (c < 0) throw java.io.EOFException(); r = r or ((c and 0x7F).toLong() shl sh); if (c and 0x80 == 0) return r; sh += 7 } }
    private fun writeVarint(o: ByteArrayOutputStream, v: Long) { var x = v; while (x and 0x7FL.inv() != 0L) { o.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }; o.write(x.toInt()) }

    companion object {
        const val PORT = 6053
        const val MEDIA_KEY = 0x45434831
        const val VERSION = "2024.2.0"
        private const val TAG = "EsphomeServer"
    }
}
