package app.filmmerkezi.tv.tv

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InteractiveEpisodePlaybackTest {
    @Test fun acceptsOnlySuccessfulPlayableHlsResponses() {
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\na.m3u8"
        assertTrue(accepted(200, master))
        assertTrue(accepted(200, "\uFEFF#EXTM3U\n#EXTINF:4,\nsegment.ts"))
        assertFalse(accepted(403, master))
        assertFalse(accepted(302, master))
        assertFalse(accepted(200, "<html>Temporarily unavailable</html>"))
        assertFalse(accepted(200, "#EXTM3U\n#EXT-X-VERSION:3"))
        assertFalse(accepted(200, " ".repeat(65536) + master))
    }

    private fun accepted(status: Int, body: String): Boolean = Response.Builder()
        .request(Request.Builder().url("https://media.example.test/master.m3u8").build())
        .protocol(Protocol.HTTP_1_1).code(status).message("Fixture").body(body.toResponseBody())
        .build().use { InteractiveEpisodePlayback.playablePlaylist(it) }
}
