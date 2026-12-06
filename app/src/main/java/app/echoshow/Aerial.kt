package app.echoshow

import android.content.Context
import org.json.JSONObject

enum class VideoSource { APPLE, AMAZON }

data class Clip(
    val id: String,
    val url: String,
    val source: VideoSource,
    /** "day", "sunrise", "sunset" or "night" (as tagged by the source lists). */
    val timeOfDay: String,
    val scene: String,
)

/**
 * The aerial video lists are the same JSON files the AerialViews app ships
 * (Apple tvOS aerials + Amazon Fire TV aerials). They contain direct URLs, so
 * there is no server API: we bundle the lists in assets/aerial and pick the
 * 1080p variants that this device's hardware decoder (H.264 / HEVC) can play.
 */
object Aerial {
    fun load(ctx: Context): List<Clip> {
        val out = ArrayList<Clip>()
        // Apple's list has a 1080p H.264 variant of every clip: best match for the MT8163 decoder.
        read(ctx, "tvos26.json", VideoSource.APPLE, listOf("url-1080-H264", "url-1080-SDR"), out)
        read(ctx, "fireos8.json", VideoSource.AMAZON, listOf("url-1080-SDR"), out)
        return out
    }

    private fun read(ctx: Context, file: String, source: VideoSource, keys: List<String>, out: MutableList<Clip>) {
        val text = ctx.assets.open("aerial/$file").bufferedReader().use { it.readText() }
        val assets = JSONObject(text).getJSONArray("assets")
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val url = keys.map { a.optString(it) }.firstOrNull { it.startsWith("http") } ?: continue
            out += Clip(
                id = a.optString("id"),
                url = url,
                source = source,
                timeOfDay = a.optString("timeOfDay", "day"),
                scene = a.optString("scene", ""),
            )
        }
    }

    /** Clips suited to the current ambient mode; never returns an empty list if any clips exist. */
    fun pool(all: List<Clip>, mode: Mode, sources: Set<VideoSource>): List<Clip> {
        val bySource = all.filter { it.source in sources }.ifEmpty { all }
        val wanted = when (mode) {
            Mode.DAY -> setOf("day")
            Mode.DUSK -> setOf("sunrise", "sunset", "day")
            Mode.NIGHT -> setOf("night")
        }
        return bySource.filter { it.timeOfDay in wanted }.ifEmpty { bySource }
    }
}
