package app.filmmerkezi.tv.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class P022DomainTest {
    @Test fun newDomainReadsCatalogAndPreservesSavedEpisodeIdentity() {
        val folder = System.getenv("FM_P022_DOMAIN_FIXTURES")
        assumeTrue(folder != null)
        val dir = File(checkNotNull(folder))
        val site = PluginWire.site(JSONObject(File(dir, "descriptor.json").readText()).getJSONObject("site"))
        val old = ContentRef(site.id, "https://dizipalorjinal24.com/bolumler/house-of-the-dragon-s1b3", ContentKind.EPISODE)
        val current = old.copy(pageUrl = SiteAddresses.rebase(old.pageUrl, site))
        assertEquals(old.id, current.id)
        assertEquals(site.base + "/bolumler/house-of-the-dragon-s1b3", current.pageUrl)
        val results = DizipalParser.list(site, File(dir, "search.html").readText(), site.base + "/api/v1/search?q=Gibi")
        assertTrue(results.cards.any { it.title == "Gibi" })
        val seed = Card(ContentRef(site.id, site.base + "/diziler/house-of-the-dragon", ContentKind.SERIES), "House of the Dragon")
        val series = DizipalParser.detail(site, File(dir, "series.html").readText(), seed)
        assertTrue(series.seasons.containsAll(listOf(1, 2)))
        assertTrue(series.episodes.any { it.card.ref.id == old.id })
        val detail = DizipalParser.detail(site, File(dir, "episode.html").readText(), Card(current, "House"))
        assertEquals(EpisodeNumber(1, 3), detail.card.episodeNumber)
        assertEquals(seed.ref, detail.card.seriesRef)
        assertTrue(detail.options.isNotEmpty())
        File(dir, "result.txt").writeText("search=${results.cards.size}, seasons=${series.seasons}, episodes=${series.episodes.size}, sources=${detail.options.map { it.label }}, savedIdentityPreserved=true")
    }
}
