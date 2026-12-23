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
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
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

/** Last snapshot seen in this app process, so the Ring page shows an image at once without a network request. */
object RingSnapCache {
    @Volatile var image: ImageBitmap? = null
}

/**
 * Controls the Ring live-view page in the local WebView. The page uses the same Home Assistant
 * WebRTC offer flow as the Ring View dashboard card (camera/webrtc/offer on the Ring live camera).
 */
class RingVideoController {
    val status = MutableStateFlow(RingLiveStatus())
    internal var web: WebView? = null
    internal var pageReady = false
    internal var autoStart = true

    fun start() = js("window.RingPlayer&&RingPlayer.start()")
    fun stop() = js("window.RingPlayer&&RingPlayer.stop()")
    fun setTalk(on: Boolean) = js("window.RingPlayer&&RingPlayer.setTalk($on)")
    fun setMuted(on: Boolean) = js("window.RingPlayer&&RingPlayer.setMuted($on)")
    internal fun js(code: String) {
        runCatching { web?.evaluateJavascript(code, null) }
    }
    internal fun destroy() {
        js("window.RingPlayer&&RingPlayer.destroy()")
        runCatching { (web?.parent as? ViewGroup)?.removeView(web) }
        runCatching { web?.destroy() }
        web = null
        pageReady = false
        status.value = RingLiveStatus()
    }
}

private fun decodeSnap(bytes: ByteArray?): ImageBitmap? =
    bytes?.let { b -> runCatching { BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() }.getOrNull() }

@SuppressLint("SetJavaScriptEnabled")
private fun makeRingWeb(ctx: Context, controller: RingVideoController): WebView {
    val web = WebView(ctx)
    web.setBackgroundColor(android.graphics.Color.TRANSPARENT)
    web.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = false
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
        override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
            android.util.Log.i("RingView", "${m.message()} (${m.sourceId()}:${m.lineNumber()})")
            return false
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
        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
            android.util.Log.w("RingView", "page error: ${error?.description}")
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
    }, "EchoRingNative")
    val html = ctx.assets.open("ringview.html").bufferedReader().use { it.readText() }
    web.loadDataWithBaseURL("http://127.0.0.1/", html, "text/html", "utf-8", null)
    return web
}

/** The live video layer. The WebView exists only while connected, so opening the page stays light. */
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

/**
 * Page: Ring View. It stays light until "Connect to ring" is pressed: no WebView, no WebRTC offer,
 * no stream and no polling. It shows the last snapshot if it has one; "Snapshot" loads a new one.
 * When connectSignal changes from jarvis / Home Assistant, it connects live by itself.
 */
@Composable
fun RingViewPanel(active: Boolean, connectSignal: Int = 0, onConnectHandled: () -> Unit = {}) {
    val ctx = LocalContext.current
    val cfg by ConfigStore.config.collectAsState()
    val controller = remember { RingVideoController() }
    val status by controller.status.collectAsState()
    val scope = rememberCoroutineScope()
    var connected by remember { mutableStateOf(false) }
    var talkPressed by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    var snap by remember { mutableStateOf(RingSnapCache.image) }
    var activityText by remember { mutableStateOf("") }

    val snapEntity = cfg.ringSnapshotEntity.ifBlank { cfg.ringLiveEntity }
    val hasLive = cfg.ringLiveEntity.isNotBlank()

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun askMic() {
        if (cfg.ringTalk && ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            runCatching { permLauncher.launch(android.Manifest.permission.RECORD_AUDIO) }
        }
    }

    // Opened from jarvis / Home Assistant: connect live (same as tapping Connect to ring).
    LaunchedEffect(active, connectSignal) {
        if (active && connectSignal > 0 && hasLive) {
            askMic()
            controller.autoStart = true
            connected = true
            onConnectHandled()
        }
    }

    // Update the fallback snapshot only while connected, and stop when live video is connected.
    LaunchedEffect(active, connected, status.state, snapEntity) {
        if (!active || !connected || status.state == "live" || snapEntity.isBlank()) return@LaunchedEffect
        while (true) {
            val bmp = withContext(Dispatchers.IO) {
                decodeSnap(HaClient.cameraSnapshot(snapEntity))
            }
            if (bmp != null) {
                snap = bmp
                RingSnapCache.image = bmp
            }
            delay(5_000L)
        }
    }

    // Last activity time: only while connected (the page stays light before that).
    LaunchedEffect(active, connected, cfg.ringLastActivityEntity) {
        if (!active || !connected || cfg.ringLastActivityEntity.isBlank()) return@LaunchedEffect
        while (true) {
            val raw = withContext(Dispatchers.IO) { HaClient.entityState(cfg.ringLastActivityEntity)?.optString("state") ?: "" }
            activityText = formatActivity(raw)
            delay(15_000L)
        }
    }
    LaunchedEffect(status.muted) { muted = status.muted }
    LaunchedEffect(active) { if (!active) { connected = false; talkPressed = false } }

    fun disconnect() {
        connected = false
        talkPressed = false
        controller.stop()
    }

    fun loadSnapshot() {
        if (snapEntity.isBlank()) return
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                if (cfg.ringSnapshotButton.isNotBlank()) HaClient.pressButton(cfg.ringSnapshotButton)
                else HaClient.updateEntity(snapEntity)
                delay(1200L)
                decodeSnap(HaClient.cameraSnapshot(snapEntity))
            }
            if (bmp != null) {
                snap = bmp
                RingSnapCache.image = bmp
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0B0F13))) {
        snap?.let { Image(it, contentDescription = "Door camera", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        RingVideo(active = active && connected && hasLive, controller = controller, modifier = Modifier.fillMaxSize())

        // Small live badge on the video, only while connected.
        if (connected && hasLive) {
            val badge = when (status.state) {
                "live" -> "● Live" to Color(0xFF4CAF50)
                "error" -> (status.error ?: "Live failed") to Color(0xFFE57373)
                "idle" -> "Connecting…" to Color(0xFFFFB74D)
                else -> "Connecting…" to Color(0xFFFFB74D)
            }
            Text(
                badge.first, color = Color.White, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopStart).padding(start = 14.dp, top = 12.dp)
                    .clip(RoundedCornerShape(12.dp)).background(badge.second.copy(alpha = 0.85f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }

        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(236.dp)
                .background(Color(0xCC101418)).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Ring View", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            if (!hasLive) {
                Text("Set the Ring camera in the setup page (long-press the clock for the address and code).",
                    color = Color(0xFF8A97A5), fontSize = 12.sp)
                ControlButton("Snapshot", Color(0xFF26323E), Modifier.fillMaxWidth()) { loadSnapshot() }
            } else if (!connected) {
                Text("Live view is off. Nothing is streaming until you connect.",
                    color = Color(0xFF8A97A5), fontSize = 12.sp)
                ControlButton("Connect to ring", Color(0xFF2F6FA8), Modifier.fillMaxWidth().height(52.dp)) {
                    askMic()
                    controller.autoStart = true
                    connected = true
                }
                ControlButton("Snapshot", Color(0xFF26323E), Modifier.fillMaxWidth()) { loadSnapshot() }
                if (activityText.isNotBlank()) {
                    Text("Last activity: $activityText", color = Color(0xFF8A97A5), fontSize = 12.sp)
                } else {
                    Text("The page uses no video, stream or polling before you connect.",
                        color = Color(0xFF6E7C8A), fontSize = 11.sp)
                }
            } else {
                val st = when (status.state) {
                    "live" -> "Live view connected"
                    "error" -> status.error ?: "Live view failed"
                    "idle" -> "Starting live view…"
                    else -> "Connecting to live view…"
                }
                Text(st, color = if (status.state == "error") Color(0xFFFF8A80) else Color(0xFF9AD7A0), fontSize = 12.sp, maxLines = 3)

                if (status.state == "error") {
                    ControlButton("Retry", Color(0xFF26323E), Modifier.fillMaxWidth()) { controller.start() }
                }

                if (cfg.ringTalk) {
                    Box(
                        Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(10.dp))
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
                    ControlButton("Snapshot", Color(0xFF26323E), Modifier.weight(1f)) { loadSnapshot() }
                }

                ControlButton("Disconnect", Color(0xFF5A3A3A), Modifier.fillMaxWidth()) { disconnect() }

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
