package app.echoshow

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** True when a running scan gets no results for [watchdogMs] and must be restarted. */
internal fun scanWatchdogDue(canScan: Boolean, scanning: Boolean, msSinceLastResult: Long, watchdogMs: Long): Boolean =
    canScan && scanning && msSinceLastResult >= watchdogMs

/** What the setup page shows about the phone presence scan. */
data class PresenceInfo(
    val enabled: Boolean = true,
    val room: String = "",
    val enterThreshold: Int = -58,
    val leaveThreshold: Int = -68,
    val smoothSeconds: Int = 2,
    val present: Boolean = false,
    val rawRssi: Int? = null,
    val smoothedRssi: Int? = null,
    val samples: Int = 0,
    val lastSeenAt: Long = 0L,
    val enterSinceAt: Long = 0L,
    val lastReportAt: Long = 0L,
    val lastReportOk: Boolean? = null,
    val scanning: Boolean = false,
    val bluetoothOn: Boolean = false,
    val hasPermission: Boolean = false,
    val scanStartedAt: Long = 0L,
    val scanResultCount: Int = 0,
    val matchCount: Int = 0,
    val scanRestarts: Int = 0,
    val watchdogSeconds: Int = 25,
    val lastDeviceSeen: String = "",
    val error: String = "",
    val uuid: String = "",
    val major: Int = 1,
    val minor: Int = 1,
    val onSeconds: Int = 1,
    val leaveHoldSeconds: Int = 5,
    val offSeconds: Int = 10,
)

/**
 * Phone presence reporter. Scans Bluetooth LE for one iBeacon (for example from the Home Assistant
 * companion app's BLE transmitter). Signal strength is the range filter, and RSSI jumps a lot even
 * when the phone stays still, so the app averages the last [smoothSeconds] of readings and decides
 * from that smoothed value:
 *  - "present" after the smoothed value reaches the enter threshold and stays above the leave
 *    threshold for [onSeconds]; a dip into the band between leave and enter keeps the wait going,
 *    but reaching the leave threshold restarts it.
 *  - "not present" after the smoothed value stays at or below the leave threshold (weaker) for
 *    [leaveHoldSeconds], or when no beacon was seen for [offSeconds].
 * The gap between the two thresholds stops flapping near one level. One event per change:
 * echoshow_presence with {"room":..., "present":bool, "rssi":smoothed}.
 */
object Presence {
    private const val TAG = "Presence"
    private const val APPLE_COMPANY_ID = 0x004C
    /** A beacon count is "recent" for entering if it arrived within this long (or the smooth window). */
    private const val ENTER_RECENT_MS = 5_000L
    private const val LOG_EVERY_MS = 15_000L
    /** A running scan that gives no results at all for this long is restarted (no callback comes when Android stops it). */
    const val SCAN_WATCHDOG_MS = 25_000L

    private data class Sample(val t: Long, val rssi: Int)

    private lateinit var app: Context
    private lateinit var callbackHandler: Handler
    private var ticker: java.util.concurrent.ScheduledExecutorService? = null

    private val _info = MutableStateFlow(PresenceInfo())
    val info: StateFlow<PresenceInfo> = _info

    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var scanning = false
    private var scanStartedAt = 0L
    private var scanLastResultAt = 0L
    private var scanResultCount = 0
    private var matchCount = 0
    private var scanRestarts = 0
    private var btReceiver: BroadcastReceiver? = null
    private var lastDeviceSeen = ""
    private var error = ""

    private val samples = ArrayDeque<Sample>()
    private var rawRssi: Int? = null
    private var smoothed: Double? = null
    private var present = false
    private var lastSeenAt = 0L
    private var lastSeenElapsed = 0L
    private var enterSinceElapsed = 0L
    private var leaveSinceElapsed = 0L
    private var lastReportAt = 0L
    private var lastReportOk: Boolean? = null
    private var lastLogAt = 0L

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val now = SystemClock.elapsedRealtime()
            synchronized(this@Presence) {
                if (!scanning) return
                scanResultCount++
                scanLastResultAt = now
                lastDeviceSeen = "${result.device.address} ${result.rssi} dBm"
                val cfg = ConfigStore.config.value
                val b = parseIBeacon(result.scanRecord) ?: return
                if (!b.first.equals(cfg.presenceUuid.trim(), ignoreCase = true) || b.second != cfg.presenceMajor || b.third != cfg.presenceMinor) return
                matchCount++
                rawRssi = result.rssi
                lastSeenAt = System.currentTimeMillis()
                lastSeenElapsed = now
                samples.addLast(Sample(now, result.rssi))
                pruneAndSmooth(now, windowMs(cfg))
            }
        }

        override fun onScanFailed(errorCode: Int) {
            synchronized(this@Presence) {
                error = "scan failed ($errorCode)"
                scanning = false
                scanner = null
            }
            Log.w(TAG, "BLE scan failed: $errorCode")
        }
    }

    @Synchronized
    fun start(ctx: Context) {
        if (this::app.isInitialized) return
        app = ctx.applicationContext
        val ht = HandlerThread("PresenceScan").also { it.start() }
        callbackHandler = Handler(ht.looper)
        ticker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "PresenceTicker").apply { isDaemon = true } }
        ticker!!.scheduleWithFixedDelay({ runCatching { tick() }.onFailure { Log.e(TAG, "tick failed", it) } }, 1, 1, TimeUnit.SECONDS)
        // Stop the scan when Bluetooth goes off; a fresh scan starts when Bluetooth comes back.
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                    BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> synchronized(this@Presence) {
                        if (scanning) stopScan()
                        Log.i(TAG, "Bluetooth off: scan stopped")
                    }
                    BluetoothAdapter.STATE_ON -> {
                        Log.i(TAG, "Bluetooth on: starting a fresh scan")
                        synchronized(this@Presence) { runCatching { tick() }.onFailure { Log.e(TAG, "tick failed", it) } }
                    }
                }
            }
        }
        runCatching { app.registerReceiver(r, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)) }
            .onFailure { Log.w(TAG, "Bluetooth receiver not registered", it) }
        btReceiver = r
        Log.i(TAG, "presence reporter started")
    }

    /** The runtime permission this Android version needs for a BLE scan. */
    fun requiredPermission(): String =
        if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION

    fun hasPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(requiredPermission()) == PackageManager.PERMISSION_GRANTED

    /** Parses an iBeacon record (Apple company id 0x004C, type 0x02, length 0x15). Returns (uuid, major, minor). */
    fun parseIBeacon(rec: ScanRecord?): Triple<String, Int, Int>? {
        val data = rec?.manufacturerSpecificData?.get(APPLE_COMPANY_ID) ?: return null
        if (data.size < 23 || data[0].toInt() != 0x02 || data[1].toInt() != 0x15) return null
        val hex = data.copyOfRange(2, 18).joinToString("") { "%02x".format(it) }
        val uuid = "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20, 32)}"
        val major = ((data[18].toInt() and 0xFF) shl 8) or (data[19].toInt() and 0xFF)
        val minor = ((data[20].toInt() and 0xFF) shl 8) or (data[21].toInt() and 0xFF)
        return Triple(uuid, major, minor)
    }

    private fun windowMs(cfg: AppConfig): Long = cfg.presenceSmoothSeconds.coerceIn(1, 120) * 1000L

    /** Drops samples older than the window and recomputes the average. When the window is empty the last average stays. */
    private fun pruneAndSmooth(now: Long, windowMs: Long) {
        while (samples.isNotEmpty() && now - samples.peekFirst().t > windowMs) samples.removeFirst()
        if (samples.isNotEmpty()) smoothed = samples.sumOf { it.rssi }.toDouble() / samples.size
    }

    @Synchronized
    private fun tick() {
        if (!this::app.isInitialized) return
        val ctx = app
        val cfg = ConfigStore.config.value
        val now = SystemClock.elapsedRealtime()
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val btOn = adapter?.isEnabled == true
        val perm = hasPermission(ctx)
        val canScan = cfg.presenceEnabled && btOn && perm
        if (canScan && !scanning) startScan(adapter!!)
        else if (!canScan && scanning) stopScan()
        else if (scanWatchdogDue(canScan, scanning, now - scanLastResultAt, SCAN_WATCHDOG_MS)) {
            // Android can stop delivering results to a long-running unfiltered scan without a failure
            // callback. Stop it and start a new one, but keep the presence state and samples.
            scanRestarts++
            Log.w(TAG, "scan watchdog: no results for ${(now - scanLastResultAt) / 1000}s, restarting scan ($scanRestarts)")
            stopScan()
            startScan(adapter!!, keepState = true)
        }

        val enter = cfg.presenceEnterThreshold
        val leave = minOf(cfg.presenceLeaveThreshold, enter - 1)
        val window = windowMs(cfg)
        val onMs = cfg.presenceOnSeconds.coerceAtLeast(1) * 1000L
        val holdMs = cfg.presenceLeaveHoldSeconds.coerceAtLeast(1) * 1000L
        val offMs = cfg.presenceOffSeconds.coerceAtLeast(1) * 1000L
        pruneAndSmooth(now, window)

        if (!cfg.presenceEnabled) {
            present = false
            enterSinceElapsed = 0L
            leaveSinceElapsed = 0L
            samples.clear()
            smoothed = null
            rawRssi = null
        } else if (btOn && perm) {
            val sm = smoothed
            val recent = lastSeenElapsed > 0L && now - lastSeenElapsed <= maxOf(window, ENTER_RECENT_MS)
            if (!present) {
                leaveSinceElapsed = 0L
                if (sm == null || !recent) {
                    enterSinceElapsed = 0L
                } else {
                    // Start the short wait when the smoothed value reaches the enter level. During
                    // the wait a dip into the band between leave and enter is fine (hysteresis);
                    // only reaching the leave level (or losing the beacon) restarts the wait.
                    if (sm >= enter && enterSinceElapsed == 0L) enterSinceElapsed = now
                    if (enterSinceElapsed > 0L) {
                        if (sm <= leave) {
                            enterSinceElapsed = 0L
                        } else if (now - enterSinceElapsed >= onMs) {
                            present = true
                            leaveSinceElapsed = 0L
                            Log.i(TAG, "state -> present (smoothed ${sm.roundToInt()}, raw ${rawRssi ?: "?"}, enter $enter, leave $leave)")
                            report(cfg, true)
                        }
                    }
                }
            } else {
                val noBeacon = lastSeenElapsed == 0L || now - lastSeenElapsed >= offMs
                val weak = sm != null && sm <= leave
                if (noBeacon) {
                    present = false
                    enterSinceElapsed = 0L
                    leaveSinceElapsed = 0L
                    Log.i(TAG, "state -> not present (no beacon for ${cfg.presenceOffSeconds}s, raw ${rawRssi ?: "?"})")
                    report(cfg, false)
                } else if (weak) {
                    if (leaveSinceElapsed == 0L) leaveSinceElapsed = now
                    if (now - leaveSinceElapsed >= holdMs) {
                        present = false
                        enterSinceElapsed = 0L
                        leaveSinceElapsed = 0L
                        Log.i(TAG, "state -> not present (smoothed ${sm?.roundToInt()} <= leave $leave for ${cfg.presenceLeaveHoldSeconds}s, raw ${rawRssi ?: "?"})")
                        report(cfg, false)
                    }
                } else {
                    leaveSinceElapsed = 0L
                }
            }
        }

        if (scanning && now - lastLogAt >= LOG_EVERY_MS) {
            lastLogAt = now
            Log.i(TAG, "scan: $scanResultCount results, $matchCount matches, raw=${rawRssi ?: "-"} dBm, smoothed=${smoothed?.roundToInt() ?: "-"} dBm (${samples.size} samples), enter=$enter, leave=$leave, present=$present, last device=${lastDeviceSeen.ifEmpty { "none" }}")
        }

        val cur = _info.value
        val next = PresenceInfo(
            enabled = cfg.presenceEnabled, room = cfg.presenceRoom,
            enterThreshold = enter, leaveThreshold = leave,
            smoothSeconds = (window / 1000L).toInt(),
            present = present, rawRssi = rawRssi, smoothedRssi = smoothed?.roundToInt(), samples = samples.size,
            lastSeenAt = lastSeenAt,
            enterSinceAt = if (enterSinceElapsed > 0L) System.currentTimeMillis() - (now - enterSinceElapsed) else 0L,
            lastReportAt = lastReportAt, lastReportOk = lastReportOk,
            scanning = scanning, bluetoothOn = btOn, hasPermission = perm,
            scanStartedAt = if (scanStartedAt > 0L) System.currentTimeMillis() - (now - scanStartedAt) else 0L,
            scanResultCount = scanResultCount, matchCount = matchCount, scanRestarts = scanRestarts,
            lastDeviceSeen = lastDeviceSeen, error = error,
            uuid = cfg.presenceUuid, major = cfg.presenceMajor, minor = cfg.presenceMinor,
            onSeconds = cfg.presenceOnSeconds, leaveHoldSeconds = cfg.presenceLeaveHoldSeconds,
            offSeconds = cfg.presenceOffSeconds,
        )
        if (next != cur) _info.value = next
    }

    private fun startScan(adapter: BluetoothAdapter, keepState: Boolean = false) {
        runCatching {
            val sc = adapter.bluetoothLeScanner ?: error("no BLE scanner")
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            sc.startScan(null, settings, callback)
            scanner = sc
            scanning = true
            scanStartedAt = SystemClock.elapsedRealtime()
            scanLastResultAt = scanStartedAt
            scanResultCount = 0
            matchCount = 0
            lastDeviceSeen = ""
            if (!keepState) {
                samples.clear()
                rawRssi = null
                smoothed = null
                lastSeenElapsed = 0L
                enterSinceElapsed = 0L
                leaveSinceElapsed = 0L
            }
            error = ""
            Log.i(TAG, "BLE scan started${if (keepState) " (watchdog restart)" else ""}")
        }.onFailure {
            error = "scan start: ${it.message ?: it.javaClass.simpleName}"
            scanning = false
            scanner = null
            Log.w(TAG, error)
        }
    }

    private fun stopScan() {
        runCatching { scanner?.stopScan(callback) }
        scanner = null
        scanning = false
        Log.i(TAG, "BLE scan stopped")
    }

    private fun report(cfg: AppConfig, newPresent: Boolean) {
        lastReportAt = System.currentTimeMillis()
        val rssi = smoothed?.roundToInt() ?: rawRssi
        val data = JSONObject()
            .put("room", cfg.presenceRoom.trim().ifEmpty { "gobo" })
            .put("present", newPresent)
            .put("rssi", rssi ?: JSONObject.NULL)
        Log.i(TAG, "report echoshow_presence $data")
        Thread {
            val ok = HaClient.fireEvent("echoshow_presence", data)
            synchronized(this@Presence) { lastReportOk = ok }
            if (!ok) Log.w(TAG, "HA event not sent (Home Assistant not set up, or the request failed)")
        }.apply { isDaemon = true; name = "PresenceReport"; start() }
    }

    /** Status for the setup page and /status. The setup API needs the setup code. */
    fun diagJson(): JSONObject {
        val i = _info.value
        return JSONObject()
            .put("enabled", i.enabled).put("room", i.room)
            .put("present", i.present)
            .put("enterThreshold", i.enterThreshold).put("leaveThreshold", i.leaveThreshold)
            .put("smoothSeconds", i.smoothSeconds)
            .put("rawRssi", i.rawRssi ?: JSONObject.NULL)
            .put("smoothedRssi", i.smoothedRssi ?: JSONObject.NULL)
            .put("samples", i.samples)
            .put("lastSeenAt", i.lastSeenAt)
            .put("enterSinceAt", i.enterSinceAt)
            .put("lastReportAt", i.lastReportAt)
            .put("lastReportOk", i.lastReportOk ?: JSONObject.NULL)
            .put("scanning", i.scanning)
            .put("bluetoothOn", i.bluetoothOn)
            .put("hasPermission", i.hasPermission)
            .put("scanStartedAt", i.scanStartedAt)
            .put("scanResultCount", i.scanResultCount)
            .put("matchCount", i.matchCount)
            .put("scanRestarts", i.scanRestarts)
            .put("watchdogSeconds", i.watchdogSeconds)
            .put("lastDeviceSeen", i.lastDeviceSeen)
            .put("error", i.error)
            .put("uuid", i.uuid).put("major", i.major).put("minor", i.minor)
            .put("onSeconds", i.onSeconds).put("leaveHoldSeconds", i.leaveHoldSeconds).put("offSeconds", i.offSeconds)
    }
}
