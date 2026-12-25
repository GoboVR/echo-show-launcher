package app.echoshow

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PresenceWatchdogTest {
    private val watchdog = Presence.SCAN_WATCHDOG_MS

    @Test
    fun noRestartBeforeTimeout() {
        assertFalse(scanWatchdogDue(true, true, watchdog - 1, watchdog))
        assertFalse(scanWatchdogDue(true, true, 0, watchdog))
    }

    @Test
    fun restartAtTimeoutAndAfter() {
        assertTrue(scanWatchdogDue(true, true, watchdog, watchdog))
        assertTrue(scanWatchdogDue(true, true, watchdog + 10_000, watchdog))
    }

    @Test
    fun noRestartWhenScanNotAllowedOrNotRunning() {
        assertFalse(scanWatchdogDue(false, true, watchdog + 1, watchdog))
        assertFalse(scanWatchdogDue(true, false, watchdog + 1, watchdog))
        assertFalse(scanWatchdogDue(false, false, watchdog + 1, watchdog))
    }

    @Test
    fun restartResetsTheClock() {
        assertTrue(scanWatchdogDue(true, true, watchdog, watchdog))
        // After a restart the counter starts again from the new scan start.
        assertFalse(scanWatchdogDue(true, true, 0, watchdog))
    }

    @Test
    fun watchdogIsBetween20And30Seconds() {
        assertTrue(watchdog in 20_000L..30_000L)
    }
}
