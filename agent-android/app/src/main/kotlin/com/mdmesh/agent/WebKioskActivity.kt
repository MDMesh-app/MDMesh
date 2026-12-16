package com.mdmesh.agent

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.proto.webKioskUrl
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.net.URI
import javax.inject.Inject

/**
 * A website kiosk ([com.mdmesh.proto.KioskApplyPayload.webUrl]): the page full screen in a [WebView]. The kiosk
 * launcher opens and reopens it like a single-app kiosk's app, so lock task, the crash-loop hold and the ways out of
 * kiosk are the same.
 *
 * The page stays on its site: a link or form to another origin, or to anything but https, does nothing, and Back goes
 * back in the page's history, never out of it. A page that can't load (no network yet after a restart, or the site
 * answering with a server error) is tried again every 10 seconds.
 * The activity closes when its kiosk ends or stops showing a website, and loads the new site when the kiosk's
 * changes.
 */
@AndroidEntryPoint
class WebKioskActivity : ComponentActivity() {

    @Inject lateinit var applier: KioskApplier

    /** Read on WebView's own thread too ([WebViewClient.shouldInterceptRequest]). */
    @Volatile private var url = ""
    private var web: WebView? = null
    private val main = Handler(Looper.getMainLooper())
    private val retry = Runnable { web?.reload() }

    /** The page's main frame failed to load: tried again after [RETRY_MS] until it loads. */
    private var failed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        url = intent.getStringExtra(EXTRA_URL) ?: return finish()
        open(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web?.takeIf { it.canGoBack() }?.goBack()
            }
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                applier.shown().map { it?.webKioskUrl() }.distinctUntilChanged().collect { shown ->
                    when (shown) {
                        null -> finish()
                        url -> Unit
                        else -> load(shown)
                    }
                }
            }
        }
    }

    /** Opened again by the launcher: the same site keeps its page; another one is loaded. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_URL)?.takeIf { it != url }?.let(::load)
    }

    private fun load(next: String) {
        url = next
        web?.loadUrl(next)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web?.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        web?.onResume()
    }

    override fun onPause() {
        web?.onPause()
        // A sign-in survives a restart that comes before WebView writes its cookies itself.
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacks(retry)
        web?.destroy()
        web = null
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun open(saved: Bundle?) {
        val view = WebView(this)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
        }
        view.webViewClient = Client()
        // The default client shows the page's alert, confirm and prompt dialogs.
        view.webChromeClient = WebChromeClient()
        web = view
        val root = FrameLayout(this).apply { addView(view) }
        // Clear of the system bars, the cutout and the keyboard: the agent targets API 35, so Android 15+ draws the
        // activity edge to edge, and a field typed in must stay above the keyboard.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val clear = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime(),
            )
            v.setPadding(clear.left, clear.top, clear.right, clear.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root)
        // Focused from the start: a barcode scanner that types like a keyboard loses no character to focusing the view.
        view.requestFocus()
        if (saved == null || view.restoreState(saved) == null) view.loadUrl(url)
    }

    private inner class Client : WebViewClient() {

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            leavesSite(request)

        /**
         * WebView asks [shouldOverrideUrlLoading] only for a GET: a form that posts to another site is stopped here,
         * before it is sent. A 204 answer leaves the page where it is.
         */
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            if (leavesSite(request)) stayHere() else null

        private fun leavesSite(request: WebResourceRequest): Boolean {
            val to = request.url
            return request.isForMainFrame && !WebKioskRules.sameSite(url, to.scheme, to.host, to.port)
        }

        override fun onPageStarted(view: WebView, address: String?, favicon: Bitmap?) {
            failed = false
            main.removeCallbacks(retry)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) retryLater()
        }

        /** The site is down or restarting (a 5xx for the page itself): tried again, like a page without network. */
        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame && response.statusCode >= SERVER_ERROR) retryLater()
        }

        override fun onPageFinished(view: WebView, address: String?) {
            if (!failed) main.removeCallbacks(retry)
        }

        private fun retryLater() {
            failed = true
            main.removeCallbacks(retry)
            main.postDelayed(retry, RETRY_MS)
        }

        /** The page's renderer died: close, so the launcher opens the site afresh (and holds if it keeps dying). */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (web === view) {
                web = null
                view.destroy()
                finish()
            }
            return true
        }
    }

    companion object {
        private const val EXTRA_URL = "com.mdmesh.agent.WEB_KIOSK_URL"
        private const val RETRY_MS = 10_000L
        private const val SERVER_ERROR = 500
        private const val NO_CONTENT = 204

        private fun stayHere() = WebResourceResponse("text/plain", "utf-8", NO_CONTENT, "No Content", emptyMap(), null)

        fun intent(context: Context, url: String): Intent =
            Intent(context, WebKioskActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/** Where a website kiosk may go. */
internal object WebKioskRules {

    /**
     * An address with [scheme], [host] and [port] (-1: none) is on the kiosk's site: https, with the host and port of
     * [kiosk] (an https address). The parts come as WebView parsed them, so an address [URI] would refuse still counts.
     */
    fun sameSite(kiosk: String, scheme: String?, host: String?, port: Int): Boolean {
        val site = runCatching { URI(kiosk) }.getOrNull() ?: return false
        return scheme.equals("https", ignoreCase = true) && !host.isNullOrEmpty() &&
            host.equals(site.host, ignoreCase = true) && orHttps(port) == orHttps(site.port)
    }

    private fun orHttps(port: Int): Int = if (port == -1) HTTPS_PORT else port

    private const val HTTPS_PORT = 443
}
