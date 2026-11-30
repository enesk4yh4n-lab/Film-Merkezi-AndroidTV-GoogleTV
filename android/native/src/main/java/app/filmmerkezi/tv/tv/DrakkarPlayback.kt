package app.filmmerkezi.tv.tv

import android.annotation.SuppressLint
import android.net.Uri
import android.view.Gravity
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.ResolvedSource
import app.filmmerkezi.tv.core.SourceOption
import app.filmmerkezi.tv.core.StreamType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream

internal object DrakkarPlayback {
    private const val EMBED = "japierdolevid.com"
    private const val MEDIA = "cdn1.blueflix.top"
    private val embedPath = Regex("/v/[A-Za-z0-9_-]+")
    private val masterPath = Regex("/hls/videos/[0-9]+/master\\.m3u8")
    private val playerComponent = Regex("(?:jwplayer\\.core(?:\\.[a-z0-9-]+)*|provider\\.(?:html5|hlsjs)|polyfills\\.[a-z0-9-]+)\\.js")

    fun accepts(siteId: String, address: Uri): Boolean =
        siteId == "p021" && trusted(address, EMBED) && embedPath.matches(address.encodedPath.orEmpty()) &&
            address.encodedQuery == null && address.encodedFragment == null

    internal fun master(address: Uri): Boolean =
        trusted(address, MEDIA) && masterPath.matches(address.encodedPath.orEmpty()) &&
            !address.getQueryParameter("t").isNullOrBlank() && address.encodedFragment == null

    private fun trusted(uri: Uri, host: String) = uri.scheme == "https" && uri.encodedAuthority == host

    private fun permits(uri: Uri, page: Uri): Boolean = when {
        trusted(uri, EMBED) -> uri == page || uri.encodedPath == page.encodedPath + "/stream" ||
            uri.path.orEmpty().startsWith("/assets/")
        trusted(uri, MEDIA) -> uri.path.orEmpty().startsWith("/hls/videos/")
        trusted(uri, "code.jquery.com") -> uri.encodedPath == "/jquery-3.7.1.min.js"
        trusted(uri, "cdnjs.cloudflare.com") -> uri.encodedPath == "/ajax/libs/crypto-js/4.2.0/crypto-js.min.js"
        trusted(uri, "ssl.p.jwpcdn.com") -> playerComponent.matches(uri.lastPathSegment.orEmpty())
        else -> false
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun resolve(host: FrameLayout, option: SourceOption): ResolvedSource? {
        val page = Uri.parse(option.url)
        require(accepts(option.content.siteId, page))
        val found = CompletableDeferred<Uri?>()
        val context = host.context
        val view = WebView(context)
        val cover = FrameLayout(context)
        val loading = ClassicUi.text(context, context.getString(R.string.tv_embedded_preparing), 19f).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(ClassicUi.background)
            isFocusableInTouchMode = true
            isClickable = true
        }
        var rendererGone = false
        val poll = object : Runnable {
            override fun run() {
                if (!found.isCompleted) {
                    view.evaluateJavascript(PLAY, null)
                    view.postDelayed(this, 500)
                }
            }
        }
        try {
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
            }
            view.isFocusable = false
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    rendererGone = true
                    found.complete(null)
                    return true
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) found.complete(null)
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                    if (request.isForMainFrame) found.complete(null)
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val address = request.url
                    if (!permits(address, page)) {
                        return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                    }
                    if (!request.isForMainFrame && request.method == "GET" && master(address)) found.complete(address)
                    return null
                }
            }
            cover.addView(view, FrameLayout.LayoutParams(-1, -1))
            cover.addView(loading, FrameLayout.LayoutParams(-1, -1))
            host.addView(cover, FrameLayout.LayoutParams(-1, -1))
            loading.requestFocus()
            view.loadUrl(option.url)
            view.post(poll)
            return withTimeoutOrNull(25_000) { found.await() }?.let {
                ResolvedSource(option.id, option.label, it.toString(), StreamType.HLS)
            }
        } finally {
            found.cancel()
            view.removeCallbacks(poll)
            if (!rendererGone) view.stopLoading()
            cover.removeView(view)
            host.removeView(cover)
            view.destroy()
        }
    }

    private const val PLAY = """
        (function () {
            if (location.origin !== 'https://japierdolevid.com' || window.__fmPlayStarted) return;
            var button = document.querySelector('.jw-display-icon-display .jw-icon, .jw-display-icon-container .jw-icon-display');
            if (!button || !button.getClientRects().length || getComputedStyle(button).visibility !== 'visible') return;
            window.__fmPlayStarted = true;
            button.click();
        })()
    """
}
