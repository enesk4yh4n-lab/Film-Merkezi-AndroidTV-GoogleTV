package app.filmmerkezi.tv.updates

import android.content.Intent
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.NativeMainActivity
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.tv.EmbeddedHlsPlayback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@androidx.media3.common.util.UnstableApi
class StandaloneLivePlaybackTest {
    @Test fun directHls() = sample("p002") { provider ->
        val series = provider.search("Şahsiyet", null).cards.first { it.title.equals("Şahsiyet", true) }
        provider.detail(provider.episodes(series).first().card)
    }

    @Test fun browserHls() = sample("p021") { provider ->
        val page = provider.site.base + "/dizi/mevlana-celaleddin-i-rumi/sezon-3/bolum-5"
        provider.detail(Card(ContentRef(provider.site.id, page, ContentKind.EPISODE),
            "Mevlânâ Celâleddîn-i Rûmî", episodeNumber = EpisodeNumber(3, 5)))
    }

    @Test fun managedYoutube() = sample("p017") { provider ->
        val series = provider.detail(Card(ContentRef(provider.site.id, provider.site.base + "/watch/karagul",
            ContentKind.SERIES), "Karagül"))
        provider.detail(provider.episodes(series.card).first().card)
    }

    @Test fun sinetopyaFilm() = sample("p025", "film") { provider ->
        val film = provider.search("Yarımada", null).cards.first { it.ref.pageUrl.endsWith("/581392-yarimada") }
        provider.detail(film)
    }

    @Test fun sinetopyaEpisode() = sample("p025", "episode") { provider ->
        val series = provider.search("Kurtlar Vadisi Pusu", null).cards.first { it.ref.pageUrl.endsWith("/49071-kurtlar-vadisi-pusu") }
        val episode = provider.episodes(series).first { it.number == EpisodeNumber(1, 1) }
        provider.detail(episode.card)
    }

    private fun sample(siteId: String, sampleId: String = "", detail: suspend (NativeSiteProvider) -> Detail) = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        val context = ins.targetContext
        check(context.packageName.endsWith(".qa"))
        ModuleRuntime.prepare(context)
        assertTrue(Sites.standalone(siteId))
        val report = JSONObject().put("site", siteId)
        val results = JSONArray()
        report.put("sources", results)
        val suffix = sampleId.takeIf(String::isNotBlank)?.let { "-$it" }.orEmpty()
        val file = File(context.getExternalFilesDir(null), "v3-$siteId$suffix-playback.json")
        try {
            val network = ProviderNetwork(context)
            val page = detail(CatalogRepository(network).provider(siteId))
            report.put("title", page.card.title)
            val hlsProbe = siteId == "p025" && InstrumentationRegistry.getArguments().getString("youtubeFormat") == "hls"
            for (candidate in page.options) {
                val option = if (!hlsProbe) candidate else candidate.copy(fields = candidate.fields + ("youtubeFormat" to "hls"))
                val row = JSONObject().put("label", option.label).put("state", option.state.name)
                results.put(row)
                if (option.state != OptionState.AVAILABLE) {
                    row.put("reason", option.reason)
                    continue
                }
                val activity = ins.startActivitySync(Intent(context, NativeMainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
                try {
                    val browser = Sites.embeddedPlayback(siteId)?.takeIf { it.acceptsPlayer(option.url) }
                    val source = if (browser == null) SourceResolver(network).resolve(option) else withContext(Dispatchers.Main) {
                        val parent = activity.window.decorView as ViewGroup
                        val host = FrameLayout(context).also { parent.addView(it, ViewGroup.LayoutParams(-1, -1)) }
                        val requests = java.util.concurrent.ConcurrentLinkedQueue<String>()
                        try { checkNotNull(EmbeddedHlsPlayback.resolve(host, option, browser, trace = { domain, method, code ->
                            if (requests.size < 80) requests.add("$domain $method $code")
                        })) { "Browser did not return media" } }
                        finally {
                            row.put("requests",JSONArray(requests.toList()))
                            parent.removeView(host)
                        }
                    }
                    row.put("resolved", true).put("type", source.type.name)
                    val mediaRequests = java.util.concurrent.ConcurrentLinkedQueue<String>()
                    val http = if (siteId != "p025") OkHttpClient() else OkHttpClient.Builder().apply {
                        if (InstrumentationRegistry.getArguments().getString("youtubeHttp1") == "true") {
                            protocols(listOf(okhttp3.Protocol.HTTP_1_1))
                        }
                    }.addInterceptor { chain ->
                        val host = chain.request().url.host
                        try {
                            chain.proceed(chain.request()).also { response ->
                                if (mediaRequests.size < 20) mediaRequests.add("$host HTTP ${response.code}")
                            }
                        } catch (error: java.io.IOException) {
                            if (mediaRequests.size < 20) mediaRequests.add("$host ${error.javaClass.simpleName}")
                            throw error
                        }
                    }.build()
                    ins.runOnMainSync {
                        activity.startSourcesWithClientForTest(listOf(Contracts.source(source)),
                            NetworkPermissionGate.client(http, "playback"))
                    }
                    val until = SystemClock.elapsedRealtime() + 45_000
                    var state = JSONObject()
                    while (SystemClock.elapsedRealtime() < until) {
                        ins.runOnMainSync { state = activity.playbackSnapshotForTest() }
                        if (!state.isNull("error") || state.optBoolean("firstFrame") && state.optLong("positionMs") >= 15_000) break
                        delay(250)
                    }
                    row.put("firstFrame", state.optBoolean("firstFrame")).put("positionMs", state.optLong("positionMs"))
                        .put("firstFrameMs", state.optLong("firstFrameMs")).put("downloadBytes", state.optLong("downloadBytes"))
                        .put("lastFailure", state.opt("lastFailure")).put("httpStatus", state.opt("httpStatus"))
                        .put("rebufferCount", state.optInt("rebufferCount")).put("engines", state.optInt("engineInstancesUsed"))
                    row.put("passed", state.optBoolean("firstFrame") && state.optLong("positionMs") >= 15_000)
                    if (siteId == "p025") row.put("mediaRequests", JSONArray(mediaRequests.toList()))
                } catch (failure: DataFailure) {
                    val message = failure.message.replace(Regex("https?://\\S+"), "[URL]").take(400)
                    row.put("failure", failure.kind.name).put("stage", failure.stage)
                        .put("message", message).put("httpCode", failure.httpCode ?: JSONObject.NULL)
                } catch (failure: IllegalStateException) {
                    row.put("failure", failure.message)
                } finally {
                    ins.runOnMainSync { activity.finish() }
                }
            }
            assertTrue(report.toString(), (0 until results.length()).any { results.getJSONObject(it).optBoolean("passed") })
        } catch (failure: DataFailure) {
            report.put("failure", failure.kind.name).put("stage", failure.stage).put("httpCode", failure.httpCode ?: JSONObject.NULL)
            throw failure
        } finally {
            file.writeText(report.toString(2))
        }
    }
}
