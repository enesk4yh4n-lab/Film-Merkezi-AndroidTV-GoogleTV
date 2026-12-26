package app.filmmerkezi.tv.updates

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.SystemClock
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.NativeMainActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Visible QA visit to the original content page. Only domains and status codes are recorded. */
class ProviderWebViewAccessTest {
    @SuppressLint("SetJavaScriptEnabled")
    @Test fun visitOriginalPage() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val sample = args.getString("providerWebView")
        assumeTrue(sample != null)
        val url = when (sample) {
            "spidy" -> "https://www.dizigom.news/sherlock-1-sezon-1-bolum/"
            "nadir" -> "https://www.nadirfilm.com/matrix-izle/"
            "lider-series" -> "https://liderfilmizle.vip/dizi/surlar/sezon-1/bolum-2"
            "lider-film" -> "https://liderfilmizle.vip/animatrix"
            else -> error("Unknown WebView QA sample")
        }
        val context = ins.targetContext
        check(context.packageName == "app.filmmerkezi.tv.qa")
        val directory = checkNotNull(context.getExternalFilesDir(null))
        val events = ConcurrentHashMap.newKeySet<String>()
        val activity = ins.startActivitySync(Intent(context, NativeMainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
        var web: WebView? = null
        try {
            ins.runOnMainSync {
                val view = WebView(activity).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            return request.url.scheme != "https"
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            events.add("page:${android.net.Uri.parse(url).host}")
                        }

                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            val address = request.url
                            val host = address.host.orEmpty()
                            val path = address.encodedPath.orEmpty()
                            if (host in setOf("spidypro.com", "player.nadirfilm.com", "play.liderfilm.cc", "challenges.cloudflare.com")) {
                                events.add("request:$host")
                            }
                            if (path.endsWith(".m3u8", true) || path.endsWith(".mpd", true) || path.endsWith(".mp4", true)) {
                                events.add("media-request:$host")
                            }
                            return null
                        }

                        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                            events.add("http:${request.url.host}:${error.statusCode}")
                        }

                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                            events.add("network:${request.url.host}:${error.errorCode}")
                        }

                        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                            events.add("tls:${android.net.Uri.parse(error.url).host}:${error.primaryError}")
                            handler.cancel()
                        }
                    }
                }
                web = view
                activity.setContentView(view)
                view.requestFocus()
                view.loadUrl(url)
            }
            val seconds = args.getString("providerWebViewSeconds")?.toIntOrNull()?.coerceIn(10, 160) ?: 45
            val deadline = SystemClock.elapsedRealtime() + seconds * 1000L
            while (SystemClock.elapsedRealtime() < deadline) {
                File(directory, "provider-webview-$sample.json").writeText(JSONObject()
                    .put("sample", sample).put("events", JSONArray(events.sorted())).toString(2))
                SystemClock.sleep(1500)
            }
            ins.uiAutomation.takeScreenshot()?.let { bitmap ->
                File(directory, "provider-webview-$sample.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                bitmap.recycle()
            }
        } finally {
            ins.runOnMainSync {
                web?.let { view ->
                    view.stopLoading()
                    (view.parent as? android.view.ViewGroup)?.removeView(view)
                    view.destroy()
                }
                activity.finish()
            }
        }
    }
}
