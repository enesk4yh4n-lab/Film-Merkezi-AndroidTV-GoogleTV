package app.filmmerkezi.tv.updates

import app.filmmerkezi.addon.DizipalizmEntry
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.pluginapi.PluginHost
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DizipalPlaybackTest {
    private val site = SiteSpec("p021", "P021", "https://catalog.example", "", "", "", "")
    private val episode = Card(ContentRef(site.id, site.base + "/dizi/sample/sezon-3/bolum-5", ContentKind.EPISODE), "Örnek")
    private val media = "https://media.example/episode-305/master.m3u8?t=fixture%2Bsignature&variant_version=1"
    private val drakkar = "https://cdn1.blueflix.top/hls/videos/42/master.m3u8"
    private var publishedSources = listOf(media)
    private val host = object : PluginHost {
        override fun request(payload: String): String {
            val page = JSONObject(payload).getString("url")
            assertEquals(episode.ref.pageUrl, page)
            val tracks = publishedSources.joinToString("") { """<source src="${it.replace("&", "&amp;")}">""" }
            val html = """<main><script type="application/ld+json">{"@type":"TVEpisode","url":"$page","episodeNumber":5,"seasonNumber":3}</script>
                <div class="watch-page"><video>$tracks</video></div>
                <div data-pal-player data-source="https://japierdolevid.com/embed/sample"></div></main>"""
            return JSONObject().put("url", page).put("body", html).toString()
        }
        override fun cancelled() = false
        override fun resolver(id: String, operation: String, payload: String): String = error("Unexpected resolver call")
        override fun storage(operation: String, key: String, value: String): String = error("Unexpected storage call")
    }

    private fun call(op: String, input: JSONObject) = JSONObject(DizipalizmEntry().call(op,
        input.put("site", PluginWire.site(site)).toString(), host))
    private fun options() = PluginWire.detail(call("detail", JSONObject().put("card", Contracts.card(episode)))).options
    private fun resolve(option: SourceOption) = PluginWire.source(call("resolve", JSONObject().put("option", Contracts.option(option))))

    @Test fun playFromTheSharedSourcePool() {
        val previous = Sites.all
        val known = Sites.known
        try {
            Sites.installed(listOf(site))
            val direct = options().single { it.state == OptionState.AVAILABLE }
            for (candidate in listOf(direct, direct.scoped())) {
                val result = resolve(candidate)
                assertEquals(candidate.id, result.id)
                assertEquals(episode.ref.pageUrl, result.referer)
                assertEquals(StreamType.HLS, result.type)
                assertEquals(media, result.url)
            }
        } finally {
            Sites.installed(previous)
            Sites.remember(known)
        }
    }

    @Test fun rejectMismatchedSourceAndUnsupportedEmbed() {
        val sources = options()
        val direct = sources.single { it.state == OptionState.AVAILABLE }
        for (mismatch in listOf(direct.copy(url = "https://media.example/episode-306/master.m3u8"),
            direct.copy(id = "p021|wrong-page|" + direct.id))) {
            assertEquals(FailureKind.PARSE, assertThrows(DataFailure::class.java) { resolve(mismatch) }.kind)
        }
        val embed = sources.single { it.state == OptionState.UNSUPPORTED }
        assertEquals(FailureKind.UNSUPPORTED, assertThrows(DataFailure::class.java) { resolve(embed) }.kind)
    }

    @Test fun useRefreshedSignaturePublishedOnTheSamePage() {
        publishedSources = listOf("$drakkar?t=expired&variant_version=1")
        val original = options().single { it.state == OptionState.AVAILABLE }
        val renewed = "$drakkar?t=fresh%2Bsignature&variant_version=1"
        publishedSources = listOf(renewed)

        val result = resolve(original)
        assertEquals(original.id, result.id)
        assertEquals(renewed, result.url)
        assertEquals(StreamType.HLS, result.type)
    }

    @Test fun rejectAmbiguousOrChangedDirectSourceOnRefresh() {
        publishedSources = listOf("$drakkar?t=expired&variant_version=1")
        val selected = options().single { it.state == OptionState.AVAILABLE }
        val candidates = listOf(
            listOf("$drakkar?t=fresh&variant_version=2"),
            listOf(drakkar.replace("/42/", "/43/") + "?t=fresh&variant_version=1"),
            listOf("$drakkar?t=fresh&variant_version=1", "$drakkar?t=another&variant_version=1"),
            listOf("$drakkar?t=fresh&t=another&variant_version=1"),
            emptyList()
        )
        for (sources in candidates) {
            publishedSources = sources
            assertEquals(FailureKind.PARSE, assertThrows(DataFailure::class.java) { resolve(selected) }.kind)
        }
    }
}
