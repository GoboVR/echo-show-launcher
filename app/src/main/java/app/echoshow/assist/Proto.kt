package app.echoshow.assist

import java.io.ByteArrayOutputStream

/** Minimal protobuf writer for the few ESPHome API messages we send. */
class PbWriter {
    private val o = ByteArrayOutputStream()
    private fun rawVarint(v: Long) { var x = v; while (x and 0x7FL.inv() != 0L) { o.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }; o.write(x.toInt()) }
    private fun tag(field: Int, wire: Int) = rawVarint(((field shl 3) or wire).toLong())
    fun varint(field: Int, v: Long): PbWriter { if (v != 0L) { tag(field, 0); rawVarint(v) }; return this }
    fun bool(field: Int, v: Boolean): PbWriter = varint(field, if (v) 1 else 0)
    fun bytes(field: Int, b: ByteArray): PbWriter { if (b.isNotEmpty()) { tag(field, 2); rawVarint(b.size.toLong()); o.write(b) }; return this }
    fun str(field: Int, s: String): PbWriter = bytes(field, s.toByteArray())
    fun msg(field: Int, w: PbWriter): PbWriter { tag(field, 2); val b = w.toByteArray(); rawVarint(b.size.toLong()); o.write(b); return this }
    fun fixed32(field: Int, v: Int): PbWriter { tag(field, 5); for (i in 0..3) o.write((v ushr (8 * i)) and 0xFF); return this }
    fun float32(field: Int, f: Float): PbWriter = fixed32(field, java.lang.Float.floatToIntBits(f))
    fun toByteArray(): ByteArray = o.toByteArray()
}

/** Minimal protobuf reader: iterate the fields of one message. */
class PbReader(private val b: ByteArray) {
    private var p = 0
    var field = 0; private set
    var varint = 0L; private set
    var bytes: ByteArray = ByteArray(0); private set
    var isBytes = false; private set

    private fun readVarint(): Long { var r = 0L; var s = 0; while (p < b.size) { val c = b[p++].toInt(); r = r or ((c and 0x7F).toLong() shl s); if (c and 0x80 == 0) break; s += 7 }; return r }

    fun next(): Boolean {
        if (p >= b.size) return false
        val t = readVarint().toInt(); field = t ushr 3; isBytes = false
        when (t and 7) {
            0 -> varint = readVarint()
            1 -> { varint = 0; p += 8 }
            2 -> { val n = readVarint().toInt(); bytes = b.copyOfRange(p, p + n); p += n; isBytes = true }
            5 -> { var v = 0L; for (i in 0..3) v = v or ((b[p + i].toLong() and 0xFF) shl (8 * i)); varint = v; p += 4 }
            else -> return false
        }
        return true
    }
    val string get() = String(bytes)
}
