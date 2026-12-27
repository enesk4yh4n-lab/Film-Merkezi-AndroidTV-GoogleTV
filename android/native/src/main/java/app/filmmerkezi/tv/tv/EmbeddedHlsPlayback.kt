package app.filmmerkezi.tv.tv

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.view.Gravity
import android.webkit.RenderProcessGoneDetail
import android.webkit.CookieManager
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
import app.filmmerkezi.tv.core.SessionCookie
import app.filmmerkezi.tv.core.StreamType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream

internal object EmbeddedHlsPlayback {
    private val preparations = Mutex()
    private val embedPath = Regex("/v/[A-Za-z0-9_-]+")
    private val playerComponent = Regex("(?:jwplayer\\.core(?:\\.[a-z0-9-]+)*|provider\\.(?:html5|hlsjs)|polyfills\\.[a-z0-9-]+)\\.js")

    fun accepts(origin: String, address: Uri): Boolean =
        trusted(address, authority(origin)) && embedPath.matches(address.encodedPath.orEmpty()) &&
            address.encodedQuery == null && address.encodedFragment == null

    fun accepts(policy: EmbeddedPlaybackPolicy, address: Uri): Boolean = policy.acceptsPlayer(address.toString())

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
            uri.path.orEmpty().startsWith("/assets/") || (policy.profile == "dailymotion-hls-v1" &&
                Regex("/libs/player/[A-Za-z0-9_-]+\\.js").matches(uri.encodedPath.orEmpty()))
        trusted(uri, "code.jquery.com") -> uri.encodedPath == "/jquery-3.7.1.min.js"
        trusted(uri, "cdnjs.cloudflare.com") -> uri.encodedPath == "/ajax/libs/crypto-js/4.2.0/crypto-js.min.js"
        trusted(uri, "ssl.p.jwpcdn.com") -> playerComponent.matches(uri.lastPathSegment.orEmpty())
        policy.commonNetwork -> listOf("player","script","api").any { app.filmmerkezi.tv.NetworkPermissionGate.allows(uri.toString(),it) }
        else -> false
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun resolve(host: FrameLayout, option: SourceOption, policy: EmbeddedPlaybackPolicy,
        timeoutMs:Long=25_000,
        trace:((String,String,Int)->Unit)?=null,
        createView:(Context)->WebView={WebView(it)}): ResolvedSource? =
        preparations.withLock { prepare(host, option, policy, timeoutMs, createView, trace) }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun prepare(host: FrameLayout, option: SourceOption, policy: EmbeddedPlaybackPolicy,
        timeoutMs:Long, createView:(Context)->WebView, trace:((String,String,Int)->Unit)?): ResolvedSource? {
        val page = Uri.parse(option.url)
        require(accepts(policy, page))
        if(policy.commonNetwork)app.filmmerkezi.tv.NetworkPermissionGate.requireAllowed(page.toString(),"player")
        val play = when (policy.profile) {
            "dailymotion-hls-v1" -> dailymotionScript(page)
            "browser-hls-v1" -> checkNotNull(policy.recipe).script
            else -> playScript(policy.origin, page.encodedPath.orEmpty())
        }
        val found = CompletableDeferred<Uri?>()
        val context = host.context
        val view = createView(context)
        val recipeNetwork = policy.recipe?.let { recipe ->
            val post = recipe.postSuffix?.let { suffix ->
                page.buildUpon().encodedPath(page.encodedPath + suffix).clearQuery().build()
            }
            RecipeBrowserNetwork({ target ->
                target.scheme == "https" && target.encodedUserInfo == null &&
                    (target.port == -1 || target.port == 443) &&
                    listOf("player", "script", "api", "media").any { use ->
                        app.filmmerkezi.tv.NetworkPermissionGate.allows(target.toString(), use)
                    }
            },trace, post, page, recipe.script.takeIf { post != null },
                baseClient=app.filmmerkezi.tv.LegacyTls.configure(context.applicationContext,okhttp3.OkHttpClient.Builder()).build())
        }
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
                    if (policy.recipe == null || view.url == option.url) view.evaluateJavascript(play, null)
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
                    if (recipeNetwork != null) {
                        if (request.isForMainFrame && address != page) {
                            return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                        }
                        return recipeNetwork.load(request, { master(policy, it) }) { found.complete(it) }
                    }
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
            return withTimeoutOrNull(timeoutMs) { found.await() }?.let { media ->
                val now = System.currentTimeMillis()
                val sessionCookies = recipeNetwork?.sessionCookies(media) ?: CookieManager.getInstance().getCookie(media.toString()).orEmpty()
                    .split(';').mapNotNull { raw ->
                        val pair = raw.trim().split('=', limit = 2)
                        if (pair.size != 2 || pair[0].isBlank()) null else SessionCookie(
                            pair[0], pair[1], media.host.orEmpty(), "/", now + 15 * 60 * 1000L,
                            secure = true, httpOnly = false, hostOnly = true
                        )
                    }.take(32)
                val referer = "${policy.origin}/"
                ResolvedSource(option.id, option.label, media.toString(), StreamType.HLS,
                    referer = referer,
                    userAgent = view.settings.userAgentString,
                    headers = mapOf("Origin" to policy.origin, "Referer" to referer),
                    sessionCookies = sessionCookies)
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
            if (recipeNetwork != null) withContext(NonCancellable + Dispatchers.IO) {
                recipeNetwork.close()
            }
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

    private fun dailymotionScript(page: Uri): String {
        val video = page.getQueryParameter("video").orEmpty()
        val embedder = page.getQueryParameter("embedder").orEmpty()
        return """
            (function () {
                if (location.origin !== "https://geo.dailymotion.com" ||
                    location.pathname !== "/player/x7tmt.html" || document.readyState === "loading" || window.__fmDmResolveStarted) return;
                window.__fmDmResolveStarted = true;
                var expected = ${JSONObject.quote(video)};
                var embedder = ${JSONObject.quote(embedder)};
                if (!/^[A-Za-z0-9_-]{6,80}$/.test(expected) || !/^https:\/\/www\.izle7\.com\/kanal7\/izle-[0-9]+-[a-z0-9-]+\.html$/.test(embedder)) return;
                var metadata = "https://www.dailymotion.com/player/metadata/video/" + expected +
                    "?embedder=" + encodeURIComponent(embedder) + "&locale=tr-TR&client_info=dm-web-v1";
                fetch(metadata, {credentials:"include", headers:{"Accept":"application/json, text/plain, */*"}})
                    .then(function (r) { if (!r.ok) throw new Error("metadata"); return r.json(); })
                    .then(function (d) {
                        if (!d || d.access_id !== expected || !d.qualities) throw new Error("identity");
                        var rows = d.qualities.auto || [];
                        var item = rows.find(function (x) { return x && (String(x.type || "").toLowerCase().indexOf("mpegurl") >= 0 || /\.m3u8(?:[?#]|$)/i.test(x.url || "")); });
                        if (!item || !item.url) throw new Error("hls");
                        var u = new URL(item.url);
                        if (u.protocol !== "https:" || !/(^|\.)dailymotion\.com$/.test(u.hostname) ||
                            !/^\/cdn\/manifest\/video\/[A-Za-z0-9_-]+\.m3u8$/.test(u.pathname)) throw new Error("url");
                        return fetch(u.toString(), {credentials:"include", headers:{"Accept":"application/vnd.apple.mpegurl, application/x-mpegURL, */*"}});
                    }).catch(function () {});
            })();
        """.trimIndent()
    }
}
