package app.echoshow

import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
fun HomePanel(ambient: Ambient, onLongPress: () -> Unit = {}) {
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures(onLongPress = { onLongPress() })
        },
    ) {
        ClockFace(ambient.clockColor, Modifier.align(Alignment.Center))
        TimerChips(Modifier.align(Alignment.BottomCenter).padding(bottom = 30.dp), ambient.clockColor)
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

/** Page 3: every launchable app on the Show (games, browser, ...) except this one. Tap to open. */
@Composable
fun AppsPanel(refreshKey: Int) {
    val ctx = LocalContext.current
    val hidden by ConfigStore.config.collectAsState()
    val loaded by produceState<List<AppEntry>?>(null, refreshKey, hidden.hiddenApps) {
        value = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(query, 0)
                .filter { it.activityInfo.packageName != ctx.packageName && it.activityInfo.packageName !in hidden.hiddenApps }
                .map { AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.loadIcon(pm).toBitmap(96, 96).asImageBitmap()) }
                .sortedBy { it.label.lowercase() }
        }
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
