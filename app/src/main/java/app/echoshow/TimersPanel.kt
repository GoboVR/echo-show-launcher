package app.echoshow

import android.media.Ringtone
import android.media.RingtoneManager
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val DIM = Color(0xFF8A97A5)
private val CARD = Color(0xFF1B2128)
private val FIELD = Color(0xFF20272F)

fun fmtRemaining(ms: Long): String {
    val s = (ms / 1000 + if (ms % 1000 > 0) 1 else 0).coerceAtLeast(0)
    val h = s / 3600; val m = s % 3600 / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** Ticks once a second while [active]; used for countdown text. */
@Composable
fun rememberNow(active: Boolean): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(active) { while (active) { now = System.currentTimeMillis(); delay(1000L - now % 1000L + 20L) } }
    return now
}

/**
 * Small chips of running timers + next alarm, shown on the clock screen.
 * The chips wrap onto more rows and are centered, so they never run off the side of the screen;
 * each chip keeps one line, and a long label is cut with "…" instead of pushing the next chip out.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TimerChips(modifier: Modifier = Modifier, color: Color = Color.White) {
    val timers by Timekeeper.timers.collectAsState()
    val alarms by Timekeeper.alarms.collectAsState()
    val now = rememberNow(timers.isNotEmpty())
    val ctx = LocalContext.current
    val nextAlarm = remember(alarms, now / 60_000) { Timekeeper.nextAlarmAt() }
    if (timers.isEmpty() && nextAlarm == null) return
    val sorted = timers.sortedBy { it.endAt }
    FlowRow(
        modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        sorted.take(3).forEach { t ->
            Text(
                "⏱ " + (if (t.label.isNotBlank()) t.label + "  " else "") + fmtRemaining(t.endAt - now),
                color = color, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 300.dp).background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
        if (sorted.size > 3) {
            Text(
                "+${sorted.size - 3} more",
                color = color, fontSize = 18.sp, maxLines = 1,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
        if (nextAlarm != null) {
            Text(
                "⏰ " + DateFormat.format(if (DateFormat.is24HourFormat(ctx)) "EEE HH:mm" else "EEE h:mm a", nextAlarm),
                color = color.copy(alpha = 0.8f), fontSize = 16.sp, maxLines = 1,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
fun TimersPanel() {
    val ctx = LocalContext.current
    val timers by Timekeeper.timers.collectAsState()
    val alarms by Timekeeper.alarms.collectAsState()
    val now = rememberNow(timers.isNotEmpty())
    var customDialog by remember { mutableStateOf(false) }
    var alarmDialog by remember { mutableStateOf(false) }
    val is24 = remember { DateFormat.is24HourFormat(ctx) }
    // Reading the ringtone list from the system can take over a second, so never do it while
    // composing the page: the page is prebuilt during a swipe to its neighbour.
    var sounds by remember { mutableStateOf<List<AlarmSound>>(emptyList()) }
    LaunchedEffect(Unit) { sounds = withContext(Dispatchers.IO) { AlarmSounds.list(ctx) } }

    Row(Modifier.fillMaxSize().background(Color(0xFF101418)).padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 22.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Timers", color = Color.White, fontSize = 26.sp)
            // Two short rows: six chips in one row do not fit the column and the last one was cut off.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1 to "1 min", 5 to "5 min", 10 to "10 min").forEach { (m, l) ->
                    QuickChip(l, Modifier.weight(1f)) { Timekeeper.addTimer(m * 60, "") }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(15 to "15 min", 30 to "30 min").forEach { (m, l) ->
                    QuickChip(l, Modifier.weight(1f)) { Timekeeper.addTimer(m * 60, "") }
                }
                QuickChip("Custom", Modifier.weight(1f), bold = true) { customDialog = true }
            }
            // Above the timer list: the small time at the bottom-left of every page is drawn over the page.
            StopwatchCard()
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (timers.isEmpty()) item { Text("No timers running", color = DIM) }
                items(timers.sortedBy { it.endAt }, key = { it.id }) { t ->
                    Row(Modifier.fillMaxWidth().background(CARD, RoundedCornerShape(12.dp)).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(fmtRemaining(t.endAt - now), color = Color.White, fontSize = 30.sp)
                            if (t.label.isNotBlank()) Text(t.label, color = DIM, fontSize = 14.sp)
                        }
                        TextButton(onClick = { Timekeeper.cancelTimer(t.id) }) { Text("Cancel") }
                    }
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Alarms", color = Color.White, fontSize = 26.sp, modifier = Modifier.weight(1f))
                Button(onClick = { alarmDialog = true }) { Text("+ Add") }
            }
            if (alarms.isEmpty()) Text("No alarms", color = DIM)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(alarms.sortedBy { it.hour * 60 + it.minute }, key = { it.id }) { a ->
                    Row(Modifier.fillMaxWidth().background(CARD, RoundedCornerShape(12.dp)).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            val t = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, a.hour); set(java.util.Calendar.MINUTE, a.minute) }.timeInMillis
                            Text(DateFormat.format(if (is24) "HH:mm" else "h:mm a", t).toString(), color = if (a.enabled) Color.White else DIM, fontSize = 30.sp)
                            val soundName = sounds.firstOrNull { it.uri == a.sound }?.name
                            val sub = listOfNotNull(daysText(a.days), a.label.takeIf { it.isNotBlank() }, soundName).joinToString(" · ")
                            Text(sub, color = DIM, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Switch(checked = a.enabled, onCheckedChange = { Timekeeper.setAlarmEnabled(a.id, it) })
                        TextButton(onClick = { Timekeeper.deleteAlarm(a.id) }) { Text("✕") }
                    }
                }
            }
        }
    }

    if (customDialog) {
        var minutes by remember { mutableStateOf("") }
        var label by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { customDialog = false },
            title = { Text("Custom timer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit).take(4) }, label = { Text("Minutes") }, singleLine = true)
                    OutlinedTextField(label, { label = it.take(24) }, label = { Text("Label (optional)") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = { minutes.toIntOrNull()?.takeIf { it > 0 }?.let { Timekeeper.addTimer(it * 60, label); customDialog = false } }) { Text("Start") }
            },
            dismissButton = { TextButton(onClick = { customDialog = false }) { Text("Cancel") } },
        )
    }
    if (alarmDialog) {
        AlarmEditor(
            sounds = sounds,
            is24 = is24,
            onDismiss = { alarmDialog = false },
            onSave = { h, m, d, label, sound -> Timekeeper.addAlarm(h, m, d, label, sound); alarmDialog = false },
        )
    }
}

/**
 * The alarm card. It is its own dialog, not an AlertDialog: the time input, the day chips, the sound list and
 * the label do not fit the 480 dp tall screen inside an AlertDialog, which cut the bottom off and squashed the rest.
 * Here everything is laid out to fit: [-] 07 [+] : [-] 00 [+], one row of days, one row of sounds, a label, buttons.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlarmEditor(sounds: List<AlarmSound>, is24: Boolean, onDismiss: () -> Unit, onSave: (Int, Int, Int, String, String?) -> Unit) {
    val ctx = LocalContext.current
    var hour by remember { mutableIntStateOf(7) }
    var minute by remember { mutableIntStateOf(0) }
    var days by remember { mutableIntStateOf(0) }
    var label by remember { mutableStateOf("") }
    var sound by remember { mutableStateOf(sounds.firstOrNull()?.uri) }
    var preview by remember { mutableStateOf<Ringtone?>(null) }
    DisposableEffect(Unit) { onDispose { runCatching { preview?.stop() } } }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(color = Color(0xFF161C22), shape = RoundedCornerShape(20.dp), modifier = Modifier.width(720.dp)) {
            Column(
                Modifier.padding(horizontal = 22.dp, vertical = 14.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("New alarm", color = Color.White, fontSize = 22.sp)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberStepper(
                        if (is24) "%02d".format(hour) else "%d".format(if (hour % 12 == 0) 12 else hour % 12),
                        up = { hour = (hour + 1) % 24 }, down = { hour = (hour + 23) % 24 },
                    )
                    Text(":", color = Color.White, fontSize = 30.sp)
                    NumberStepper(
                        "%02d".format(minute),
                        up = { minute = (minute + 1) % 60 }, down = { minute = (minute + 59) % 60 },
                    )
                    if (!is24) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(start = 4.dp)) {
                            listOf(false, true).forEach { pm ->
                                val on = (hour >= 12) == pm
                                Box(
                                    Modifier.clip(RoundedCornerShape(10.dp))
                                        .background(if (on) Color(0xFF3D6EA8) else FIELD)
                                        .clickable {
                                            val h12 = hour % 12
                                            hour = if (pm) h12 + 12 else h12
                                        }
                                        .padding(horizontal = 14.dp, vertical = 5.dp),
                                ) { Text(if (pm) "PM" else "AM", color = Color.White, fontSize = 14.sp) }
                            }
                        }
                    }
                }
                // Days on their own row: beside the time the last two chips were cut off.
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Repeat", color = DIM, fontSize = 14.sp, modifier = Modifier.width(60.dp))
                    listOf("M", "T", "W", "T", "F", "S", "S").forEachIndexed { i, l ->
                        FilterChip(
                            selected = days and (1 shl i) != 0,
                            onClick = { days = days xor (1 shl i) },
                            label = { Text(l, fontSize = 14.sp) },
                        )
                    }
                    Text(daysText(days), color = DIM, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Sound", color = DIM, fontSize = 14.sp, modifier = Modifier.width(60.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        items(sounds) { s ->
                            FilterChip(
                                selected = sound == s.uri,
                                onClick = {
                                    sound = s.uri
                                    runCatching { preview?.stop() }
                                    preview = runCatching { RingtoneManager.getRingtone(ctx, android.net.Uri.parse(s.uri))?.also { it.play() } }.getOrNull()
                                },
                                label = { Text(s.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        label, { label = it.take(24) }, label = { Text("Label (optional)") }, singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Button(onClick = { onSave(hour, minute, days, label, sound) }) { Text("Save") }
                }
            }
        }
    }
}

/** [-] 07 [+] : a number with two tap targets, so the whole row fits one screen line. */
@Composable
private fun NumberStepper(value: String, up: () -> Unit, down: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StepButton("−", down)
        Text(value, color = Color.White, fontSize = 34.sp, textAlign = TextAlign.Center, modifier = Modifier.width(52.dp))
        StepButton("+", up)
    }
}

@Composable
private fun StepButton(symbol: String, onClick: () -> Unit) {
    Box(
        Modifier.height(40.dp).width(44.dp).clip(RoundedCornerShape(12.dp)).background(FIELD).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(symbol, color = Color.White, fontSize = 20.sp) }
}

/** Small tap chip used for the quick timer lengths. */
@Composable
private fun QuickChip(text: String, modifier: Modifier = Modifier, bold: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(50)).background(FIELD).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color.White, fontSize = 14.sp, fontWeight = if (bold) androidx.compose.ui.text.font.FontWeight.Bold else null, maxLines = 1)
    }
}

/** Stopwatch: big time on the left, Start/Stop, Lap and Reset on the right. Runs even when this page is left. */
@Composable
private fun StopwatchCard(modifier: Modifier = Modifier) {
    val sw by Stopwatch.state.collectAsState()
    var tick by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(sw.running) {
        while (sw.running) {
            tick = SystemClock.elapsedRealtime()
            delay(50)
        }
    }
    val elapsed = if (sw.running) sw.elapsed(tick) else sw.elapsed()
    Column(
        modifier.fillMaxWidth().background(CARD, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // The time gets its own line: with three buttons beside it, a full time such as 1:02:03.07 was cut off.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Stopwatch", color = DIM, fontSize = 12.sp)
                Text(fmtStopwatch(elapsed), color = Color.White, fontSize = 30.sp, maxLines = 1, softWrap = false)
            }
            if (sw.laps.isNotEmpty()) {
                Text(
                    "${sw.laps.size} lap${if (sw.laps.size == 1) "" else "s"} · last ${fmtStopwatch(sw.laps.last())}",
                    color = DIM, fontSize = 12.sp, maxLines = 2, textAlign = TextAlign.End,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { if (sw.running) Stopwatch.stop() else Stopwatch.start() }, modifier = Modifier.height(38.dp)) {
                Text(if (sw.running) "Stop" else "Start", fontSize = 14.sp)
            }
            OutlinedButton(onClick = { Stopwatch.lap() }, enabled = sw.running || sw.banked > 0, modifier = Modifier.height(38.dp)) {
                Text("Lap", fontSize = 14.sp)
            }
            OutlinedButton(onClick = { Stopwatch.reset() }, enabled = elapsed > 0, modifier = Modifier.height(38.dp)) {
                Text("Reset", fontSize = 14.sp)
            }
        }
    }
}

private fun daysText(d: Int): String = when (d) {
    0 -> "Once"
    127 -> "Every day"
    31 -> "Weekdays"
    96 -> "Weekends"
    else -> listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").filterIndexed { i, _ -> d and (1 shl i) != 0 }.joinToString(" ")
}
