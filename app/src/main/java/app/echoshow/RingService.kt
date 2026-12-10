package app.echoshow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class RingInfo(val text: String, val snoozeSeconds: Int)

/** Plays the alarm sound (looping) and shows RingActivity until dismissed (or after 10 minutes). */
class RingService : Service() {
    private var player: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopRinging(); return START_NOT_STICKY }
            ACTION_SNOOZE -> {
                val info = current.value
                stopRinging()
                if (info != null && info.snoozeSeconds > 0) {
                    Timekeeper.init(this)
                    Timekeeper.addTimer(info.snoozeSeconds, "Snoozed alarm")
                }
                return START_NOT_STICKY
            }
        }
        val text = intent?.getStringExtra("text") ?: "Alarm"
        val snooze = intent?.getIntExtra("snooze", 0) ?: 0
        val sound = intent?.getStringExtra("sound")
        current.value = RingInfo(text, snooze)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Alarms and timers", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) })
        val full = PendingIntent.getActivity(this, 2, Intent(this, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm).setContentTitle(text)
            .setCategory(Notification.CATEGORY_ALARM).setFullScreenIntent(full, true).setContentIntent(full).setOngoing(true).build()
        startForeground(NOTIF_ID, n)
        runCatching { startActivity(Intent(this, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        startSound(sound)
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ stopRinging() }, 10 * 60_000L)
        return START_NOT_STICKY
    }

    /** Plays [sound] (a ringtone URI from the alarm) in a loop; falls back to the default alarm sound if it will not load. */
    private fun startSound(sound: String?) {
        player?.release(); player = null
        val am = getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        if (am.getStreamVolume(AudioManager.STREAM_ALARM) < max * 6 / 10) am.setStreamVolume(AudioManager.STREAM_ALARM, max * 6 / 10, 0)
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        player = makePlayer(sound, attrs) ?: makePlayer(null, attrs)
    }

    private fun makePlayer(sound: String?, attrs: AudioAttributes): MediaPlayer? = runCatching {
        val uri = sound?.let(Uri::parse) ?: AlarmSounds.defaultUri(this) ?: error("no alarm sound")
        MediaPlayer().apply {
            setAudioAttributes(attrs)
            setDataSource(this@RingService, uri)
            isLooping = true
            prepare(); start()
        }
    }.getOrNull()

    private fun stopRinging() {
        handler.removeCallbacksAndMessages(null)
        runCatching { player?.stop() }; player?.release(); player = null
        current.value = null
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    override fun onDestroy() { player?.release(); super.onDestroy() }

    companion object {
        const val CH = "ring"; const val NOTIF_ID = 77
        const val ACTION_STOP = "app.echoshow.STOP"; const val ACTION_SNOOZE = "app.echoshow.SNOOZE"
        val current = MutableStateFlow<RingInfo?>(null)
        val ringing: StateFlow<RingInfo?> = current

        fun start(ctx: Context, text: String, snoozeSeconds: Int, sound: String? = null) {
            ctx.startForegroundService(
                Intent(ctx, RingService::class.java).putExtra("text", text).putExtra("snooze", snoozeSeconds).putExtra("sound", sound),
            )
        }
        fun send(ctx: Context, action: String) = ctx.startService(Intent(ctx, RingService::class.java).setAction(action))
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Timekeeper.init(ctx)
        Timekeeper.fired(intent.getStringExtra("kind") ?: return, intent.getLongExtra("id", 0))
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Timekeeper.init(ctx)
        Timekeeper.rescheduleAll()
        ControlService.start(ctx)
    }
}
