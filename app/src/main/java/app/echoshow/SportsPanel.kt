package app.echoshow

import android.graphics.BitmapFactory
import android.text.format.DateFormat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val logoCache = HashMap<String, ImageBitmap?>()

@Composable
private fun rememberLogo(url: String?): ImageBitmap? {
    val img by produceState<ImageBitmap?>(logoCache[url], url) {
        if (url == null) return@produceState
        value = logoCache[url] ?: withContext(Dispatchers.IO) {
            val key = "logo_" + url.hashCode()
            runCatching {
                val bytes = DiskCache.getBytes(key) ?: URL(url).openStream().use { it.readBytes() }.also { DiskCache.putBytes(key, it) }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { Bitmap2(it) }
            }.getOrNull()
        }.also { logoCache[url] = it }
    }
    return img
}

private fun Bitmap2(b: android.graphics.Bitmap): ImageBitmap =
    android.graphics.Bitmap.createScaledBitmap(b, 96, 96, true).asImageBitmap()

/** Scores dashboard: every ESPN Team Tracker team already in Home Assistant, refreshed while visible. */
@Composable
fun SportsPanel(active: Boolean) {
    var games by remember { mutableStateOf<List<TeamGame>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(active) {
        if (games == null) withContext(Dispatchers.IO) { HaClient.cachedTeamGames() }.takeIf { it.isNotEmpty() }?.let { games = it }
        while (active) {
            withContext(Dispatchers.IO) {
                runCatching { HaClient.teamGames() }.onSuccess { games = it; error = null }.onFailure { error = "Can't reach Home Assistant" }
            }
            delay(30_000)
        }
    }
    Box(Modifier.fillMaxSize().background(Color(0xFF101418))) {
        val g = games
        when {
            !HaClient.configured -> Msg("Home Assistant isn't set up on this Echo yet.")
            g == null -> Msg(error ?: "Loading scores…")
            g.isEmpty() -> Msg("No ESPN team sensors found in Home Assistant.")
            else -> {
                val cols = if (g.size <= 4) 2 else 3
                Column(Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    g.chunked(cols).forEach { row ->
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { Box(Modifier.weight(1f).fillMaxHeight()) { GameCard(it) } }
                            repeat(cols - row.size) { Box(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
        if (error != null && games != null) Text(error!!, color = Color(0xFFE57373), fontSize = 12.sp, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
    }
}

@Composable
private fun Msg(t: String) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(t, color = Color(0xFF8A97A5), fontSize = 18.sp) }

@Composable
private fun GameCard(g: TeamGame) {
    val live = g.state == "IN"
    Column(
        Modifier.fillMaxSize().background(Color(0xFF1B2128), RoundedCornerShape(14.dp)).padding(10.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(g.league, color = Color(0xFF8A97A5), fontSize = 13.sp, modifier = Modifier.weight(1f))
            if (live) Text("● LIVE", color = Color(0xFFE53935), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        if (g.state == "NOT_FOUND" || g.opponent.isBlank()) {
            val logo = rememberLogo(g.teamLogo ?: fallbackLogo(g))
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Badge(logo, g.title, 48)
                Text(g.title, color = Color.White, fontSize = 14.sp, maxLines = 1, textAlign = TextAlign.Center)
            }
            Text("No game scheduled", color = Color(0xFF8A97A5), fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            return@Column
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Side(g.team, g.teamLogo ?: fallbackLogo(g), g.teamScore, g.teamRecord, bold = g.winner == true || live, showScore = g.state != "PRE")
            Text(if (g.state == "PRE") (if (g.homeAway == "home") "vs" else "@") else "–", color = Color(0xFF8A97A5), fontSize = 18.sp)
            Side(g.opponent, g.oppLogo, g.oppScore, g.oppRecord, bold = g.winner == false, showScore = g.state != "PRE")
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(statusLine(g), color = if (live) Color.White else Color(0xFFB0BAC5), fontSize = 14.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Side(name: String, logo: String?, score: String?, record: String?, bold: Boolean, showScore: Boolean) {
    val img = rememberLogo(logo)
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Badge(img, name, 40)
            if (showScore) Text(score ?: "–", color = Color.White, fontSize = 30.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
        }
        Text(name, color = Color.White, fontSize = 14.sp, maxLines = 1)
        if (record != null) Text(record, color = Color(0xFF8A97A5), fontSize = 11.sp)
    }
}

private fun statusLine(g: TeamGame): String = when (g.state) {
    "IN" -> g.clock ?: "In progress"
    "POST" -> when (g.winner) { true -> "Final · W"; false -> "Final · L"; null -> "Final" }
    "PRE" -> listOfNotNull(kickoff(g.dateIso), g.kickoffIn?.takeIf { !it.contains("ago") }).joinToString(" · ")
    else -> g.state.lowercase().replaceFirstChar { it.uppercase() }
}

private fun kickoff(iso: String?): String? = runCatching {
    val t = Instant.parse(if (iso!!.length == 17) iso.dropLast(1) + ":00Z" else iso).atZone(ZoneId.systemDefault())
    t.format(DateTimeFormatter.ofPattern("EEE h:mm a"))
}.getOrNull()

/** Logo from ESPN's CDN when the sensor has none (no game scheduled): pro leagues by abbreviation, college by team id. */
private fun fallbackLogo(g: TeamGame): String? {
    val lp = g.leaguePath ?: return null
    return when {
        lp.startsWith("college") && g.teamId != null -> "https://a.espncdn.com/i/teamlogos/ncaa/500/${g.teamId}.png"
        g.teamAbbr.isNotBlank() -> "https://a.espncdn.com/i/teamlogos/$lp/500/${g.teamAbbr.lowercase()}.png"
        else -> null
    }
}

/** Team logo on a light circle so dark logos stay visible on the dark card. */
@Composable
private fun Badge(img: ImageBitmap?, name: String, size: Int) {
    Box(Modifier.size(size.dp).background(Color(0xFFEDEFF2), androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
        if (img != null) Image(img, name, Modifier.size((size - 8).dp))
    }
}
