package app.echoshow.youtube

import android.content.Context
import android.graphics.BitmapFactory
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.search.SearchExtractor
import org.schabi.newpipe.extractor.search.filter.FilterItem
import org.schabi.newpipe.extractor.services.youtube.search.filter.YoutubeFilters
import org.schabi.newpipe.extractor.stream.StreamInfoItem

private val Background = Color(0xFF101418)
private val CardColor = Color(0xFF1A1F25)
private val Muted = Color(0xFF8A97A5)
private val ErrorColor = Color(0xFFFF6B6B)

/**
 * YouTube panel: type a query, scroll through the matching videos and tap one to play it.
 */
@Composable
fun YouTubePanel(active: Boolean, onPlayerChange: (Boolean) -> Unit = {}) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<YouTubeSearchResult>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf<YouTubeSearchResult?>(null) }
    var hasMore by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    val session = remember { SearchSession() }
    val listState = rememberLazyListState()
    // The page bar and the small clock hide while a video is on, so nothing covers its controls.
    LaunchedEffect(playing != null) { onPlayerChange(playing != null) }
    DisposableEffect(Unit) { onDispose { onPlayerChange(false) } }
    // True while the big search field is on screen. After a search it shrinks to a small bar, so
    // the field is not in the screen any more and the keyboard cannot stay over the results.
    var editing by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val view = LocalView.current
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current

    // clearFocus() alone leaves the keyboard on screen on this old Android. The focus change is
    // applied after this call returns, so the hide is also posted to run a moment later, and the
    // window inset controller asks again for the whole IME window to go.
    fun hideKeyboard() {
        val ime = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        fun hideNow() {
            focusManager.clearFocus(force = true)
            // Focus must land on this panel and not stay free. A free focus lets the Enter of the
            // IME's search key fall on a clickable card of a page that is built ahead of time;
            // the Apps grid sits next to this page, and such a card opens an app.
            runCatching { panelFocus.requestFocus() }
            keyboard?.hide()
            ime?.hideSoftInputFromWindow(view.windowToken, 0)
            (context as? android.app.Activity)?.let { activity ->
                WindowCompat.getInsetsController(activity.window, view).hide(WindowInsetsCompat.Type.ime())
            }
        }
        hideNow()
        view.postDelayed({ hideNow() }, 120)
    }

    // Opening the field again: give it the focus and bring the keyboard back.
    LaunchedEffect(editing) {
        if (editing) {
            runCatching { field.requestFocus() }
            keyboard?.show()
        }
    }

    // One place runs the search. A new keystroke cancels the previous run, so a slow answer for an
    // old query never overwrites the results of the current one.
    LaunchedEffect(query) {
        error = null
        hasMore = false
        session.reset()
        if (query.isBlank()) {
            results = emptyList()
            loading = false
            return@LaunchedEffect
        }
        loading = true
        delay(500) // wait for the typing to stop
        when (val outcome = searchYouTube(query.trim(), session)) {
            is SearchOutcome.Ok -> {
                results = outcome.results
                hasMore = outcome.hasMore && outcome.results.isNotEmpty()
            }
            is SearchOutcome.Failed -> {
                results = emptyList()
                error = outcome.message
            }
        }
        loading = false
    }

    // A search answer holds about 20 videos. When the last cards come into view, ask the same
    // extractor for the next page and add it. snapshotFlow emits only when the visible card
    // changes, so the cards added by a load do not start another load by themselves.
    LaunchedEffect(listState, hasMore) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last ->
                if (!hasMore || loading || loadingMore || results.isEmpty()) return@collect
                if (last < results.size - 2) return@collect
                loadingMore = true
                try {
                    val forQuery = query.trim()
                    val outcome = loadMoreYouTube(session)
                    if (outcome != null && session.belongsTo(forQuery)) {
                        when (outcome) {
                            is SearchOutcome.Ok -> {
                                results = results + outcome.results
                                // An empty page with a "next" link would make this loop for ever.
                                hasMore = outcome.hasMore && outcome.results.isNotEmpty()
                            }
                            is SearchOutcome.Failed -> {
                                error = outcome.message
                                hasMore = false
                            }
                        }
                    }
                } finally {
                    // Also runs when a new search cancels this load, so the footer cannot keep a
                    // spinner that blocks every later load.
                    loadingMore = false
                }
            }
    }

    Box(Modifier.fillMaxSize().focusRequester(panelFocus).focusable()) {
    Column(
        modifier = Modifier.fillMaxSize().background(Background),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
            if (!editing) {
                // Small bar with the current search: tap it to type again.
                Row(
                    Modifier.fillMaxWidth().height(52.dp)
                        .clip(RoundedCornerShape(12.dp)).background(CardColor)
                        .clickable { editing = true }
                        .padding(start = 16.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("\uD83D\uDD0D", fontSize = 15.sp)
                    Text(
                        if (query.isBlank()) "Search YouTube" else query,
                        color = if (query.isBlank()) Muted else Color.White,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = 10.dp),
                    )
                    if (query.isNotBlank()) {
                        Text(
                            "\u2715", color = Muted, fontSize = 18.sp,
                            modifier = Modifier.clickable { query = ""; editing = true }.padding(10.dp),
                        )
                    }
                }
            } else OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search YouTube") },
                singleLine = true,
                keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Search),
                // The return key closes the field, which also puts the keyboard away.
                keyboardActions = KeyboardActions(onSearch = {
                    hideKeyboard()
                    editing = false
                }),
                modifier = Modifier.fillMaxWidth().focusRequester(field),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedContainerColor = CardColor,
                    unfocusedContainerColor = CardColor,
                    cursorColor = Color.White,
                    focusedLabelColor = Muted,
                    unfocusedLabelColor = Muted,
                    focusedBorderColor = Muted,
                    unfocusedBorderColor = Muted,
                )
            )
        }

        error?.let { msg ->
            Text(msg, color = ErrorColor, modifier = Modifier.padding(horizontal = 16.dp), fontSize = 14.sp)
        }

        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White)
            }

            results.isNotEmpty() -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(results) { result ->
                    YouTubeResultCard(result) {
                        hideKeyboard()
                        editing = false
                        playing = result
                    }
                }
                if (hasMore) item {
                    Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.Center) {
                        if (loadingMore) CircularProgressIndicator(
                            color = Color.White,
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                        ) else Text("Scroll for more", color = Muted, fontSize = 13.sp)
                    }
                }
            }

            query.isBlank() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("YouTube", color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Light)
                    Text("Search for videos", color = Muted, fontSize = 16.sp)
                }
            }

            error == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No results", color = Muted, fontSize = 16.sp)
            }
        }
    }

        playing?.let { video -> YouTubePlayerScreen(video) { playing = null } }
    }
}

/** One search result, ready to show. */
data class YouTubeSearchResult(
    val videoId: String,
    val title: String,
    val channel: String,
    val thumbnailUrl: String,
    val duration: String?,
    val viewCount: String?
)

private sealed interface SearchOutcome {
    data class Ok(val results: List<YouTubeSearchResult>, val hasMore: Boolean) : SearchOutcome
    data class Failed(val message: String) : SearchOutcome
}

/**
 * The extractor between pages. A "next page" request must go to the same extractor that answered
 * the first page, and its answer must not be mixed into the list of a newer search.
 */
private class SearchSession {
    private var extractor: SearchExtractor? = null
    private var next: Page? = null
    private var query = ""

    @Synchronized fun reset() { extractor = null; next = null; query = "" }

    @Synchronized fun start(q: String, e: SearchExtractor, first: InfoItemsPage<InfoItem>) {
        query = q; extractor = e; next = first.nextPage
    }

    @Synchronized fun take(): Pair<SearchExtractor, Page>? {
        val e = extractor ?: return null
        val p = next ?: return null
        next = null
        return e to p
    }

    @Synchronized fun setNext(p: Page?) { next = p }

    @Synchronized fun belongsTo(q: String) = q == query
}

/**
 * Run one extractor call and turn a failure into text for the panel: a library error (a missing
 * class, for one) must not take the launcher down. A cancelled call is not a failure.
 */
private fun outcomeOf(what: String, call: () -> SearchOutcome): SearchOutcome = try {
    call()
} catch (e: CancellationException) {
    throw e
} catch (e: ExtractionException) {
    SearchOutcome.Failed("YouTube could not read $what: ${e.message ?: "unknown reason"}")
} catch (e: Throwable) {
    android.util.Log.d("EchoYT", "$what: failed", e)
    SearchOutcome.Failed("YouTube failed (${e.javaClass.simpleName}): ${e.message ?: "no message"}")
}

/** Search YouTube with PipePipeExtractor. Failures are reported, not turned into "no results". */
private suspend fun searchYouTube(query: String, session: SearchSession): SearchOutcome = withContext(Dispatchers.IO) {
    outcomeOf("the results") {
        YouTubeBackend.ensureInit()
        // The extractor reads its "what content" filter from the link handler and throws
        // "we have a problem here" when there is none. The item must be the factory's own object,
        // not a new one, so take "all" (YouTube's default) out of the factory's filter tree.
        val factory = ServiceList.YouTube.searchQHFactory
        val allFilter: FilterItem = factory.availableContentFilter.filterGroups
            .flatMap { group -> group.filterItems.toList() }
            .filterNotNull()
            .firstOrNull { it.name.equals(YoutubeFilters.ALL, ignoreCase = true) }
            ?: throw ExtractionException("no \"all\" search filter in the extractor")
        val handler = factory.fromQuery(query, listOf(allFilter), null)
        // getInitialPage() only parses in this fork: the page must be fetched first, or the parser
        // reads a null document.
        val extractor = ServiceList.YouTube.getSearchExtractor(handler)
        extractor.fetchPage()
        val page = extractor.getInitialPage()
        android.util.Log.d("EchoYT", "got ${page.items.size} items for '$query', more=${page.hasNextPage()}")
        session.start(query, extractor, page)
        SearchOutcome.Ok(page.items.mapStreamItems(), page.hasNextPage())
    }
}

/** The next page of the current search. Null when the result already holds every page. */
private suspend fun loadMoreYouTube(session: SearchSession): SearchOutcome? = withContext(Dispatchers.IO) {
    val (extractor, page) = session.take() ?: return@withContext null
    try {
        outcomeOf("the next page") {
            val next = extractor.getPage(page)
            android.util.Log.d("EchoYT", "next page: ${next.items.size} more items, more=${next.hasNextPage()}")
            session.setNext(next.nextPage)
            SearchOutcome.Ok(next.items.mapStreamItems(), next.hasNextPage())
        }
    } catch (e: CancellationException) {
        session.setNext(page) // the load was cancelled, so hand the page back for the next try
        throw e
    }
}

/** Only videos: live streams and shorts have no length or view count worth showing. */
private fun List<InfoItem>.mapStreamItems(): List<YouTubeSearchResult> =
    filterIsInstance<StreamInfoItem>().map { item ->
        YouTubeSearchResult(
            videoId = videoIdOf(item.url),
            title = item.name ?: "Untitled",
            channel = item.uploaderName.orEmpty(),
            thumbnailUrl = item.thumbnailUrl.orEmpty(),
            // The extractor writes -1 when the video hides its length or view count.
            duration = item.duration.takeIf { it > 0 }?.let(::formatDuration),
            viewCount = item.viewCount.takeIf { it > 0 }?.let(::formatViewCount),
        )
    }

/** The video id from a watch, shorts or mobile link. */
private fun videoIdOf(url: String): String = when {
    url.contains("watch?v=") -> url.substringAfter("watch?v=").substringBefore('&')
    else -> url.substringAfterLast('/').substringBefore('?')
}

private fun formatDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

private fun formatViewCount(count: Long): String = when {
    count >= 1_000_000 -> "%.1fM".format(count / 1_000_000.0)
    count >= 1_000 -> "%.1fK".format(count / 1_000.0)
    else -> count.toString()
}

@Composable
fun YouTubeResultCard(result: YouTubeSearchResult, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(8.dp)
            .background(CardColor, RoundedCornerShape(12.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AsyncImage(
                url = result.thumbnailUrl,
                contentDescription = result.title,
                modifier = Modifier.size(120.dp, 68.dp).clip(RoundedCornerShape(8.dp))
            )

            Column(
                modifier = Modifier.weight(1f).padding(start = 12.dp, end = 12.dp),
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
                if (result.channel.isNotEmpty()) {
                    Text(
                        result.channel,
                        color = Muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    result.duration?.let { Text(it, color = Muted, fontSize = 11.sp) }
                    result.viewCount?.let { Text("$it views", color = Muted, fontSize = 11.sp) }
                }
            }
        }
    }
}

/** Loads a thumbnail with a plain HTTP read and BitmapFactory (no extra dependency). */
@Composable
fun AsyncImage(url: String, contentDescription: String, modifier: Modifier = Modifier) {
    val bitmap by produceState<ImageBitmap?>(null, url) {
        value = if (url.isBlank()) null else withContext(Dispatchers.IO) {
            try {
                java.net.URL(url).openStream().use { input ->
                    BitmapFactory.decodeStream(input)?.asImageBitmap()
                }
            } catch (e: Exception) {
                null
            }
        }
    }

    val image = bitmap
    if (image != null) {
        Image(bitmap = image, contentDescription = contentDescription, modifier = modifier)
    } else {
        Box(modifier.background(CardColor), contentAlignment = Alignment.Center) {
            Text("▶", color = Muted, fontSize = 24.sp)
        }
    }
}
