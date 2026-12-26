package app.filmmerkezi.tv.updates

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.NativeMainActivity
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.core.Contracts
import app.filmmerkezi.tv.core.ContentKind
import app.filmmerkezi.tv.core.ContentRef
import app.filmmerkezi.tv.core.ResolvedSource
import app.filmmerkezi.tv.core.Sites
import app.filmmerkezi.tv.core.SourceOption
import app.filmmerkezi.tv.core.StreamType
import app.filmmerkezi.tv.tv.InteractiveEpisodePlayback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentSkipListSet

@androidx.media3.common.util.UnstableApi
class NadirWebViewProbe {
    @Test fun legacyBrowserReportsCompatibilityBeforeLoading() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".qa"))
        ModuleRuntime.prepare(context)
        val policy = checkNotNull(Sites.embeddedPlayback("p018"))
        check(InteractiveEpisodePlayback.needsWebViewUpdate(WebView.getCurrentWebViewPackage()?.versionName))
        val url = "https://liderfilmizle.vip/dizi/agent-kim-reactivated/sezon-1/bolum-10"
        val option = SourceOption("legacy-browser-qa", ContentRef("p018", url, ContentKind.EPISODE), "P018 PlayerJS", url)
        val error = withContext(Dispatchers.Main) {
            runCatching { InteractiveEpisodePlayback.resolve(context, option, policy) }.exceptionOrNull()
        }
        check(error is InteractiveEpisodePlayback.BrowserUpdateRequired) { "Expected WebView update requirement" }
    }

    @Test fun installedEpisodeBrowserHandsOffToPlayer() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".qa"))
        ModuleRuntime.prepare(context)
        val policy = checkNotNull(Sites.embeddedPlayback("p018"))
        check(policy.interactive)
        val url = "https://liderfilmizle.vip/dizi/agent-kim-reactivated/sezon-1/bolum-10"
        val option = SourceOption("p018-agent-interactive-qa", ContentRef("p018", url, ContentKind.EPISODE), "P018 PlayerJS", url)
        val activity = instrumentation.startActivitySync(
            Intent(context, NativeMainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as NativeMainActivity
        try {
            val blocked = ConcurrentSkipListSet<String>()
            val candidates = ConcurrentSkipListSet<String>()
            val outcome = withContext(Dispatchers.Main) {
                val source = try {
                    InteractiveEpisodePlayback.resolve(activity, option, policy,
                        onBlockedHost = { blocked.add(it) },
                        onPlaylistProbe = { host, validated -> candidates.add("$host verified=$validated") })
                } catch (error: InteractiveEpisodePlayback.PlaylistNotReady) {
                    return@withContext JSONObject().put("masterSeen", false)
                        .put("preparationTimedOut", true).put("foundCandidate", error.foundCandidate)
                }
                if (source == null) JSONObject().put("masterSeen", false) else verifyAgentPlayback(activity, source)
            }
            outcome.put("blockedHosts", org.json.JSONArray(blocked.toList()))
                .put("playlistCandidates", org.json.JSONArray(candidates.toList()))
            File(context.getExternalFilesDir(null), "p018-interactive-installed.json").writeText(outcome.toString(2))
            check(outcome.optBoolean("firstFrame") && outcome.optLong("positionMs") >= 15_000 && !outcome.optBoolean("failed"))
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Test fun observePublicPageInStandardWebView() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val attachDevTools = arguments.getString("devtools") == "true"
        val extraObservationMs = arguments.getString("extraObservationMs")?.toLongOrNull()?.coerceIn(0, 175_000) ?: 0L
        val sample = when (arguments.getString("sample")) {
            "p015" -> Sample("p015", "https://www.filmifullizle.news/film/balerin.html", "www.filmifullizle.news", "/smplayer/")
            "p015-serseri" -> Sample("p015-serseri", "https://www.filmifullizle.news/film/serseri.html", "www.filmifullizle.news", "/smplayer/")
            "p018" -> Sample("p018", "https://liderfilmizle.vip/dizi/surlar/sezon-1/bolum-2", "play.liderfilm.cc", "/")
            "p018-agent" -> Sample("p018-agent", "https://liderfilmizle.vip/dizi/agent-kim-reactivated/sezon-1/bolum-10", "play.liderfilm.cc", "/")
            else -> Sample("p016", "https://www.nadirfilm.com/never-after-dark-izle/", "player.nadirfilm.com", "/")
        }
        val siteHost = checkNotNull(Uri.parse(sample.url).host)
        check(context.packageName.endsWith(".qa"))
        val verifyHandoff = sample.code == "p018-agent" && arguments.getString("handoff") == "true"
        if (verifyHandoff) ModuleRuntime.prepare(context)
        val playlist = CompletableDeferred<Uri>()
        val activity = instrumentation.startActivitySync(
            Intent(context, NativeMainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as NativeMainActivity
        val events = ConcurrentSkipListSet<String>()
        withContext(Dispatchers.Main) {
            val parent = activity.window.decorView as ViewGroup
            if (attachDevTools) WebView.setWebContentsDebuggingEnabled(true)
            val view = WebView(activity)
            try {
                view.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    javaScriptCanOpenWindowsAutomatically = false
                }
                view.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        request.url.scheme != "https" || request.isForMainFrame &&
                            request.url.host != siteHost

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                        events.add("HTTP ${error.statusCode} ${request.url.host} main=${request.isForMainFrame}")
                    }

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        val host = request.url.host.orEmpty()
                        if (host.isNotBlank()) events.add("requested $host")
                        val suffix = request.url.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()
                            .takeIf { it in setOf("m3u8", "mpd", "mp4", "m4s", "ts", "webm") }
                        val ranged = request.requestHeaders.keys.any { it.equals("range", ignoreCase = true) }
                        if (suffix != null || ranged) {
                            events.add("media-like request $host suffix=$suffix range=$ranged")
                        }
                        val address = request.url
                        if (verifyHandoff && !request.isForMainFrame && request.method == "GET" &&
                            address.scheme == "https" && address.encodedAuthority == "o3zr.uk-traffic-076.com" &&
                            address.encodedPath.orEmpty().startsWith("/hls2/") && address.lastPathSegment == "master.m3u8" &&
                            !address.getQueryParameter("t").isNullOrBlank()) {
                            playlist.complete(address)
                        }
                        return null
                    }
                }
                parent.addView(view, ViewGroup.LayoutParams(-1, -1))
                if (attachDevTools) delay(15_000)
                view.loadUrl(sample.url)
                delay(25_000)
                view.evaluateJavascript("""(function(){
                    const frames = Array.from(document.querySelectorAll('iframe'));
                    const player = frames.find(frame => frame.src.startsWith('https://${sample.frameHost}${sample.framePath}'));
                    if (player) player.scrollIntoView({block:'center'});
                    return JSON.stringify({frames:frames.length,player:!!player,videos:document.querySelectorAll('video').length});
                })()""") {
                    println("SourceWebView ${sample.code} document=$it")
                }
                delay(1000)
                if (verifyHandoff) {
                    val media = withTimeoutOrNull(15_000 + extraObservationMs) { playlist.await() }
                    val result = if (media == null) JSONObject().put("masterSeen", false) else {
                        val userAgent = view.settings.userAgentString
                        view.stopLoading()
                        parent.removeView(view)
                        verifyAgentPlayback(activity, media, userAgent)
                    }
                    withContext(Dispatchers.IO) {
                        File(context.getExternalFilesDir(null), "p018-agent-exoplayer-handoff.json").writeText(result.toString(2))
                    }
                    return@withContext
                }
                for (frame in 1..2) {
                    withContext(Dispatchers.IO) {
                        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                            File(context.getExternalFilesDir(null), "${sample.code}-public-webview-$frame.png").outputStream().use {
                                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                            bitmap.recycle()
                        }
                    }
                    if (frame == 1) delay(15_000 + extraObservationMs)
                }
                events.forEach { println("SourceWebView ${sample.code} $it") }
            } finally {
                view.stopLoading()
                parent.removeView(view)
                view.destroy()
                if (attachDevTools) WebView.setWebContentsDebuggingEnabled(false)
                activity.finish()
            }
        }
    }

    private suspend fun verifyAgentPlayback(activity: NativeMainActivity, media: Uri, userAgent: String): JSONObject {
        val origin = "https://x.ag2m5.cfd"
        val source = ResolvedSource("p018-agent-browser-qa", "P018 PlayerJS", media.toString(), StreamType.HLS,
            referer = "$origin/", userAgent = userAgent, headers = mapOf("Origin" to origin))
        return verifyAgentPlayback(activity, source)
    }

    private suspend fun verifyAgentPlayback(activity: NativeMainActivity, source: ResolvedSource): JSONObject {
        checkNotNull(NetworkPermissionGate.checker) { "Signed QA network policy must be active" }
        val events = ConcurrentSkipListSet<String>()
        val transport = OkHttpClient.Builder().eventListener(object : okhttp3.EventListener() {
            override fun connectionAcquired(call: okhttp3.Call, connection: okhttp3.Connection) {
                events.add("connected ${call.request().url.host} ${connection.protocol()} ${connection.handshake()?.tlsVersion?.javaName}")
            }

            override fun responseHeadersEnd(call: okhttp3.Call, response: okhttp3.Response) {
                events.add("HTTP ${response.code} ${response.request.url.host}")
            }

            override fun callFailed(call: okhttp3.Call, ioe: java.io.IOException) {
                val causes = generateSequence<Throwable>(ioe) { it.cause }.take(8).joinToString("/") { it.javaClass.simpleName }
                events.add("failed ${call.request().url.host} $causes")
            }
        }).build()
        activity.startSourcesWithClientForTest(listOf(Contracts.source(source)), NetworkPermissionGate.client(transport, "playback"))
        val deadline = SystemClock.elapsedRealtime() + 65_000
        var state: JSONObject
        do {
            delay(250)
            state = activity.playbackSnapshotForTest()
        } while (SystemClock.elapsedRealtime() < deadline && state.isNull("error") && state.optLong("positionMs") < 15_000)
        return JSONObject().put("masterSeen", true).put("host", Uri.parse(source.url).host)
            .put("firstFrame", state.optBoolean("firstFrame")).put("firstFrameMs", state.opt("firstFrameMs"))
            .put("positionMs", state.optLong("positionMs")).put("width", state.optInt("width"))
            .put("height", state.optInt("height")).put("httpStatus", state.opt("httpStatus")).put("failed", !state.isNull("error"))
            .put("transport", org.json.JSONArray(events.toList()))
    }

    private data class Sample(val code: String, val url: String, val frameHost: String, val framePath: String)
}
