package app.echoshow.youtube

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo

/** What the extractor found for one video: one file, or a video and an audio file to play together. */
private data class Playback(val videoUrl: String?, val audioUrl: String?, val problem: String?)

/**
 * Full-screen playback of one search result: the extractor finds the stream URLs, ExoPlayer plays
 * them. A tap on ✕ or the back button returns to the results.
 */
@Composable
fun YouTubePlayerScreen(video: YouTubeSearchResult, onClose: () -> Unit) {
    BackHandler { onClose() }

    val view = LocalView.current
    val context = LocalContext.current
    var playback by remember(video.videoId) { mutableStateOf<Playback?>(null) }

    LaunchedEffect(video.videoId) {
        val ime = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        ime?.hideSoftInputFromWindow(view.windowToken, 0)
        playback = resolveStreams(video.videoId)
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val ready = playback
        when {
            ready?.videoUrl != null -> VideoSurface(ready.videoUrl, ready.audioUrl)
            ready != null -> Text(
                ready.problem ?: "This video has no stream the app can play.",
                color = Color(0xFF8A97A5),
                fontSize = 18.sp,
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            )
            else -> Text(
                "Loading video…",
                color = Color(0xFF8A97A5),
                fontSize = 18.sp,
                modifier = Modifier.align(Alignment.Center),
            )
        }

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
            Text(
                "✕",
                color = Color.White,
                fontSize = 26.sp,
                modifier = Modifier.clickable { onClose() }.padding(start = 16.dp),
            )
        }
    }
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

        val muxed = info.videoStreams.firstOrNull {
            it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && !it.url.isNullOrBlank()
        }
        if (muxed != null) return@withContext Playback(muxed.url, null, null)

        val video = (info.videoStreams + info.videoOnlyStreams).firstOrNull { !it.url.isNullOrBlank() }
        val audio = info.audioStreams.firstOrNull { !it.url.isNullOrBlank() }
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
private fun VideoSurface(videoUrl: String, audioUrl: String?) {
    val ctx = LocalContext.current
    val player = remember { ExoPlayer.Builder(ctx).build() }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                android.util.Log.d("EchoYT", "playback error: ${error.errorCodeName}", error)
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(videoUrl, audioUrl) {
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

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            PlayerView(context).apply {
                useController = false
                this.player = player
            }
        },
        update = { view -> view.player = player },
    )
}
