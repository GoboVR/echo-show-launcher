package app.echoshow

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.ln

enum class Mode { DAY, DUSK, NIGHT }

/** What the room's light means for the screen. */
data class Ambient(
    val lux: Float,
    val mode: Mode,
    /** 0.05..1.0 window brightness. */
    val brightness: Float,
    /** Clock colour: white by day, warm amber at dusk, dim red at night. */
    val clockColor: Color,
) {
    companion object {
        val Default = Ambient(200f, Mode.DAY, 1f, Color.White)
    }
}

private val WHITE = Color(0xFFFFFFFF)
private val AMBER = Color(0xFFFFC27A)
private val RED = Color(0xFFD9442B)

private fun colorFor(lux: Float): Color = when {
    lux >= 150f -> WHITE
    lux >= 25f -> lerp(AMBER, WHITE, (lux - 25f) / 125f)
    lux >= 4f -> lerp(RED, AMBER, (lux - 4f) / 21f)
    else -> RED
}

private fun brightnessFor(lux: Float): Float =
    (0.05f + 0.95f * (ln(1f + lux) / ln(1f + 400f))).coerceIn(0.05f, 1f)

/** Smooths the sensor and applies hysteresis so the mode does not flicker around a threshold. */
private class Tracker {
    private var smooth = -1f
    private var mode = Mode.DAY

    fun update(rawLux: Float): Ambient {
        smooth = if (smooth < 0f) rawLux else smooth + 0.2f * (rawLux - smooth)
        val lux = smooth
        mode = when (mode) {
            Mode.DAY -> if (lux < 40f) Mode.DUSK else Mode.DAY
            Mode.DUSK -> when {
                lux > 80f -> Mode.DAY
                lux < 5f -> Mode.NIGHT
                else -> Mode.DUSK
            }
            Mode.NIGHT -> if (lux > 12f) Mode.DUSK else Mode.NIGHT
        }
        return Ambient(lux, mode, brightnessFor(lux), colorFor(lux))
    }

    /**
     * First guess from the clock of the day. No hysteresis here: at 23:00 it must be night at once,
     * not turn into night after a few more readings.
     */
    fun start(lux: Float): Ambient {
        smooth = lux
        mode = when { lux >= 40f -> Mode.DAY; lux < 5f -> Mode.NIGHT; else -> Mode.DUSK }
        return Ambient(lux, mode, brightnessFor(lux), colorFor(lux))
    }
}

/**
 * Flow of [Ambient] from the Show's light sensor. If a device has no light
 * sensor, it falls back to a time-of-day guess so the app still dims at night.
 */
class AmbientLight(private val ctx: Context) {
    val flow: Flow<Ambient> = callbackFlow {
        val tracker = Tracker()
        val sm = ctx.getSystemService(SensorManager::class.java)
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_LIGHT)
        // The light sensor reports several times a second and the smoothed value nearly always moves a
        // little. Emitting every one of those made the screen rebuild and relayout the clock constantly.
        // Send only what the user can see: a new mode or colour, or a real step in brightness.
        var last: Ambient? = null
        var lastAt = 0L
        fun push(a: Ambient) {
            val l = last
            if (l == null) {
                last = a; lastAt = android.os.SystemClock.elapsedRealtime(); trySend(a); return
            }
            val step = kotlin.math.abs(l.brightness - a.brightness)
            // A new mode or clock colour goes out at once, a big jump with it; small drifts of the
            // brightness go out at most every 400 ms, so the screen is not rebuilt over and over.
            val now = android.os.SystemClock.elapsedRealtime()
            val wanted = l.mode != a.mode || l.clockColor != a.clockColor || (step >= 0.008f && (step >= 0.04f || now - lastAt >= 400L))
            if (!wanted) return
            last = a
            lastAt = now
            trySend(a)
        }
        // Start from the clock of the day. This Echo's light sensor is an "on-change" sensor: in a
        // steady room it can say nothing for hours, and right after a start it said nothing at all,
        // so the screen sat at the bright daytime default all night. The first real reading replaces
        // this guess.
        push(tracker.start(fallbackLux()))
        var sensorSpoke = false
        launch {
            while (isActive) {
                delay(60_000L)
                // Until the sensor gives one reading, keep the guess in step with the clock.
                if (!sensorSpoke) push(tracker.update(fallbackLux()))
            }
        }

        if (sm != null && sensor != null) {
            val listener = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) {
                    sensorSpoke = true
                    push(tracker.update(e.values[0]))
                }

                override fun onAccuracyChanged(s: Sensor?, accuracy: Int) = Unit
            }
            sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            awaitClose { sm.unregisterListener(listener) }
        } else {
            awaitClose { }
        }
    }.conflate()

    private fun fallbackLux(): Float {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when (h) {
            in 7..18 -> 200f
            in 19..21, 6 -> 30f
            else -> 1f
        }
    }
}
