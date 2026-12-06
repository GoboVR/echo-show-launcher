package app.echoshow

import java.io.File

/**
 * Tiny file cache for the last good answer of slow or network-dependent data (weather, scores, calendar, team logos),
 * so pages show something instantly after a restart or when Wi-Fi or Home Assistant is down, then refresh.
 */
object DiskCache {
    @Volatile private var dir: File? = null

    fun init(context: android.content.Context) {
        if (dir == null) dir = File(context.applicationContext.filesDir, "cache").apply { mkdirs() }
    }

    private fun file(key: String): File? = dir?.let { File(it, key.replace(Regex("[^A-Za-z0-9_.-]"), "_")) }

    fun get(key: String): String? = runCatching { file(key)?.takeIf { it.exists() }?.readText() }.getOrNull()
    fun put(key: String, text: String) { runCatching { file(key)?.writeText(text) } }
    fun getBytes(key: String): ByteArray? = runCatching { file(key)?.takeIf { it.exists() }?.readBytes() }.getOrNull()
    fun putBytes(key: String, bytes: ByteArray) { runCatching { file(key)?.writeBytes(bytes) } }
}
