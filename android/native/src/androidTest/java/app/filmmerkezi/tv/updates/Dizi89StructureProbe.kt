package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.webkit.ConsoleMessage
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import app.filmmerkezi.tv.core.ProviderNetwork
import app.filmmerkezi.tv.core.WebRequest
import app.filmmerkezi.tv.core.Literals
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.Jsoup
import org.junit.Test
import java.net.URI

class Dizi89StructureProbe {
    @Test fun inspectCatalogAndDetail() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = "https://dizi89.life"
        suspend fun page(path: String): Pair<String, String> {
            val url = URI(base + "/").resolve(path).toString()
            val response = ProviderNetwork(context).request(WebRequest(url, base + "/"))
            return response.url to response.body
        }
        fun report(label: String, url: String, body: String) {
            val d = Jsoup.parse(body, url)
            println("D89 $label TITLE=${d.title()} H1=${d.select("h1").firstOrNull()?.text()} BYTES=${body.length}")
            println("D89 $label INPUTS=" + d.select("input,form,button[type=submit]").take(16).joinToString(" | ") { it.outerHtml().take(240) })
            println("D89 $label LINKS=" + d.select("a[href]").take(55).joinToString(" | ") { (it.text().ifBlank { it.attr("aria-label") } + " => " + it.attr("href")).take(180) })
            println("D89 $label SCRIPTS=" + d.select("script[src]").joinToString(" | ") { it.attr("src") })
            println("D89 $label META=" + d.select("meta[property],meta[name]").filter { it.attr("property").startsWith("og:") || it.attr("name").contains("description", true) }.take(12).joinToString(" | ") { it.attr("property") + "/" + it.attr("name") + "=" + it.attr("content") })
            val endpoints = Regex("(?:/api/|/arama|search\\()", RegexOption.IGNORE_CASE).findAll(body).map { m -> body.substring((m.range.first - 100).coerceAtLeast(0), (m.range.last + 180).coerceAtMost(body.length)).replace(Regex("\\s+"), " ") }.distinct().take(12).toList()
            println("D89 $label ENDPOINTS=" + endpoints.joinToString(" || "))
            val cards = d.select("a[href*='/film/'],a[href*='/dizi/']").take(2)
            println("D89 $label SAMPLE_CARDS=" + cards.joinToString(" || ") { "classes=${it.className()} html=${it.outerHtml().take(800)}" })
            if (label.contains("DETAIL") || label.contains("COLLECTION")) {
                println("D89 $label PLAYER=" + d.select("iframe,video,source,[data-src],[data-video],[data-player],[data-embed],button,a[href]")
                    .filter { e -> e.normalName() in setOf("iframe", "video", "source") ||
                        (e.attributes().asList().any { it.key.startsWith("data-") && it.key.contains("video|source|player|embed|stream|url", true) }) ||
                        Regex("play|oynat|kaynak|server|sunucu|player|video", RegexOption.IGNORE_CASE).containsMatchIn(e.text() + " " + e.className() + " " + e.id()) }
                    .take(40).joinToString(" || ") { it.outerHtml().take(500) })
                val scriptData = body.split("<script", ignoreCase = true).drop(1).map { it.take(1200) }
                    .filter { Regex("m3u8|iframe|player|video|source|embed", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                    .take(12)
                println("D89 $label SCRIPT_DATA=" + scriptData.joinToString(" || ") { it.replace(Regex("\\s+"), " ") })
            }
        }
        val paths = listOf("/", "/filmler", "/diziler", "/ara?q=spider-man", "/koleksiyonlar", "/trend")
        val pages = paths.map { it to page(it) }
        pages.forEach { (path, pair) -> report(path, pair.first, pair.second) }
        val series = Jsoup.parse(pages.first { it.first == "/diziler" }.second.second)
            .select("a[href*='/dizi/']").map { it.attr("href") }.firstOrNull()
        if (series != null) {
            val detail = page(series)
            report("SERIES_DETAIL", detail.first, detail.second)
            val episode = Jsoup.parse(detail.second, detail.first).select("a[href]").map { it.attr("href") }
                .firstOrNull { it.contains("bolum", true) || it.contains("episode", true) || it.contains("watch", true) }
            if (episode != null) {
                val ep = page(episode); report("EPISODE_DETAIL", ep.first, ep.second)
                val iframe = Jsoup.parse(ep.second, ep.first).selectFirst("iframe[src]")?.absUrl("src")
                if (!iframe.isNullOrBlank()) {
                    runCatching {
                        val response = ProviderNetwork(context).request(WebRequest(iframe, ep.first, timeoutMs=12000, byteLimit=2*1024*1024))
                        report("PLAYER_PAGE", response.url, response.body)
                        val unpacked = runCatching { Literals.unpack(response.body) }.getOrDefault(response.body)
                        println("D89 PLAYER_UNPACKED=${unpacked.replace(Regex("\\s+"), " ").take(18000)}")
                        println("D89 PLAYER_PAGE_BODY=" + response.body.take(5600).replace(Regex("\\s+"), " "))
                        val js = Jsoup.parse(response.body, response.url).select("script[src]").firstOrNull()?.absUrl("src")
                        if (!js.isNullOrBlank()) {
                            val script = ProviderNetwork(context).request(WebRequest(js, response.url, timeoutMs=12000, byteLimit=2*1024*1024))
                            println("D89 PLAYER_SCRIPT url=${script.url} bytes=${script.body.length} body=" + script.body.take(12000).replace(Regex("\\s+"), " "))
                        }
                        val urls = mutableListOf<String>()
                        val pageFinished = CompletableDeferred<Unit>()
                        val web = arrayOfNulls<WebView>(1)
                        instrumentation.runOnMainSync {
                            web[0] = WebView(context).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                webViewClient = object : WebViewClient() {
                                    override fun onPageFinished(view: WebView, url: String) { pageFinished.complete(Unit) }
                                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                        synchronized(urls) { urls.add(request.url.toString()) }
                                        return null
                                    }
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                                        println("D89 WEBVIEW_CONSOLE ${message.messageLevel()}: ${message.message()} @${message.sourceId()}:${message.lineNumber()}")
                                        return true
                                    }
                                }
                                loadUrl(iframe, mapOf("Referer" to ep.first))
                            }
                        }
                        withTimeoutOrNull(25000) { pageFinished.await() }
                        val main = Handler(Looper.getMainLooper())
                        for (i in 0 until 8) {
                            val inspected = CompletableDeferred<String>()
                            instrumentation.runOnMainSync {
                                web[0]?.evaluateJavascript("""(function(){var vs=Array.prototype.slice.call(document.querySelectorAll('video')).map(v=>({src:v.currentSrc||v.src,ready:v.readyState,html:v.outerHTML.slice(0,300)}));var names=Object.keys(window).filter(k=>/player|stream|video|source|config/i.test(k)).slice(0,100);var p=window.player||window.uxPlayer||window.UXPlayer;var c=window.playerConfig||window.player_config||window.uxPlayerConfig;var x=function(v){if(!v)return null;var o={};Object.keys(v).slice(0,80).forEach(function(k){var z=v[k];o[k]=typeof z==='string'?z.slice(0,180):Array.isArray(z)?z.slice(0,8).map(function(y){return typeof y==='string'?y.slice(0,160):Object.keys(y||{})}):typeof z==='object'&&z?Object.keys(z).slice(0,30):typeof z});return o};var els=Array.prototype.slice.call(document.querySelectorAll('[class],[id]')).filter(function(e){return /play|video|player|overlay/i.test(e.className+' '+e.id)}).slice(0,60).map(function(e){return {tag:e.tagName,id:e.id,c:String(e.className).slice(0,140),t:(e.innerText||'').slice(0,50)}});var node=document.querySelector('#player-container');return JSON.stringify({title:document.title,text:document.body.innerText.slice(0,250),vs:vs,windowKeys:names,p:x(p),c:x(c),els:els,container:node?node.outerHTML.slice(0,1500):''});})()""") { value ->
                                    main.post { inspected.complete(value ?: "null") }
                                }
                            }
                            val state = withTimeoutOrNull(4000) { inspected.await() } ?: "timeout"
                            println("D89 WEBVIEW_STATE[$i]=$state")
                            if (state.contains(".m3u8") || state.contains("video/mp4")) break
                            kotlinx.coroutines.delay(1000)
                        }
                        println("D89 WEBVIEW_REQUESTS=" + synchronized(urls) { urls.distinct().joinToString(" | ") })
                        instrumentation.runOnMainSync { web[0]?.apply { stopLoading(); destroy() } }
                    }.onFailure { println("D89 PLAYER_PAGE_ERROR=${it.javaClass.simpleName}:${it.message}") }
                }
            }
        }
        val movie = Jsoup.parse(pages.first { it.first == "/filmler" }.second.second).select("a[href*='/film/']")
            .map { it.attr("href") }.firstOrNull()
        if (movie != null) { val detail = page(movie); report("MOVIE_DETAIL", detail.first, detail.second) }
        val collection = Jsoup.parse(pages.first { it.first == "/koleksiyonlar" }.second.second).select("a[href*='/koleksiyon/']").firstOrNull()?.attr("href")
        if (collection != null) { val detail = page(collection); report("COLLECTION_DETAIL", detail.first, detail.second) }
    }
}
