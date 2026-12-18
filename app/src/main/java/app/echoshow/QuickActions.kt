package app.echoshow

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Small buttons on the clock screen: Ask (listen now), Type, Recent and Stop (silence a ringing timer/alarm). */
@Composable
fun QuickActions(modifier: Modifier = Modifier, color: Color = Color.White) {
    val ctx = LocalContext.current
    var showType by remember { mutableStateOf(false) }
    var showRecent by remember { mutableStateOf(false) }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        QuickAction("Ask", QIcon.MIC, color) { app.echoshow.assist.VoiceSatellite.instance.value?.trigger() }
        QuickAction("Type", QIcon.KEYBOARD, color) { showType = true }
        QuickAction("Recent", QIcon.RECENT, color) { showRecent = true }
        QuickAction("Stop", QIcon.STOP, color) { RingService.send(ctx, RingService.ACTION_STOP) }
    }
    if (showType) TypeCommandDialog(onClose = { showType = false })
    if (showRecent) RecentDialog(onClose = { showRecent = false })
}

private enum class QIcon { MIC, KEYBOARD, RECENT, STOP }

@Composable
private fun QuickAction(label: String, icon: QIcon, color: Color, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.45f)).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        QuickActionIcon(icon, color.copy(alpha = 0.9f))
        Text(label, color = color.copy(alpha = 0.9f), fontSize = 14.sp)
    }
}

/** Drawn vector icons, so they follow the clock colour and do not look like emoji. */
@Composable
private fun QuickActionIcon(kind: QIcon, color: Color, size: Dp = 15.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.09f
        when (kind) {
            QIcon.MIC -> {
                drawRoundRect(color, Offset(w * 0.35f, h * 0.04f), Size(w * 0.30f, h * 0.50f), CornerRadius(w * 0.15f))
                drawArc(color, 0f, 180f, false, Offset(w * 0.18f, h * 0.20f), Size(w * 0.64f, h * 0.52f), style = Stroke(sw, cap = StrokeCap.Round))
                drawLine(color, Offset(w * 0.5f, h * 0.72f), Offset(w * 0.5f, h * 0.93f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.30f, h * 0.93f), Offset(w * 0.70f, h * 0.93f), sw, StrokeCap.Round)
            }
            QIcon.KEYBOARD -> {
                drawRoundRect(color, Offset(w * 0.05f, h * 0.20f), Size(w * 0.90f, h * 0.60f), CornerRadius(w * 0.12f), style = Stroke(sw))
                for (i in 0..3) drawCircle(color, sw * 0.75f, Offset(w * (0.22f + 0.185f * i), h * 0.42f))
                drawLine(color, Offset(w * 0.28f, h * 0.65f), Offset(w * 0.72f, h * 0.65f), sw, StrokeCap.Round)
            }
            QIcon.RECENT -> {
                drawArc(color, -60f, 300f, false, Offset(w * 0.10f, h * 0.10f), Size(w * 0.80f, h * 0.80f), style = Stroke(sw, cap = StrokeCap.Round))
                drawLine(color, Offset(w * 0.5f, h * 0.28f), Offset(w * 0.5f, h * 0.52f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.5f, h * 0.52f), Offset(w * 0.68f, h * 0.62f), sw, StrokeCap.Round)
            }
            QIcon.STOP -> drawRoundRect(color, Offset(w * 0.18f, h * 0.18f), Size(w * 0.64f, h * 0.64f), CornerRadius(w * 0.10f))
        }
    }
}

/** A small on-screen keyboard, so a command can be typed when the room is too loud for voice. */
@Composable
private fun TypeCommandDialog(onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun send() {
        val q = text.trim()
        if (q.isEmpty() || busy) return
        busy = true; error = null; answer = null
        scope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { HaClient.converse(q) } }
            busy = false
            res.onSuccess { a -> answer = a.ifBlank { "(no answer)" }; HistoryStore.add(q, a); text = "" }
                .onFailure { e -> error = e.message ?: "Could not reach Home Assistant" }
        }
    }

    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth(0.96f).clip(RoundedCornerShape(18.dp)).background(Color(0xF21A2027))
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Type a command", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                if (busy) Text("Thinking…", color = Color(0xFF8AB4F8), fontSize = 13.sp)
            }
            Box(
                Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF0E1318)).padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(text.ifEmpty { "Tap the keys below" }, color = if (text.isEmpty()) Color(0xFF6E7C8A) else Color.White, fontSize = 18.sp, maxLines = 1)
            }
            val shown = error ?: answer
            if (shown != null) {
                Text(shown, color = if (error != null) Color(0xFFFF8A80) else Color(0xFF9AD7A0), fontSize = 13.sp, maxLines = 4)
            }
            KeyRow(listOf("Q","W","E","R","T","Y","U","I","O","P")) { text += it }
            KeyRow(listOf("A","S","D","F","G","H","J","K","L")) { text += it }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                Key("⌫", Modifier.weight(2f)) { text = text.dropLast(1) }
                KeyRow(listOf("Z","X","C","V","B","N","M"), Modifier.weight(7f)) { text += it }
                Key("Clear", Modifier.weight(1.6f)) { text = ""; answer = null; error = null }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                Key("Space", Modifier.weight(5f)) { text += " " }
                Key("Send", Modifier.weight(2.5f), accent = true) { send() }
                Key("Close", Modifier.weight(2f)) { onClose() }
            }
        }
    }
}

@Composable
private fun KeyRow(keys: List<String>, modifier: Modifier = Modifier, onKey: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = modifier.fillMaxWidth()) {
        keys.forEach { k -> Key(k, Modifier.weight(1f)) { onKey(k) } }
    }
}

@Composable
private fun Key(label: String, modifier: Modifier = Modifier, accent: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier.height(36.dp).clip(RoundedCornerShape(7.dp))
            .background(if (accent) Color(0xFF2F6FA8) else Color(0xFF2A3440))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = if (label.length <= 1) 16.sp else 13.sp)
    }
}

/** The last few questions and answers; tap "Ask again" to repeat one. */
@Composable
private fun RecentDialog(onClose: () -> Unit) {
    var items by remember { mutableStateOf(HistoryStore.list()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun reask(q: String) {
        if (busy) return
        busy = true; status = null
        scope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { HaClient.converse(q) } }
            busy = false
            res.onSuccess { a -> status = a.ifBlank { "(no answer)" }; HistoryStore.add(q, a); items = HistoryStore.list() }
                .onFailure { e -> status = e.message ?: "Could not reach Home Assistant" }
        }
    }

    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth(0.92f).clip(RoundedCornerShape(18.dp)).background(Color(0xF21A2027))
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Recent questions", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Box(Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFF2A3440)).clickable(onClick = onClose).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text("Close", color = Color.White, fontSize = 14.sp)
                }
            }
            if (items.isEmpty()) Text("Nothing yet. Ask Jarvis something first.", color = Color(0xFF8A97A5), fontSize = 14.sp)
            items.forEach { h ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(h.q, color = Color.White, fontSize = 15.sp, maxLines = 1)
                        Text(h.a, color = Color(0xFF8A97A5), fontSize = 12.sp, maxLines = 2)
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFF2F6FA8)).clickable(enabled = !busy) { reask(h.q) }.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text("Ask again", color = Color.White, fontSize = 13.sp)
                    }
                }
            }
            if (busy) Text("Thinking…", color = Color(0xFF8AB4F8), fontSize = 13.sp)
            status?.let { Text(it, color = Color(0xFF9AD7A0), fontSize = 14.sp, maxLines = 3) }
        }
    }
}
