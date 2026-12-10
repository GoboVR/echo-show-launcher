package app.echoshow.youtube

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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo

/**
 * Full-screen playback of one search result: the extractor finds a stream URL, ExoPlayer plays it.
 * A tap on ✕ or the back button returns to the results.
 */
@OptIn(UnstableApi::class)
@Composable
fun YouTubePlayerScreen(video: YouTubeSearchResult, onClose: () -> Unit) {
    BackHandler { onClose() }

    var url by remember(video.videoId) { mutableStateOf<String?>(null) }
    var message by remember(video.videoId) { mutableStateOf("Loading video…") }

    LaunchedEffect(video.videoId) {
        val found = playableUrl(video.videoId)
        if (found == null) {
            message = "This video has no stream the app can play (YouTube may ask for a token)."
        } else {
            url = found
            message = ""
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val direct = url
        if (direct != null) {
            VideoSurface(direct)
        } else {
            Text(
                message,
                color = Color(0xFF8A97A5),
                fontSize = 18.sp,
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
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
 * The URL of the video itself, with its sound. Progressive (a single muxed file) is tried first
 * because this device is small; a DASH video stream is the fallback when only that is offered.
 */
private suspend fun playableUrl(videoId: String): String? = withContext(Dispatchers.IO) {
    try {
        YouTubeBackend.ensureInit()
        val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
        val withUrl = info.videoStreams.filter { !it.url.isNullOrBlank() }
        android.util.Log.d(
            "EchoYT",
            "video $videoId streams: " +
                info.videoStreams.joinToString { "${it.deliveryMethod}/${it.resolution}/${it.itag}" },
        )
        val chosen = withUrl.firstOrNull { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            ?: withUrl.firstOrNull { it.deliveryMethod == DeliveryMethod.DASH }
        chosen?.url
    } catch (t: Throwable) {
        android.util.Log.d("EchoYT", "video $videoId failed", t)
        null
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoSurface(url: String) {
    val ctx = LocalContext.current
    val player = remember {
        ExoPlayer.Builder(ctx).build().apply { playWhenReady = true }
    }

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

    LaunchedEffect(url) {
        player.setMediaItem(MediaItem.fromUri(url))
        player.prepare()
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
