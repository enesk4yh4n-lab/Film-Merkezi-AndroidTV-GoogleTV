package app.filmmerkezi.tv.updates

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CancellationException

class UserIptvParserTest {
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
}
