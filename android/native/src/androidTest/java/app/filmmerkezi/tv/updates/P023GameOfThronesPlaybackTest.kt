package app.filmmerkezi.tv.updates

import android.content.Intent
import android.os.SystemClock
import android.view.View
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.NativeMainActivity
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Live P023 episode page -> installed add-on -> resolver -> ExoPlayer test. */
@androidx.media3.common.util.UnstableApi
class P023GameOfThronesPlaybackTest {
    @Test fun episodeResolvesAndPlaysThroughTheInstalledP023Addon() = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        val context = ins.targetContext
        assertTrue("Use the local QA app", context.packageName.endsWith(".qa"))

        ModuleRuntime.prepare(context)
        val site = Sites.get("dizi89")
        assertEquals("https://dizi89.life", site.base)
        val page = "https://dizi89.life/dizi/game-of-thrones/sezon/1/bolum/1"
        val series = ContentRef(site.id, "https://dizi89.life/dizi/game-of-thrones", ContentKind.SERIES)
        val card = Card(
            ref = ContentRef(site.id, page, ContentKind.EPISODE),
            title = "Game of Thrones - 1. Sezon 1. Bölüm",
            episodeNumber = EpisodeNumber(1, 1),
            seriesRef = series
        )
        val network = ProviderNetwork(context)
        val pageResponse = network.request(WebRequest(page, site.base + "/"))
        File(context.getExternalFilesDir(null), "p023-game-of-thrones-page.html").writeText(pageResponse.body)
        ModuleRuntime.trim()
        kotlinx.coroutines.delay(300)
        val remote = PluginGateway.remote
        val detail = CatalogRepository(network).provider(site.id).detail(card)
        PluginGateway.remote = null
        val currentSourceDetail = try { CatalogRepository(network).provider(site.id).detail(card) }
            finally { PluginGateway.remote = remote }
        File(context.getExternalFilesDir(null), "p023-game-of-thrones-source-probe.json").writeText(
            JSONObject().put("pageStatus", pageResponse.code)
                .put("iframeUrls", org.jsoup.Jsoup.parse(pageResponse.body, page).select("iframe[src]").eachAttr("src"))
                .put("installedOptionCount", detail.options.size)
                .put("currentSourceOptionCount", currentSourceDetail.options.size)
                .put("installedCardTitle", detail.card.title)
                .put("currentSourceCardTitle", currentSourceDetail.card.title).toString(2)
        )
        assertEquals(ContentKind.EPISODE, detail.card.ref.kind)
        assertTrue("P023 returned no playable source: ${detail.options}", detail.options.isNotEmpty())
        val option = detail.options.first()
        assertEquals("uxplayer-hls", option.extractor)
        assertTrue(option.url.startsWith("https://one.makesomthingup.click/"))
        assertTrue(option.fields["playerUrl"].orEmpty().startsWith("https://dcdlc9f2bddfff97.xyz/player/"))

        val resolved = SourceResolver(network).resolve(option)
        assertEquals(StreamType.HLS, resolved.type)
        assertEquals(option.fields["playerUrl"], resolved.referer)

        val activity = ins.startActivitySync(
            Intent(context, NativeMainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as NativeMainActivity
        try {
            val mediaClient = NetworkPermissionGate.client(OkHttpClient(), "playback")
            ins.runOnMainSync {
                val method = activity.javaClass.declaredMethods.single { it.name.startsWith("startSourcesWithClientForTest") }
                method.isAccessible = true
                method.invoke(activity, listOf(Contracts.source(resolved)), mediaClient)
            }
            val started = SystemClock.elapsedRealtime()
            var state = JSONObject()
            while (SystemClock.elapsedRealtime() - started < 65_000) {
                kotlinx.coroutines.delay(500)
                ins.runOnMainSync { state = activity.playbackSnapshotForTest() }
                if ((state.optBoolean("firstFrame") && state.optLong("positionMs") >= 15_000) || !state.isNull("error")) break
            }
            var host: String? = null
            ins.runOnMainSync {
                val content = activity.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
                val playerView = generateSequence(content) { it.parent as? View }.filterIsInstance<PlayerView>().firstOrNull()
                host = playerView?.player?.currentMediaItem?.localConfiguration?.uri?.host
            }
            assertTrue("No first frame: $state", state.optBoolean("firstFrame"))
            assertTrue("Playback did not advance 15s: $state", state.optLong("positionMs") >= 15_000)
            assertEquals("one.makesomthingup.click", host)
            File(context.getExternalFilesDir(null), "p023-game-of-thrones-playback.json").writeText(
                JSONObject().put("siteCode", "P023").put("pageStatus", 200).put("sourceCount", detail.options.size)
                    .put("extractor", option.extractor).put("mediaHost", host).put("firstFrame", state.optBoolean("firstFrame"))
                    .put("positionMs", state.optLong("positionMs")).toString(2)
            )
        } finally {
            ins.runOnMainSync { activity.finish() }
            ModuleRuntime.stop()
        }
    }
}
