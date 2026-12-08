package app.filmmerkezi.tv.tv

import android.annotation.SuppressLint
import android.content.Context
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
import app.filmmerkezi.tv.core.EmbeddedPlaybackPolicy
import app.filmmerkezi.tv.core.ResolvedSource
import app.filmmerkezi.tv.core.SourceOption
import app.filmmerkezi.tv.core.StreamType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream

internal object EmbeddedHlsPlayback {
    private val embedPath = Regex("/v/[A-Za-z0-9_-]+")
    private val playerComponent = Regex("(?:jwplayer\\.core(?:\\.[a-z0-9-]+)*|provider\\.(?:html5|hlsjs)|polyfills\\.[a-z0-9-]+)\\.js")

    fun accepts(origin: String, address: Uri): Boolean =
        trusted(address, authority(origin)) && embedPath.matches(address.encodedPath.orEmpty()) &&
            address.encodedQuery == null && address.encodedFragment == null

    internal fun master(policy: EmbeddedPlaybackPolicy, address: Uri): Boolean =
        allowsMedia(policy, address) && policy.isMasterPath(address.encodedPath) &&
            policy.playlistQuery?.let { !address.getQueryParameter(it).isNullOrBlank() } != false

    private fun trusted(uri: Uri, host: String) = uri.scheme == "https" && uri.encodedAuthority == host
    private fun authority(origin: String) = origin.removePrefix("https://")
    private fun allowsMedia(policy: EmbeddedPlaybackPolicy, uri: Uri) =
        uri.encodedFragment == null && policy.allowsMedia(uri.scheme, uri.encodedAuthority, uri.encodedPath)

    private fun permits(policy: EmbeddedPlaybackPolicy, uri: Uri, page: Uri): Boolean = when {
        allowsMedia(policy, uri) -> true
        trusted(uri, authority(policy.origin)) -> uri == page || uri.encodedPath == page.encodedPath + "/stream" ||
            uri.path.orEmpty().startsWith("/assets/")
        trusted(uri, "code.jquery.com") -> uri.encodedPath == "/jquery-3.7.1.min.js"
        trusted(uri, "cdnjs.cloudflare.com") -> uri.encodedPath == "/ajax/libs/crypto-js/4.2.0/crypto-js.min.js"
        trusted(uri, "ssl.p.jwpcdn.com") -> playerComponent.matches(uri.lastPathSegment.orEmpty())
        policy.commonNetwork -> listOf("player","script","api").any { app.filmmerkezi.tv.NetworkPermissionGate.allows(uri.toString(),it) }
        else -> false
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun resolve(host: FrameLayout, option: SourceOption, policy: EmbeddedPlaybackPolicy,
        timeoutMs:Long=25_000,
        createView:(Context)->WebView={WebView(it)}): ResolvedSource? {
        val page = Uri.parse(option.url)
        require(accepts(policy.origin, page))
        if(policy.commonNetwork)app.filmmerkezi.tv.NetworkPermissionGate.requireAllowed(page.toString(),"player")
        val play = playScript(policy.origin, page.encodedPath.orEmpty())
        val found = CompletableDeferred<Uri?>()
        val context = host.context
        val view = createView(context)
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
                    view.evaluateJavascript(play, null)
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
                    if(policy.commonNetwork&&!listOf("player","script","api","media").any{app.filmmerkezi.tv.NetworkPermissionGate.allows(address.toString(),it)})
                        return WebResourceResponse("text/plain","UTF-8",403,"Blocked",emptyMap(),ByteArrayInputStream(byteArrayOf()))
                    if (!(if (request.isForMainFrame) address == page else permits(policy, address, page))) {
                        return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                    }
                    if (!request.isForMainFrame && request.method == "GET" && master(policy, address)) found.complete(address)
                    return null
                }
            }
            cover.addView(view, FrameLayout.LayoutParams(-1, -1))
            cover.addView(loading, FrameLayout.LayoutParams(-1, -1))
            host.addView(cover, FrameLayout.LayoutParams(-1, -1))
            loading.requestFocus()
            view.loadUrl(option.url)
            view.post(poll)
            return withTimeoutOrNull(timeoutMs) { found.await() }?.let {
                ResolvedSource(option.id, option.label, it.toString(), StreamType.HLS)
            }
        } finally {
            found.cancel()
            view.removeCallbacks(poll)
            if (!rendererGone) {
                view.stopLoading()
                view.onPause()
                view.webViewClient=WebViewClient()
            }
            cover.removeView(view)
            host.removeView(cover)
            view.removeAllViews()
            view.destroy()
        }
    }

    private fun playScript(origin: String, path: String) = """
        (function () {
            if (location.origin !== ${JSONObject.quote(origin)} || location.pathname !== ${JSONObject.quote(path)} ||
                window.__fmPlayStarted) return;
            var button = document.querySelector('.jw-display-icon-display .jw-icon, .jw-display-icon-container .jw-icon-display');
            if (!button || !button.getClientRects().length || getComputedStyle(button).visibility !== 'visible') return;
            window.__fmPlayStarted = true;
            button.click();
        })()
    """.trimIndent()
}
