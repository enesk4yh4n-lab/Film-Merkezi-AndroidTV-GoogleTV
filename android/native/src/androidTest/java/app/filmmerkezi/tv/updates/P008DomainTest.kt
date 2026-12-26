package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.URI

class P008DomainTest {
    @Test fun migratedDomainAndSavedEpisodes() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("p008Domain") == "yes")
        check(context.packageName == "app.filmmerkezi.tv.qa")
        val dir = context.filesDir
        PilotWorkerTest().withSet(folder = File(dir, "p008-domain-qa")) { worker ->
            val site = Sites.get("p008")
            assertEquals("https://dizigom2.biz", site.base)
            val old = ContentRef(site.id, "https://www.dizigom.news/sherlock-1-sezon-1-bolum/", ContentKind.EPISODE)
            val rebased = SiteAddresses.card(Card(old, "Sherlock"))
            assertEquals(old.id, rebased.ref.id)
            assertEquals(site.base + "/sherlock-1-sezon-1-bolum/", rebased.ref.pageUrl)
            suspend fun call(type: String, op: String, payload: JSONObject) =
                worker.call(site.id, type, op, payload.put("site", PluginWire.site(site)))
            val search = PluginWire.page(call("site", "search", JSONObject().put("query", "Sherlock")))
            val series = search.cards.first { it.ref.kind == ContentKind.SERIES && it.title.contains("Sherlock") }
            val browse = PluginWire.page(call("site", "browse", JSONObject().put("kind", ContentKind.SERIES.name)))
            assertTrue(browse.cards.isNotEmpty())
            val detail = PluginWire.detail(call("site", "detail", JSONObject().put("card", Contracts.card(series))))
            assertTrue(detail.episodes.any { it.card.ref.id == old.id })
            val episode = PluginWire.detail(call("site", "detail", JSONObject().put("card", Contracts.card(rebased))))
            assertEquals(old.id, episode.card.ref.id)
            assertTrue(episode.options.any { it.label == "SpidyPro" })
            val sources = JSONArray()
            for (option in episode.options) {
                val row = JSONObject().put("label", option.label).put("state", option.state.name)
                sources.put(row)
                if (option.state != OptionState.AVAILABLE) continue
                try {
                    val media = PluginWire.source(call("resolver", "resolve", JSONObject().put("option", Contracts.option(option))))
                    row.put("resolved", true).put("host", URI(media.url).host)
                } catch (failure: DataFailure) {
                    row.put("resolved", false).put("failure", failure.kind.name).put("stage", failure.stage)
                        .put("http", failure.httpCode ?: JSONObject.NULL)
                }
            }
            File(dir, "p008-domain-result.json").writeText(JSONObject().put("searchCards", search.cards.size)
                .put("browseCards", browse.cards.size).put("episodes", detail.episodes.size)
                .put("savedIdentityPreserved", true).put("sources", sources).toString(2))
        }
    }
}
