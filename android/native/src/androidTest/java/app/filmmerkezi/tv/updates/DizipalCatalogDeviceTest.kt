package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import java.io.File

class DizipalCatalogDeviceTest {
    fun liveCatalog() = runBlocking {
        val host = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(host.getExternalFilesDir(null), "dizipalizm-qa")
        PilotWorkerTest().withSet(folder = folder) { worker ->
            val site = Sites.get("p021")
            assertEquals(listOf("p021"), Sites.all.map { it.id })
            val reports = JSONObject()
            fun payload() = JSONObject().put("site", PluginWire.site(site))
            suspend fun page(operation: String, wire: JSONObject) = PluginWire.page(worker.call(site.id, "site", operation, wire))
            suspend fun detail(card: Card) = PluginWire.detail(worker.call(site.id, "site", "detail", payload().put("card", Contracts.card(card))))
            suspend fun catalog(kind: ContentKind) = page("browse", payload().put("kind", kind.name))
            val movies = catalog(ContentKind.MOVIE)
            val shows = catalog(ContentKind.SERIES)
            assertTrue(movies.cards.isNotEmpty() && movies.cards.all { it.ref.kind == ContentKind.MOVIE })
            assertTrue(shows.cards.isNotEmpty() && shows.cards.all { it.ref.kind == ContentKind.SERIES })
            val next = page("browse", payload().put("kind", "MOVIE").put("next", Contracts.cursor(checkNotNull(movies.next))))
            assertTrue(next.cards.isNotEmpty() && next.cards.first().ref.id != movies.cards.first().ref.id)
            reports.put("movieCards", movies.cards.size).put("seriesCards", shows.cards.size).put("moviePageTwo", next.cards.size)

            val search = page("search", payload().put("query", "Peacemaker"))
            val series = search.cards.single { it.title == "Peacemaker" && it.ref.kind == ContentKind.SERIES }
            assertTrue(page("search", payload().put("query", "zzzzfmmissing999")).cards.isEmpty())
            val seasons = detail(series)
            assertEquals(listOf(1, 2), seasons.seasons)
            assertTrue(seasons.episodes.all { it.series == series.ref && it.card.seriesRef == series.ref })
            assertEquals(16, seasons.episodes.size)
            reports.put("searchCards", search.cards.size).put("seasons", JSONArray(seasons.seasons)).put("episodes", seasons.episodes.size)

            val filters = worker.call(site.id, "site", "filtered", payload().put("query", PluginWire.query(CatalogQuery(ContentKind.MOVIE, "Aile"))))
            val filtered = PluginWire.page(filters)
            assertTrue(filtered.cards.isNotEmpty() && filtered.coverage?.remote?.contains("genre") == true)
            reports.put("filtered", filtered.cards.size)

            val anime = detail(Card(ContentRef(site.id, site.base + "/anime/devils-crest", ContentKind.SERIES), "Devils' Crest"))
            assertTrue(anime.episodes.any { it.number == EpisodeNumber(1, 2) })
            reports.put("animeEpisodes", anime.episodes.size)
            val collectionReply = worker.call(site.id, "site", "collections", payload())
            val choices = collectionReply.getJSONArray("cards")
            assertTrue(choices.length() > 0)
            val collection = detail(Contracts.readCard(choices.getJSONObject(0)))
            assertEquals(ContentKind.COLLECTION, collection.card.ref.kind)
            assertTrue(collection.collectionItems.isNotEmpty() && collection.options.isEmpty())
            reports.put("collections", choices.length()).put("collectionItems", collection.collectionItems.size)

            val movie = Card(ContentRef(site.id, site.base + "/film/yuzuklerin-efendisi-yuzuk-kardesligi"), "Yüzük Kardeşliği")
            val selected = listOf(movie, seasons.episodes.last().card, anime.episodes.first().card)
            val sources = JSONArray()
            for (card in selected) {
                val observed = detail(card)
                assertTrue(observed.options.isNotEmpty())
                for (option in observed.options) {
                    assertEquals(card.ref.id, option.content.id)
                    assertEquals(OptionState.UNSUPPORTED, option.state)
                    sources.put(JSONObject().put("title", observed.card.title).put("label", option.label).put("reason", option.reason))
                }
            }
            reports.put("sources", sources)
            File(host.getExternalFilesDir(null), "dizipalizm-catalog.json").writeText(reports.toString(2))
        }
    }

    fun liveCatalogFollowup() = runBlocking {
        val host = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(host.getExternalFilesDir(null), "dizipalizm-qa-followup")
        PilotWorkerTest().withSet(folder = folder) { worker ->
            val site = Sites.get("p021")
            val network = ProviderNetwork(host)
            val base = JSONObject().put("site", PluginWire.site(site))
            suspend fun parse(url: String): CatalogPage {
                val response = network.request(WebRequest(url, site.base + "/"))
                return PluginWire.page(worker.call(site.id, "site", "parseList", JSONObject(base.toString())
                    .put("url", response.url).put("body", response.body)))
            }
            suspend fun candidates(allowUnverified: Boolean): CatalogPage {
                val query = CatalogQuery(kind = ContentKind.MOVIE, language = "turkce dublaj")
                return PluginWire.page(worker.call(site.id, "site", "filtered",
                    JSONObject(base.toString()).put("query", PluginWire.query(query)).put("unverifiedCandidates", allowUnverified)))
            }
            assertTrue(candidates(false).cards.isEmpty())
            val unverified = candidates(true)
            assertTrue(unverified.cards.isNotEmpty() && unverified.coverage?.local?.contains("language") == true)
            val anime = parse(site.base + "/animeler")
            val next = checkNotNull(anime.next)
            assertEquals(site.base + "/animeler/page/2", next.url)
            assertEquals(2, next.page)
            assertTrue(anime.cards.all { it.ref.kind == ContentKind.SERIES && "Anime" in it.genres })
            val animeTwo = parse(next.url)
            assertTrue(animeTwo.cards.isNotEmpty() && animeTwo.cards.first().ref.id != anime.cards.first().ref.id)
            assertEquals(site.base + "/animeler/page/3", animeTwo.next?.url)
            val episode = Card(ContentRef(site.id, site.base + "/dizi/mevlana-celaleddin-i-rumi/sezon-3/bolum-5",
                ContentKind.EPISODE), "Mevlânâ")
            val result = PluginWire.detail(worker.call(site.id, "site", "detail", base.put("card", Contracts.card(episode))))
            assertEquals(EpisodeNumber(3, 5), result.card.episodeNumber)
            assertEquals(site.base + "/dizi/mevlana-celaleddin-i-rumi", result.card.seriesRef?.pageUrl)
            assertEquals(OptionState.UNSUPPORTED, result.options.single().state)
            File(host.getExternalFilesDir(null), "dizipalizm-followup.json").writeText(JSONObject()
                .put("unverifiedFilterCandidates", unverified.cards.size).put("animePageOne", anime.cards.size).put("animePageTwo", animeTwo.cards.size)
                .put("episode", result.card.title).put("source", result.options.single().label)
                .put("playbackStatus", result.options.single().state.name).toString(2))
        }
    }
}
