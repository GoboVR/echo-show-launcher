package app.echoshow

import app.echoshow.assist.Endpointer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointerTest {
    // 80 ms frames: quiet room at 0.005 RMS, a loud signal at 0.2 RMS.
    private val quiet = 0.005f
    private val loud = 0.2f

    private fun calibrate(e: Endpointer) {
        repeat(4) { assertEquals(Endpointer.Result.CONTINUE, e.feed(quiet)) }
    }

    @Test
    fun shortTapIsNoiseNotSpeech() {
        val e = Endpointer()
        calibrate(e)
        // A tap: two loud frames (160 ms), then silence.
        assertEquals(Endpointer.Result.CONTINUE, e.feed(loud))
        assertEquals(Endpointer.Result.CONTINUE, e.feed(loud))
        assertTrue(e.speechStarted)
        var res = Endpointer.Result.CONTINUE
        repeat(20) { if (res == Endpointer.Result.CONTINUE) res = e.feed(quiet) }
        assertEquals(Endpointer.Result.NOISE, res)
        assertTrue(e.voicedMs < Endpointer.MIN_VOICED_MS)
    }

    @Test
    fun speechIsEndOfSpeech() {
        val e = Endpointer()
        calibrate(e)
        repeat(8) { assertEquals(Endpointer.Result.CONTINUE, e.feed(loud)) }
        assertTrue(e.voicedMs >= Endpointer.MIN_VOICED_MS)
        var res = Endpointer.Result.CONTINUE
        repeat(20) { if (res == Endpointer.Result.CONTINUE) res = e.feed(quiet) }
        assertEquals(Endpointer.Result.END_OF_SPEECH, res)
    }

    @Test
    fun silenceGivesNoSpeech() {
        val e = Endpointer()
        calibrate(e)
        var res = Endpointer.Result.CONTINUE
        repeat(120) { if (res == Endpointer.Result.CONTINUE) res = e.feed(quiet) }
        assertEquals(Endpointer.Result.NO_SPEECH, res)
    }
}
