package app.echoshow.sendspin

import android.content.Context
import android.media.AudioManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import app.echoshow.ConfigStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** What the Echo shows on screen while a Sendspin server plays to it. */
class NowPlaying(val title: String?, val artist: String?, val playing: Boolean, val artwork: ByteArray?, val commands: Set<String>)

/** Makes the Echo a Sendspin speaker (shows up as a synced player in Music Assistant). */
class SendspinPlayer(private val context: Context, private val scope: CoroutineScope) : PlayerHost {
    private val prefs = context.getSharedPreferences("sendspin", Context.MODE_PRIVATE)
    private val store by lazy { SendspinStore({ prefs.getString("identity", null) }, { prefs.edit().putString("identity", it).apply() }) }
    private val audio = context.getSystemService(AudioManager::class.java)
    private val nsd = context.getSystemService(NsdManager::class.java)
    private var mdns: NsdManager.RegistrationListener? = null
    private var lock: WifiManager.MulticastLock? = null
    private var listener: Listener? = null

    @Volatile private var output: AudioOutput? = null
    @Volatile private var requestedVolume: Int? = null
    private val _now = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _now

    private val name get() = ConfigStore.config.value.speakerName.ifBlank { DEFAULT_NAME } + " MA"
    override val device get() = DeviceInfo(name, DEFAULT_NAME, "Amazon", "0.1")
    override val unpairedAccess get() = true

    /** Play/pause/next/previous for the whole group (sent to the Sendspin server). */
    fun command(name: String) {
        scope.launch(Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> Log.w(TAG, "command failed", e) }) {
            listener?.active?.command(name)
        }
    }

    fun start() {
        instance.value = this
        scope.launch(Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }) {
            kotlinx.coroutines.flow.combine(app.echoshow.VolumeControl.level, app.echoshow.VolumeControl.muted) { a, b -> a to b }.collect { listener?.active?.sendState() }
        }
        scope.launch(Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> Log.e(TAG, "failed", e) }) {
            ConfigStore.config.map { Triple(it.sendspin, it.speakerName, 0) }.distinctUntilChanged().collectLatest { restart() }
        }
    }

    private suspend fun restart() {
        listener?.stop("restart"); listener = null
        mdns?.let { runCatching { nsd.unregisterService(it) } }; mdns = null
        if (!ConfigStore.config.value.sendspin) return
        try {
            listener = Listener(store, this).also { it.start(PORT) }
            if (lock == null) lock = context.getSystemService(WifiManager::class.java).createMulticastLock("sendspin").apply { setReferenceCounted(false); acquire() }
            val info = NsdServiceInfo().apply {
                serviceName = name; serviceType = "_sendspin._tcp."; port = PORT
                setAttribute("path", Listener.PATH); setAttribute("name", name)
            }
            val l = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(s: NsdServiceInfo) { Log.i(TAG, "registered ${s.serviceName}") }
                override fun onRegistrationFailed(s: NsdServiceInfo, code: Int) { Log.w(TAG, "mdns failed $code") }
                override fun onServiceUnregistered(s: NsdServiceInfo) {}
                override fun onUnregistrationFailed(s: NsdServiceInfo, code: Int) {}
            }
            mdns = l
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
        } catch (e: Exception) { Log.e(TAG, "could not start", e) }
    }

    override fun nowUs() = System.nanoTime() / 1000

    override fun status(): PlayerStatus {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val step = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val req = requestedVolume?.takeIf { (it * max / 100f).roundToInt() == step }
        return PlayerStatus(req ?: (step * 100f / max).roundToInt(), audio.isStreamMute(AudioManager.STREAM_MUSIC), ConfigStore.config.value.sendspinDelayMs)
    }

    override fun setVolume(volume: Int) {
        requestedVolume = volume
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (volume * max / 100f).roundToInt().coerceIn(0, max), 0)
    }
    override fun setMuted(muted: Boolean) = audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0)
    override fun setOutputDelay(ms: Int) = ConfigStore.update(ConfigStore.config.value.copy(sendspinDelayMs = ms))

    override fun streamStart(format: StreamFormat, clock: TimeFilter) {
        if (output?.let { it.format == format && it.clock === clock } != true) {
            output?.release()
            output = AudioOutput(format, clock) { ConfigStore.config.value.sendspinDelayMs * 1000L }
        }
    }
    override fun audio(serverTimeUs: Long, pcm: ByteArray) { output?.write(serverTimeUs, pcm) }
    override fun streamClear() { output?.clear() }
    override fun streamEnd() { output?.release(); output = null; _now.value = null }
    override fun group(state: GroupState) {
        _now.value = if (output == null && !state.playing) null else NowPlaying(state.title, state.artist, state.playing, state.artwork, state.commands)
    }
    override fun log(message: String) { Log.i(TAG, message) }

    companion object { const val DEFAULT_NAME = "Echo Show 5 (2nd Gen)"; private const val TAG = "Sendspin"; private const val PORT = 8928; val instance = MutableStateFlow<SendspinPlayer?>(null) }
}
