package app.echoshow

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * The Show's home screen. Pages (swipe left/right):
 * 0 clock over aerial video, 1 dashboard (todo), 2 weather (todo), 3 apps/games.
 */
class MainActivity : ComponentActivity() {
    private val homeSignal = mutableIntStateOf(0)
    private val resumeCount = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideBars()
        Timekeeper.init(this)
        ConfigStore.init(this)
        HaClient.init(this)
        ControlService.start(this)
        val settings = Settings(this)
        val ambient = AmbientLight(this).flow
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                EchoApp(this, settings, ambient, homeSignal, resumeCount)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeCount.intValue++
        hideBars()
        // The Show has ~1 GB RAM: when we are back on the home screen, close the other apps that were left running.
        window.decorView.postDelayed({ closeOtherApps() }, 2500)
    }

    /**
     * Ask the root helper (/system/bin/closeapps.sh, see README) to force-stop every other launchable app.
     * killBackgroundProcesses() is ignored for the previous app on this ROM, so a file in our external dir is
     * the request: one package name per line. Only when we are still the foreground app.
     */
    private fun closeOtherApps() {
        if (!ConfigStore.config.value.closeOtherApps || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        val keep = setOf(packageName, "com.android.deskclock", "com.android.systemui")
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pkgs = packageManager.queryIntentActivities(intent, 0).map { it.activityInfo.packageName }.toSet().filter { it !in keep }
        runCatching {
            val dir = getExternalFilesDir(null) ?: return
            val tmp = java.io.File(dir, "closeapps.tmp")
            tmp.writeText(pkgs.joinToString("\n"))
            tmp.renameTo(java.io.File(dir, "closeapps"))
        }
    }

    /** Home button pressed while we are already the foreground launcher: go back to the clock. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        homeSignal.intValue++
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun hideBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    fun setBrightness(value: Float) {
        val lp = window.attributes
        lp.screenBrightness = value.coerceIn(0.02f, 1f)
        window.attributes = lp
    }
}

@Composable
private fun EchoApp(
    activity: MainActivity,
    settings: Settings,
    ambientFlow: Flow<Ambient>,
    homeSignal: State<Int>,
    resumeCount: State<Int>,
) {
    val ambient by ambientFlow.collectAsState(initial = Ambient.Default)
    // Parse the video lists off the main thread so the first frame shows right away.
    val all by produceState(emptyList<Clip>()) { value = withContext(Dispatchers.Default) { Aerial.load(activity) } }
    // The light sensor flips with every shadow/move of the Echo; only switch the playlist (which restarts the
    // video) once the mode has stayed the same for 2 minutes. Brightness and clock colour still follow live lux.
    var stableMode by remember { mutableStateOf(ambient.mode) }
    LaunchedEffect(ambient.mode) {
        if (ambient.mode != stableMode) { kotlinx.coroutines.delay(120_000L); stableMode = ambient.mode }
    }
    val pool = remember(all, stableMode) { Aerial.pool(all, stableMode, settings.sources()) }
    val night = stableMode == Mode.NIGHT
    var videoOn by remember { mutableStateOf(settings.videoEnabled) }
    var showSettings by remember { mutableStateOf(false) }
    val showVideo = videoOn && pool.isNotEmpty() && (!night || settings.nightVideo)
    val cfg by ConfigStore.config.collectAsState()
    val haOn by HaClient.configuredFlow.collectAsState()
    val pages = remember(cfg, haOn) { pagesFor(cfg, haOn) }
    val browserIdx = pages.indexOf(Page.BROWSER)
    val appsIdx = pages.indexOf(Page.APPS)
    val pager = rememberPagerState(pageCount = { pages.size })
    val scope = rememberCoroutineScope()

    LaunchedEffect(ambient.brightness) { activity.setBrightness(ambient.brightness) }
    LaunchedEffect(homeSignal.value) { if (homeSignal.value > 0) pager.animateScrollToPage(0) }
    var browserBack by remember { mutableStateOf<(() -> Boolean)?>(null) }
    BackHandler(enabled = pager.currentPage != 0) {
        if (pager.currentPage == browserIdx && browserBack?.invoke() == true) return@BackHandler
        scope.launch { pager.animateScrollToPage(if (pager.currentPage == browserIdx && appsIdx >= 0) appsIdx else 0) }
    }

    val micMuted = rememberMicMuted()
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // One long-lived video layer under the pager: it is never destroyed when swiping away, so coming
        // back does not need a new decoder (that produced a frozen frame). Other pages are opaque and cover it.
        if (pool.isNotEmpty()) {
            VideoBackground(pool, play = pager.settledPage == 0 && !pager.isScrollInProgress, enabled = showVideo, modifier = Modifier.fillMaxSize())
        }
        if (showVideo) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (night) 0.55f else 0.25f)))
        }
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 0, userScrollEnabled = pager.currentPage != browserIdx) { page ->
            val active = pager.settledPage == page
            when (pages.getOrNull(page)) {
                Page.HOME, null -> HomePanel(ambient, onLongPress = { showSettings = true })
                Page.TIMERS -> TimersPanel()
                Page.SCORES -> SportsPanel(active = active)
                Page.WEATHER -> WeatherPanel(active = active)
                Page.CALENDAR -> CalendarPanel(active = active)
                Page.CONTROLS -> ControlsPanel(active = active)
                Page.APPS -> AppsPanel(refreshKey = resumeCount.value)
                Page.BROWSER -> BrowserPanel(
                    active = active,
                    onClose = { scope.launch { pager.animateScrollToPage(if (appsIdx >= 0) appsIdx else 0) } },
                    registerBack = { browserBack = it },
                )
            }
        }
        if (micMuted) {
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(8.dp).background(Color(0xFFE53935)))
        }
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) {
            repeat(pages.size) { i ->
                Box(
                    Modifier
                        .padding(horizontal = 4.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = if (i == pager.currentPage) 0.8f else 0.25f)),
                )
            }
        }
    }

    if (showSettings) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showSettings = false },
            title = {
                androidx.compose.foundation.layout.Column {
                    androidx.compose.material3.Text("Home screen")
                    androidx.compose.material3.Text(
                        "Setup: open http://${remember { localIp() }}:8929 on a phone or computer\nand enter the code ${remember(showSettings) { ConfigStore.pairCode() }}",
                        style = MaterialTheme.typography.bodySmall, color = Color(0xFF8A97A5),
                    )
                }
            },
            text = {
                androidx.compose.foundation.layout.Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                        androidx.compose.material3.Text("Aerial video background")
                        androidx.compose.material3.Text(
                            "Streams large videos. Turn off on a metered connection.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF8A97A5),
                        )
                    }
                    androidx.compose.material3.Switch(
                        checked = videoOn,
                        onCheckedChange = { videoOn = it; settings.videoEnabled = it },
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { showSettings = false }) {
                    androidx.compose.material3.Text("Done")
                }
            },
        )
    }
}

/** True while the Show's hardware mic-mute switch is on (red bar at the top of the screen). */
@Composable
private fun rememberMicMuted(): Boolean {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val am = remember { ctx.getSystemService(android.media.AudioManager::class.java) }
    var muted by remember { mutableStateOf(am.isMicrophoneMute) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: Intent) { muted = am.isMicrophoneMute }
        }
        ctx.registerReceiver(r, android.content.IntentFilter(android.media.AudioManager.ACTION_MICROPHONE_MUTE_CHANGED))
        muted = am.isMicrophoneMute
        onDispose { ctx.unregisterReceiver(r) }
    }
    return muted
}

/** This device's Wi-Fi address, for the setup instructions. */
private fun localIp(): String = runCatching {
    java.net.NetworkInterface.getNetworkInterfaces().toList().filter { !it.isLoopback && it.isUp }
        .flatMap { it.inetAddresses.toList() }.firstOrNull { it is java.net.Inet4Address && !it.isLoopbackAddress }?.hostAddress
}.getOrNull() ?: "this-device"
