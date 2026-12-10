package app.echoshow

import android.content.Context
import android.content.SharedPreferences

/**
 * Tiny settings store. There is no settings screen yet (milestone 2); change
 * values with `adb shell` or by editing the defaults here.
 */
class Settings(ctx: Context) {
    private val p: SharedPreferences = ctx.getSharedPreferences("echoshow", Context.MODE_PRIVATE)

    /** Master switch for the aerial video background. Off = plain black with only the clock (no video data used). */
    var videoEnabled: Boolean
        get() = p.getBoolean("video_enabled", true)
        set(v) = p.edit().putBoolean("video_enabled", v).apply()

    /** Which aerial lists to use. */
    var useApple: Boolean
        get() = p.getBoolean("use_apple", true)
        set(v) = p.edit().putBoolean("use_apple", v).apply()
    var useAmazon: Boolean
        get() = p.getBoolean("use_amazon", true)
        set(v) = p.edit().putBoolean("use_amazon", v).apply()

    /**
     * At night: false = black screen with only a dim red clock (best for a bedroom
     * and for burn-in); true (default) = keep playing night-tagged videos, very dim.
     */
    var nightVideo: Boolean
        get() = p.getBoolean("night_video", true)
        set(v) = p.edit().putBoolean("night_video", v).apply()

    /** true = the screen brightness follows the light sensor; false = it stays at [brightnessLevel]. */
    var brightnessFollow: Boolean
        get() = p.getBoolean("brightness_follow", true)
        set(v) = p.edit().putBoolean("brightness_follow", v).apply()

    /** Brightness for the screen when it does not follow the light: 0.05 (very dim) to 1 (full). */
    var brightnessLevel: Float
        get() = p.getFloat("brightness_level", 0.6f)
        set(v) = p.edit().putFloat("brightness_level", v).apply()

    fun sources(): Set<VideoSource> = buildSet {
        if (useApple) add(VideoSource.APPLE)
        if (useAmazon) add(VideoSource.AMAZON)
        if (isEmpty()) addAll(VideoSource.values())
    }
}
