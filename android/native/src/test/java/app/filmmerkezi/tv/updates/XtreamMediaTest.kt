package app.filmmerkezi.tv.updates

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class XtreamMediaTest {
    @Test fun independentCategoryAndPlaybackKindsKeepLiveAddressesUnchanged() {
        val base="https://xtream.example.org/".toHttpUrl()
        val account=XtreamAccount("qa-user","qa-secret")
        assertEquals("https://xtream.example.org/live/qa-user/qa-secret/42.m3u8",XtreamIptv.media(base,account,"42").toString())
        assertEquals("/movie/qa-user/qa-secret/42.mkv",XtreamIptv.media(base,account,"42",IptvMediaKind.VOD,"mkv").encodedPath)
        assertEquals("/series/qa-user/qa-secret/42.mp4",XtreamIptv.media(base,account,"42",IptvMediaKind.SERIES).encodedPath)
        for(kind in IptvMediaKind.entries){
            val key=XtreamIptv.categoryKey(kind,"1")
            assertEquals(kind,XtreamIptv.categoryKind(key));assertEquals("1",XtreamIptv.categoryNumber(key))
        }
        assertThrows(IllegalArgumentException::class.java){XtreamIptv.media(base,account,"42",IptvMediaKind.VOD,"../ts")}
    }
    @Test fun seriesInfoOrdersRealSeasonsAndEpisodesWithoutInventingNumbers() {
        val rows=XtreamIptv.parseSeriesEpisodes("""{"episodes":{
            "2":[{"id":"22","title":"Second season","episode_num":2,"container_extension":"mkv"}],
            "1":[{"id":"12","title":"Second","episode_num":2},{"id":"11","title":"First","episode_num":1}],
            "unknown":[{"id":"99","title":"Unknown numbers"},{"id":"not-a-stream"}]
        }}""")
        assertEquals(listOf("11","12","22","99"),rows.map{it.id})
        assertEquals("mkv",rows[2].extension)
        assertNull(rows.last().season);assertNull(rows.last().number)
    }
}
