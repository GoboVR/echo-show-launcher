package app.echoshow

import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

/**
 * Muted, looping, shuffled aerial videos. Kept deliberately light for a 1 GB device:
 * small buffers, a capped playlist, no controller UI, and it pauses whenever the
 * screen is not showing it or the activity is not resumed.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoBackground(clips: List<Clip>, play: () -> Boolean, enabled: Boolean = true, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    // The caller passes a lambda so that the page state is read here, inside this small composable.
    val playing by remember(play) { androidx.compose.runtime.derivedStateOf { play() } }
    val player = remember {
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(10_000, 25_000, 1_500, 3_000)
            .build()
        ExoPlayer.Builder(ctx).setLoadControl(load).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ALL
        }
    }

    // Consecutive playback errors (offline, bad URL): skip ahead with a growing delay instead of spinning.
    var errors by remember { mutableIntStateOf(0) }
    // Watchdog for a clip whose first frame never shows (seen after the player is restarted): skip it.
    var clipStartedAt by remember { mutableLongStateOf(0L) }
    var gotFrame by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                clipStartedAt = android.os.SystemClock.elapsedRealtime(); gotFrame = false
            }

            override fun onPlayerError(error: PlaybackException) {
                errors++
            }

            override fun onRenderedFirstFrame() {
                gotFrame = true
                errors = 0
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(playing, enabled) {
        while (enabled && playing) {
            delay(2_000)
            val waited = android.os.SystemClock.elapsedRealtime() - clipStartedAt
            if (!gotFrame && player.playWhenReady && player.mediaItemCount > 1 && clipStartedAt > 0 && waited > 8_000) {
                clipStartedAt = android.os.SystemClock.elapsedRealtime()
                player.seekToNextMediaItem()
                player.prepare()
            }
        }
    }
    LaunchedEffect(errors) {
        if (errors > 0) {
            delay((3_000L * errors).coerceAtMost(30_000L))
            if (player.mediaItemCount > 0) {
                player.seekToNextMediaItem()
                player.prepare()
            }
        }
    }

    // The player and its surface are never rebuilt: "disabled" just stops playback and drops the playlist
    // (no network use, black shutter shows), and enabling again loads the playlist into the same player.
    LaunchedEffect(clips, enabled) {
        if (enabled) {
            val items = clips.shuffled().take(30).map { MediaItem.fromUri(it.url) }
            player.setMediaItems(items)
            player.prepare()
        } else {
            player.stop()
            player.clearMediaItems()
        }
    }

    val owner = LocalLifecycleOwner.current
    var resumed by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumed = true
            if (event == Lifecycle.Event.ON_PAUSE) resumed = false
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(playing, resumed, enabled) { player.playWhenReady = enabled && playing && resumed }

    AndroidView(
        modifier = modifier,
        factory = { c ->
            PlayerView(c).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                setShutterBackgroundColor(AndroidColor.BLACK)
                this.player = player
            }
        },
    )
}
