package app.filmmerkezi.tv.updates

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginBrowserRequestTest {
    @Test fun postBridgeKeepsTheEndpointOnTheDeclaredOriginAndInstallsBeforePageScripts() {
        val input=request().put("url","https://player.example/watch/1?mode=sample")
            .put("sameOriginPostSuffix","/start").put("script","window.fixtureWrapped=true;")
            .put("document","<!doctype html><html><head><script>window.pageBoot=true;</script></head><body></body></html>")
        val value=PluginBrowserRequest.parse("prepare",input)
        assertEquals("https://player.example/watch/1/start",value.postEndpoint.toString())
        val document=checkNotNull(value.initialDocument())
        assertTrue(document.indexOf("window.fixtureWrapped")<document.indexOf("window.pageBoot"))
        assertTrue(matchesPluginBootstrapDocument("data:text/html;charset=utf-8;base64,"+java.util.Base64.getEncoder().encodeToString(document.toByteArray()),document))
        assertNotEquals(value.document,document)
    }
    @Test fun postBridgeRejectsOtherOriginsQueriesTraversalAndHtmlTerminators() {
        for(suffix in listOf("https://other.example/start","//other.example","/../start","/a/b","/start?token=x","/%2fstart",""))
            assertThrows(Exception::class.java){PluginBrowserRequest.parse("prepare",request().put("sameOriginPostSuffix",suffix))}
        assertThrows(Exception::class.java){PluginBrowserRequest.parse("prepare",request().put("sameOriginPostSuffix","/start").put("script","window.x='</ScRiPt>'"))}
    }
    @Test fun ordinaryBrowserRequestsDoNotInjectAnEarlyScriptOrInventAPostEndpoint() {
        val document="<!doctype html><body>recorded document</body>"
        val value=PluginBrowserRequest.parse("evaluate",request().put("document",document))
        assertNull(value.postEndpoint);assertEquals(document,value.initialDocument())
    }
    private fun request()=JSONObject("""{"url":"https://player.example/watch/1","script":"document.title",
        "match":{"pathPrefix":"/streams/","playlistFile":"master.m3u8"}}""")
    @Test fun mediaMatchUsesPluginInputInsteadOfSiteNames() {
        val value=PluginBrowserRequest.parse("prepare",request())
        assertTrue(value.matches("https://new-cdn.example/streams/1/master.m3u8?token=x".toHttpUrl()))
        assertFalse(value.matches("https://new-cdn.example/streams/1/audio.m3u8".toHttpUrl()))
        assertFalse(value.matches("https://new-cdn.example/unrelated/master.m3u8".toHttpUrl()))
        assertEquals(25000L,value.timeoutMs)
    }
    @Test fun invalidSchemesPathsAndBudgetsAreRejected() {
        for(change in listOf<(JSONObject)->Unit>(
            {it.put("url","http://player.example/a")},
            {it.put("url","https://user:password@player.example/a")},
            {it.put("timeoutMs",100000)}, {it.put("pollMs",0)},
            {it.put("script","x".repeat(16385))},
            {it.getJSONObject("match").put("pathPrefix","/streams/../")}
        )) assertThrows(Exception::class.java) { PluginBrowserRequest.parse("prepare",request().also(change)) }
    }
    @Test fun extensionlessHlsCanBeMatchedByHostPathAndExactQuery() {
        val input=request().put("match",JSONObject("""{"hosts":["new-cdn.example"],"pathPrefix":"/play/","playlistFile":"manifest","query":{"id":"77"}}"""))
        val value=PluginBrowserRequest.parse("prepare",input)
        assertTrue(value.matches("https://new-cdn.example/play/manifest?id=77&token=temporary".toHttpUrl()))
        assertFalse(value.matches("https://other.example/play/manifest?id=77".toHttpUrl()))
        assertFalse(value.matches("https://new-cdn.example/play/manifest?id=78".toHttpUrl()))
        assertFalse(value.matches("https://new-cdn.example/play/manifest?id=77&id=77".toHttpUrl()))
        assertFalse(value.matches("https://new-cdn.example/play/ad?id=77".toHttpUrl()))
    }
}
