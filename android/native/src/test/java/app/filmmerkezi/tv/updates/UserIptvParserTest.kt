package app.filmmerkezi.tv.updates

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CancellationException

class UserIptvParserTest {
    @Test fun explicitListKindCanBeUndoneWithoutChangingIdentityOrLosingSourceEvidence() {
        val body="#EXTM3U\n#EXTINF:-1,Unspecified\nhttps://example.org/v/123\n#EXTINF:-1 media-type=\"movie\",Film\nhttps://example.org/file.m3u8\n"
        val original=UserIptvParser.playlist(body,"qa","QA")
        val movies=UserIptvParser.playlist(body,"qa","QA",forcedKind=IptvMediaKind.VOD)
        assertTrue(movies.channels.all{it.mediaKind==IptvMediaKind.VOD})
        assertEquals(original.channels.map{it.id},movies.channels.map{it.id})
        assertEquals(original.channels,UserIptvParser.playlist(movies.normalized,"qa","QA").channels)
        assertTrue(UserIptvParser.playlist(movies.normalized,"qa","QA",forcedKind=IptvMediaKind.SERIES).channels.all{it.mediaKind==IptvMediaKind.SERIES})
    }
    @Test fun publicHttpAndVlcHeadersSurviveNormalizationWithoutLeakingToNextRow() {
        val body="""
            #EXTM3U
            #EXTINF:-1,HTTP channel
            #EXTVLCOPT:http-user-agent=FilmCentral QA
            #EXTVLCOPT:http-referrer=https://source.example.org/
            http://media.example.org:8080/live.m3u8
            #EXTINF:-1,HTTPS channel
            https://media.example.org/live.m3u8
        """.trimIndent()
        val parsed=UserIptvParser.playlist(body,"qa","QA")
        assertEquals(2,parsed.channels.size)
        assertEquals("FilmCentral QA",parsed.channels.first().requestHeaders["User-Agent"])
        assertEquals("https://source.example.org/",parsed.channels.first().requestHeaders["Referer"])
        assertTrue(parsed.channels.last().requestHeaders.isEmpty())
        assertEquals(parsed.channels,UserIptvParser.playlist(parsed.normalized,"qa","QA").channels)
        assertNull(UserIptvNetwork.userMediaAddress("http://127.0.0.1/live"))
        assertNull(UserIptvNetwork.userMediaAddress("http://user:password@example.org/live"))
        assertNull(UserIptvNetwork.address("http://media.example.org/live"))
    }
    @Test fun acceptedFileCanNormalizeAboveInputLimitWithoutBeingLostOnReload() {
        val input=buildString {
            append("#EXTM3U\n")
            repeat(30_000){append("#EXTINF:-1,C$it\nhttps://example.org/$it.m3u8?x=").append("a".repeat(260)).append('\n')}
        }
        assertTrue(input.toByteArray().size<UserIptvParser.playlistLimit)
        val parsed=UserIptvParser.playlist(input,"qa","QA")
        assertTrue(parsed.normalized.toByteArray().size>UserIptvParser.playlistLimit)
        assertEquals(parsed.channels,UserIptvParser.playlist(parsed.normalized,"qa","QA",trustedNormalized=true).channels)
        assertThrows(IllegalArgumentException::class.java){UserIptvParser.playlist(parsed.normalized,"qa","QA")}
    }
    @Test fun iptvMediaKindsUseExplicitEvidenceAndSurviveNormalization() {
        val input="""
            #EXTM3U
            #EXTINF:-1 tvg-type="live",Same name
            https://media.example.org/live.mp4
            #EXTINF:3600,Same name
            https://media.example.org/feature.m3u8
            #EXTINF:-1 content-type="series",Episode
            https://media.example.org/episode.m3u8
            #EXTINF:-1,Unknown HLS
            https://media.example.org/unknown.m3u8
            #EXTINF:-1,Film file
            https://media.example.org/feature.mp4
            #EXTINF:-1,Series file
            https://media.example.org/series/user/pass/12.mp4
        """.trimIndent()
        val parsed=UserIptvParser.playlist(input,"qa","QA")
        assertEquals(listOf(IptvMediaKind.LIVE,IptvMediaKind.VOD,IptvMediaKind.SERIES,
            IptvMediaKind.LIVE,IptvMediaKind.VOD,IptvMediaKind.SERIES),parsed.channels.map{it.mediaKind})
        assertEquals(parsed.channels,UserIptvParser.playlist(parsed.normalized,"qa","QA").channels)
        assertEquals(6,LiveChannels.groupChannels(parsed.channels).size)
    }
    @Test fun playlistTenMiBBoundaryAndThirtyThousandRecordCeiling() {
        val valid = "#EXTM3U\n#EXTINF:-1,Channel\nhttps://example.org/live.m3u8\n#"
        val exact = valid + "a".repeat(UserIptvParser.playlistLimit - valid.toByteArray().size)
        assertEquals(1, UserIptvParser.playlist(exact, "qa", "QA").channels.size)
        assertThrows(IllegalArgumentException::class.java) { UserIptvParser.playlist(exact + "a", "qa", "QA") }
        val tooMany = buildString {
            append("#EXTM3U\n")
            repeat(UserIptvParser.channelLimit + 1) { append("#EXTINF:-1,Channel $it\nhttps://example.org/$it.m3u8\n") }
        }
        assertThrows(IllegalArgumentException::class.java) { UserIptvParser.playlist(tooMany, "qa", "QA") }
    }
    @Test fun sameNameAndTvgIdCanStillBelongToDistinctStreams() {
        fun channels(paths: List<String>, token: String) = UserIptvParser.playlist(
            paths.joinToString("\n", prefix = "#EXTM3U\n") {
                "#EXTINF:-1 tvg-id=\"shared\",Channel\nhttps://media.example.org/play.m3u8?id=$it&t=$token"
            }, "example", "Feed"
        ).channels
        val first = channels(listOf("one", "two"), "a")
        val next = channels(listOf("two", "one"), "b")
        assertEquals(2, first.size)
        assertEquals(first.map { it.id }, next.map { it.id }.reversed())
    }
    @Test fun identitySurvivesReorderingAndTokenChangesAndSeparatesSharedTvgId() {
        fun playlist(first: String, second: String, token: String): List<LiveChannel> {
            val lines = listOf(first, second).joinToString("\n") {
                "#EXTINF:-1 tvg-id='shared' group-title='News, local', $it\n$it.m3u8?t=$token"
            }
            return UserIptvParser.playlist("#EXTM3U\n$lines", "list", "Feed", "https://example.com:8443/list/index.m3u".toHttpUrl()).channels
        }
        val first = playlist("Alpha", "Bravo", "one")
        val second = playlist("Bravo", "Alpha", "two")
        assertEquals(2, first.map { it.id }.toSet().size)
        assertEquals(first.associate { it.name to it.id }, second.associate { it.name to it.id })
        assertEquals("https://example.com:8443/list/Alpha.m3u8?t=one", first.first().url)
        assertEquals("News, local", first.first().group)
    }

    @Test fun guideHintLogoAndExplicitMatchSurviveNormalization() {
        val input = """
            #EXTM3U x-tvg-url="epg.xml"
            #EXTINF:-1 tvg-id="a" tvg-logo="a.png",Maç 1
            https://live.example.org/a.m3u8
            #EXTINF:-1 live-kind="event",Evening
            https://live.example.org/b
            #EXTINF:-1,Unsupported
            #EXTVLCOPT:http-referrer=https://example.org
            https://live.example.org/c.m3u8
            #EXTINF:-1,HTTP
            http://live.example.org/d.m3u8
        """.trimIndent()
        val result = UserIptvParser.playlist(input, "feed", "Feed", "https://example.org/feeds/a.m3u".toHttpUrl())
        assertEquals("https://example.org/feeds/epg.xml", result.guide)
        assertEquals("https://example.org/feeds/a.png", result.channels[0].logo)
        assertFalse(result.channels[0].event)
        assertTrue(result.channels[1].event)
        val cached = UserIptvParser.playlist(result.normalized, "feed", "Feed")
        assertEquals(result.channels, cached.channels)
        assertEquals(result.guide, cached.guide)
    }

    @Test fun rejectsHlsMasterInvalidCredentialsAndOversizedInput() {
        assertThrows(IllegalArgumentException::class.java) {
            UserIptvParser.playlist("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\na.m3u8", "feed", "Feed")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UserIptvParser.playlist("#EXTM3U\n#EXTINF:-1,Test\nhttps://u:password@example.com/a.m3u8", "feed", "Feed")
        }
        assertThrows(IOException::class.java) {
            UserIptvNetwork.read(ByteArrayInputStream(ByteArray(1025)), 1024)
        }
        assertThrows(CancellationException::class.java) {
            UserIptvParser.playlist("#EXTM3U\n#EXTINF:-1,Test\nhttps://example.com/a.m3u8", "f", "F") {
                throw CancellationException()
            }
        }
    }

    @Test fun liveManifestReadAcceptsOneMiBAndRejectsAnAdditionalByte() {
        val oneMiB = 1_048_576
        val limit = UserIptvNetwork.liveManifestLimit
        assertEquals(oneMiB, limit)
        assertEquals(oneMiB, UserIptvNetwork.read(ByteArrayInputStream(ByteArray(oneMiB)), limit).size)
        assertThrows(IOException::class.java) {
            UserIptvNetwork.read(ByteArrayInputStream(ByteArray(oneMiB + 1)), limit)
        }
    }

    @Test fun xmlTvUsesOffsetMatchesIdsAndRejectsExternalEntities() {
        val from = requireNotNull(UserIptvParser.time("202612111729 +0300"))
        assertEquals(from, UserIptvParser.time("20261211142900 Z"))
        assertNull(UserIptvParser.time("20261232172900 +0300"))
        val guide = UserIptvParser.guide("""
            <tv>
              <channel id="test"><icon src="https://epg.example.org/t.png"/></channel>
              <programme channel="test" start="20261211172900 +0300" stop="20261211175900 +0300">
                <title>Programme</title><desc>Details</desc>
              </programme>
              <programme channel="other" start="20261211172900 +0300" stop="20261211175900 +0300"><title>Other</title></programme>
            </tv>
        """.trimIndent(), setOf("test"), from)
        assertEquals(setOf("test"), guide.keys)
        assertEquals("https://epg.example.org/t.png", guide.getValue("test").logo)
        assertEquals(IptvProgram(from, from + 1_800_000, "Programme", "Details"), guide.getValue("test").programmes.single())
        assertThrows(IllegalArgumentException::class.java) {
            UserIptvParser.guide("<!DOCTYPE tv SYSTEM 'file:///private'><tv/>", setOf("test"), from)
        }
    }

    @Test fun signedSiteChannelsRequireExplicitClassificationAndSignedWebOrigin() {
        val source = JSONObject("""{"base":"https://example.org","liveChannels":[{"id":"a","name":"Channel",
            "kind":"match","mode":"web","url":"https://example.org/live"}]}""")
        val row = LiveChannels.siteChannels(source, "publisher/p005", "P005").single()
        assertTrue(row.event && row.web && row.sitePackage)
        source.getJSONArray("liveChannels").getJSONObject(0).put("url", "https://outside.example.net/live")
        assertThrows(IllegalArgumentException::class.java) { LiveChannels.siteChannels(source, "publisher/p005", "P005") }
    }
    @Test fun fragmentsAreNotSentAsMediaPaths() {
        val parsed=UserIptvParser.playlist("#EXTM3U\n#EXTINF:-1,TRT 1\nhttps://media.example.org/live.php?id=1#.m3u8\n","qa","QA")
        assertEquals("https://media.example.org/live.php?id=1",parsed.channels.single().url)
    }
}
