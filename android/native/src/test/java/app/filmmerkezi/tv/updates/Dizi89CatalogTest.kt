package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.SiteHttpPolicy
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class Dizi89CatalogTest {
    private val base = "https://dizi89.life"
    private val site = SiteSpec(
        id = "dizi89", name = "P023", base = base, search = "/ara?q=", list = "/filmler",
        cards = "main a.group.block[href]", title = "div.font-display", seriesPath = "/diziler",
        contentPattern = Regex("^/(?:film/[a-z0-9-]+|dizi/[a-z0-9-]+|dizi/[a-z0-9-]+/sezon/[1-9]\\d{0,2}/bolum/[1-9]\\d{0,4}|koleksiyon/[a-z0-9-]+)/?$")
    )
    private val parser = CatalogParser(site)

    @Test fun searchAndCatalogKeepKindsSmallPostersMetadataAndPagination() {
        val html = """
            <main>
              <a href="$base/film/son-yemek"><article class="media-card"><img src="$base/storage/media/movie-poster/small/a.jpg" alt="Son Yemek"><div class="font-display">Son Yemek</div><span>IMDb 9.0</span><span>2026</span></article></a>
              <a href="$base/dizi/konusanlar"><article class="media-card"><img src="$base/storage/media/series-poster/small/b.jpg" alt="Konuşanlar"><div class="font-display">Konuşanlar</div><span>6.2</span><span>2020</span></article></a>
              <a rel="next" href="$base/filmler?page=2">Sonraki</a>
            </main>
        """.trimIndent()
        val result = parser.list(html, "$base/filmler")
        assertEquals(listOf(ContentKind.MOVIE, ContentKind.SERIES), result.cards.map { it.ref.kind })
        assertEquals("Son Yemek", result.cards[0].title)
        assertEquals("$base/storage/media/movie-poster/small/a.jpg", result.cards[0].poster)
        assertEquals(2026, result.cards[0].year)
        assertEquals(9.0, result.cards[0].imdb!!, 0.001)
        assertEquals("$base/filmler?page=2", result.next?.url)
    }

    @Test fun seriesDetailPreservesVerifiedSeasonAndEpisodeNumbers() {
        val page = "$base/dizi/konusanlar"
        val html = """
            <link rel="canonical" href="$page">
            <main><h1>Konuşanlar</h1>
              <a href="$base/dizi/konusanlar/sezon/1">1. Sezon</a>
              <a href="$base/dizi/konusanlar/sezon/1/bolum/1"><img src="$base/storage/tmdb/still/e1.jpg" alt="1. Bölüm"><div class="font-display">1. Bölüm</div></a>
              <a href="$base/dizi/konusanlar/sezon/2/bolum/3"><img src="$base/storage/tmdb/still/e2.jpg" alt="3. Bölüm"><div class="font-display">3. Bölüm</div></a>
            </main>
            <script type="application/ld+json">{"@type":"TVSeries","name":"Konuşanlar","url":"$page","datePublished":"2020-01-01","numberOfSeasons":2,"genre":["Komedi"]}</script>
        """.trimIndent()
        val detail = parser.detail(html, Card(ContentRef(site.id, page, ContentKind.SERIES), "Konuşanlar"))
        assertEquals(ContentKind.SERIES, detail.card.ref.kind)
        assertEquals(2020, detail.card.year)
        assertEquals(listOf("Komedi"), detail.genres)
        assertEquals(listOf(EpisodeNumber(1, 1), EpisodeNumber(2, 3)), detail.episodes.map { it.number })
        assertTrue(detail.episodes.all { it.card.seriesRef == detail.card.ref })
        assertEquals(listOf(1, 2), detail.seasons)
    }

    @Test fun episodeDetailRequiresItsSeriesAndRouteNumberToAgree() {
        val page = "$base/dizi/konusanlar/sezon/1/bolum/1"
        val series = "$base/dizi/konusanlar"
        val html = """
            <link rel="canonical" href="$page"><main><h1>1. Bölüm</h1></main>
            <script type="application/ld+json">{"@type":"TVEpisode","name":"1. Bölüm","url":"$page","episodeNumber":1,"partOfSeason":{"seasonNumber":1},"partOfSeries":{"@type":"TVSeries","name":"Konuşanlar","url":"$series"}}</script>
        """.trimIndent()
        val detail = parser.detail(html, Card(ContentRef(site.id, page, ContentKind.EPISODE), "Bölüm"))
        assertEquals(EpisodeNumber(1, 1), detail.card.episodeNumber)
        assertEquals(ContentRef(site.id, series, ContentKind.SERIES), detail.card.seriesRef)

        val mismatch = html.replace("\"episodeNumber\":1", "\"episodeNumber\":2")
        assertEquals(FailureKind.PARSE, assertThrows(DataFailure::class.java) {
            parser.detail(mismatch, Card(ContentRef(site.id, page, ContentKind.EPISODE), "Bölüm"))
        }.kind)
    }

    @Test fun collectionIsNotAPlayableFilmAndKeepsMemberOrderAndUnknownYear() {
        val page = "$base/koleksiyon/hizli-ve-ofkeli-seri"
        val html = """
            <link rel="canonical" href="$page"><main><h1>Hızlı ve Öfkeli [Seri]</h1>
              <a href="$base/film/hizli-ve-ofkeli"><article class="media-card"><img src="$base/a.jpg" alt="Hızlı ve Öfkeli"><div class="font-display">Hızlı ve Öfkeli</div><span>2001</span></article></a>
              <a href="$base/film/devam"><article class="media-card"><img src="$base/b.jpg" alt="Devam"><div class="font-display">Devam</div></article></a>
            </main>
        """.trimIndent()
        val list = parser.list("<main><a href=\"$page\"><img alt=\"Hızlı ve Öfkeli [Seri]\" src=\"$base/collection.jpg\"><h2>Hızlı ve Öfkeli [Seri]</h2></a></main>", "$base/koleksiyonlar")
        assertEquals(ContentKind.COLLECTION, list.cards.single().ref.kind)
        val detail = parser.detail(html, list.cards.single())
        assertEquals(ContentKind.COLLECTION, detail.card.ref.kind)
        assertEquals(listOf("Hızlı ve Öfkeli", "Devam"), detail.collectionItems.map { it.title })
        assertEquals(listOf(2001, null), detail.collectionItems.map { it.knownYear })
    }

    @Test fun uxPlayerHlsUrlIsResolvedFromTheValidatedPlayerPage() = runBlocking {
        val page = "$base/film/son-yemek"
        val player = "https://dcdlc9f2bddfff97.xyz/player/uYYVabPmk4D65wAfx9HKuDY_"
        val html = """
            <link rel="canonical" href="$page"><main><h1>Son Yemek</h1><iframe src="$player"></iframe></main>
            <script type="application/ld+json">{"@type":"Movie","name":"Son Yemek","url":"$page","datePublished":"2026-01-01","image":"$base/poster.jpg","genre":["Dram"]}</script>
        """.trimIndent()
        val detail = parser.detail(html, Card(ContentRef(site.id, page, ContentKind.MOVIE), "Son Yemek"))
        assertEquals(1, detail.options.size)
        val option = detail.options.single()
        assertEquals(OptionState.AVAILABLE, option.state)
        assertEquals("uxplayer-hls", option.extractor)
        assertEquals(player, option.url)
        assertEquals(player, option.fields["playerUrl"])

        Sites.remember(listOf(site))
        val media = "https://one.makesomthingup.click/uYYVabPmk4D65wAfx9HKuDY_/master.m3u8"
        val resolver = AddonSourceResolver(object : WebTransport {
            override suspend fun request(request: WebRequest): WebResponse {
                assertEquals(player, request.url)
                assertEquals(page, request.referer)
                return WebResponse(request.url, """const playerConfig = { file: "$media" };""")
            }
        })
        assertEquals(media, resolver.resolve(option).url)
    }

    @Test fun gameOfThronesSampleResolvesEpisodeSpecificHlsAndBrowserContextHeaders() = runBlocking {
        val id = "wzx5XyPILUnFSPfVXevYousY"
        val page = "$base/dizi/game-of-thrones/sezon/1/bolum/1"
        val player = "https://dcdlc9f2bddfff97.xyz/player/$id"
        val html = """
            <link rel="canonical" href="$page"><main><h1>Game of Thrones - 1. Sezon 1. Bölüm</h1><iframe src="$player"></iframe></main>
            <script type="application/ld+json">{"@type":"TVEpisode","name":"Game of Thrones - 1. Sezon 1. Bölüm","url":"$page","episodeNumber":1,"partOfSeason":{"seasonNumber":1},"partOfSeries":{"@type":"TVSeries","name":"Game of Thrones","url":"$base/dizi/game-of-thrones"}}</script>
        """.trimIndent()
        val detail = parser.detail(html, Card(ContentRef(site.id, page, ContentKind.EPISODE), "Game of Thrones - 1. Sezon 1. Bölüm"))
        val option = detail.options.single()
        assertEquals(player, option.url)

        Sites.remember(listOf(site))
        fun resolver(host: String) = AddonSourceResolver(object : WebTransport {
            override suspend fun request(request: WebRequest): WebResponse {
                assertEquals(player, request.url)
                assertEquals(page, request.referer)
                return WebResponse(request.url, """const playerConfig = { file: "https://$host/$id/master.m3u8" };""")
            }
        })
        val resolver = resolver("one.makesomthingup.click")
        val resolved = resolver.resolve(option)
        assertEquals("https://one.makesomthingup.click/$id/master.m3u8", resolved.url)
        assertEquals(StreamType.HLS, resolved.type)
        assertEquals(player, resolved.referer)
        assertEquals("https://dcdlc9f2bddfff97.xyz", resolved.headers["Origin"])
        assertEquals(SiteHttpPolicy.BROWSER_USER_AGENT, resolved.userAgent)

        val rotatedHost = resolver("cdn4.makesomthingup.click").resolve(option)
        assertEquals("https://cdn4.makesomthingup.click/$id/master.m3u8", rotatedHost.url)
        assertEquals(resolved.referer, rotatedHost.referer)
    }
}
