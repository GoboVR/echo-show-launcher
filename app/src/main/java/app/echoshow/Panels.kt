package app.echoshow

import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import app.echoshow.sendspin.SendspinPlayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Page 0: just the clock (long-press opens the home settings); the aerial video is a persistent layer under the pager (see MainActivity). */
@Composable
fun HomePanel(color: Color, onLongPress: () -> Unit = {}) {
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures(onLongPress = { onLongPress() })
        },
    ) {
        ClockFace(color, Modifier.align(Alignment.Center))
        SystemButtons(color, Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 8.dp))
        QuickActions(Modifier.align(Alignment.TopStart).padding(top = 8.dp, start = 8.dp), color)
        TimerChips(Modifier.align(Alignment.BottomCenter).padding(bottom = 30.dp), color)
        NowPlayingCard(Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 16.dp))
        PresenceChip(Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 44.dp))
    }
}

/** Small line on the clock screen while phone presence is on: state, raw and smoothed RSSI, thresholds. */
@Composable
fun PresenceChip(modifier: Modifier = Modifier) {
    val cfg by ConfigStore.config.collectAsState()
    val i by Presence.info.collectAsState()
    if (!cfg.presenceEnabled) return
    val room = i.room.ifBlank { cfg.presenceRoom }.ifBlank { "room" }
    val enter = i.enterThreshold
    val leave = i.leaveThreshold
    val raw = i.rawRssi
    val sm = i.smoothedRssi
    val color = when {
        !i.hasPermission || !i.bluetoothOn || (i.error.isNotBlank() && !i.scanning) -> Color(0xFFE57373)
        i.present -> Color(0xFF81C784)
        else -> Color(0xFFB8C2CC)
    }
    val text = when {
        !i.hasPermission -> "Phone presence: needs location permission"
        !i.bluetoothOn -> "Phone presence: Bluetooth is off"
        i.error.isNotBlank() && !i.scanning -> "Phone presence: ${i.error}"
        i.present -> "● $room phone: in room · avg $sm / raw $raw dBm (enter $enter, leave $leave)"
        sm != null && raw != null && sm >= enter && i.samples > 0 -> "● $room phone: in range, waiting… · avg $sm / raw $raw dBm (enter $enter)"
        raw != null -> "○ $room phone: not in room · avg ${sm ?: "-"} / raw $raw dBm (enter $enter, leave $leave)"
        else -> "○ $room phone: not in room · no beacon yet (enter $enter, leave $leave)"
    }
    Row(
        modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .background(Color(0xCC000000)).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = color, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Shown on the clock screen while a Sendspin server (e.g. Music Assistant) plays to this Echo. */
@Composable
fun NowPlayingCard(modifier: Modifier = Modifier) {
    val player = SendspinPlayer.instance.collectAsState().value ?: return
    val now by player.nowPlaying.collectAsState()
    val n = now ?: return
    val art by produceState<ImageBitmap?>(null, n.artwork) {
        value = n.artwork?.let { b -> withContext(Dispatchers.Default) {
            runCatching { android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() }.getOrNull()
        } }
    }
    Row(
        modifier.background(Color(0xCC000000), androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        art?.let { Image(it, null, Modifier.size(72.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))) }
        Column(Modifier.padding(horizontal = 12.dp).widthIn(max = 230.dp)) {
            Text(n.title ?: "Playing", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            n.artist?.let { Text(it, color = Color(0xFFB8C2CC), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                fun has(c: String) = c in n.commands
                if (has("previous")) TransportButton("previous") { player.command("previous") }
                if (n.playing) { val stop = if (has("stop")) "stop" else "pause"; if (has(stop)) TransportButton("stop") { player.command(stop) } }
                else if (has("play")) TransportButton("play") { player.command("play") }
                if (has("next")) TransportButton("next") { player.command("next") }
            }
        }
    }
}

/** Big clock. It drifts a few pixels every minute so a static image never burns into the panel. */
@Composable
fun ClockFace(color: Color, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(60_000L - now % 60_000L + 50L)
        }
    }
    val is24 = remember { DateFormat.is24HourFormat(ctx) }
    val time = DateFormat.format(if (is24) "HH:mm" else "h:mm", now).toString()
    val date = DateFormat.format("EEEE, MMMM d", now).toString()
    val minute = (now / 60_000L).toInt()
    val dx = ((minute * 7) % 41 - 20).dp
    val dy = ((minute * 11) % 25 - 12).dp
    val shadow = Shadow(Color.Black.copy(alpha = 0.6f), Offset(0f, 2f), 12f)
    Column(modifier.offset(dx, dy), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(time, color = color, fontSize = 132.sp, fontWeight = FontWeight.Light, style = TextStyle(shadow = shadow))
        Text(date, color = color.copy(alpha = 0.85f), fontSize = 26.sp, style = TextStyle(shadow = shadow))
    }
}

@Composable
fun PlaceholderPanel(title: String, note: String) {
    Box(Modifier.fillMaxSize().background(Color(0xFF101418)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Light)
            Text(note, color = Color(0xFF8A97A5), fontSize = 16.sp, textAlign = TextAlign.Center)
        }
    }
}

private data class AppEntry(val label: String, val pkg: String, val icon: ImageBitmap)

/** Last app list, so the Apps page is instant when you come back to it (it refreshes in the background). */
private var lastApps: List<AppEntry>? = null

/** Page 3: every launchable app on the Show (games, browser, ...) except this one. Tap to open. */
@Composable
fun AppsPanel(refreshKey: Int) {
    val ctx = LocalContext.current
    val hidden by ConfigStore.config.collectAsState()
    val loaded by produceState<List<AppEntry>?>(lastApps, refreshKey, hidden.hiddenApps) {
        value = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(query, 0)
                .filter { it.activityInfo.packageName != ctx.packageName && it.activityInfo.packageName !in hidden.hiddenApps }
                .map { AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.loadIcon(pm).toBitmap(96, 96).asImageBitmap()) }
                .sortedBy { it.label.lowercase() }
        }.also { lastApps = it }
    }
    Box(Modifier.fillMaxSize().background(Color(0xFF101418))) {
        val apps = loaded ?: emptyList()
        if (loaded != null && apps.isEmpty()) {
            Text("No other apps installed yet", color = Color(0xFF8A97A5), modifier = Modifier.align(Alignment.Center))
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(104.dp),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 40.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(apps, key = { it.pkg }) { app ->
                Column(
                    Modifier
                        .padding(6.dp)
                        // This page is built while a page beside it is on screen. A card that can
                        // take focus can be clicked by a stray Enter key from the page on screen.
                        .focusProperties { canFocus = false }
                        .clickable {
                            ctx.packageManager.getLaunchIntentForPackage(app.pkg)?.let {
                                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                ctx.startActivity(it)
                            }
                        }
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Image(app.icon, contentDescription = app.label, modifier = Modifier.size(56.dp))
                    Text(app.label, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/**
 * Page 4: the built-in browser. The WebView is created on the first visit. Pressing X asks whether to keep the
 * tab (stays in RAM, instant to come back to) or discard it (frees the RAM, next visit starts fresh).
 */
@Composable
fun BrowserPanel(active: Boolean, onClose: () -> Unit, registerBack: ((() -> Boolean)?) -> Unit) {
    val ctx = LocalContext.current
    var browser by remember { androidx.compose.runtime.mutableStateOf<BrowserView?>(null) }
    var asking by remember { androidx.compose.runtime.mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(active) {
        if (active) {
            val b = browser ?: BrowserView(ctx) { asking = true }.also { browser = it }
            b.ensureStarted(); b.resume(); registerBack { b.goBackIfPossible() }
        } else {
            browser?.pause(); registerBack(null)
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { browser?.destroy(); browser = null } }

    browser?.let { b -> androidx.compose.ui.viewinterop.AndroidView(factory = { b }, modifier = Modifier.fillMaxSize()) }

    if (asking) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Keep tab or discard?") },
            text = { Text("Keeping the tab uses more RAM (about 90 MB) but it opens instantly next time. Discarding frees the memory.") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { asking = false; onClose() }) { Text("Keep") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = {
                    asking = false
                    browser?.destroy(); browser = null
                    onClose()
                }) { Text("Discard") }
            },
        )
    }
}

/** A round playback button with a drawn icon (previous, play, stop, next). */
@Composable
fun TransportButton(kind: String, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color(0x33FFFFFF)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(22.dp)) {
            val w = size.width; val h = size.height; val c = Color.White
            fun tri(x1: Float, x2: Float) = androidx.compose.ui.graphics.Path().apply { moveTo(w * x1, h * .15f); lineTo(w * x2, h * .5f); lineTo(w * x1, h * .85f); close() }
            when (kind) {
                "play" -> drawPath(tri(.22f, .88f), c)
                "stop" -> drawRoundRect(c, androidx.compose.ui.geometry.Offset(w * .15f, h * .15f), androidx.compose.ui.geometry.Size(w * .7f, h * .7f), androidx.compose.ui.geometry.CornerRadius(w * .1f))
                "next" -> { drawPath(tri(.1f, .7f), c); drawRect(c, androidx.compose.ui.geometry.Offset(w * .76f, h * .15f), androidx.compose.ui.geometry.Size(w * .14f, h * .7f)) }
                "previous" -> {
                    drawRect(c, androidx.compose.ui.geometry.Offset(w * .1f, h * .15f), androidx.compose.ui.geometry.Size(w * .14f, h * .7f))
                    drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(w * .9f, h * .15f); lineTo(w * .3f, h * .5f); lineTo(w * .9f, h * .85f); close() }, c)
                }
            }
        }
    }
}
