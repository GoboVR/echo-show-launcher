package app.echoshow

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

/** Only used when another app opens a web link: the same browser as the home panel, full screen, in its own process. */
class BrowserActivity : ComponentActivity() {
    private lateinit var browser: BrowserView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        browser = BrowserView(this) { finish() }
        setContentView(browser)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (!browser.goBackIfPossible()) finish() }
        })
        browser.ensureStarted(intent?.data?.toString() ?: "https://duckduckgo.com")
    }

    override fun onPause() { super.onPause(); browser.pause() }
    override fun onResume() { super.onResume(); browser.resume() }
    override fun onDestroy() { browser.destroy(); super.onDestroy() }
}
