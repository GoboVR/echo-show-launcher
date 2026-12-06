package app.echoshow

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import java.io.ByteArrayInputStream

/** Domain-level ad/tracker blocker: requests to a listed host (or any subdomain of it) get an empty response. */
object AdBlock {
    @Volatile private var hosts: Set<String>? = null
    @Volatile var blocked = 0; private set

    fun load(ctx: Context) {
        if (hosts != null) return
        Thread {
            val set = HashSet<String>(8192)
            ctx.applicationContext.assets.open("adblock/hosts.txt").bufferedReader().useLines { lines ->
                lines.map { it.trim().lowercase() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { set += it }
            }
            hosts = set
        }.start()
    }

    fun isBlocked(host: String?): Boolean {
        val set = hosts ?: return false
        var h = host?.lowercase() ?: return false
        while (true) {
            if (h in set) return true
            val dot = h.indexOf('.')
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false  // never match a bare TLD
            h = h.substring(dot + 1)
        }
    }

    fun count() { blocked++ }
}

/** Cosmetic filter: hides common empty ad containers left behind after their requests are blocked. */
private const val HIDE_ADS_JS = """(function(){
if(document.getElementById('__es_noads'))return;
var s=document.createElement('style');s.id='__es_noads';
s.textContent='ins.adsbygoogle,.adsbygoogle,[id^="google_ads"],[id^="div-gpt-ad"],[id^="gpt-ad"],[data-ad-slot],[data-google-query-id],'+
'iframe[src*="doubleclick.net"],iframe[src*="googlesyndication"],iframe[id^="google_ads"],'+
'.ad-slot,.ad-container,.ad-banner,.ad-wrapper,.advert,.advertisement,.advertising,.banner-ad,.sponsored-ad,.sticky-ad,'+
'[aria-label="Advertisement"],[aria-label="advertisement"],[id*="ad-slot"],[id*="ad_slot"],[class*="adsbox"],[class*="ad-unit"],'+
'[class*="google-ad"],[class*="taboola"],[id*="taboola"],[class*="outbrain"],[id*="outbrain"]{display:none!important}';
(document.head||document.documentElement).appendChild(s);})();"""

/**
 * Small browser UI (system WebView) built from plain views: address bar, back/forward/reload,
 * close button, progress line and ad-domain blocking. Used both by the home pager panel and BrowserActivity.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class BrowserView(ctx: Context, private val onClose: () -> Unit) : LinearLayout(ctx) {
    private val web = WebView(ctx)
    private val address = EditText(ctx)
    private val progress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal)
    private var started = false
    private val loadingCover = android.widget.TextView(ctx)

    init {
        AdBlock.load(ctx)
        orientation = VERTICAL
        setBackgroundColor(Color.BLACK)
        val dp = resources.displayMetrics.density

        fun bar(label: String, click: () -> Unit) = Button(ctx).apply {
            text = label; textSize = 16f
            setTextColor(Color.WHITE); setBackgroundColor(Color.TRANSPARENT)
            minWidth = 0; minimumWidth = (44 * dp).toInt()
            setOnClickListener { click() }
        }
        address.apply {
            setSingleLine(); setTextColor(Color.WHITE); setHintTextColor(0xFF8A97A5.toInt())
            hint = "Search or enter address"; textSize = 15f
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
            setOnEditorActionListener { _, _, _ -> go(text.toString()); true }
            setOnFocusChangeListener { _, f -> if (f) post { selectAll() } }
        }
        progress.apply { max = 100; visibility = GONE }
        val top = LinearLayout(ctx).apply {
            orientation = HORIZONTAL
            setBackgroundColor(0xFF1B2128.toInt())
            gravity = Gravity.CENTER_VERTICAL
            addView(bar("✕") { onClose() })
            addView(bar("◀") { if (web.canGoBack()) web.goBack() })
            addView(bar("▶") { if (web.canGoForward()) web.goForward() })
            addView(address, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(bar("⟳") { web.reload() })
        }
        addView(top, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (46 * dp).toInt()))
        addView(progress, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (3 * dp).toInt()))
        loadingCover.apply {
            text = "Browser loading…"; setTextColor(0xFF8A97A5.toInt()); textSize = 22f
            gravity = Gravity.CENTER; setBackgroundColor(Color.BLACK)
        }
        val holder = android.widget.FrameLayout(ctx)
        holder.addView(web, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        holder.addView(loadingCover, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(holder, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportZoom(true); builtInZoomControls = true; displayZoomControls = false
            loadWithOverviewMode = true; useWideViewPort = true
        }
        web.webViewClient = object : WebViewClient() {
            private val empty = ByteArray(0)
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                if (AdBlock.isBlocked(r.url.host)) {
                    AdBlock.count()
                    return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(empty))
                }
                return null
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean =
                r.url.scheme !in setOf("http", "https", "about", "data", "blob", "file")
            override fun onPageStarted(v: WebView, url: String, icon: Bitmap?) {
                if (!address.hasFocus()) address.setText(url)
                progress.visibility = VISIBLE
            }
            override fun onPageFinished(v: WebView, url: String) {
                progress.visibility = GONE
                loadingCover.visibility = GONE
                v.evaluateJavascript(HIDE_ADS_JS, null)
            }
            override fun onPageCommitVisible(v: WebView, url: String) { loadingCover.visibility = GONE; v.evaluateJavascript(HIDE_ADS_JS, null) }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) { progress.progress = p }
        }
    }

    /** Load the start page the first time the browser is shown (so the panel costs nothing until visited). */
    fun ensureStarted(url: String? = null) {
        if (url != null) { go(url); started = true }
        else if (!started) { started = true; go("https://duckduckgo.com") }
    }

    fun go(input: String) {
        val t = input.trim()
        val url = when {
            t.isEmpty() -> return
            t.contains("://") -> t
            !t.contains(' ') && t.contains('.') -> "https://$t"
            else -> "https://duckduckgo.com/?q=" + Uri.encode(t)
        }
        web.loadUrl(url)
        address.clearFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(address.windowToken, 0)
    }

    /** Back button: go back in history. Returns false when there is nothing to go back to. */
    fun goBackIfPossible(): Boolean = if (web.canGoBack()) { web.goBack(); true } else false

    fun pause() { web.onPause(); web.pauseTimers() }
    fun resume() { web.onResume(); web.resumeTimers() }
    fun destroy() { removeView(web); web.destroy() }
}
