package app.filmmerkezi.tv.core

import org.junit.Assert.*
import org.junit.Test

class Izle7EpisodeNumberTest {
    @Test fun namedArchiveBypassesCatalogProjectionWithoutInventingNumbers()=kotlinx.coroutines.runBlocking {
        val site=SiteSpec("izle7","P024","https://www.izle7.com","/arama?q=","/kanal7/diziler","a","h1",seriesPath="/kanal7/diziler",contentPattern=Regex(".*"))
        val parent=Card(ContentRef(site.id,site.base+"/kanal7/kategori/kalp-gozu",ContentKind.SERIES),"Kalp Gözü")
        val story=Card(ContentRef(site.id,site.base+"/kanal7/izle-100-kacis.html",ContentKind.EPISODE),"Kalp Gözü - Kaçış")
        val original=PluginGateway.remote
        PluginGateway.remote={_,_,op,_->check(op=="browse");org.json.JSONObject().put("cards",org.json.JSONArray().put(Contracts.card(story)))}
        try{
            val provider=NativeSiteProvider(site,object:WebTransport{override suspend fun request(r:WebRequest):WebResponse=error("No HTTP expected")},kotlinx.coroutines.Dispatchers.Default)
            assertTrue(provider.browse(ContentKind.SERIES,PageCursor(site.id,parent.ref.pageUrl,1)).cards.isEmpty())
            val actual=provider.episodeArchive(parent,null).cards.single()
            assertEquals(story.ref,actual.ref);assertNull(actual.episodeNumber)
            assertTrue(runCatching{provider.episodeArchive(parent,PageCursor(site.id,site.base+"/kanal7/kategori/other",2))}.isFailure)
        }finally{PluginGateway.remote=original}
    }
    @Test fun continuousEpisodeNumbersDoNotBecomeCrossSiteSeasonEvidence() {
        val series = ContentRef("izle7", "https://www.izle7.com/kanal7/kategori/arafta", ContentKind.SERIES)
        val number = EpisodeNumber(1, 100) // Display grouping only; İzle7 doesn't publish a season number.
        val card = Card(ContentRef("izle7", "https://www.izle7.com/kanal7/izle-82001-arafta-100-bolum-final-21-nisan-sali.html", ContentKind.EPISODE),
            "Arafta 100. Bölüm", seriesIdentity = "work:arafta", episodeNumber = number, seriesRef = series)
        assertFalse(EpisodeMerge.explicit(Episode(card, series, number)))
        assertFalse(EpisodeSourcePool.canDiscover(card))

        val own = EpisodeMerge.combine(listOf(listOf(Episode(card, series, number))), "work:arafta", "izle7")
        assertEquals(1, own.episodes.size)
        assertEquals(number, own.episodes.single().number)
        val otherSeries=ContentRef("other-site","https://other.example/series/arafta",ContentKind.SERIES)
        val otherCard=card.copy(ref=ContentRef("other-site","https://other.example/episode/1-100",ContentKind.EPISODE),seriesRef=otherSeries)
        val mixed=EpisodeMerge.combine(listOf(listOf(Episode(card,series,number)),listOf(Episode(otherCard,otherSeries,number))),"work:arafta","izle7")
        assertTrue(mixed.episodes.single().alternatives.all{it.ref.siteId=="izle7"})
        val otherPreferred = EpisodeMerge.combine(listOf(listOf(Episode(card, series, number))), "work:arafta", "other-site")
        assertTrue(otherPreferred.episodes.isEmpty())
    }
}
