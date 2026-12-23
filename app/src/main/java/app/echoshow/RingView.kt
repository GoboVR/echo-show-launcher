package app.echoshow

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class RingLiveStatus(
    val state: String = "idle",
    val error: String? = null,
    val twoWay: Boolean? = null,
    val muted: Boolean = false,
)

/**
 * Controls the Ring live-view page in the local WebView. The page uses the same Home Assistant
 * WebRTC offer flow as the Ring View dashboard card (camera/webrtc/offer on the Ring live camera).
 */
class RingVideoController {
    val status = MutableStateFlow(RingLiveStatus())
    internal var web: WebView? = null
    internal var pageReady = false
    internal var autoStart = true

    fun start() = js("window.EchoRing&&EchoRing.start()")
    fun stop() = js("window.EchoRing&&EchoRing.stop()")
    fun setTalk(on: Boolean) = js("window.EchoRing&&EchoRing.setTalk($on)")
    fun setMuted(on: Boolean) = js("window.EchoRing&&EchoRing.setMuted($on)")
    internal fun js(code: String) {
        runCatching { web?.evaluateJavascript(code, null) }
    }
    internal fun destroy() {
        js("window.EchoRing&&EchoRing.destroy()")
        runCatching { (web?.parent as? ViewGroup)?.removeView(web) }
        runCatching { web?.destroy() }
        web = null
        pageReady = false
        status.value = RingLiveStatus()
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun makeRingWeb(ctx: Context, controller: RingVideoController): WebView {
    val web = WebView(ctx)
    web.setBackgroundColor(android.graphics.Color.TRANSPARENT)
    web.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        mediaPlaybackRequiresUserGesture = false
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        allowFileAccess = false
        allowContentAccess = false
    }
    web.webChromeClient = object : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) {
            val granted = ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val wantsAudio = request.resources.any { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }
            if (wantsAudio && granted) request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
            else request.deny()
        }
    }
    web.webViewClient = object : WebViewClient() {
        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
            controller.pageReady = false
        }
        override fun onPageFinished(view: WebView?, url: String?) {
            controller.pageReady = true
            if (controller.autoStart) controller.start()
        }
    }
    web.addJavascriptInterface(object {
        @JavascriptInterface
        fun config(): String = HaClient.ringConfigJson()

        @JavascriptInterface
        fun status(json: String) {
            val s = runCatching { JSONObject(json) }.getOrNull() ?: return
            Handler(Looper.getMainLooper()).post {
                controller.status.value = RingLiveStatus(
                    state = s.optString("state", "idle"),
                    error = s.optString("error").takeIf { it.isNotBlank() && it != "null" },
                    twoWay = if (s.has("twoWay") && !s.isNull("twoWay")) s.optBoolean("twoWay") else null,
                    muted = s.optBoolean("muted", false),
                )
            }
        }
    }, "EchoRing")
    val html = ctx.assets.open("ringview.html").bufferedReader().use { it.readText() }
    web.loadDataWithBaseURL("http://127.0.0.1/", html, "text/html", "utf-8", null)
    return web
}

/** The live video layer. The WebView exists only while the page is active, so the Show frees its memory on leave. */
@Composable
fun RingVideo(active: Boolean, controller: RingVideoController, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var view by remember { mutableStateOf<WebView?>(null) }
    DisposableEffect(active) {
        var created: WebView? = null
        if (active) {
            val web = makeRingWeb(ctx, controller)
            created = web
            controller.web = web
            view = web
        }
        onDispose {
            if (created != null) {
                view = null
                controller.destroy()
            }
        }
    }
    view?.let { web ->
        AndroidView(factory = { web }, modifier = modifier)
    }
}

private fun formatActivity(raw: String): String = runCatching {
    val t = OffsetDateTime.parse(raw).atZoneSameInstant(ZoneId.systemDefault())
    val now = java.time.ZonedDateTime.now()
    if (t.toLocalDate() == now.toLocalDate()) t.format(DateTimeFormatter.ofPattern("h:mm a"))
    else t.format(DateTimeFormatter.ofPattern("MMM d, h:mm a"))
}.getOrDefault("")

/** Page: Ring View. Snapshot preview, live Ring view over Home Assistant WebRTC, hold-to-talk, mute and a new snapshot. */
@Composable
fun RingViewPanel(active: Boolean) {
    val ctx = LocalContext.current
    val cfg by ConfigStore.config.collectAsState()
    val controller = remember { RingVideoController() }
    val status by controller.status.collectAsState()
    val scope = rememberCoroutineScope()
    var liveOn by remember { mutableStateOf(true) }
    var talkPressed by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    var snap by remember { mutableStateOf<ImageBitmap?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var activityText by remember { mutableStateOf("") }

    val snapEntity = cfg.ringSnapshotEntity.ifBlank { cfg.ringLiveEntity }
    val hasLive = cfg.ringLiveEntity.isNotBlank()

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(active, cfg.ringTalk) {
        if (active && cfg.ringTalk && ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            runCatching { permLauncher.launch(android.Manifest.permission.RECORD_AUDIO) }
        }
    }

    // Snapshot preview and fallback image from the Ring snapshot camera (or the live camera's still).
    LaunchedEffect(active, snapEntity, refreshKey) {
        if (!active) return@LaunchedEffect
        while (true) {
            val bmp = withContext(Dispatchers.IO) {
                HaClient.cameraSnapshot(snapEntity)?.let { b ->
                    runCatching { BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() }.getOrNull()
                }
            }
            if (bmp != null) snap = bmp
            delay(15_000L)
        }
    }

    // Last activity time from the Ring last activity sensor.
    LaunchedEffect(active, cfg.ringLastActivityEntity) {
        if (!active) return@LaunchedEffect
        while (true) {
            val e = cfg.ringLastActivityEntity
            activityText = if (e.isBlank()) "" else {
                val raw = withContext(Dispatchers.IO) { HaClient.entityState(e)?.optString("state") ?: "" }
                formatActivity(raw)
            }
            delay(20_000L)
        }
    }

    // Start or stop the live stream with the page and the Live switch (stops the Ring session and saves battery).
    LaunchedEffect(active, liveOn, hasLive) {
        if (!active) return@LaunchedEffect
        controller.autoStart = liveOn && hasLive
        if (liveOn && hasLive) {
            if (controller.pageReady) controller.start()
        } else {
            controller.stop()
        }
    }
    LaunchedEffect(status.muted) { muted = status.muted }

    Box(Modifier.fillMaxSize().background(Color(0xFF0B0F13))) {
        snap?.let { Image(it, contentDescription = "Door camera", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        RingVideo(active = active, controller = controller, modifier = Modifier.fillMaxSize())

        // Small live badge on the video.
        val badge = when {
            !hasLive -> null
            !liveOn -> "Live off" to Color(0xFF6E7C8A)
            status.state == "live" -> "● Live" to Color(0xFF4CAF50)
            status.state == "error" -> (status.error ?: "Live failed") to Color(0xFFE57373)
            else -> "Connecting…" to Color(0xFFFFB74D)
        }
        if (badge != null) {
            Text(
                badge.first, color = Color.White, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopStart).padding(start = 14.dp, top = 12.dp)
                    .clip(RoundedCornerShape(12.dp)).background(badge.second.copy(alpha = 0.85f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }

        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(232.dp)
                .background(Color(0xCC101418)).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Text("Ring View", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            if (!hasLive) {
                Text("Set the Ring camera in the setup page (long-press the clock for the address and code).",
                    color = Color(0xFF8A97A5), fontSize = 12.sp)
            } else {
                val st = when {
                    !liveOn -> "Live view stopped"
                    status.state == "live" -> "Live view connected"
                    status.state == "error" -> status.error ?: "Live view failed"
                    else -> "Connecting to live view…"
                }
                Text(st, color = if (status.state == "error") Color(0xFFFF8A80) else Color(0xFF9AD7A0), fontSize = 12.sp, maxLines = 3)

                ControlButton(if (liveOn) "Stop live view" else "Start live view", Color(0xFF26323E), Modifier.fillMaxWidth()) {
                    liveOn = !liveOn
                }

                if (cfg.ringTalk) {
                    Box(
                        Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (talkPressed) Color(0xFF2F6FA8) else Color(0xFF26323E))
                            .pointerInput(status.state) {
                                detectTapGestures(
                                    onPress = {
                                        if (status.state == "live") {
                                            talkPressed = true
                                            controller.setTalk(true)
                                            tryAwaitRelease()
                                            talkPressed = false
                                            controller.setTalk(false)
                                        }
                                    },
                                    onTap = { },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (talkPressed) "Listening…" else "Hold to talk", color = Color.White, fontSize = 15.sp, textAlign = TextAlign.Center)
                    }
                    if (status.twoWay == false) {
                        Text("Two-way talk is off in Home Assistant Labs (Settings → System → Labs → Two-way audio).",
                            color = Color(0xFFFFB74D), fontSize = 10.sp, maxLines = 3)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                    ControlButton(if (muted) "Unmute" else "Mute", Color(0xFF26323E), Modifier.weight(1f)) {
                        val next = !muted
                        muted = next
                        controller.setMuted(next)
                    }
                    ControlButton("Snapshot", Color(0xFF26323E), Modifier.weight(1f)) {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                if (cfg.ringSnapshotButton.isNotBlank()) HaClient.pressButton(cfg.ringSnapshotButton)
                                else HaClient.updateEntity(snapEntity)
                            }
                            delay(1200L)
                            refreshKey++
                        }
                    }
                }

                if (activityText.isNotBlank()) {
                    Text("Last activity: $activityText", color = Color(0xFF8A97A5), fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun ControlButton(label: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(40.dp).clip(RoundedCornerShape(10.dp)).background(color).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}
