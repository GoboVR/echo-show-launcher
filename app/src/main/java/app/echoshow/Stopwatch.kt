package app.echoshow

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A plain stopwatch. The time is kept as "time banked" plus the moment the current run started, measured on
 * [SystemClock.elapsedRealtime], so it keeps running while the page is not shown and does not drift.
 */
data class StopwatchState(
    val running: Boolean = false,
    val startedAt: Long = 0L,
    val banked: Long = 0L,
    val laps: List<Long> = emptyList(),
) {
    /** Milliseconds on the clock right now. */
    fun elapsed(now: Long = SystemClock.elapsedRealtime()): Long =
        banked + if (running) (now - startedAt).coerceAtLeast(0L) else 0L
}

/** 0:05.42 or 1:02:03.07. */
fun fmtStopwatch(ms: Long): String {
    val cs = ms / 10 % 100
    val s = ms / 1000 % 60
    val m = ms / 60_000 % 60
    val h = ms / 3_600_000
    return if (h > 0) "%d:%02d:%02d.%02d".format(h, m, s, cs) else "%d:%02d.%02d".format(m, s, cs)
}

object Stopwatch {
    private val _state = MutableStateFlow(StopwatchState())
    val state: StateFlow<StopwatchState> = _state

    @Synchronized
    fun start() {
        val s = _state.value
        if (!s.running) _state.value = s.copy(running = true, startedAt = SystemClock.elapsedRealtime())
    }

    @Synchronized
    fun stop() {
        val s = _state.value
        if (s.running) _state.value = s.copy(running = false, banked = s.elapsed())
    }

    @Synchronized
    fun reset() {
        _state.value = StopwatchState()
    }

    @Synchronized
    fun lap() {
        val s = _state.value
        if (s.running || s.banked > 0) _state.value = s.copy(laps = (s.laps + s.elapsed()).takeLast(50))
    }
}
