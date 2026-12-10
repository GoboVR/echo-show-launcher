package app.echoshow

import android.content.Context
import android.media.RingtoneManager
import android.net.Uri

/** One sound the user can pick for an alarm: a ringtone URI and the name Android shows for it. */
data class AlarmSound(val uri: String, val name: String)

/**
 * The alarm sounds the system knows about: the default alarm sound first, then everything in the alarm
 * and ringtone lists. This includes files the user copies into /sdcard/Alarms or /sdcard/Ringtones.
 */
object AlarmSounds {
    @Synchronized
    fun list(ctx: Context): List<AlarmSound> {
        val out = LinkedHashMap<String, AlarmSound>()
        defaultUri(ctx)?.let { out[it.toString()] = AlarmSound(it.toString(), "Default alarm sound") }
        listOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE).forEach { type ->
            runCatching {
                val rm = RingtoneManager(ctx).apply { setType(type) }
                val c = rm.cursor
                try {
                    while (c.moveToNext()) {
                        val uri = rm.getRingtoneUri(c.position)?.toString() ?: continue
                        if (uri in out) continue
                        val title = runCatching { c.getString(RingtoneManager.TITLE_COLUMN_INDEX) }.getOrNull()?.trim().orEmpty()
                        if (title.isEmpty()) continue
                        out[uri] = AlarmSound(uri, title)
                    }
                } finally {
                    c.close()
                }
            }
        }
        return out.values.toList()
    }

    /** The sound Android uses when an alarm or timer names none. */
    fun defaultUri(ctx: Context): Uri? =
        RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
}
