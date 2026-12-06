package app.echoshow

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/** The Echo's media volume (0..1): one place for the hardware buttons, the on-screen slider, Music Assistant and Home Assistant. */
object VolumeControl {
    private var audio: AudioManager? = null
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level
    private val _muted = MutableStateFlow(false)
    val muted: StateFlow<Boolean> = _muted
    /** Changes every time the on-screen slider should pop up. */
    val showSignal = MutableStateFlow(0L)

    @Synchronized
    fun init(ctx: Context) {
        if (audio != null) return
        val app = ctx.applicationContext
        audio = app.getSystemService(AudioManager::class.java)
        refresh()
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { refresh() }
        }, IntentFilter().apply { addAction("android.media.VOLUME_CHANGED_ACTION"); addAction("android.media.STREAM_MUTE_CHANGED_ACTION") })
    }

    fun refresh() {
        val a = audio ?: return
        val max = a.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        _level.value = a.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
        _muted.value = a.isStreamMute(AudioManager.STREAM_MUSIC)
    }

    fun set(fraction: Float) {
        val a = audio ?: return
        val max = a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (a.isStreamMute(AudioManager.STREAM_MUSIC) && fraction > 0f) a.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        a.setStreamVolume(AudioManager.STREAM_MUSIC, (fraction.coerceIn(0f, 1f) * max).roundToInt(), 0)
        refresh()
    }

    fun step(direction: Int) {
        val a = audio ?: return
        a.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (direction > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
        refresh()
    }

    fun setMuted(m: Boolean) {
        audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (m) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0); refresh()
    }

    fun show() { showSignal.value = System.nanoTime() }
}
