package app.filmmerkezi.tv.updates

import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.addon.DizipalizmEntry
import app.filmmerkezi.tv.NativeMainActivity
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.pluginapi.PluginHost
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DizipalDirectPlaybackTest {
    @Test fun directPageHttpProbe() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(arguments.getString("p021HttpProbe") == "yes")
        val raw = arguments.getString("p021HttpRaw") == "yes"
        val ctx = ins.targetContext
        check(ctx.packageName.endsWith(".qa"))
        val url = "https://japierdolevid.com/v/qatxl9i3E2N"
        val activity = ins.startActivitySync(Intent(ctx, NativeMainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
        try {
            lateinit var display: android.widget.TextView
            val heading = "P021 · Android düz HTTP denemesi\n\nGET $url\n\n"
            ins.runOnMainSync {
                display = android.widget.TextView(activity).apply {
                    gravity = if (raw) android.view.Gravity.START else android.view.Gravity.CENTER
                    setBackgroundColor(0xff111923.toInt())
                    setTextColor(android.graphics.Color.WHITE)
                    textSize = if (raw) 16f else 22f
                    if (raw) {
                        typeface = android.graphics.Typeface.MONOSPACE
                        val inset = (24 * resources.displayMetrics.density).toInt()
                        setPadding(inset, inset, inset, inset)
                    }
                    text = heading + "Yanıt bekleniyor…"
                }
                val content = if (raw) android.widget.ScrollView(activity).apply {
                    isFocusable = true
                    addView(display)
                } else display
                activity.setContentView(content)
                if (raw) content.requestFocus()
            }
            val report = JSONObject().put("androidApi", android.os.Build.VERSION.SDK_INT)
                .put("abi", android.os.Build.SUPPORTED_ABIS.first()).put("method", "GET").put("url", url)
                .put("transport", "ProviderNetwork").put("webView", false)
            val text = try {
                val response = kotlinx.coroutines.runBlocking { ProviderNetwork(ctx).request(WebRequest(url)) }
                val contentType = response.headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value
                report.put("httpCode", response.code).put("contentType", contentType)
                    .put("bodyChars", response.body.length).put("rawBody", raw)
                val status = "HTTP ${response.code}\n${contentType.orEmpty()}"
                if (raw) {
                    File(ctx.getExternalFilesDir(null), "p021-http-response.html.txt").writeText(response.body)
                    "$status\n\n${response.body}"
                } else {
                    val count = Regex("\\.m3u8(?![a-z0-9])", RegexOption.IGNORE_CASE).findAll(response.body).count()
                    report.put("m3u8Mentions", count)
                    "$status\n.m3u8 eşleşmesi: $count"
                }
            } catch (error: DataFailure) {
                report.put("httpCode", error.httpCode ?: JSONObject.NULL)
                    .put("errorKind", error.kind.name).put("stage", error.stage)
                "${error.httpCode?.let { "HTTP $it" } ?: "Ağ hatası"}\n${error.message}"
            }
            File(ctx.getExternalFilesDir(null), "p021-http-probe.json").writeText(report.toString(2))
            ins.runOnMainSync { display.text = heading + if (raw) text else "$text\n\nWebView ve JavaScript kullanılmadı." }
            if (arguments.getString("p021ShowHttp") == "yes") SystemClock.sleep(if (raw) 300000 else 90000)
        } finally {
            ins.runOnMainSync { activity.finish() }
        }
    }

    @Test fun directPageToNativePlaybackTrial() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(arguments.getString("p021PageTrial") == "yes")
        val visible = arguments.getString("p021PageVisible") == "yes"
        val loadingCover = arguments.getString("p021NativeCover") == "yes"
        val manual = arguments.getString("p021PageManual") == "yes"
        val autoClick = arguments.getString("p021PageAutoClick") == "yes"
        check(!manual || visible && !loadingCover)
        check(!autoClick || visible && !manual)
        val ctx = ins.targetContext
        check(ctx.packageName.endsWith(".qa"))
        val activity = ins.startActivitySync(Intent(ctx, NativeMainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
        val master = java.util.concurrent.CompletableFuture<String>()
        val browserStages = java.util.concurrent.CopyOnWriteArrayList<String>()
        val playClickScript = if (autoClick) """(() => {
            if (location.origin !== 'https://japierdolevid.com' || location.pathname !== '/v/qatxl9i3E2N') return 'wrong-page';
            if (window.__fmQaPlayClicked) return 'already-clicked';
            var icon = document.querySelector('.jw-display-icon-display .jw-icon, .jw-display-icon-container .jw-icon-display');
            if (!icon || !icon.getClientRects().length || getComputedStyle(icon).visibility !== 'visible') return 'waiting-for-play';
            window.__fmQaPlayClicked = true;
            icon.click();
            return 'clicked';
        })()""" else null
        fun observeMaster(uri: android.net.Uri) {
            if (uri.scheme == "https" && uri.host == "cdn1.blueflix.top" &&
                uri.path == "/hls/videos/17610/master.m3u8" && !uri.getQueryParameter("t").isNullOrBlank()) {
                master.complete(uri.toString())
            }
        }
        var browser: android.webkit.WebView? = null
        var hostView: android.widget.FrameLayout? = null
        val requests = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val response = chain.proceed(chain.request())
            requests.add(JSONObject().put("path",response.request.url.encodedPath).put("code",response.code))
            response
        }.build()
        try {
            fun closeBrowser() {
                browser?.let { view ->
                    (view.parent as? android.view.ViewGroup)?.removeView(view)
                    view.destroy()
                }
                browser = null
                hostView?.let { view -> (view.parent as? android.view.ViewGroup)?.removeView(view) }
                hostView = null
            }
            ins.runOnMainSync {
                android.widget.Toast.makeText(activity, "P021: Drakkar sayfasından HLS adresi aranıyor", android.widget.Toast.LENGTH_LONG).show()
                browser = android.webkit.WebView(activity).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: android.webkit.WebView, request: android.webkit.WebResourceRequest): Boolean = true
                        override fun onPageFinished(view: android.webkit.WebView, url: String) {
                            browserStages.add("page-finished")
                        }
                        override fun onReceivedHttpError(view: android.webkit.WebView, request: android.webkit.WebResourceRequest, error: android.webkit.WebResourceResponse) {
                            val stage = if (request.url.path?.endsWith("/stream") == true) "stream" else if (request.isForMainFrame) "page" else "resource"
                            browserStages.add("http:$stage:${request.url.host}:${error.statusCode}")
                        }
                        override fun onReceivedError(view: android.webkit.WebView, request: android.webkit.WebResourceRequest, error: android.webkit.WebResourceError) {
                            browserStages.add("network:${request.url.host}:${error.errorCode}")
                        }
                        override fun shouldInterceptRequest(view: android.webkit.WebView, request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
                            val uri = request.url
                            if (uri.host == "japierdolevid.com" && uri.path?.endsWith("/stream") == true) browserStages.add("stream-request")
                            if (uri.host == "cdn1.blueflix.top") browserStages.add("cdn-request")
                            if (!request.isForMainFrame && request.method == "GET") observeMaster(uri)
                            return null
                        }
                    }
                }
                if (visible) {
                    hostView = android.widget.FrameLayout(activity).apply {
                        addView(browser, android.widget.FrameLayout.LayoutParams(-1,-1))
                        if (loadingCover) addView(android.widget.TextView(activity).apply {
                            setBackgroundColor(android.graphics.Color.BLACK)
                            setTextColor(android.graphics.Color.WHITE)
                            textSize = 24f
                            gravity = android.view.Gravity.CENTER
                            text = "Film Merkezi · Yayın hazırlanıyor…"
                        }, android.widget.FrameLayout.LayoutParams(-1,-1))
                    }
                    activity.addContentView(hostView, android.view.ViewGroup.LayoutParams(-1,-1))
                }
                browser?.loadUrl("https://japierdolevid.com/v/qatxl9i3E2N")
            }
            val deadline = SystemClock.elapsedRealtime() + if (manual) 180000L else 25000L
            while (!master.isDone && SystemClock.elapsedRealtime() < deadline) {
                ins.runOnMainSync {
                    if (playClickScript != null) {
                        browser?.evaluateJavascript(playClickScript) { result ->
                            browserStages.add("auto-click:${result.trim('"')}")
                        }
                    }
                    browser?.evaluateJavascript("""(() => {
                        var video = document.querySelector('video');
                        var stream = performance.getEntriesByType('resource').find(entry => new URL(entry.name).pathname.endsWith('/stream'));
                        return {src: video ? video.currentSrc || video.getAttribute('src') || '' : '', ready: video ? video.readyState : -1,
                            streamStatus: stream ? stream.responseStatus || 0 : 0};
                    })()""") { result ->
                        if (result.startsWith("{")) {
                            val video = JSONObject(result)
                            val uri = android.net.Uri.parse(video.optString("src"))
                            browserStages.add("video:${uri.scheme ?: "no-source"}:${video.optInt("ready")}")
                            if (video.optInt("streamStatus") != 0) browserStages.add("stream-status:${video.optInt("streamStatus")}")
                            observeMaster(uri)
                        }
                    }
                }
                SystemClock.sleep(500)
            }
            val url = master.getNow(null)
            ins.runOnMainSync { closeBrowser() }
            var state = JSONObject()
            if (url != null) {
                val source = Contracts.source(ResolvedSource("p021-page", "Drakkar", url, StreamType.HLS))
                ins.runOnMainSync { activity.startSourcesWithClientForTest(listOf(source), http) }
                val until = SystemClock.elapsedRealtime() + 45000
                while (SystemClock.elapsedRealtime() < until) {
                    ins.runOnMainSync { state = activity.playbackSnapshotForTest() }
                    if (!state.isNull("error") || state.optBoolean("firstFrame") && state.optLong("positionMs") >= 15000) break
                    SystemClock.sleep(250)
                }
            }
            val reportName = when {
                autoClick -> "p021-page-auto-click-trial.json"
                manual -> "p021-page-manual-trial.json"
                else -> "p021-page-trial.json"
            }
            File(ctx.getExternalFilesDir(null), reportName).writeText(JSONObject()
                .put("visible",visible)
                .put("nativeLoadingCover",loadingCover)
                .put("autoClick",autoClick)
                .put("webView",android.webkit.WebView.getCurrentWebViewPackage()?.versionName)
                .put("masterObserved",url != null).put("firstFrame",state.optBoolean("firstFrame"))
                .put("positionMs",state.optLong("positionMs")).put("playerError",!state.isNull("error"))
                .put("engines",state.optInt("engineInstancesUsed")).put("requests",org.json.JSONArray(requests))
                .put("browserStages",org.json.JSONArray(browserStages.distinct())).toString(2))
        } finally {
            ins.runOnMainSync {
                browser?.let { view ->
                    (view.parent as? android.view.ViewGroup)?.removeView(view)
                    view.destroy()
                }
                hostView?.let { view -> (view.parent as? android.view.ViewGroup)?.removeView(view) }
                activity.finish()
            }
        }
    }

    @Test fun directLiveHlsTrial() {
        val ins = InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("p021LiveHls") == "yes")
        val ctx = ins.targetContext
        check(ctx.packageName.endsWith(".qa"))
        val input = File(ctx.getExternalFilesDir(null), "p021-live-input.txt")
        val url = input.readText().trim()
        check(input.delete())
        val address = android.net.Uri.parse(url)
        check(address.scheme == "https" && address.host == "cdn1.blueflix.top" &&
            address.path == "/hls/videos/17610/master.m3u8" && !address.getQueryParameter("t").isNullOrBlank())
        val requests = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val response = chain.proceed(chain.request())
            requests.add(JSONObject().put("path",response.request.url.encodedPath).put("code",response.code))
            response
        }.build()
        val activity = ins.startActivitySync(Intent(ctx, NativeMainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
        try {
            val source = Contracts.source(ResolvedSource("p021-live", "Drakkar", url, StreamType.HLS))
            ins.runOnMainSync { activity.startSourcesWithClientForTest(listOf(source), http) }
            val until = SystemClock.elapsedRealtime() + 45000
            var state = JSONObject()
            while (SystemClock.elapsedRealtime() < until) {
                ins.runOnMainSync { state = activity.playbackSnapshotForTest() }
                if (!state.isNull("error") || state.optBoolean("firstFrame") && state.optLong("positionMs") >= 15000) break
                SystemClock.sleep(250)
            }
            val report = JSONObject().put("firstFrame", state.optBoolean("firstFrame"))
                .put("positionMs", state.optLong("positionMs")).put("playerError", !state.isNull("error"))
                .put("engines", state.optInt("engineInstancesUsed")).put("requests", org.json.JSONArray(requests))
            File(ctx.getExternalFilesDir(null), "p021-live-result.json").writeText(report.toString(2))
        } finally {
            ins.runOnMainSync { activity.finish() }
        }
    }

    @Test fun localHlsRendersAfterPoolSelection() = localHlsTrial(refresh = false)

    @Test fun publishedHlsRefreshesAfterHttp403() = localHlsTrial(refresh = true)

    private fun localHlsTrial(refresh: Boolean) {
        val ins = InstrumentationRegistry.getInstrumentation()
        val ctx = ins.targetContext
        check(ctx.packageName.endsWith(".qa"))
        val fixture = File(ctx.getExternalFilesDir(null), "p021-media")
        val site = SiteSpec("p021", "P021", "https://p021.example", "", "", "", "")
        val ref = ContentRef(site.id, site.base + "/dizi/example/sezon-3/bolum-5", ContentKind.EPISODE)
        val rejected = java.util.concurrent.atomic.AtomicBoolean()
        val host = object : PluginHost {
            override fun request(payload: String): String {
                assertEquals(ref.pageUrl, JSONObject(payload).getString("url"))
                val video = if (refresh) "https://cdn1.blueflix.top/hls/videos/42/master.m3u8?t=${if (rejected.get()) "renewed" else "expired"}"
                    else "https://media.example/index.m3u8"
                val html = """<main><script type="application/ld+json">{"@type":"TVEpisode","url":"${ref.pageUrl}","episodeNumber":5,"seasonNumber":3}</script>
                    <div class="watch-page"><video src="$video"></video></div></main>"""
                return JSONObject().put("url", ref.pageUrl).put("body", html).put("code", 200).toString()
            }
            override fun resolver(id: String, operation: String, payload: String): String = error("Unexpected dependency")
            override fun storage(operation: String, key: String, value: String): String = error("Unexpected storage")
            override fun cancelled() = false
        }
        fun call(op: String, request: JSONObject) = JSONObject(DizipalizmEntry().call(op,
            request.put("site", PluginWire.site(site)).toString(), host))
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val leaf = req.url.pathSegments.last()
            val file = if (refresh && leaf == "master.m3u8") "index.m3u8" else leaf
            check(req.url.host == (if (refresh) "cdn1.blueflix.top" else "media.example") &&
                (file == "index.m3u8" || Regex("segment-[0-9]{4}\\.ts").matches(file)))
            check(req.header("Referer") == ref.pageUrl)
            if (refresh && req.url.queryParameter("t") == "expired") {
                rejected.set(true)
                return@addInterceptor Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(403)
                    .message("Expired test signature").body("".toResponseBody()).build()
            }
            if (refresh && file == "index.m3u8") check(req.url.queryParameter("t") == "renewed")
            val type = if (file.endsWith(".ts")) "video/mp2t" else "application/vnd.apple.mpegurl"
            requests.add(file)
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(File(fixture, file).readBytes().toResponseBody(type.toMediaType())).build()
        }.build()
        val oldSites = Sites.all
        val oldKnown = Sites.known
        val activity = ins.startActivitySync(Intent(ctx, NativeMainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
        try {
            Sites.installed(listOf(site))
            val detail = PluginWire.detail(call("detail", JSONObject().put("card", Contracts.card(Card(ref, "Örnek")))))
            val selected = detail.options.single().scoped()
            val resolutionCount = java.util.concurrent.atomic.AtomicInteger()
            fun resolve(): JSONObject {
                resolutionCount.incrementAndGet()
                return call("resolve", JSONObject().put("option", Contracts.option(selected)))
                    .also { assertEquals(selected.id, it.getString("id")) }
            }
            ins.runOnMainSync {
                if (refresh) {
                    val candidate = JSONObject().put("id", selected.id).put("label", selected.label).put("lazyOptionId", selected.id)
                    val lookup = app.filmmerkezi.tv.PlaybackSession.SourceLookup { _, done ->
                        val result = runCatching { resolve() }
                        done(result.getOrNull(), result.exceptionOrNull())
                        AutoCloseable { }
                    }
                    activity.startSourcesForTest(listOf(candidate), lookup, http)
                } else activity.startSourcesWithClientForTest(listOf(resolve()), http)
            }
            val until = SystemClock.elapsedRealtime() + 45000
            var state = JSONObject()
            while (SystemClock.elapsedRealtime() < until) {
                ins.runOnMainSync { state = activity.playbackSnapshotForTest() }
                if (!state.isNull("error") || state.optBoolean("firstFrame") && state.optLong("positionMs") >= 15000) break
                SystemClock.sleep(250)
            }
            assertTrue(state.toString(), state.isNull("error") && state.optBoolean("firstFrame") && state.optLong("positionMs") >= 15000)
            assertEquals(1, state.getInt("engineInstancesUsed"))
            assertTrue(requests.contains("index.m3u8") && requests.distinct().count { it.endsWith(".ts") } >= 3)
            if (refresh) {
                assertTrue("Expired address did not return HTTP 403", rejected.get())
                assertEquals("Expected one renewed lookup", 2, resolutionCount.get())
            }
            val report = if (refresh) "p021-refresh.json" else "p021-direct.json"
            File(fixture.parentFile, report).writeText(JSONObject().put("fixture", true)
                .put("firstFrame", true).put("positionMs", state.getLong("positionMs")).put("engines", 1)
                .put("renewedAfter403", rejected.get()).put("resolutionCount", resolutionCount.get())
                .put("mediaRequests", requests.size).toString(2))
        } finally {
            ins.runOnMainSync { activity.finish() }
            Sites.installed(oldSites)
            Sites.remember(oldKnown)
        }
    }
}
