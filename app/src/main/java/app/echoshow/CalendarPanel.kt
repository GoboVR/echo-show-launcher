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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val DIM = Color(0xFF8A97A5)
private val CARD = Color(0xFF1B2128)

/** Calendar page: today on the left, the next days on the right, from the shared Google calendar in Home Assistant. */
@Composable
fun CalendarPanel(active: Boolean) {
    val cfg by ConfigStore.config.collectAsState()
    var events by remember { mutableStateOf<List<CalEvent>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val now = rememberNow(active)
    LaunchedEffect(active, cfg.calendars) {
        if (events == null && cfg.calendars.isNotEmpty()) withContext(Dispatchers.IO) { HaClient.cachedCalendar() }.takeIf { it.isNotEmpty() }?.let { events = it }
        while (active && cfg.calendars.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                runCatching { HaClient.calendarEvents(cfg.calendars) }.onSuccess { events = it; err = null }
                    .onFailure { err = "Can't load the calendar" }
            }
            delay(10 * 60_000L)
        }
    }
    val is24 = DateFormat.is24HourFormat(LocalContext.current)
    val tf = DateTimeFormatter.ofPattern(if (is24) "HH:mm" else "h:mm a", Locale.US)
    val today = LocalDate.now()
    Box(Modifier.fillMaxSize().background(Color(0xFF101418))) {
        val ev = events
        if (ev == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(if (cfg.calendars.isEmpty()) "No calendars chosen. Pick some in the setup page (long-press the clock screen)." else err ?: "Loading calendar…", color = DIM, fontSize = 18.sp) }
        } else {
            val nowZ = ZonedDateTime.now()
            val todays = ev.filter { it.allDay && !it.start.toLocalDate().isAfter(today) && it.end.toLocalDate().isAfter(today) || !it.allDay && it.start.toLocalDate() == today }
            val upcoming = ev.filter { it.start.toLocalDate().isAfter(today) }.take(7)
            Row(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 26.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(0.46f).fillMaxSize().background(CARD, RoundedCornerShape(14.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Today", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Light)
                    Text(today.format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US)), color = DIM, fontSize = 14.sp)
                    if (todays.isEmpty()) Text("Nothing scheduled", color = DIM, fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp))
                    todays.take(6).forEach { e ->
                        val past = !e.allDay && e.end.isBefore(nowZ)
                        Row(verticalAlignment = Alignment.Top) {
                            Text(if (e.allDay) "All day" else e.start.format(tf), color = if (past) DIM else Color(0xFF64B5F6), fontSize = 15.sp, modifier = Modifier.width(78.dp))
                            Text(e.title, color = if (past) DIM else Color.White, fontSize = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Column(Modifier.weight(0.54f).fillMaxSize().background(CARD, RoundedCornerShape(14.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Coming up", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Light)
                    if (upcoming.isEmpty()) Text("Nothing in the next two weeks", color = DIM, fontSize = 16.sp)
                    upcoming.forEach { e ->
                        val d = e.start.toLocalDate()
                        val day = if (d == today.plusDays(1)) "Tomorrow" else d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US) + " " + d.dayOfMonth
                        Row(verticalAlignment = Alignment.Top) {
                            Text(day, color = Color(0xFF64B5F6), fontSize = 15.sp, modifier = Modifier.width(92.dp))
                            Text((if (e.allDay) "" else e.start.format(tf) + "  ") + e.title, color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
