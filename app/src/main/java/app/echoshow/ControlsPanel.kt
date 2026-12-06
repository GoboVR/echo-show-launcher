package app.echoshow

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val TileCfg.domain get() = entity.substringBefore('.')

private val ON = Color(0xFF2E5E8C)
private val OFF = Color(0xFF1B2128)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ControlsPanel(active: Boolean) {
    val cfg by ConfigStore.config.collectAsState()
    val TILES = cfg.tiles
    val states = remember { mutableStateMapOf<String, Pair<String, Int>>() }
    var err by remember { mutableStateOf<String?>(null) }
    var dim by remember { mutableStateOf<TileCfg?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        runCatching { HaClient.entityStates(TILES.map { it.entity }) }
            .onSuccess { states.putAll(it); err = null }.onFailure { err = "Can't reach Home Assistant" }
    }
    LaunchedEffect(active, TILES) { while (active && TILES.isNotEmpty()) { refresh(); delay(5_000) } }

    fun press(t: TileCfg) = scope.launch {
        val isOn = states[t.entity]?.first == "on"
        if (t.domain != "scene" && t.domain != "script") states[t.entity] = (if (isOn) "off" else "on") to (states[t.entity]?.second ?: -1)
        withContext(Dispatchers.IO) {
            runCatching {
                if (t.domain == "scene" || t.domain == "script") HaClient.callService(t.domain, "turn_on", JSONObject().put("entity_id", t.entity))
                else HaClient.callService("homeassistant", "toggle", JSONObject().put("entity_id", t.entity))
            }
        }
        delay(800); refresh()
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF101418))) {
        if (TILES.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("No controls yet. Add some in the setup page (long-press the clock screen).", color = Color(0xFF8A97A5), fontSize = 18.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp)) }
        } else {
            Column(Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TILES.chunked(if (TILES.size <= 4) 2 else if (TILES.size <= 9) 3 else 4).forEach { row ->
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { t ->
                            val st = states[t.entity]?.first
                            val on = st == "on"
                            val gone = st == "unavailable" || st == null && err != null
                            Column(
                                Modifier.weight(1f).fillMaxHeight().background(if (on) ON else OFF, RoundedCornerShape(14.dp))
                                    .combinedClickable(onClick = { press(t) }, onLongClick = { if (t.domain == "light") dim = t })
                                    .padding(8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                            ) {
                                Text(t.emoji, fontSize = if (TILES.size > 9) 26.sp else 34.sp)
                                Text(t.label, color = if (gone) Color(0xFF6B7682) else Color.White, fontSize = 17.sp, textAlign = TextAlign.Center, maxLines = 1)
                                Text(
                                    when { t.domain == "scene" -> "Tap to run"; gone -> "Unavailable"; on -> if ((states[t.entity]?.second ?: -1) >= 0) "On · ${(states[t.entity]!!.second * 100 / 255)}%" else "On"; else -> "Off" },
                                    color = Color(0xFFB0BAC5), fontSize = 12.sp,
                                )
                            }
                        }
                        repeat((if (TILES.size <= 4) 2 else if (TILES.size <= 9) 3 else 4) - row.size) { Box(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }

    dim?.let { t ->
        var pct by remember(t) { mutableStateOf(((states[t.entity]?.second ?: 128).coerceAtLeast(3) * 100f / 255f)) }
        AlertDialog(
            onDismissRequest = { dim = null },
            title = { Text(t.label) },
            text = { Slider(value = pct, onValueChange = { pct = it }, valueRange = 1f..100f, onValueChangeFinished = {
                scope.launch(Dispatchers.IO) { runCatching { HaClient.callService("light", "turn_on", JSONObject().put("entity_id", t.entity).put("brightness_pct", pct.toInt())) }; delay(600); refresh() }
            }) },
            confirmButton = { TextButton(onClick = { dim = null }) { Text("Done") } },
        )
    }
}
