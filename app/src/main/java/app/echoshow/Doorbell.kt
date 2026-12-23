package app.echoshow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Doorbell alert. Home Assistant fires it from the Ring ding entity (state_changed over the app's
 * WebSocket), from the echoshow_doorbell event, or from GET /doorbell. It shows a full-screen
 * door view, wakes the screen and can say "Someone is at the front door".
 */
object Doorbell {
    @Volatile private var lastAt = 0L

    fun trigger(ctx: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(this) {
            if (now - lastAt < 6000L) return
            lastAt = now
        }
        val c = ConfigStore.config.value
        if (!c.ringDoorbellPopup && !c.ringDoorbellAnnounce) return
        runCatching { ctx.startForegroundService(Intent(ctx, DoorbellService::class.java)) }
    }

    fun dismiss(ctx: Context) {
        runCatching { ctx.startService(Intent(ctx, DoorbellService::class.java).setAction(DoorbellService.ACTION_DISMISS)) }
    }
}

class DoorbellService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISMISS) {
            stopSelf()
            return START_NOT_STICKY
        }
        ConfigStore.init(this)
        val cfg = ConfigStore.config.value
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH, "Doorbell", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) }
        )
        val full = PendingIntent.getActivity(
            this, 4,
            Intent(this, DoorbellActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val b = Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Someone is at the front door")
            .setCategory(Notification.CATEGORY_CALL)
            .setContentIntent(full)
            .setOngoing(true)
        if (cfg.ringDoorbellPopup) b.setFullScreenIntent(full, true)
        startForeground(NOTIF_ID, b.build())
        if (cfg.ringDoorbellPopup) {
            runCatching { startActivity(Intent(this, DoorbellActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        if (cfg.ringDoorbellAnnounce) announce()
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ stopSelf() }, 60_000L)
        return START_NOT_STICKY
    }

    private fun announce() {
        if (tts != null) return
        tts = TextToSpeech(applicationContext) { st ->
            if (st == TextToSpeech.SUCCESS) {
                val t = tts
                if (t == null) {
                    playChime()
                    return@TextToSpeech
                }
                val lang = t.setLanguage(Locale.US)
                if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                    playChime()
                    return@TextToSpeech
                }
                t.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f) }
                t.speak("Someone is at the front door", TextToSpeech.QUEUE_FLUSH, params, "doorbell")
            } else {
                playChime()
            }
        }
    }

    private fun playChime() {
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            RingtoneManager.getRingtone(applicationContext, uri)?.play()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        super.onDestroy()
    }

    companion object {
        const val CH = "doorbell"
        const val NOTIF_ID = 79
        const val ACTION_DISMISS = "app.echoshow.DOORBELL_DISMISS"
    }
}

/** Full-screen door view shown when the doorbell rings. */
class DoorbellActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 1f }
        setContent {
            val ctx = LocalContext.current
            val cfg by ConfigStore.config.collectAsState()
            val entity = cfg.ringSnapshotEntity.ifBlank { cfg.ringLiveEntity }
            var snap by remember { mutableStateOf<ImageBitmap?>(null) }

            fun dismiss() {
                Doorbell.dismiss(ctx)
                finish()
            }

            // Refresh the door image while the alert is shown.
            LaunchedEffect(entity) {
                while (true) {
                    val bmp = withContext(Dispatchers.IO) {
                        HaClient.cameraSnapshot(entity)?.let { b ->
                            runCatching { BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() }.getOrNull()
                        }
                    }
                    if (bmp != null) snap = bmp
                    delay(4000L)
                }
            }
            LaunchedEffect(Unit) {
                delay(45_000L)
                dismiss()
            }

            Box(Modifier.fillMaxSize().background(Color.Black)) {
                snap?.let { Image(it, contentDescription = "Door camera", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                Box(Modifier.fillMaxSize().background(Color(0x66000000)))
                Text(
                    "🔔 Someone is at the front door",
                    color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 24.dp, top = 22.dp),
                )
                Row(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 22.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    DoorbellButton("Talk", Color(0xFF2F6FA8), Modifier.width(210.dp)) {
                        startActivity(
                            Intent(this@DoorbellActivity, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                .putExtra("open_ring", true)
                        )
                        dismiss()
                    }
                    DoorbellButton("Dismiss", Color(0xFF39424D), Modifier.width(210.dp)) { dismiss() }
                }
            }
        }
    }
}

@Composable
private fun DoorbellButton(label: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(58.dp).clip(RoundedCornerShape(12.dp)).background(color).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 20.sp, textAlign = TextAlign.Center)
    }
}
