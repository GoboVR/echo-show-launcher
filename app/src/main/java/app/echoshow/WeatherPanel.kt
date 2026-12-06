package app.echoshow

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.util.Locale

private data class Hour(val label: String, val temp: Int, val code: Int, val rain: Int, val day: Boolean)
private data class Day(val name: String, val hi: Int, val lo: Int, val code: Int, val rain: Int)
private data class Weather(
    val temp: Int, val feels: Int, val humidity: Int, val wind: Int, val code: Int, val isDay: Boolean,
    val hi: Int, val lo: Int, val hours: List<Hour>, val days: List<Day>,
)

private val DIM = Color(0xFF8A97A5)
private val CARD = Color(0xFF1B2128)

/** WMO weather code -> emoji + words (Open-Meteo). */
private fun icon(code: Int, day: Boolean) = when (code) {
    0 -> if (day) "☀️" else "🌙"
    1 -> if (day) "🌤️" else "🌙"
    2 -> "⛅"; 3 -> "☁️"; 45, 48 -> "🌫️"
    51, 53, 55, 56, 57 -> "🌦️"
    61, 63, 65, 66, 67, 80, 81, 82 -> "🌧️"
    71, 73, 75, 77, 85, 86 -> "🌨️"
    95, 96, 99 -> "⛈️"
    else -> "🌡️"
}

private fun words(code: Int) = when (code) {
    0 -> "Clear"; 1 -> "Mostly clear"; 2 -> "Partly cloudy"; 3 -> "Overcast"; 45, 48 -> "Fog"
    51, 53, 55 -> "Drizzle"; 56, 57, 66, 67 -> "Freezing rain"; 61 -> "Light rain"; 63 -> "Rain"; 65 -> "Heavy rain"
    80, 81, 82 -> "Showers"; 71, 73, 75, 77 -> "Snow"; 85, 86 -> "Snow showers"; 95, 96, 99 -> "Thunderstorm"
    else -> ""
}

private fun fetch(lat: Double, lon: Double, f: Boolean): Weather {
    val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
        "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m,is_day" +
        "&hourly=temperature_2m,weather_code,precipitation_probability,is_day" +
        "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
        "&temperature_unit=${if (f) "fahrenheit" else "celsius"}&wind_speed_unit=mph&timezone=auto&forecast_days=6"
    val c = URL(url).openConnection().apply { connectTimeout = 10_000; readTimeout = 15_000 }
    val text = c.getInputStream().bufferedReader().readText()
    DiskCache.put("weather", text)
    return parseWeather(JSONObject(text))
}

private fun cachedWeather(): Weather? =
    DiskCache.get("weather")?.let { runCatching { parseWeather(JSONObject(it)) }.getOrNull() }

private fun parseWeather(j: JSONObject): Weather {
    val cur = j.getJSONObject("current"); val h = j.getJSONObject("hourly"); val d = j.getJSONObject("daily")
    val nowHour = cur.getString("time").take(13) // yyyy-MM-ddTHH
    val times = h.getJSONArray("time")
    var start = 0
    for (i in 0 until times.length()) if (times.getString(i).take(13) >= nowHour) { start = i; break }
    val hours = (start until minOf(start + 24, times.length()) step 3).take(8).map { i ->
        val t = LocalDateTime.parse(times.getString(i))
        Hour(
            (if (t.hour % 12 == 0) 12 else t.hour % 12).toString() + if (t.hour < 12) "a" else "p",
            Math.round(h.getJSONArray("temperature_2m").getDouble(i)).toInt(), h.getJSONArray("weather_code").getInt(i),
            h.getJSONArray("precipitation_probability").optInt(i), h.getJSONArray("is_day").getInt(i) == 1,
        )
    }
    val dt = d.getJSONArray("time")
    val days = (1 until dt.length()).map { i ->
        Day(
            LocalDate.parse(dt.getString(i)).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US),
            Math.round(d.getJSONArray("temperature_2m_max").getDouble(i)).toInt(), Math.round(d.getJSONArray("temperature_2m_min").getDouble(i)).toInt(),
            d.getJSONArray("weather_code").getInt(i), d.getJSONArray("precipitation_probability_max").optInt(i),
        )
    }
    return Weather(
        Math.round(cur.getDouble("temperature_2m")).toInt(), Math.round(cur.getDouble("apparent_temperature")).toInt(),
        cur.getInt("relative_humidity_2m"), Math.round(cur.getDouble("wind_speed_10m")).toInt(), cur.getInt("weather_code"), cur.getInt("is_day") == 1,
        Math.round(d.getJSONArray("temperature_2m_max").getDouble(0)).toInt(), Math.round(d.getJSONArray("temperature_2m_min").getDouble(0)).toInt(),
        hours, days,
    )
}

/** Weather page: current conditions, next hours and 5 days, from Open-Meteo for the Home Assistant home location. */
@Composable
fun WeatherPanel(active: Boolean) {
    val cfg by ConfigStore.config.collectAsState()
    var w by remember { mutableStateOf<Weather?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(active, cfg.tempF, cfg.lat, cfg.lon) {
        if (w == null) withContext(Dispatchers.IO) { cachedWeather() }?.let { w = it }
        while (active) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val loc = if (cfg.lat != null && cfg.lon != null) cfg.lat!! to cfg.lon!! else HaClient.homeLocation() ?: error("no location")
                    fetch(loc.first, loc.second, cfg.tempF)
                }.onSuccess { w = it; err = null }.onFailure { err = if (it.message == "no location") "Set a location (or connect Home Assistant) in the setup page." else "Can't load the weather" }
            }
            delay(15 * 60_000L)
        }
    }
    Box(Modifier.fillMaxSize().background(Color(0xFF101418))) {
        val x = w
        if (x == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(err ?: "Loading weather…", color = DIM, fontSize = 18.sp) }
        } else {
            Row(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 28.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(0.42f).fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(icon(x.code, x.isDay), fontSize = 64.sp)
                    Text("${x.temp}°", color = Color.White, fontSize = 96.sp, fontWeight = FontWeight.Light)
                    Text(words(x.code), color = Color.White, fontSize = 22.sp)
                    Text("Feels ${x.feels}° · H ${x.hi}° L ${x.lo}°", color = DIM, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
                    Text("Humidity ${x.humidity}% · Wind ${x.wind} mph", color = DIM, fontSize = 15.sp)
                }
                Column(Modifier.weight(0.58f).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth().weight(1f).background(CARD, RoundedCornerShape(14.dp)).padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                        x.hours.forEach { hr ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxSize().weight(1f)) {
                                Text(hr.label, color = DIM, fontSize = 13.sp)
                                Text(icon(hr.code, hr.day), fontSize = 22.sp)
                                Text("${hr.temp}°", color = Color.White, fontSize = 16.sp)
                                Text(if (hr.rain >= 20) "${hr.rain}%" else " ", color = Color(0xFF64B5F6), fontSize = 12.sp)
                            }
                        }
                    }
                    Column(Modifier.fillMaxWidth().weight(1.6f).background(CARD, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.SpaceEvenly) {
                        x.days.forEach { d ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(d.name, color = Color.White, fontSize = 16.sp, modifier = Modifier.weight(0.8f))
                                Text(icon(d.code, true), fontSize = 20.sp, modifier = Modifier.weight(0.6f))
                                Text(if (d.rain >= 20) "${d.rain}%" else "", color = Color(0xFF64B5F6), fontSize = 13.sp, modifier = Modifier.weight(0.7f))
                                Text("${d.lo}°", color = DIM, fontSize = 16.sp, textAlign = TextAlign.End, modifier = Modifier.weight(0.5f))
                                Text("${d.hi}°", color = Color.White, fontSize = 16.sp, textAlign = TextAlign.End, modifier = Modifier.weight(0.5f))
                            }
                        }
                    }
                }
            }
        }
    }
}
