package app.filmmerkezi.tv.tv

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.EmbeddedPlaybackPolicy
import app.filmmerkezi.tv.core.ResolvedSource
import app.filmmerkezi.tv.core.SourceOption
import app.filmmerkezi.tv.core.StreamType
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Visible provider preparation. The site's controls and pre-roll run in its own browser session. */
internal object InteractiveEpisodePlayback {
    private const val playerOrigin = "https://x.ag2m5.cfd"
    private const val FIRST_CHROMIUM_WITH_OPTIONAL_CHAINING = 80

    internal fun needsWebViewUpdate(versionName: String?): Boolean =
        versionName?.substringBefore('.')?.toIntOrNull()?.let { it in 1 until FIRST_CHROMIUM_WITH_OPTIONAL_CHAINING } == true

    class BrowserUpdateRequired : IllegalStateException()
    class PlaylistNotReady(val foundCandidate: Boolean) : IOException()

    internal fun playablePlaylist(response: Response): Boolean {
        if (!response.isSuccessful) return false
        val lines = response.peekBody(64L * 1024).string().trimStart('\uFEFF', ' ', '\r', '\n', '\t').lineSequence()
        val tags = lines.iterator()
        return tags.hasNext() && tags.next().trimEnd() == "#EXTM3U" &&
            tags.asSequence().any { it.startsWith("#EXT-X-STREAM-INF:") || it.startsWith("#EXTINF:") }
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun resolve(context: Context, option: SourceOption, policy: EmbeddedPlaybackPolicy,
        onBlockedHost: ((String) -> Unit)? = null, onPlaylistProbe: ((String, Boolean) -> Unit)? = null): ResolvedSource? {
        require(policy.interactive && option.url == option.content.pageUrl && policy.acceptsPlayer(option.url))
        // This site's player uses optional chaining and globalThis. Older WebViews
        // can show the episode page but cannot initialize its player.
        if (Build.VERSION.SDK_INT >= 26 && needsWebViewUpdate(WebView.getCurrentWebViewPackage()?.versionName)) {
            throw BrowserUpdateRequired()
        }
        val pending = CompletableDeferred<Uri?>()
        val dialog = Dialog(context)
        val view = WebView(context)
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val notice = ClassicUi.text(context, context.getString(R.string.tv_interactive_browser_play), 20f)
        content.addView(notice)
        content.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        val page = Uri.parse(option.url)
        val userAgent = view.settings.userAgentString
        val manifestClient = NetworkPermissionGate.client(OkHttpClient.Builder()
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .followRedirects(false).callTimeout(6, TimeUnit.SECONDS).build(), "playback")
        val attempts = AtomicInteger()
        var rendererGone = false
        try {
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    request.url.scheme != "https" || request.isForMainFrame && request.url != page

                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    rendererGone = true
                    pending.complete(null)
                    return true
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                    if (request.isForMainFrame) pending.complete(null)
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                    if (request.isForMainFrame) pending.complete(null)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (url == option.url) view.evaluateJavascript(
                        "(function(){var cover=document.getElementById('videoCover');if(cover)cover.scrollIntoView({block:'center'});})()", null)
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url
                    val allowed = url.scheme == "https" && url.encodedUserInfo == null && (url.port == -1 || url.port == 443) &&
                        if (request.isForMainFrame) url == page && NetworkPermissionGate.allows(url.toString(), "plugin")
                        else listOf("player", "script", "api", "media", "image").any { NetworkPermissionGate.allows(url.toString(), it) }
                    if (!allowed) {
                        onBlockedHost?.invoke(url.host.orEmpty())
                        return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                    }
                    if (!pending.isCompleted && !request.isForMainFrame && request.method == "GET" &&
                        EmbeddedHlsPlayback.master(policy, url) && attempts.getAndIncrement() < 4) {
                        // A request being issued by WebView does not mean the CDN returned a playlist.
                        // Verify with the native transport before dismissing the browser.
                        val probe = Request.Builder().url(url.toString()).header("Accept", "*/*")
                            .header("Origin", playerOrigin).header("Referer", "$playerOrigin/")
                            .header("User-Agent", userAgent).build()
                        val playable = try {
                            manifestClient.newCall(probe).execute().use(::playablePlaylist)
                        } catch (_: IOException) {
                            false
                        }
                        onPlaylistProbe?.invoke(url.host.orEmpty(), playable)
                        if (playable) pending.complete(url)
                    }
                    return null
                }
            }
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setContentView(content)
            dialog.setOnCancelListener { pending.complete(null) }
            dialog.show()
            dialog.window?.setLayout(-1, -1)
            dialog.setOnKeyListener { _, key, event ->
                if (key != KeyEvent.KEYCODE_DPAD_CENTER && key != KeyEvent.KEYCODE_ENTER) return@setOnKeyListener false
                if (event.action == KeyEvent.ACTION_UP && view.width > 0 && view.height > 0) {
                    view.evaluateJavascript("""(function(){
                        var cover=document.getElementById('videoCover');
                        var node=cover&&cover.getClientRects().length?cover:document.getElementById('videoFrame');
                        if(!node)return null;
                        var rect=node.getBoundingClientRect();
                        return [(rect.left+rect.width/2)/innerWidth,(rect.top+rect.height/2)/innerHeight];
                    })()""") { result ->
                        if (!dialog.isShowing || pending.isCompleted || result == null || !result.startsWith("[")) return@evaluateJavascript
                        val coordinates = org.json.JSONArray(result)
                        val x = coordinates.optDouble(0)
                        val y = coordinates.optDouble(1)
                        if (x !in 0.0..1.0 || y !in 0.0..1.0) return@evaluateJavascript
                        val now = SystemClock.uptimeMillis()
                        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                            val touch = MotionEvent.obtain(now, now, action, (view.width * x).toFloat(), (view.height * y).toFloat(), 0)
                            try { view.dispatchTouchEvent(touch) } finally { touch.recycle() }
                        }
                    }
                }
                true
            }
            view.requestFocus()
            view.loadUrl(option.url)
            // A completed null means the browser was closed or its page failed.
            // Preserve that outcome separately from a preparation timeout.
            val result = withTimeoutOrNull(240_000) { Result.success(pending.await()) }
                ?: throw PlaylistNotReady(attempts.get() > 0)
            val media = result.getOrNull() ?: return null
            return ResolvedSource(option.id, option.label, media.toString(), StreamType.HLS, referer = "$playerOrigin/",
                userAgent = userAgent, headers = mapOf("Origin" to playerOrigin))
        } finally {
            pending.cancel()
            manifestClient.dispatcher.cancelAll()
            if (!rendererGone) view.stopLoading()
            content.removeView(view)
            view.destroy()
            dialog.dismiss()
        }
    }
}
