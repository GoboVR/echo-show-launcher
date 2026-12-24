package app.echoshow

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The Show's home screen. Pages (swipe left/right):
 * 0 clock over aerial video, 1 dashboard (todo), 2 weather (todo), 3 apps/games.
 */
class MainActivity : ComponentActivity() {
    private val homeSignal = mutableIntStateOf(0)
    private val resumeCount = mutableIntStateOf(0)
    private val ringSignal = mutableIntStateOf(0)
    private val pageSignal = mutableIntStateOf(0)
    private val pendingPage = mutableStateOf<String?>(null)
    private val ringConnectSignal = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleOpenIntent(intent)
        DiskCache.init(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideBars()
        Timekeeper.init(this)
        ConfigStore.init(this)
        HaClient.init(this)
        HistoryStore.init(this)
        ControlService.start(this)
        if (ConfigStore.config.value.voiceAssist && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 7)
        // Android needs the location permission (Android 11) or Bluetooth scan permission (12+) for a BLE scan.
        if (ConfigStore.config.value.presenceEnabled && !Presence.hasPermission(this)) requestPermissions(arrayOf(Presence.requiredPermission()), 8)
        val settings = Settings(this)
        val ambient = AmbientLight(this).flow
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                EchoApp(this, settings, ambient, homeSignal, resumeCount, ringSignal, pageSignal, pendingPage, ringConnectSignal)
            }
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        app.echoshow.assist.VoiceSatellite.instance.value?.refresh()
    }

    /** Volume buttons: change the media volume ourselves and show our own slider (no Android volume popup). */
    /**
     * The mute button is mapped to BUTTON_16 in Generic.kl (so it no longer sleeps the screen). Android treats gamepad
     * buttons as "press the focused item", which clicked the Wi-Fi/power corner; swallow it here.
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BUTTON_16) true else super.dispatchKeyEvent(event)

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP || keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) {
            VolumeControl.step(if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) 1 else -1)
            VolumeControl.show()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP || keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) true else super.onKeyUp(keyCode, event)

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
        if (!handleOpenIntent(intent)) homeSignal.intValue++
    }

    /** Handles open_page (any page) and open_ring (doorbell Talk) intents; true when the intent was for a page. */
    private fun handleOpenIntent(intent: Intent?): Boolean {
        val page = intent?.getStringExtra("open_page")
        if (page != null) {
            pendingPage.value = page
            pageSignal.intValue++
            if (intent.getBooleanExtra("start_ring", false)) ringConnectSignal.intValue++
            intent.removeExtra("open_page")
            intent.removeExtra("start_ring")
            return true
        }
        if (intent?.getBooleanExtra("open_ring", false) == true) {
            intent.removeExtra("open_ring")
            ringSignal.intValue++
            ringConnectSignal.intValue++
            return true
        }
        return false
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
    ringSignal: State<Int>,
    pageSignal: State<Int>,
    pendingPage: State<String?>,
    ringConnectSignal: androidx.compose.runtime.MutableIntState,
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
    // Values the family changes on the Settings screen. Each one is a Compose state, so the screen
    // reacts at once, and it is written to SharedPreferences, so it survives a restart.
    var videoOn by remember { mutableStateOf(settings.videoEnabled) }
    var nightVideo by remember { mutableStateOf(settings.nightVideo) }
    var appleVideos by remember { mutableStateOf(settings.useApple) }
    var amazonVideos by remember { mutableStateOf(settings.useAmazon) }
    var followLight by remember { mutableStateOf(settings.brightnessFollow) }
    var brightnessLevel by remember { mutableStateOf(settings.brightnessLevel) }
    val sources = remember(appleVideos, amazonVideos) {
        buildSet {
            if (appleVideos) add(VideoSource.APPLE)
            if (amazonVideos) add(VideoSource.AMAZON)
        }
    }
    val pool = remember(all, stableMode, sources) { Aerial.pool(all, stableMode, sources) }
    val night = stableMode == Mode.NIGHT
    var showSettings by remember { mutableStateOf(false) }
    val showVideo = videoOn && pool.isNotEmpty() && (!night || nightVideo)
    val cfg by ConfigStore.config.collectAsState()
    val haOn by HaClient.configuredFlow.collectAsState()
    val pages = remember(cfg, haOn) { pagesFor(cfg, haOn) }
    val browserIdx = pages.indexOf(Page.BROWSER)
    val appsIdx = pages.indexOf(Page.APPS)
    val pager = rememberPagerState(pageCount = { pages.size })
    // Read the pager through derived values. A swipe changes currentPage on many frames; a plain read
    // in this scope would rebuild the whole screen, pages included, while the finger is still moving.
    val swipeOn by remember(browserIdx) { derivedStateOf { pager.currentPage != browserIdx } }
    // A lambda, not a value: reading the pager here would rebuild this whole screen every time a swipe
    // starts or ends. VideoBackground reads it in its own small composition instead.
    val videoPlaying = remember(pager) { { pager.settledPage == 0 } }
    val scope = rememberCoroutineScope()
    var showPages by remember { mutableStateOf(false) }
    // Darkness over the page for a moment when a far page is switched to (see jump).
    val flash = remember { Animatable(0f) }

    // The light sensor changes all the time, and every change to the window attributes forces a
    // re-layout of the window (a stutter in the middle of a swipe). So: follow the light in 1% steps,
    // write at most every 700 ms unless the light jumps by 4% or more, and never write during a swipe.
    val brightnessWanted = remember { floatArrayOf(ambient.brightness) }
    LaunchedEffect(ambient.brightness) { brightnessWanted[0] = ambient.brightness }
    LaunchedEffect(Unit) {
        var last = -1f
        var lastAt = 0L
        while (true) {
            val want = if (followLight) brightnessWanted[0] else brightnessLevel
            val b = (want * 100f).roundToInt() / 100f
            val now = android.os.SystemClock.elapsedRealtime()
            val step = kotlin.math.abs(b - last)
            val due = last < 0f || now - lastAt >= 700L || step >= 0.04f
            if (step >= 0.005f && due && !pager.isScrollInProgress) {
                last = b
                lastAt = now
                activity.setBrightness(b.coerceIn(0.05f, 1f))
            }
            kotlinx.coroutines.delay(250L)
        }
    }
    var browserBack by remember { mutableStateOf<(() -> Boolean)?>(null) }
    /**
     * Go to a page. A neighbour slides in. A far page is switched to at once, covered by a short
     * fade: sliding through the pages in between builds and draws every one of them, and this
     * device lags while it does that.
     */
    val jump: (Int) -> Unit = { target ->
        val from = pager.currentPage
        showPages = false
        scope.launch {
            if (kotlin.math.abs(target - from) <= 1) {
                pager.animateScrollToPage(target, animationSpec = tween(300, easing = FastOutSlowInEasing))
            } else {
                pager.scrollToPage(target)
                flash.snapTo(0.75f)
                flash.animateTo(0f, tween(190))
            }
        }
    }
    LaunchedEffect(homeSignal.value) { if (homeSignal.value > 0) jump(0) }
    LaunchedEffect(ringSignal.value) {
        if (ringSignal.value > 0) {
            val i = pages.indexOf(Page.RING)
            if (i >= 0) jump(i)
        }
    }
    LaunchedEffect(pageSignal.value) {
        if (pageSignal.value > 0) {
            val p = Page.values().firstOrNull { it.id == pendingPage.value }
            if (p != null) {
                val i = pages.indexOf(p)
                if (i >= 0) jump(i)
            }
        }
    }
    // Always enabled: as the home app, letting back finish the activity just relaunches it (looks like a restart).
    BackHandler(enabled = true) {
        if (showSettings) { showSettings = false; return@BackHandler }
        if (showPages) { showPages = false; return@BackHandler }
        if (pager.currentPage == 0) return@BackHandler
        if (pager.currentPage == browserIdx && browserBack?.invoke() == true) return@BackHandler
        jump(if (pager.currentPage == browserIdx && appsIdx >= 0) appsIdx else 0)
    }

    val micMuted = rememberMicMuted()
    LaunchedEffect(cfg.voiceAssist) {
        if (cfg.voiceAssist && activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            activity.requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 7)
    }
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
        // Double tap on any empty spot goes back to the clock screen.
        detectTapGestures(onDoubleTap = { if (pager.currentPage != 0) jump(0) })
    }) {
        // One long-lived video layer under the pager: it is never destroyed when swiping away, so coming
        // back does not need a new decoder (that produced a frozen frame). Other pages are opaque and cover it.
        if (pool.isNotEmpty()) {
            VideoBackground(pool, play = videoPlaying, enabled = showVideo, modifier = Modifier.fillMaxSize())
        }
        if (showVideo) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (night) 0.55f else 0.25f)))
        }
        // beyondViewportPageCount = 1: the page next to the one on screen is built ahead of time. With 0 it
        // was built at the moment the finger started the swipe, which is what made swiping lag.
        // A short snap after the finger lifts: the settle animation is the part that still draws two
        // full pages at once, so it should be over quickly.
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
            userScrollEnabled = swipeOn && !showSettings,
            flingBehavior = PagerDefaults.flingBehavior(
                state = pager,
                snapAnimationSpec = tween(200, easing = FastOutSlowInEasing),
            ),
        ) { page ->
            val active = pager.settledPage == page
            when (pages.getOrNull(page)) {
                Page.HOME, null -> HomePanel(ambient.clockColor, onLongPress = { showSettings = true })
                Page.TIMERS -> TimersPanel()
                Page.CALC -> CalcPanel()
                Page.SCORES -> SportsPanel(active = active)
                Page.WEATHER -> WeatherPanel(active = active)
                Page.CALENDAR -> CalendarPanel(active = active)
                Page.CONTROLS -> ControlsPanel(active = active)
                Page.RING -> RingViewPanel(active = active, connectSignal = ringConnectSignal.intValue, onConnectHandled = { ringConnectSignal.intValue = 0 })
                Page.APPS -> AppsPanel(refreshKey = resumeCount.value)
                Page.BROWSER -> BrowserPanel(
                    active = active,
                    onClose = { jump(if (appsIdx >= 0) appsIdx else 0) },
                    registerBack = { browserBack = it },
                )
            }
        }
        // Covers the cut when a far page is switched to. Drawn under the clock and the bar.
        PageFlash(flash)
        TapToCancel()
        VoiceOverlay(Modifier.align(Alignment.BottomCenter))
        ListeningBar(Modifier.align(Alignment.TopCenter))
        VolumeSlider(Modifier.align(Alignment.TopCenter).padding(top = 18.dp))
        // The big clock is on the home page only; other pages get a small time in the bottom-left corner.
        // TopClock follows the pager itself, so a page change does not rebuild the screen.
        TopClock(pager, Modifier.align(Alignment.BottomStart).padding(bottom = 4.dp, start = 16.dp))

        if (micMuted) {
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(8.dp).background(Color(0xFFE53935)))
        }
        // Page bar: tap a dot to jump to that page, or tap "Pages" for the whole list by name.
        PageBar(
            pager = pager,
            count = pages.size,
            onPick = { jump(it) },
            onPages = { showPages = true },
            onHome = { jump(0) },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        // The card grows in and fades out, so the change of screen is soft.
        androidx.compose.animation.AnimatedVisibility(
            visible = showPages,
            enter = fadeIn(tween(150)) + scaleIn(initialScale = 0.92f, animationSpec = tween(180)),
            exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.96f, animationSpec = tween(120)),
        ) {
            PagePicker(pages, pager.currentPage, onPick = { jump(it) }, onClose = { showPages = false })
        }
        // The Settings screen fills the window and is drawn above the page bar, so no tap can fall
        // through to a page while it is open. Swipes are switched off in the pager below. It grows
        // in and fades out with the same timing as the Pages card, so the change is soft.
        androidx.compose.animation.AnimatedVisibility(
            visible = showSettings,
            enter = fadeIn(tween(160)) + scaleIn(initialScale = 0.94f, animationSpec = tween(200)),
            exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.97f, animationSpec = tween(140)),
            modifier = Modifier.fillMaxSize(),
        ) {
            HomeSettingsScreen(
                videoOn = videoOn,
                onVideoOn = { videoOn = it; settings.videoEnabled = it },
                apple = appleVideos,
                amazon = amazonVideos,
                onApple = { appleVideos = it; settings.useApple = it },
                onAmazon = { amazonVideos = it; settings.useAmazon = it },
                nightVideo = nightVideo,
                onNightVideo = { nightVideo = it; settings.nightVideo = it },
                followLight = followLight,
                onFollowLight = { followLight = it; settings.brightnessFollow = it },
                level = brightnessLevel,
                onLevel = { brightnessLevel = it; settings.brightnessLevel = it },
                setup = "Setup: http://${remember { localIp() }}:8929  ·  code ${remember(showSettings) { ConfigStore.pairCode() }}",
                onClose = { showSettings = false },
            )
        }
    }
}

/**
 * The dots and the Pages button. This is a composable of its own so that the dot animation only
 * redraws the bar, not the whole screen with the page in it.
 */
@Composable
private fun PageBar(
    pager: androidx.compose.foundation.pager.PagerState,
    count: Int,
    onPick: (Int) -> Unit,
    onPages: () -> Unit,
    onHome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val current = pager.currentPage
    Row(
        modifier.padding(bottom = 2.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .background(Color(0x59000000))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            val on = i == current
            // The dot grows and brightens when its page is chosen; a tap shows a round ripple.
            val dotSize by animateDpAsState(if (on) 9.dp else 6.dp, tween(180), label = "dotSize")
            val dotAlpha by animateFloatAsState(if (on) 0.9f else 0.3f, tween(180), label = "dotAlpha")
            // Wait for the double-tap timeout before picking a page, so a double tap here goes home
            // instead of opening the Timers page (the dot under the finger).
            Box(
                Modifier.width(26.dp).height(26.dp).clip(CircleShape)
                    .pointerInput(on, i) { detectTapGestures(onTap = { if (!on) onPick(i) }, onDoubleTap = { onHome() }) },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(dotSize).clip(CircleShape).background(Color.White.copy(alpha = dotAlpha)))
            }
        }
        var pressed by remember { mutableStateOf(false) }
        // The button lights up while a finger is on it, so a tap is answered straight away.
        val buttonColor by animateColorAsState(
            if (pressed) Color.White.copy(alpha = 0.34f) else Color.White.copy(alpha = 0.14f),
            tween(120), label = "pagesButton",
        )
        Box(
            Modifier.padding(start = 4.dp).height(26.dp)
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(13.dp))
                .background(buttonColor)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = { pressed = true; tryAwaitRelease(); pressed = false },
                        onTap = { onPages() },
                        onDoubleTap = { onHome() },
                    )
                }
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.material3.Text("Pages", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
        }
    }
}

/** Black cover over the page while a far page is switched to. The alpha is set at draw time, so the screen does not recompose. */
@Composable
private fun PageFlash(flash: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>) {
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = flash.value }.background(Color.Black))
}

/** "Go to page" overlay: every enabled page by name, so a far page needs one tap instead of many swipes. */
@Composable
private fun PagePicker(pages: List<Page>, current: Int, onPick: (Int) -> Unit, onClose: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(Color(0xE6000000)).pointerInput(Unit) { detectTapGestures { onClose() } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxWidth(0.88f).fillMaxHeight(0.9f)
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp))
                .background(Color(0xF21A2027))
                // Taps on the card itself must not close it.
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(14.dp),
        ) {
            androidx.compose.material3.Text(
                "Go to page", color = Color.White, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
            )
            LazyVerticalGrid(
                columns = GridCells.Adaptive(140.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(6.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(pages.size) { i ->
                    val selected = i == current
                    Box(
                        Modifier.height(56.dp).fillMaxWidth()
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
                            .background(if (selected) Color(0xFF2F6FA8) else Color(0xFF262F39))
                            .clickable { onPick(i) },
                        contentAlignment = Alignment.Center,
                    ) {
                        androidx.compose.material3.Text(
                            pages[i].label.substringBefore(" ("),
                            color = Color.White, fontSize = 16.sp, textAlign = TextAlign.Center,
                            maxLines = 2, modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Small time, refreshed every 15 seconds. Hidden on the clock page. */
@Composable
private fun TopClock(pager: androidx.compose.foundation.pager.PagerState, modifier: Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val onHome by remember(pager) { derivedStateOf { pager.settledPage == 0 } }
    if (onHome) return
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(15_000L) }
    }
    val pattern = if (android.text.format.DateFormat.is24HourFormat(ctx)) "HH:mm" else "h:mm a"
    val text = remember(now, pattern) { android.text.format.DateFormat.format(pattern, now).toString() }
    androidx.compose.material3.Text(
        text,
        color = Color.White,
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .background(Color(0xB3101418)).padding(horizontal = 12.dp, vertical = 4.dp),
    )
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

/** While the assistant is listening, thinking or speaking, a tap anywhere cancels it. */
@Composable
private fun TapToCancel() {
    val vs = app.echoshow.assist.VoiceSatellite.instance.collectAsState().value ?: return
    val ui by vs.ui.collectAsState()
    if (!ui.visible) return
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { vs.cancel() } })
}

/** Bottom banner while the voice satellite is listening, thinking or answering. */
@Composable
private fun VoiceOverlay(modifier: Modifier) {
    val vs = app.echoshow.assist.VoiceSatellite.instance.collectAsState().value ?: return
    val ui by vs.ui.collectAsState()
    if (!ui.visible) return
    val label = when (ui.phase) {
        app.echoshow.assist.VoicePhase.LISTENING -> "Listening…"
        app.echoshow.assist.VoicePhase.PROCESSING -> ui.transcript.ifBlank { "Thinking…" }
        app.echoshow.assist.VoicePhase.ERROR -> ui.error ?: "Error"
        else -> ui.response
    }
    androidx.compose.foundation.layout.Column(
        modifier.padding(bottom = 24.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
            .clickable { vs.cancel() }   // tap the banner to dismiss
            .background(Color(0xE6101418)).padding(horizontal = 28.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (ui.phase == app.echoshow.assist.VoicePhase.PROCESSING && ui.transcript.isNotBlank()) {
            androidx.compose.material3.Text("Thinking…", color = Color(0xFF8A97A5), style = MaterialTheme.typography.bodySmall)
        }
        androidx.compose.material3.Text(label, color = Color.White, style = MaterialTheme.typography.titleLarge, maxLines = 4)
        if (ui.phase == app.echoshow.assist.VoicePhase.RESPONDING && ui.transcript.isNotBlank()) {
            androidx.compose.material3.Text(ui.transcript, color = Color(0xFF8A97A5), style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
    }
}

/** Animated light-blue / dark-blue bar along the top edge while the voice assistant is listening. */
@Composable
private fun ListeningBar(modifier: Modifier) {
    val vs = app.echoshow.assist.VoiceSatellite.instance.collectAsState().value ?: return
    val ui by vs.ui.collectAsState()
    if (ui.phase != app.echoshow.assist.VoicePhase.LISTENING) return
    val shift by androidx.compose.animation.core.rememberInfiniteTransition(label = "listen").animateFloat(
        initialValue = 0f, targetValue = 960f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1400, easing = androidx.compose.animation.core.LinearEasing)),
        label = "shift",
    )
    val brush = androidx.compose.ui.graphics.Brush.horizontalGradient(
        0f to Color(0xFF4FC3F7), 0.5f to Color(0xFF0D47A1), 1f to Color(0xFF4FC3F7),
        startX = shift - 960f, endX = shift, tileMode = androidx.compose.ui.graphics.TileMode.Repeated,
    )
    Box(modifier.fillMaxWidth().height(8.dp).background(brush))
}

/** Our own volume slider: pops up for a few seconds when a volume button is pressed or the volume changes from Home Assistant / Music Assistant. */
@Composable
private fun VolumeSlider(modifier: Modifier) {
    val level by VolumeControl.level.collectAsState()
    val muted by VolumeControl.muted.collectAsState()
    val signal by VolumeControl.showSignal.collectAsState()
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(signal) {
        if (signal != 0L) { visible = true; kotlinx.coroutines.delay(2500); visible = false }
    }
    if (!visible) return
    Row(
        modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(32.dp)).background(Color(0xE6101418)).padding(horizontal = 22.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(26.dp)) {
            val w = size.width; val h = size.height; val c = Color.White
            val body = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * .08f, h * .38f); lineTo(w * .3f, h * .38f); lineTo(w * .55f, h * .15f); lineTo(w * .55f, h * .85f); lineTo(w * .3f, h * .62f); lineTo(w * .08f, h * .62f); close()
            }
            drawPath(body, c)
            if (muted || level == 0f) {
                drawLine(c, androidx.compose.ui.geometry.Offset(w * .68f, h * .35f), androidx.compose.ui.geometry.Offset(w * .95f, h * .65f), 3f)
                drawLine(c, androidx.compose.ui.geometry.Offset(w * .95f, h * .35f), androidx.compose.ui.geometry.Offset(w * .68f, h * .65f), 3f)
            } else {
                val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 3f)
                drawArc(c, -45f, 90f, false, androidx.compose.ui.geometry.Offset(w * .45f, h * .3f), androidx.compose.ui.geometry.Size(w * .3f, h * .4f), style = stroke)
                if (level > 0.5f) drawArc(c, -50f, 100f, false, androidx.compose.ui.geometry.Offset(w * .45f, h * .15f), androidx.compose.ui.geometry.Size(w * .5f, h * .7f), style = stroke)
            }
        }
        androidx.compose.material3.Slider(
            value = if (muted) 0f else level,
            onValueChange = { VolumeControl.set(it); VolumeControl.show() },
            modifier = Modifier.width(300.dp).padding(horizontal = 12.dp),
        )
        androidx.compose.material3.Text("${((if (muted) 0f else level) * 100).toInt()}", color = Color.White, modifier = Modifier.width(34.dp))
    }
}

/**
 * The Settings screen: opened by a long press on the clock. It holds the choices the family is
 * likely to change (video, night video, brightness), so no adb or setup page is needed.
 */
@Composable
private fun HomeSettingsScreen(
    videoOn: Boolean,
    onVideoOn: (Boolean) -> Unit,
    apple: Boolean,
    amazon: Boolean,
    onApple: (Boolean) -> Unit,
    onAmazon: (Boolean) -> Unit,
    nightVideo: Boolean,
    onNightVideo: (Boolean) -> Unit,
    followLight: Boolean,
    onFollowLight: (Boolean) -> Unit,
    level: Float,
    onLevel: (Float) -> Unit,
    setup: String,
    onClose: () -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(Color(0xFF101418)).padding(horizontal = 28.dp, vertical = 12.dp)
            // Swallow taps, so they cannot reach a card of the page under this screen.
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", color = Color.White, fontSize = 20.sp, modifier = Modifier.weight(1f))
                Text(
                    "Done", color = Color(0xFF8AB4F8), fontSize = 16.sp,
                    modifier = Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                        .clickable(onClick = onClose).padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            SettingRow(
                "Aerial video background",
                "Large videos; turn it off on a metered connection.",
                videoOn, onVideoOn,
            )
            // One source must stay on, or there is no video at all.
            SettingRow("Apple videos", null, apple, onApple, enabled = !(apple && !amazon))
            SettingRow("Amazon videos", null, amazon, onAmazon, enabled = !(amazon && !apple))
            SettingRow(
                "Keep the video at night",
                "Off: a black screen with a dim red clock at night.",
                nightVideo, onNightVideo,
            )
            SettingRow(
                "Follow the room light",
                "Off: the screen keeps one brightness.",
                followLight, onFollowLight,
            )
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Brightness", color = Color.White, fontSize = 14.sp)
                    Text(
                        if (followLight) "Set by the room light now" else "${(level * 100).roundToInt()}%",
                        color = Color(0xFF8A97A5), fontSize = 11.sp,
                    )
                }
                Slider(
                    value = level,
                    onValueChange = onLevel,
                    valueRange = 0.05f..1f,
                    enabled = !followLight,
                    modifier = Modifier.width(320.dp).padding(end = 8.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Text(setup, color = Color(0xFF8A97A5), fontSize = 11.sp)
        }
    }
}

/** One line of the Settings screen: a title, an optional note and a switch. */
@Composable
private fun SettingRow(
    title: String,
    note: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 14.sp)
            if (note != null) Text(note, color = Color(0xFF8A97A5), fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
