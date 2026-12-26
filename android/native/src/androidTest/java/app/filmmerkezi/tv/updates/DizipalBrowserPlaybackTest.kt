package app.filmmerkezi.tv.updates

import android.content.Intent
import android.content.IntentFilter
import android.os.PatternMatcher
import android.view.View
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.settings.AppSettings
import app.filmmerkezi.tv.tv.EmbeddedHlsPlayback
import app.filmmerkezi.tv.tv.RemoteAuditData
import app.filmmerkezi.tv.tv.Settings110Fixture
import app.filmmerkezi.tv.tv.TvData
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@UnstableApi
class DizipalBrowserPlaybackTest {
    @Test fun masterRequiresBlueflixSubdomainAndHttpsPlaylistPath() {
        val policy = checkNotNull(EmbeddedPlaybackPolicy.fromManifest(JSONObject("""
            {"browserPlaybackOrigin":"https://player.example.com","embeddedPlayback":{
                "profile":"jwplayer-hls-v1","mediaOrigins":["https://*.blueflix.top"],
                "mediaPathPrefix":"/hls/videos/","playlistQuery":"t"}}
        """.trimIndent())))
        fun matches(url: String) = EmbeddedHlsPlayback.master(policy, android.net.Uri.parse(url))
        for (host in listOf("cdn1.blueflix.top", "cdn2.blueflix.top", "cdn4.blueflix.top",
            "cdn5.blueflix.top", "edge.eu.Blueflix.top")) {
            assertTrue(matches("https://$host/hls/videos/123/master.m3u8?t=fixture"))
        }
        for (authority in listOf("blueflix.top", "fakeblueflix.top", "cdn5.blueflix.top.example.org",
            "other.example@cdn5.blueflix.top", "cdn5.blueflix.top:443", "cdn5..blueflix.top", "-cdn5.blueflix.top")) {
            assertFalse(matches("https://$authority/hls/videos/123/master.m3u8?t=fixture"))
        }
        assertFalse(matches("http://cdn2.blueflix.top/hls/videos/123/master.m3u8?t=fixture"))
        assertFalse(matches("https://cdn2.blueflix.top/hls/videos/123/variant.m3u8?t=fixture"))
        assertFalse(matches("https://cdn2.blueflix.top/hls/videos/123/master.m3u8"))
        assertFalse(matches("https://cdn2.blueflix.top/hls/videos/../123/master.m3u8?t=fixture"))
        assertFalse(matches("https://cdn2.blueflix.top/hls/videos/%2e%2e/123/master.m3u8?t=fixture"))
        assertFalse(matches("https://cdn2.blueflix.top/hls/videos/123/master.m3u8?t=fixture#fragment"))
    }

    @Test fun selectedEpisodePlaysInExoPlayer() = checkPlayback(
        "/dizi/mevlana-celaleddin-i-rumi/sezon-3/bolum-5", ContentKind.EPISODE, "Mevlânâ Celâleddîn-i Rûmî",
        "p021-integrated-playback.json", EpisodeNumber(3, 5)
    )

    @Test fun selectedMoviePlaysInExoPlayer() = checkPlayback(
        "/film/siyah-ve-mavi", ContentKind.MOVIE, "Siyah ve Mavi", "p021-movie-playback.json"
    )

    @Test fun anotherMoviePlaysInExoPlayer() = checkPlayback(
        "/film/tatli-villa", ContentKind.MOVIE, "Tatlı Villa", "p021-second-movie-playback.json"
    )

    @Test fun expandedLiveSamplePlaysInExoPlayer() {
        val argument = InstrumentationRegistry.getArguments().getString("p021Sample")
        assumeTrue(argument != null)
        when (argument) {
            "rings" -> checkPlayback("/film/yuzuklerin-efendisi-yuzuk-kardesligi",
                ContentKind.MOVIE, "Yüzüklerin Efendisi: Yüzük Kardeşliği", "p021-rings.json")
            "marriage" -> checkPlayback("/film/marriage-story",
                ContentKind.MOVIE, "Marriage Story", "p021-marriage.json")
            "sniper" -> checkPlayback("/film/keskin-nisanci-aykiri-gorev",
                ContentKind.MOVIE, "Keskin Nişancı: Aykırı Görev", "p021-sniper.json")
            "peacemaker" -> checkPlayback("/dizi/peacemaker/sezon-2/bolum-8",
                ContentKind.EPISODE, "Peacemaker", "p021-peacemaker.json", EpisodeNumber(2, 8))
            "anime" -> checkPlayback("/anime/devils-crest-drakkar-series-203275-s1-b2",
                ContentKind.EPISODE, "Devils' Crest", "p021-anime.json", EpisodeNumber(1, 2))
            else -> error("Unknown P021 live sample")
        }
    }

    private fun checkPlayback(path: String, kind: ContentKind, title: String, output: String, episode: EpisodeNumber? = null) = runBlocking<Unit> {
        val ins = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("p021Browser") == "yes")
        check(ins.targetContext.packageName.endsWith(".qa"))
        val folder = File(ins.targetContext.getExternalFilesDir(null), "p021-embedded-profile")
        PilotWorkerTest().withSet(folder = folder) { worker ->
            val site = Sites.get("p021")
            val card = Card(ContentRef(site.id, site.base + path, kind), title,
                workId = "work:p021-browser", episodeNumber = episode)
            val detail = PluginWire.detail(worker.call(site.id, "site", "detail", JSONObject()
                .put("site", PluginWire.site(site)).put("card", Contracts.card(card))))
            assertEquals(card.ref, detail.card.ref)
            assertEquals("https://japierdolevid.com", Sites.browserPlaybackOrigin(site.id))
            assertEquals(Sites.browserPlaybackOrigin(site.id), checkNotNull(Sites.embeddedPlayback(site.id)).origin)
            val source = detail.options.single { it.label == "Drakkar" }
            val embed = android.net.Uri.parse(source.url)
            assertEquals("https", embed.scheme)
            assertEquals("japierdolevid.com", embed.host)

            val fixture = Settings110Fixture()
            val checkpoints = AtomicInteger()
            val data = object : TvData by RemoteAuditData() {
                override fun browseSite(siteId: String, kind: ContentKind, cursors: Map<String, PageCursor>) = flowOf(
                    UnifiedPage(listOf(UnifiedItem(card.workId, card, listOf(card))), emptyMap(), emptyList())
                )
                override suspend fun detail(card: Card): Detail = detail
                override suspend fun beginPlayback(card: Card): PlaybackCheckpoint {
                    checkpoints.incrementAndGet()
                    return PlaybackCheckpoint("p021-browser-playback", card)
                }
                override suspend fun savePlayback(checkpoint: PlaybackCheckpoint, position: Long, duration: Long) = Unit
            }
            val filter = IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addDataScheme("https")
                addDataAuthority("japierdolevid.com", null)
                addDataPath(embed.path, PatternMatcher.PATTERN_LITERAL)
            }
            val monitor = ins.addMonitor(filter, null, true)
            try {
                fixture.start(AppSettings(entry = "RESTART"), data)
                val nav = if (kind == ContentKind.MOVIE) R.id.tv_nav_movies else R.id.tv_nav_series
                fixture.main { fixture.activity.findViewById<View>(nav).performClick() }
                fixture.waitFor(15000) { fixture.tag(card.workId) != null }
                fixture.main { fixture.tag(card.workId).performClick() }
                if (kind == ContentKind.MOVIE) {
                    fixture.waitFor(15000) { fixture.activity.findViewById<View>(R.id.tv_play_action) != null }
                    fixture.main { fixture.activity.findViewById<View>(R.id.tv_play_action).performClick() }
                }
                fixture.waitFor(65_000) {
                    val state = fixture.activity.snapshotForUiTest()
                    state.optBoolean("firstFrame") && state.optLong("positionMs") >= 15_000
                }
                assertEquals(0, monitor.hits)
                assertEquals(1, checkpoints.get())
                assertEquals(1, fixture.snap().optInt("engineInstancesUsed"))
                assertFalse(fixture.snap().optBoolean("entry"))
            } finally {
                val state = fixture.snap()
                var mediaHost: String? = null
                fixture.main {
                    val content = fixture.activity.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
                    val playerView = generateSequence(content) { it.parent as? View }.filterIsInstance<PlayerView>().firstOrNull()
                    mediaHost = playerView?.player?.currentMediaItem?.localConfiguration?.uri?.host
                }
                File(ins.targetContext.getExternalFilesDir(null), output).writeText(JSONObject()
                    .put("detailSourceCount", detail.options.size).put("embedHost", embed.host)
                    .put("mediaHost", mediaHost ?: JSONObject.NULL)
                    .put("firstFrame", state.optBoolean("firstFrame")).put("positionMs", state.optLong("positionMs"))
                    .put("httpStatus", state.optInt("httpStatus")).put("entry", state.optBoolean("entry"))
                    .put("classicWindow", state.optBoolean("classicWindow"))
                    .put("engines", state.optInt("engineInstancesUsed")).put("browserLaunches", monitor.hits).toString(2))
                ins.removeMonitor(monitor)
                fixture.close()
            }
        }
    }
}
