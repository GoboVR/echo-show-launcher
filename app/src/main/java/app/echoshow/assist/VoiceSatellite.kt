package app.echoshow.assist

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.util.Log
import app.echoshow.ConfigStore
import app.echoshow.HaClient
import app.echoshow.HistoryStore
import app.echoshow.Timekeeper
import app.echoshow.VolumeControl
import org.json.JSONObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class VoicePhase { OFF, WAKE_WORD, LISTENING, PROCESSING, RESPONDING, ERROR }

data class VoiceUi(val phase: VoicePhase = VoicePhase.OFF, val transcript: String = "", val response: String = "", val error: String? = null) {
    val visible get() = phase == VoicePhase.LISTENING || phase == VoicePhase.PROCESSING || phase == VoicePhase.RESPONDING || phase == VoicePhase.ERROR
}

private sealed class In {
    data class Response(val error: Boolean) : In()
    data class Event(val type: Int, val data: Map<String, String>) : In()
    class Audio(val data: ByteArray, val end: Boolean) : In()
    /** The turn was dropped locally (noise or silence); the pipeline on Home Assistant was aborted. */
    object Cancelled : In()
}

/**
 * Makes the Echo an ESPHome voice satellite. Home Assistant discovers it (mDNS, port 6053) and connects to it like to
 * an ESP32 satellite. The wake word runs on the Echo (openWakeWord); after it, the speech is streamed to Home
 * Assistant over that connection and the spoken answer streams back. The hardware mic-mute switch always wins.
 */
class VoiceSatellite(private val context: Context, private val scope: CoroutineScope) : EsphomeServer.Handler {
    private val _ui = MutableStateFlow(VoiceUi())
    val ui: StateFlow<VoiceUi> = _ui
    private val mic = AudioCapture()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val prefs = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
    private var engine: WakeWordEngine? = null
    private var watching = false
    private var server: EsphomeServer? = null
    private var serverName = ""
    @Volatile private var runJob: Job? = null
    /** True while the spoken answer plays: the wake word may interrupt it. */
    @Volatile private var speaking = false
    @Volatile private var inbox = Channel<In>(Channel.UNLIMITED)
    private val timers = HashMap<String, Long>()
    private var diagFrames = 0; private var diagPeak = 0f; private var diagScore = 0f
    @Volatile private var lastBestScore = 0f; @Volatile private var lastPeak = 0f; @Volatile private var lastThreshold = 0.5f
    /** Set while the current turn is being stopped on purpose (tap or noise): suppresses the audio-end message. */
    @Volatile private var cancelRequested = false
    /** True while a voice turn (wake, listen, answer) is running; used to ignore our own satellite state changes. */
    val turnActive: Boolean get() = runJob?.isActive == true

    /** Live wake-word score, for the setup page test. */
    fun diagJson(): JSONObject = JSONObject()
        .put("watching", watching).put("phase", _ui.value.phase.name)
        .put("score", lastBestScore.toDouble()).put("threshold", lastThreshold.toDouble()).put("peak", lastPeak.toDouble())

    private val mac: String by lazy {
        prefs.getString("mac", null) ?: run {
            val r = java.util.Random(); val b = ByteArray(6).also { r.nextBytes(it) }
            b[0] = ((b[0].toInt() and 0xFC) or 0x02).toByte()   // locally administered, unicast
            b.joinToString(":") { "%02X".format(it) }.also { prefs.edit().putString("mac", it).apply() }
        }
    }
    private val friendly get() = ConfigStore.config.value.speakerName.ifBlank { "Echo Show 5 (2nd Gen)" }
    private val deviceName get() = friendly.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "echo-show" }.take(31)

    private val hasMic get() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun idle() = if (watching) VoicePhase.WAKE_WORD else VoicePhase.OFF
    private fun phrase(id: String) = WAKE_PHRASES[id] ?: id

    private val wakeListener = AudioCapture.Listener { frame, rms ->
        val e = engine ?: return@Listener
        if (audio.isMicrophoneMute) return@Listener
        val busy = runJob?.isActive == true
        // While the answer is being spoken, the wake word interrupts it (barge-in). Any other time a turn runs, ignore it.
        if (busy && !speaking) return@Listener
        val fired = e.process(frame)
        diagFrames++; if (rms > diagPeak) diagPeak = rms; if (e.lastScore > diagScore) diagScore = e.lastScore
        if (diagFrames >= 37) { Log.i(TAG, "wake: peak level %.4f, best score %.3f (needs %.2f)".format(diagPeak, diagScore, e.threshold)); lastBestScore = diagScore; lastPeak = diagPeak; lastThreshold = e.threshold; diagFrames = 0; diagPeak = 0f; diagScore = 0f }
        if (fired) scope.launch(Dispatchers.IO) {
            val bargeIn = busy && speaking
            if (busy) { Log.i(TAG, "barge-in"); runJob?.cancelAndJoin() }
            // EchoMuse (the Echo Dot) and the Show both answer "Hey Jarvis". Wait a moment: if another Assist
            // satellite started a turn for the same wake word, stay quiet with no chime, no error and no request.
            if (!bargeIn && ConfigStore.config.value.yieldToOthers) {
                delay(ARBITRATION_MS)
                if (HaClient.otherSatelliteActiveSince((ARBITRATION_MS + 1100).toInt())) {
                    Log.i(TAG, "another satellite heard the wake word; staying quiet")
                    return@launch
                }
            }
            run(null, phrase(ConfigStore.config.value.wakeWord))
        }
    }

    fun start() {
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.flow.combine(VolumeControl.level, VolumeControl.muted) { a, b -> a to b }.collect { server?.pushMediaState() }
        }
        scope.launch(Dispatchers.IO) {
            ConfigStore.config.map { listOf(it.voiceAssist, it.wakeWord, it.wakeWordThreshold, it.speakerName) }.distinctUntilChanged().collect { apply() }
        }
    }

    /** Re-check, e.g. after the microphone permission was granted. */
    fun refresh() { scope.launch(Dispatchers.IO) { apply() } }

    @Synchronized
    private fun apply() {
        val c = ConfigStore.config.value
        if (c.voiceAssist) {
            if (server == null || serverName != deviceName) {
                server?.stop()
                serverName = deviceName
                server = EsphomeServer(context, { deviceName }, { friendly }, mac, FLAGS, this).also { runCatching { it.start() }.onFailure { e -> Log.e(TAG, "esphome server", e) } }
            }
        } else { server?.stop(); server = null }
        if (c.voiceAssist && hasMic) {
            val e = engine ?: runCatching { WakeWordEngine(context) }.onFailure { Log.e(TAG, "wake word init", it) }.getOrNull() ?: return
            engine = e; e.setModel(c.wakeWord); e.threshold = c.wakeWordThreshold
            if (!watching) { mic.add(wakeListener); watching = true }
            if (_ui.value.phase == VoicePhase.OFF) _ui.value = VoiceUi(VoicePhase.WAKE_WORD)
        } else {
            if (watching) { mic.remove(wakeListener); watching = false }
            if (_ui.value.phase == VoicePhase.WAKE_WORD) _ui.value = VoiceUi(VoicePhase.OFF)
        }
    }

    /**
     * Stop the current turn at once (a tap on the screen, or the wake word interrupting an answer).
     * Sends VoiceAssistantRequest with start=false, which makes Home Assistant abort the pipeline; an audio-end
     * message would instead tell Home Assistant the request is complete and let it run.
     */
    fun cancel() {
        val job = runJob
        if (job != null && job.isActive) {
            cancelRequested = true
            val srv = server
            if (srv != null && runCatching { srv.connected }.getOrDefault(false)) runCatching { srv.send(90, PbWriter()) }
            job.cancel()
        }
        _ui.value = VoiceUi(idle())
    }

    /** Start listening right now, without the wake word (setup page test / API). */
    fun trigger() { if (!audio.isMicrophoneMute && runJob?.isActive != true) scope.launch(Dispatchers.IO) { run(null, "") } }

    // ---- messages from Home Assistant ----
    override fun volume(): Pair<Float, Boolean> = VolumeControl.level.value to VolumeControl.muted.value

    override fun onConnected(connected: Boolean) { Log.i(TAG, "Home Assistant ${if (connected) "connected" else "disconnected"}") }

    override fun onMessage(type: Int, payload: ByteArray) {
        val r = PbReader(payload)
        when (type) {
            91 -> { var err = false; while (r.next()) if (r.field == 2) err = r.varint != 0L; inbox.trySend(In.Response(err)) }
            92 -> {
                var t = 0; val d = HashMap<String, String>()
                while (r.next()) when (r.field) {
                    1 -> t = r.varint.toInt()
                    2 -> { val m = PbReader(r.bytes); var k = ""; var v = ""; while (m.next()) { if (m.field == 1) k = m.string else if (m.field == 2) v = m.string }; d[k] = v }
                }
                inbox.trySend(In.Event(t, d))
            }
            106 -> { var data = ByteArray(0); var end = false; while (r.next()) { if (r.field == 1) data = r.bytes else if (r.field == 2) end = r.varint != 0L }; inbox.trySend(In.Audio(data, end)) }
            65 -> {                                                      // media player command from Home Assistant
                var hasCmd = false; var cmd = 0; var hasVol = false; var vol = 0f
                while (r.next()) when (r.field) { 2 -> hasCmd = r.varint != 0L; 3 -> cmd = r.varint.toInt(); 4 -> hasVol = r.varint != 0L; 5 -> vol = Float.fromBits(r.varint.toInt()) }
                if (hasVol) VolumeControl.set(vol)
                if (hasCmd) when (cmd) { 3 -> VolumeControl.setMuted(true); 4 -> VolumeControl.setMuted(false); 6 -> VolumeControl.step(1); 7 -> VolumeControl.step(-1) }
                VolumeControl.show()
            }
            115 -> onTimer(r)
            119 -> { var media = ""; var pre = ""; var conv = false
                while (r.next()) when (r.field) { 1 -> media = r.string; 3 -> pre = r.string; 4 -> conv = r.varint != 0L }
                scope.launch(Dispatchers.IO) { announce(media, pre, conv) } }
            121 -> server?.send(122, PbWriter().also { w ->
                WAKE_PHRASES.forEach { (id, ph) -> w.msg(1, PbWriter().str(1, id).str(2, ph).str(3, "en")) }
                w.str(2, ConfigStore.config.value.wakeWord).varint(3, 1)
            })
            123 -> { var id: String? = null; while (r.next()) if (r.field == 1 && id == null) id = r.string
                id?.takeIf { it in WAKE_PHRASES }?.let { ConfigStore.update(ConfigStore.config.value.copy(wakeWord = it)) } }
        }
    }

    private fun onTimer(r: PbReader) {
        var ev = 0; var id = ""; var name = ""; var left = 0L; var total = 0L
        while (r.next()) when (r.field) { 1 -> ev = r.varint.toInt(); 2 -> id = r.string; 3 -> name = r.string; 4 -> total = r.varint; 5 -> left = r.varint }
        when (ev) {
            0 -> timers[id] = Timekeeper.addTimer((if (left > 0) left else total).toInt(), name).id            // started
            1 -> { timers.remove(id)?.let { Timekeeper.cancelTimer(it) }; if (left > 0) timers[id] = Timekeeper.addTimer(left.toInt(), name).id }  // updated
            2 -> timers.remove(id)?.let { Timekeeper.cancelTimer(it) }                                         // cancelled
            3 -> timers.remove(id)                                                                              // finished: our own timer rings
        }
    }

    // ---- one voice turn ----
    private fun run(conversationId: String?, wakePhrase: String) {
        if (runJob?.isActive == true) return
        runJob = scope.launch(Dispatchers.IO) {
            try {
                var conv = conversationId; var phrase = wakePhrase
                while (true) { conv = turn(conv, phrase) ?: break; phrase = "" }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                Log.w(TAG, "turn failed", e)
                if (e.message?.contains("duplicate", true) == true) { _ui.value = VoiceUi(idle()); return@launch }
                _ui.value = VoiceUi(VoicePhase.ERROR, error = e.message ?: "Something went wrong")
                chime(false); delay(4000); _ui.value = VoiceUi(idle())
            }
        }
    }

    /** Returns the conversation id if Home Assistant wants to continue the conversation, else null. */
    private suspend fun turn(conversationId: String?, wakePhrase: String): String? {
        val srv = server
        if (srv == null || !srv.connected) throw IllegalStateException("Not connected to Home Assistant. Add this Echo there (Settings, Devices).")
        inbox = Channel(Channel.UNLIMITED)
        val inbox = this.inbox
        cancelRequested = false
        _ui.value = VoiceUi(VoicePhase.LISTENING)
        srv.send(90, PbWriter().bool(1, true).str(2, conversationId ?: "").varint(3, 0).msg(4, PbWriter().varint(1, 2).varint(2, 31).float32(3, 1.0f)).str(5, wakePhrase))   // field 4: audio settings: noise suppression 2, auto gain 31 dBFS, volume_multiplier 1.0 (unset = 0.0 = silence on HA 2026.12)
        val first = withTimeoutOrNull(5000) { inbox.receive() } ?: throw IllegalStateException("Home Assistant didn't answer")
        if (first is In.Response && first.error) throw IllegalStateException("Home Assistant couldn't start the assistant")
        // Chime only after Home Assistant accepted the turn, so a satellite that loses a wake-word race (duplicate
        // wake word) does not beep while the other Echo answers.
        chime(true); delay(150)

        val micOpen = java.util.concurrent.atomic.AtomicBoolean(true)
        val endpointer = if (conversationId != null) Endpointer(noSpeechTimeoutMs = 4500) else Endpointer()
        lateinit var streamer: AudioCapture.Listener
        var nFrames = 0
        var agcPeak = 0.05f
        // Nothing is sent to Home Assistant until there is real speech: short taps and room noise stay on the Echo.
        var streaming = false
        val pending = ArrayDeque<ByteArray>()
        fun closeMic(end: Boolean = true) {
            if (micOpen.compareAndSet(true, false)) {
                mic.remove(streamer)
                // On a cancel or noise drop, do not send the audio end: Home Assistant takes a closed stream as
                // "the request is complete" and runs it. The abort message (start=false) already stopped it.
                if (end && !cancelRequested) srv.send(106, PbWriter().bool(2, true))
            }
        }
        fun abortTurn(reason: String) {
            Log.i(TAG, "turn audio: $reason, aborting request")
            cancelRequested = true
            runCatching { srv.send(90, PbWriter()) }   // start=false: abort the pipeline on Home Assistant
            closeMic(end = false)
            inbox.trySend(In.Cancelled)
        }
        streamer = AudioCapture.Listener { frame, rms ->
            if (!micOpen.get()) return@Listener
            if (audio.isMicrophoneMute) { closeMic(); return@Listener }
            // Speech-to-text needs a healthy level (it answers "You" to quiet speech): scale each frame towards a steady peak.
            var fp = 0; for (x in frame) { val a = if (x < 0) -x.toInt() else x.toInt(); if (a > fp) fp = a }
            agcPeak = maxOf(fp / 32768f, agcPeak * 0.98f)
            val g = (0.4f / agcPeak).coerceIn(1f, 10f)
            val b = ByteArray(frame.size * 2)
            for (i in frame.indices) { val v = (frame[i] * g).toInt().coerceIn(-32768, 32767); b[2 * i] = v.toByte(); b[2 * i + 1] = (v shr 8).toByte() }
            if (streaming) srv.send(106, PbWriter().bytes(1, b))
            else { pending.addLast(b); if (pending.size > 250) pending.removeFirst() }
            nFrames++
            val res = endpointer.feed(rms)
            if (!streaming && endpointer.speechStarted && endpointer.voicedMs >= Endpointer.MIN_VOICED_MS) {
                streaming = true
                while (pending.isNotEmpty()) srv.send(106, PbWriter().bytes(1, pending.removeFirst()))
            }
            if (res != Endpointer.Result.CONTINUE) {
                Log.i(TAG, "turn audio: $res after ${nFrames * 80} ms, peak level %.3f, speech started=${endpointer.speechStarted}, voiced ${endpointer.voicedMs} ms, threshold %.3f, noise floor %.3f".format(endpointer.peak, endpointer.threshold, endpointer.noiseFloor))
                when (res) {
                    Endpointer.Result.END_OF_SPEECH -> closeMic()
                    // NO_SPEECH or NOISE: no speech reached Home Assistant; cancel the request so it does not run.
                    else -> abortTurn(res.name)
                }
            }
        }
        mic.add(streamer)

        var next: String? = null; var follow = false; var convId = conversationId
        var transcript = ""; var reply = ""
        var ttsStarted = false; var ttsDone = false; var player: TtsPlayer? = null; var ended = false
        val deadline = System.currentTimeMillis() + 120_000
        try {
            while (System.currentTimeMillis() < deadline) {
                val m = withTimeoutOrNull(if (ended) 4_000 else 100_000) { inbox.receive() } ?: break
                when (m) {
                    is In.Event -> when (m.type) {
                        4 -> { closeMic(); transcript = m.data["text"].orEmpty(); _ui.value = VoiceUi(VoicePhase.PROCESSING, transcript = transcript) }
                        12 -> { closeMic(); if (_ui.value.phase == VoicePhase.LISTENING) _ui.value = _ui.value.copy(phase = VoicePhase.PROCESSING) }
                        6 -> { follow = m.data["continue_conversation"] == "1" && app.echoshow.ConfigStore.config.value.followUp; m.data["conversation_id"]?.takeIf { it.isNotBlank() }?.let { convId = it }
                            reply = m.data["speech"].orEmpty(); _ui.value = _ui.value.copy(phase = VoicePhase.RESPONDING, response = reply) }
                        8 -> ttsStarted = true
                        98 -> { ttsStarted = true; speaking = true; player = player ?: TtsPlayer() }
                        99 -> { player?.finish(); ttsDone = true; if (ended) break }
                        2 -> { ended = true; if (!ttsStarted || ttsDone) break }
                        0 -> {
                            val code = m.data["code"].orEmpty()
                            if (code == "stt-no-text-recognized" || code == "no_wake_word" || code.contains("duplicate")) { _ui.value = VoiceUi(idle()); return null }
                            throw IllegalStateException(m.data["message"] ?: "Assist error")
                        }
                    }
                    is In.Audio -> {
                        if (m.data.isNotEmpty()) { speaking = true; player = player ?: TtsPlayer(); player.write(m.data) }
                        if (m.end) { player?.finish(); ttsDone = true; if (ended) break }
                    }
                    is In.Cancelled -> { _ui.value = VoiceUi(idle()); return null }
                    else -> {}
                }
            }
        } finally { speaking = false; closeMic(); player?.release() }
        if (transcript.isNotBlank() && reply.isNotBlank()) HistoryStore.add(transcript, reply)
        if (follow) next = convId
        if (next == null) { _ui.value = VoiceUi(idle()) }
        return next
    }

    /**
     * Plays the TTS audio Home Assistant streams to us: 16 kHz, mono, 16-bit PCM. The whole clip is collected first.
     * AudioFlinger keeps a new streaming track in FS_FILLING until its buffer holds the full start threshold
     * (the buffer capacity), so the clip is padded with silence to fill the whole buffer before play(). A track that
     * stays under the threshold is disabled after ~0.6 s with "BUFFER TIMEOUT: remove(...)" and stays silent.
     */
    private class TtsPlayer {
        private val pcm = java.io.ByteArrayOutputStream()
        fun write(b: ByteArray) { pcm.write(b) }
        fun finish() {
            val data = pcm.toByteArray()
            val frames = data.size / 2
            if (frames == 0) return
            val secs = frames / 16000.0
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(data.size + 1024).setTransferMode(AudioTrack.MODE_STREAM).build()
            try {
                val n = track.write(data, 0, data.size)
                val cap = track.bufferSizeInFrames
                val padBytes = maxOf(0, cap - frames) * 2
                val padded = if (padBytes > 0) track.write(ByteArray(padBytes), 0, padBytes) else 0
                Log.i(TAG, "tts: %.2fs clip, wrote %d of %d bytes, buffer %d frames, padded %d bytes".format(secs, n, data.size, cap, padded))
                track.play()
                val end = System.currentTimeMillis() + (secs * 1000).toLong() + 10_000
                var head = 0
                while (true) {
                    head = track.playbackHeadPosition
                    if (head >= frames || System.currentTimeMillis() >= end) break
                    Thread.sleep(20)
                }
                Log.i(TAG, "tts: head %d of %d frames after %.2fs (played=%b)".format(head, frames, secs, head >= frames))
            } catch (e: Exception) { Log.w(TAG, "tts playback failed", e) }
            finally { runCatching { track.stop() }; track.release() }
        }
        fun release() {}
    }

    // ---- announcements ----
    private suspend fun announce(media: String, pre: String, startConversation: Boolean) {
        var ok = true
        try {
            _ui.value = VoiceUi(VoicePhase.RESPONDING)
            if (pre.isNotBlank()) play(pre)
            if (media.isNotBlank()) play(media)
        } catch (e: Exception) { Log.w(TAG, "announce", e); ok = false }
        server?.send(120, PbWriter().bool(1, ok))
        _ui.value = VoiceUi(idle())
        if (startConversation) run(null, "")
    }

    private suspend fun play(url: String) {
        val done = CompletableDeferred<Unit>(); val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setOnCompletionListener { done.complete(Unit) }
            mp.setOnErrorListener { _, w, _ -> done.completeExceptionally(IllegalStateException("playback error $w")); true }
            mp.setOnPreparedListener { it.start() }
            mp.setDataSource(url); mp.prepareAsync()
            withTimeoutOrNull(120_000) { done.await() }
        } finally { runCatching { mp.release() } }
    }

    private fun chime(listening: Boolean) = runCatching {
        val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 60)
        tg.startTone(if (listening) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_PROMPT, 150)
        scope.launch { delay(400); tg.release() }
    }

    companion object {
        private const val TAG = "VoiceSatellite"
        /** How long to wait after the wake word to see if another Echo (the Echo Dot) heard it too. */
        private const val ARBITRATION_MS = 700L
        /** VOICE_ASSISTANT | SPEAKER | API_AUDIO | TIMERS | ANNOUNCE | START_CONVERSATION */
        const val FLAGS = 1 or 2 or 4 or 8 or 16 or 32
        val WAKE_PHRASES = linkedMapOf("hey_jarvis" to "Hey Jarvis", "ok_nabu" to "Okay Nabu", "alexa" to "Alexa", "hey_mycroft" to "Hey Mycroft")
        val instance = MutableStateFlow<VoiceSatellite?>(null)
    }
}
