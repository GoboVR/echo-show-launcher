package app.echoshow.youtube

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.list.LazyColumn
import androidx.compose.foundation.lazy.list.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.search.SearchExtractor
import org.schabi.newpipe.extractor.exceptions.ExtractionException

/**
 * YouTube panel: search, browse results, and play videos.
 * Uses PipePipeExtractor (bundled JAR) for the YouTube backend.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YouTubePanel(active: Boolean) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<YouTubeSearchResult>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // Search when query changes (debounced) or on IME action
    LaunchedEffect(query) {
        if (query.isNotBlank()) {
            delay(500) // debounce
            scope.launch { performSearch(query, ctx) }
        } else {
            results = emptyList()
            error = null
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFF101418)),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Search bar
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, top = 16.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search YouTube", color = Color(0xFF8A97A5)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { scope.launch { performSearch(query, ctx) } }
                ),
                modifier = Modifier.fillMaxWidth(),
                colors = TextFieldDefaults.textFieldColors(
                    containerColor = Color(0xFF1A1F25),
                    focusedContainerColor = Color(0xFF1A1F25),
                    unfocusedContainerColor = Color(0xFF1A1F25),
                    cursorColor = Color.White,
                    textColor = Color.White,
                    labelColor = Color(0xFF8A97A5),
                    focusedLabelColor = Color(0xFF8A97A5),
                )
            )
        }

        // Error message
        error?.let { msg ->
            Text(msg, color = Color(0xFFFF6B6B), modifier = Modifier.padding(horizontal = 16.dp), fontSize = 14.sp)
        }

        // Results list
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White)
            }
        } else if (results.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(results, key = { it.videoId }) { result ->
                    YouTubeResultCard(result) {
                        // TODO: navigate to playback screen
                    }
                }
            }
        } else if (query.isBlank()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("YouTube", color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Light)
                    Text("Search for videos", color = Color(0xFF8A97A5), fontSize = 16.sp)
                }
            }
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No results", color = Color(0xFF8A97A5), fontSize = 16.sp)
            }
        }
    }
}

/** Search result item from YouTube. */
data class YouTubeSearchResult(
    val videoId: String,
    val title: String,
    val channel: String,
    val thumbnailUrl: String,
    val duration: String?,
    val viewCount: String?
)

/** Search YouTube using PipePipeExtractor. */
private suspend fun performSearch(query: String, ctx: Context): List<YouTubeSearchResult> {
    return withContext(Dispatchers.IO) {
        try {
            val service = ServiceList.YouTube
            val extractor: SearchExtractor = service.getSearchExtractor(query)
            val page = extractor.getInitialPage()
            val items = page.items
            val results = mutableListOf<YouTubeSearchResult>()

            for (item in items) {
                if (item is StreamInfoItem) {
                    val videoId = item.url.substringAfterLast("watch?v=")
                    val title = item.name ?: "Unknown"
                    val channel = item.uploaderName ?: "Unknown"
                    val thumbnailUrl = item.thumbnailUrl ?: ""
                    val duration = item.duration?.let { formatDuration(it) }
                    val viewCount = item.viewCount?.let { formatViewCount(it) }
                    results.add(YouTubeSearchResult(videoId, title, channel, thumbnailUrl, duration, viewCount))
                }
            }
            results
        } catch (e: ExtractionException) {
            emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }
}

private fun formatDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

private fun formatViewCount(count: Long): String {
    return when {
        count >= 1_000_000 -> "%.1fM".format(count / 1_000_000.0)
        count >= 1_000 -> "%.1fK".format(count / 1_000.0)
        else -> count.toString()
    }
}

@Composable
fun YouTubeResultCard(
    result: YouTubeSearchResult,
    onClick: () -> Unit
) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(8.dp)
            .background(Color(0xFF1A1F25), androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Thumbnail
            AsyncImage(
                url = result.thumbnailUrl,
                contentDescription = result.title,
                modifier = Modifier
                    .size(120.dp, 68.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
            )

            // Title & metadata
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp, end = 12.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    result.title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    result.channel,
                    color = Color(0xFF8A97A5),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    result.duration?.let {
                        Text(it, color = Color(0xFF8A97A5), fontSize = 11.sp)
                    }
                    result.viewCount?.let {
                        Text("$it views", color = Color(0xFF8A97A5), fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

/** Async image loading using simple HTTP + BitmapFactory (no extra deps). */
@Composable
fun AsyncImage(
    url: String,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val bitmap by produceState<ImageBitmap?>(null, url) {
        value = withContext(Dispatchers.IO) {
            try {
                val input = java.net.URL(url).openStream()
                val bmp = BitmapFactory.decodeStream(input)
                input.close()
                if (bmp != null) bmp.asImageBitmap() else null
            } catch (e: Exception) {
                null
            }
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = contentDescription,
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier.background(Color(0xFF2A2F35)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Videocam.vector,
                contentDescription = contentDescription,
                tint = Color(0xFF5A6A7A),
                modifier = Modifier.size(32.dp)
            )
        }
    }
}