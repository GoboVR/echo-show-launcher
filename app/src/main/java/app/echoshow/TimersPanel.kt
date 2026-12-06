package app.echoshow

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private val DIM = Color(0xFF8A97A5)
private val CARD = Color(0xFF1B2128)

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

/** Small row of running timers + next alarm, shown on the clock screen. */
@Composable
fun TimerChips(modifier: Modifier = Modifier, color: Color = Color.White) {
    val timers by Timekeeper.timers.collectAsState()
    val alarms by Timekeeper.alarms.collectAsState()
    val now = rememberNow(timers.isNotEmpty())
    val ctx = LocalContext.current
    val nextAlarm = remember(alarms, now / 60_000) { Timekeeper.nextAlarmAt() }
    if (timers.isEmpty() && nextAlarm == null) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        timers.sortedBy { it.endAt }.take(3).forEach { t ->
            Text(
                "⏱ " + (if (t.label.isNotBlank()) t.label + "  " else "") + fmtRemaining(t.endAt - now),
                color = color, fontSize = 20.sp,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
        if (nextAlarm != null) {
            Text(
                "⏰ " + DateFormat.format(if (DateFormat.is24HourFormat(ctx)) "EEE HH:mm" else "EEE h:mm a", nextAlarm),
                color = color.copy(alpha = 0.8f), fontSize = 16.sp,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimersPanel() {
    val ctx = LocalContext.current
    val timers by Timekeeper.timers.collectAsState()
    val alarms by Timekeeper.alarms.collectAsState()
    val now = rememberNow(timers.isNotEmpty())
    var customDialog by remember { mutableStateOf(false) }
    var alarmDialog by remember { mutableStateOf(false) }
    val is24 = remember { DateFormat.is24HourFormat(ctx) }

    Row(Modifier.fillMaxSize().background(Color(0xFF101418)).padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 28.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Timers", color = Color.White, fontSize = 26.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "1 min", 5 to "5 min", 10 to "10 min").forEach { (m, l) ->
                    OutlinedButton(onClick = { Timekeeper.addTimer(m * 60, "") }) { Text(l) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15 to "15 min", 30 to "30 min").forEach { (m, l) ->
                    OutlinedButton(onClick = { Timekeeper.addTimer(m * 60, "") }) { Text(l) }
                }
                Button(onClick = { customDialog = true }) { Text("Custom") }
            }
            if (timers.isEmpty()) Text("No timers running", color = DIM)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(alarms.sortedBy { it.hour * 60 + it.minute }, key = { it.id }) { a ->
                    Row(Modifier.fillMaxWidth().background(CARD, RoundedCornerShape(12.dp)).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            val t = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, a.hour); set(java.util.Calendar.MINUTE, a.minute) }.timeInMillis
                            Text(DateFormat.format(if (is24) "HH:mm" else "h:mm a", t).toString(), color = if (a.enabled) Color.White else DIM, fontSize = 30.sp)
                            Text(daysText(a.days) + if (a.label.isNotBlank()) " · ${a.label}" else "", color = DIM, fontSize = 14.sp)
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
        val state = rememberTimePickerState(7, 0, is24)
        var label by remember { mutableStateOf("") }
        var days by remember { mutableStateOf(0) }
        AlertDialog(
            onDismissRequest = { alarmDialog = false },
            title = { Text("New alarm") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TimeInput(state)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("M", "T", "W", "T", "F", "S", "S").forEachIndexed { i, l ->
                            FilterChip(selected = days and (1 shl i) != 0, onClick = { days = days xor (1 shl i) }, label = { Text(l) })
                        }
                    }
                    OutlinedTextField(label, { label = it.take(24) }, label = { Text("Label (optional)") }, singleLine = true)
                }
            },
            confirmButton = { TextButton(onClick = { Timekeeper.addAlarm(state.hour, state.minute, days, label); alarmDialog = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { alarmDialog = false }) { Text("Cancel") } },
        )
    }
}

private fun daysText(d: Int): String = when (d) {
    0 -> "Once"
    127 -> "Every day"
    31 -> "Weekdays"
    96 -> "Weekends"
    else -> listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").filterIndexed { i, _ -> d and (1 shl i) != 0 }.joinToString(" ")
}
