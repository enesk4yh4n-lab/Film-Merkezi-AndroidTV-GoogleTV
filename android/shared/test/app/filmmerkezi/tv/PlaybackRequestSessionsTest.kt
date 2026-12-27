package app.filmmerkezi.tv

import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaybackRequestSessionsTest {
    @Test fun renewalChangesOnlyMatchingMediaRequestsWithoutChangingPlayerObjects() {
        val update=PlaybackRequestSessions.Update.parse(JSONObject("""{
            "match":{"hosts":["old-cdn.example"],"pathPrefix":"/media/"},
            "headers":{"X-Session":"renewed"},"query":{"token":"new-token"},
            "urlPrefixes":[{"from":"https://old-cdn.example/media/","to":"https://new-cdn.example/videos/"}] }"""))
        val request=Request.Builder().url("https://old-cdn.example/media/segment.ts?token=old&part=1").build()
        val renewed=update.apply(request)
        assertEquals("new-cdn.example",renewed.url.host);assertEquals("/videos/segment.ts",renewed.url.encodedPath)
        assertEquals("new-token",renewed.url.queryParameter("token"));assertEquals("1",renewed.url.queryParameter("part"))
        assertEquals("renewed",renewed.header("X-Session"))
        val unrelated=Request.Builder().url("https://other.example/media/segment.ts").build()
        assertSame(unrelated,update.apply(unrelated))
        assertEquals("old",request.url.queryParameter("token"))
    }
    @Test fun malformedRulesAndGlobalCookieHeadersAreNotAccepted() {
        for(raw in listOf(
            """{"match":{"hosts":["a.example"]},"headers":{"Cookie":"a=b"}}""",
            """{"match":{"hosts":["a.example:443"]}}""",
            """{"match":{"hosts":["a.example"],"pathPrefix":"/../"}}""",
            """{"match":{"hosts":["a.example"]},"urlPrefixes":[{"from":"https://a.example/a/","to":"http://b.example/a/"}]}"""
        ))assertThrows(Exception::class.java){PlaybackRequestSessions.Update.parse(JSONObject(raw))}
    }
}
