package tribixbite.cleverkeys

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.ContextCompat

/**
 * Test-only host for instrumented tests of the real keyboard in a WebView field (test-gap audit
 * 2026-11-28, item 11): one WebView holding two `<textarea>`s, [TEXTAREA_A] and [TEXTAREA_B].
 * Every WebView textarea reports the same package, field id and input type, which is why the
 * keyboard's learn window has to tell them apart by their text. Debug APK only (src/debug), never
 * in a release build; it loads inline HTML, so it needs no network permission.
 *
 * It runs in its OWN process (`:webviewtest`, src/debug/AndroidManifest.xml), as a real app does.
 * In the keyboard's process every InputConnection call the keyboard made into the WebView waited
 * for the main thread it was itself holding and timed out after 2 s, so no word was ever
 * assembled (Note10+ and Saga, 2026-11-28). The test therefore reaches the page only from outside:
 * UiAutomator for taps and the textareas' text (WebView exposes each textarea as an accessibility
 * node whose view id is its HTML id), and the broadcasts below for what a page script does.
 */
class WebViewTextareaTestActivity : Activity() {

    private lateinit var webView: WebView

    /**
     * Page actions sent by the test from the instrumentation process. Registered not-exported:
     * only this app's own uid (the instrumentation runs in it) can send them.
     */
    private val commands = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                // What a page's own script does to a field: set its value, with the textarea
                // keeping focus (a button in the page would take the focus first).
                ACTION_CLEAR -> {
                    val id = intent.getStringExtra(EXTRA_TEXTAREA_ID) ?: return
                    webView.evaluateJavascript("document.getElementById('$id').value = '';", null)
                }
                ACTION_FINISH -> finish()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled") // inline test page only
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            webViewClient = WebViewClient()
            loadDataWithBaseURL(null, PAGE, "text/html", "utf-8", null)
        }
        setContentView(webView)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        ContextCompat.registerReceiver(
            this,
            commands,
            IntentFilter().apply { addAction(ACTION_CLEAR); addAction(ACTION_FINISH) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onDestroy() {
        unregisterReceiver(commands)
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        /** HTML ids of the two textareas; WebView reports them as the nodes' view id. */
        const val TEXTAREA_A = "cktest_textarea_a"
        const val TEXTAREA_B = "cktest_textarea_b"

        /** Clears the value of the textarea named by [EXTRA_TEXTAREA_ID] from JavaScript. */
        const val ACTION_CLEAR = "tribixbite.cleverkeys.test.WEBVIEW_CLEAR_TEXTAREA"

        /** Finishes the activity (the test's cleanup). */
        const val ACTION_FINISH = "tribixbite.cleverkeys.test.WEBVIEW_FINISH"
        const val EXTRA_TEXTAREA_ID = "textarea_id"

        /** Two textareas one above the other, tall enough to tap above the keyboard. */
        private const val PAGE = """<!doctype html><html><head>
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>body{margin:8px;font:16px sans-serif}textarea{display:block;width:95%;height:72px;margin:0 0 16px 0}</style>
</head><body>
<textarea id="$TEXTAREA_A" aria-label="textarea a"></textarea>
<textarea id="$TEXTAREA_B" aria-label="textarea b"></textarea>
</body></html>"""
    }
}
