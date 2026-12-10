package app.echoshow.youtube

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Slider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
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

/**
 * Full-screen playback of one search result: the extractor finds the stream URLs, ExoPlayer plays
 * them. A tap shows the controls (play/pause, 10 seconds back or forward, and a seek bar); they go
 * away again after five seconds. ✕ or the back button returns to the results.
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
                problem = "Playback failed (${error.errorCodeName}). Tap ✕ and try another video."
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
    var playing by remember { mutableStateOf(true) }
    var dragging by remember { mutableStateOf(false) }

    // Follow the player while the controls are on screen. While a finger is on the seek bar the bar
    // follows the finger, not the player.
    LaunchedEffect(controls, dragging) {
        while (controls && !dragging) {
            position = player.currentPosition
            length = player.duration.coerceAtLeast(0L)
            playing = player.isPlaying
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

        problem?.let { text ->
            Text(
                text,
                color = Color.White,
                fontSize = 16.sp,
                modifier = Modifier.align(Alignment.Center)
                    .background(Color(0xCC101418))
                    .padding(horizontal = 18.dp, vertical = 12.dp),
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
                    // A 48 dp box: a tap near the glyph (not only on it) must close the video.
                    Box(
                        Modifier.size(48.dp).clickable {
                            touch++
                            onClose()
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("✕", color = Color.White, fontSize = 26.sp)
                    }
                }

                // Play or pause, and jump ten seconds either way.
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(36.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ControlButton("⏪ 10") {
                        touch++
                        player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0L))
                    }
                    Text(
                        if (playing) "⏸" else "▶",
                        color = Color.White,
                        fontSize = 44.sp,
                        modifier = Modifier.clickable {
                            touch++
                            if (player.isPlaying) player.pause() else player.play()
                        }.padding(horizontal = 12.dp),
                    )
                    ControlButton("10 ⏩") {
                        touch++
                        val end = if (player.duration > 0) player.duration else Long.MAX_VALUE
                        player.seekTo((player.currentPosition + 10_000).coerceAtMost(end))
                    }
                }

                // Time, the seek bar and the length.
                Row(
                    modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(horizontal = 22.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(clock(position), color = Color.White, fontSize = 13.sp)
                    Slider(
                        value = if (length > 0) position.coerceIn(0, length).toFloat() else 0f,
                        onValueChange = {
                            dragging = true
                            touch++
                            position = it.toLong()
                        },
                        onValueChangeFinished = {
                            player.seekTo(position)
                            dragging = false
                        },
                        valueRange = 0f..(if (length > 0) length.toFloat() else 1f),
                        modifier = Modifier.weight(1f),
                    )
                    Text(clock(length), color = Color.White, fontSize = 13.sp)
                }
            }
        }
    }
}

/** A small text button, e.g. "10 back" or "10 forward". */
@Composable
private fun ControlButton(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = Color.White,
        fontSize = 18.sp,
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp),
    )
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
