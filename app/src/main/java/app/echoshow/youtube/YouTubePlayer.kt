package app.echoshow.youtube

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream

/** What the extractor found for one video: one file, or a video and an audio file to play together. */
private data class Playback(val videoUrl: String?, val audioUrl: String?, val problem: String?)

private val Muted = Color(0xFFB8C2CC)
private val Accent = Color(0xFFE8A33D)

/**
 * Full-screen playback of one search result: the extractor finds the stream URLs, ExoPlayer plays
 * them. A tap shows the controls (play/pause, 10 seconds back or forward, and a seek bar); they go
 * away again after five seconds. The close button or the back button returns to the results.
 */
@Composable
fun YouTubePlayerScreen(video: YouTubeSearchResult, onClose: () -> Unit) {
    BackHandler { onClose() }

    val view = LocalView.current
    val context = LocalContext.current
    // One player for the whole screen: the video view and the controls both use it.
    val player = remember { ExoPlayer.Builder(context).build() }
    // A stream can break after it was picked (a codec the device cannot decode, for one). Say so,
    // instead of leaving a black screen with no explanation.
    var problem by remember(video.videoId) { mutableStateOf<String?>(null) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                android.util.Log.d("EchoYT", "playback error: ${error.errorCodeName}", error)
                problem = describe(error)
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    var playback by remember(video.videoId) { mutableStateOf<Playback?>(null) }
    LaunchedEffect(video.videoId) {
        val ime = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        ime?.hideSoftInputFromWindow(view.windowToken, 0)
        val found = resolveStreams(video.videoId)
        playback = found
        if (found.videoUrl != null) {
            setSource(player, context, found.videoUrl, found.audioUrl)
        }
    }

    // The controls: shown by a tap, hidden again after five seconds without one.
    var controls by remember { mutableStateOf(true) }
    var touch by remember { mutableIntStateOf(0) }
    var position by remember { mutableLongStateOf(0) }
    var length by remember { mutableLongStateOf(0) }
    // What the player was told to do, not what it is doing right now: during a seek it stops
    // playing for a moment while it fetches the new place, and the button must not say "paused".
    var wantsPlay by remember { mutableStateOf(true) }
    var buffering by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }

    // Follow the player while the controls are on screen. While a finger is on the seek bar the bar
    // follows the finger, not the player.
    LaunchedEffect(controls, dragging) {
        while (controls && !dragging) {
            position = player.currentPosition
            length = player.duration.coerceAtLeast(0L)
            wantsPlay = player.playWhenReady
            buffering = player.playbackState == Player.STATE_BUFFERING
            delay(400)
        }
    }
    LaunchedEffect(controls, touch) {
        if (!controls) return@LaunchedEffect
        delay(5000)
        if (!dragging) controls = false
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures {
                    controls = !controls
                    touch++
                }
            },
    ) {
        val ready = playback
        when {
            ready?.videoUrl != null -> VideoSurface(player)
            ready != null -> Text(
                ready.problem ?: "This video has no stream the app can play.",
                color = Muted,
                fontSize = 18.sp,
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            )
            else -> Text(
                "Loading video…",
                color = Muted,
                fontSize = 18.sp,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        AnimatedVisibility(
            visible = controls,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(200)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000))) {
                // Title and close button.
                Row(
                    modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        video.title,
                        color = Color.White,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    CloseButton {
                        touch++
                        onClose()
                    }
                }

                // Play or pause, and jump ten seconds either way. Hidden while a problem
                // message covers the middle of the screen: these buttons do nothing then.
                if (problem == null) {
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(30.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SkipButton(back = true) {
                            touch++
                            player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0L))
                        }
                        PlayPauseButton(
                            playing = wantsPlay,
                            buffering = buffering,
                        ) {
                            touch++
                            if (player.playWhenReady) player.pause() else player.play()
                            wantsPlay = player.playWhenReady
                        }
                        SkipButton(back = false) {
                            touch++
                            val end = if (player.duration > 0) player.duration else Long.MAX_VALUE
                            player.seekTo((player.currentPosition + 10_000).coerceAtMost(end))
                        }
                    }
                }

                // Time, the seek bar and the length.
                Row(
                    modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(horizontal = 22.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(clock(position), color = Color.White, fontSize = 13.sp)
                    Box(
                        modifier = Modifier.weight(1f).height(44.dp)
                            .then(
                                if (length > 0) {
                                    Modifier.pointerInput(length) {
                                        seekGestures(
                                            length = { length },
                                            onMove = { position = it; dragging = true },
                                            onRelease = { target ->
                                                dragging = false
                                                touch++
                                                player.seekTo(target)
                                                android.util.Log.d("EchoYT", "seek to ${target / 1000}s of ${length / 1000}s")
                                            },
                                        )
                                    }
                                } else {
                                    Modifier
                                },
                            ),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        val fraction = if (length > 0) {
                            (position.toFloat() / length).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        Canvas(Modifier.fillMaxWidth().height(24.dp)) {
                            val y = size.height / 2
                            val line = 4.dp.toPx()
                            drawLine(
                                Color(0x59FFFFFF),
                                Offset(0f, y),
                                Offset(size.width, y),
                                strokeWidth = line,
                                cap = StrokeCap.Round,
                            )
                            if (fraction > 0f) {
                                drawLine(
                                    Accent,
                                    Offset(0f, y),
                                    Offset(size.width * fraction, y),
                                    strokeWidth = line,
                                    cap = StrokeCap.Round,
                                )
                            }
                            drawCircle(
                                Color.White,
                                radius = if (dragging) 9.dp.toPx() else 7.dp.toPx(),
                                center = Offset(size.width * fraction, y),
                            )
                        }
                    }
                    Text(clock(length), color = Color.White, fontSize = 13.sp)
                }
            }
        }

        // Last, so the message sits above the controls and nothing shows through it.
        problem?.let { text ->
            Text(
                text,
                color = Color.White,
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center)
                    .padding(horizontal = 40.dp)
                    .background(Color(0xF014181C))
                    .padding(horizontal = 22.dp, vertical = 16.dp),
            )
        }
    }
}

/**
 * Plain words for the failures people actually meet, instead of the player's own error names.
 * The long ones say why YouTube refused the video, because that is what the app can find out.
 */
private fun describe(error: PlaybackException): String {
    // The controls hide after five seconds, so say how to get the cross back.
    val back = " Tap the screen, then ✕, and try another video."
    return when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> {
            val code = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            when (code) {
                403 -> "YouTube will not send this video to the app. Some videos need a sign-in." + back
                404 -> "YouTube has no file for this video any more." + back
                null -> "YouTube refused to send this video." + back
                else -> "YouTube refused to send this video (error $code)." + back
            }
        }
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "The Show cannot reach YouTube. Check the Wi-Fi, then tap the video again."
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ->
            "The Show cannot play the picture in this video." + back
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
            "YouTube sent this video in a file the app cannot read." + back
        else -> "This video did not play (${error.errorCodeName})." + back
    }
}

/**
 * The seek bar takes the touch itself, so a tap and a drag behave the same way: the bar follows
 * the finger, and the video jumps to the place where the finger left the bar.
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.seekGestures(
    length: () -> Long,
    onMove: (Long) -> Unit,
    onRelease: (Long) -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        fun at(x: Float): Long =
            ((x / size.width).coerceIn(0f, 1f) * length()).toLong()

        var target = at(down.position.x)
        onMove(target)
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull() ?: break
            if (change.changedToUpIgnoreConsumed()) break
            if (change.positionChanged()) {
                target = at(change.position.x)
                onMove(target)
                change.consume()
            }
        }
        onRelease(target)
    }
}

/** A round box with a drawn play triangle, pause bars or a loading ring. */
@Composable
private fun PlayPauseButton(playing: Boolean, buffering: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(64.dp).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (buffering) {
            CircularProgressIndicator(
                modifier = Modifier.size(34.dp),
                color = Color.White,
                strokeWidth = 3.dp,
            )
        } else {
            Canvas(Modifier.size(30.dp)) {
                if (playing) {
                    val bar = size.width * 0.26f
                    drawRect(Color.White, Offset(size.width * 0.08f, 0f), Size(bar, size.height))
                    drawRect(Color.White, Offset(size.width * 0.66f, 0f), Size(bar, size.height))
                } else {
                    drawPath(
                        Path().apply {
                            moveTo(0f, 0f)
                            lineTo(size.width, size.height / 2f)
                            lineTo(0f, size.height)
                            close()
                        },
                        Color.White,
                    )
                }
            }
        }
    }
}

/** Ten seconds back or forward: a drawn arrow and the number 10. */
@Composable
private fun SkipButton(back: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(64.dp).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (back) Arrow(left = true)
            Text("10", color = Color.White, fontSize = 16.sp)
            if (!back) Arrow(left = false)
        }
    }
}

/** A small filled triangle that points left or right. */
@Composable
private fun Arrow(left: Boolean) {
    Canvas(Modifier.size(11.dp)) {
        drawPath(
            Path().apply {
                if (left) {
                    moveTo(size.width, 0f)
                    lineTo(0f, size.height / 2f)
                    lineTo(size.width, size.height)
                } else {
                    moveTo(0f, 0f)
                    lineTo(size.width, size.height / 2f)
                    lineTo(0f, size.height)
                }
                close()
            },
            Color.White,
        )
    }
}

/** A drawn cross, in a 48 dp box so a tap near it still closes the video. */
@Composable
private fun CloseButton(onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(20.dp)) {
            val stroke = 2.5.dp.toPx()
            drawLine(Color.White, Offset(0f, 0f), Offset(size.width, size.height), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(Color.White, Offset(size.width, 0f), Offset(0f, size.height), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

/** Minutes and seconds, or hours, minutes and seconds for a long video. */
private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0L)
    val h = s / 3600
    val m = (s % 3600) / 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s % 60) else "%d:%02d".format(m, s % 60)
}

/** The video and sound files, played as one thing. */
@OptIn(UnstableApi::class)
private fun setSource(player: ExoPlayer, ctx: Context, videoUrl: String, audioUrl: String?) {
    val factory = DefaultDataSource.Factory(ctx)
    val videoSource = ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(videoUrl))
    val source = if (audioUrl != null) {
        val audioSource = ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(audioUrl))
        MergingMediaSource(videoSource, audioSource)
    } else {
        videoSource
    }
    player.setMediaSource(source)
    player.prepare()
    player.playWhenReady = true
}

/**
 * A single file with sound is tried first, because this device is small. Otherwise the video and
 * the audio files are played together, which is how YouTube serves most videos now.
 */
private suspend fun resolveStreams(videoId: String): Playback = withContext(Dispatchers.IO) {
    try {
        YouTubeBackend.ensureInit()
        val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
        android.util.Log.d(
            "EchoYT",
            "video $videoId: muxed=" + info.videoStreams.joinToString { "${it.itag}/${it.deliveryMethod}/${it.resolution}" } +
                " videoOnly=" + info.videoOnlyStreams.joinToString { "${it.itag}/${it.deliveryMethod}/${it.resolution}" } +
                " audio=" + info.audioStreams.joinToString { "${it.itag}/${it.deliveryMethod}" },
        )

        // This Show has hardware decoders for H.264 and HEVC only; there is no hardware for VP9
        // or AV1. YouTube lists its 2160p AV1 stream first, so taking the first stream gave a
        // black screen (the decoder failed). Take H.264, up to 1080p, and AAC sound.
        fun avc(s: VideoStream) = s.codec.startsWith("avc")
        fun hevc(s: VideoStream) = s.codec.startsWith("hev") || s.codec.startsWith("hvc")

        val muxed = info.videoStreams.firstOrNull {
            it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && !it.url.isNullOrBlank() && avc(it)
        }
        if (muxed != null) return@withContext Playback(muxed.url, null, null)

        val usable = (info.videoStreams + info.videoOnlyStreams).filter {
            !it.url.isNullOrBlank() && (it.height <= 0 || it.height <= 1080)
        }
        val video = usable.filter(::avc).maxByOrNull { it.height } ?: usable.firstOrNull(::hevc)
        val audio = info.audioStreams.firstOrNull { !it.url.isNullOrBlank() && it.codec.startsWith("mp4a") }
            ?: info.audioStreams.firstOrNull { !it.url.isNullOrBlank() }
        android.util.Log.d("EchoYT", "picked ${video?.codec}/${video?.height}p + ${audio?.codec}")
        when {
            video != null && audio != null -> Playback(video.url, audio.url, null)
            video != null -> Playback(video.url, null, null)
            else -> Playback(null, null, "This video has no stream the app can play (YouTube may want a token).")
        }
    } catch (t: Throwable) {
        android.util.Log.d("EchoYT", "video $videoId failed", t)
        Playback(null, null, "Could not load the video (${t.javaClass.simpleName}: ${t.message ?: "no message"}).")
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoSurface(player: ExoPlayer) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            PlayerView(context).apply {
                useController = false   // the Compose controls above drive the player
                this.player = player
            }
        },
        update = { view -> view.player = player },
    )
}
