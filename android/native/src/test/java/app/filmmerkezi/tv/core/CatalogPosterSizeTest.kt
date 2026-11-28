package app.filmmerkezi.tv.core

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CatalogPosterSizeTest {
    private val page="https://example.test/films/"

    @Test fun choosesSmallAdvertisedPosterAndKeepsItsQuery(){
        val node=Jsoup.parseBodyFragment("""<img src="/p-original.jpg"
            data-srcset="/p-160.jpg 160w, /p-360.jpg?token=a 360w, /p-1200.jpg 1200w">""").selectFirst("img")
        assertEquals("https://example.test/p-360.jpg?token=a",CatalogPosters.image(node,page))
    }

    @Test fun ignoresUnusableVariantsAndFallsBackToExistingImage(){
        val node=Jsoup.parseBodyFragment("""<img src="/original.jpg" srcset="data:image/gif,placeholder 80w, javascript:bad 320w">""").selectFirst("img")
        assertEquals("https://example.test/original.jpg",CatalogPosters.image(node,page))
    }

    @Test fun keepsCatalogImageWhenItsAdvertisedWidthIsAlreadySmall(){
        val markup=listOf(
            """<img src="/small.jpg" srcset="/small.jpg 239w, /detail.jpg 399w">""",
            """<img src="/small.jpg" srcset="/small.jpg 160w, /detail.jpg 200w">"""
        )
        for(html in markup){
            val node=Jsoup.parseBodyFragment(html).selectFirst("img")
            assertEquals("https://example.test/small.jpg",CatalogPosters.image(node,page))
        }
    }

    @Test fun ddiziIndexUsesItsOwnEpisodeThumbnailWithoutGuessingAnAmbiguousSeries(){
        val site=Sites.defaults.first{it.id=="ddizi"}
        val recorded=checkNotNull(javaClass.getResource("/catalog/7cf5a2b20b37731de9a36f49406729e86339bd783cf7112465a2f3a0bd2a8b8c.html")).readText()
        val path="/diziler/2171/alti-ustu-istanbul-son-bolum-izle"
        val parser=CatalogParser(site)
        fun poster(html:String)=parser.seriesIndex(html,site.base).cards.single{it.ref.pageUrl==site.base+path}.poster
        assertEquals(site.base+"/diziresimleri/altiustuistanbulkapakmin.jpg",poster(recorded))
        assertEquals("",poster("""<a href="/diziler/999/alti-ustu-istanbul-son-bolum-izle">Altı Üstü İstanbul</a>"""+recorded))
    }

    @Test fun ddiziReadsCurrentCoversForNumberedAndHdArchiveLinks(){
        val site=Sites.defaults.first{it.id=="ddizi"}
        val html="""
            <a href="/diziler/2171/alti-ustu-istanbul-5-son-bolum-izle">Altı Üstü İstanbul</a>
            <a href="/diziler/2038/tasacak-bu-deniz-hd02-son-bolum-izle">Taşacak Bu Deniz</a>
            <a href="/diziler/2179/evlilik-guzeldir-30-son-bolum-izle">Evlilik Güzeldir</a>
            <div class="dizi-boxpost"><a href="/izle/93580/alti-ustu-istanbul-22-bolum-izle-hd2.htm">
                <img data-src="/diziresimleri/altiustuistanbulkapak.jpg"></a></div>
            <div class="dizi-boxpost"><a href="/izle/93603/tasacak-bu-deniz-40-bolum-izle-hd1.htm">
                <img data-src="/diziresimleri/tasacakbudenizkapak-min.jpg"></a></div>
            <div class="dizi-boxpost"><a href="/izle/93578/evlilik-guzeldir-11-bolum-hd1.htm">
                <img data-src="/diziresimleri/evlilikguzeldirkapak.jpg"></a></div>
        """
        val cards=CatalogParser(site).seriesIndex(html,site.base).cards
        assertEquals(listOf("altiustuistanbulkapak.jpg","tasacakbudenizkapak-min.jpg","evlilikguzeldirkapak.jpg"),
            cards.map{it.poster.substringAfterLast('/')})
    }

    @Test fun ddiziRefreshesStaleCoverOnlyFromItsOwnArchive(){
        val site=Sites.defaults.first{it.id=="ddizi"}
        val ref=ContentRef(site.id,site.base+"/diziler/2171/alti-ustu-istanbul-son-bolum-izle",ContentKind.SERIES)
        val card=Card(ref,"Altı Üstü İstanbul",site.base+"/diziresimleri/altiustuistanbulkapakmin.jpg")
        val html="""
            <link rel="canonical" href="/diziler/2171/alti-ustu-istanbul-5-son-bolum-izle">
            <div class="dizi_content"><h1>Altı Üstü İstanbul son bölüm izle</h1></div>
            <div class="content_">
                <div class="dizi-boxpost-cat"><a href="/izle/100/other-22-bolum-izle-hd2.htm">
                    <img data-src="/other.jpg">Other 22. Bölüm</a></div>
                <div class="dizi-boxpost-cat"><a href="/izle/93580/alti-ustu-istanbul-22-bolum-izle-hd2.htm">
                    <img data-src="/diziresimleri/altiustuistanbulkapak.jpg">Altı Üstü İstanbul 22. Bölüm</a></div>
            </div>
        """
        val parser=CatalogParser(site)
        val detail=parser.detail(html,card)
        assertEquals(card.ref,detail.card.ref)
        assertEquals(site.base+"/diziresimleri/altiustuistanbulkapak.jpg",detail.card.poster)
        assertThrows(DataFailure::class.java){parser.detail(html.replace("/2171/","/1234/"),card)}
    }
}
