package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.core.EmbeddedPlaybackPolicy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GenericBrowserRecipeTest {
    private fun site()=JSONObject("""{"browserPlaybackOrigin":"https://player.example.com",
      "embeddedPlayback":{"profile":"browser-hls-v1","commonNetwork":true,"mediaPathPrefix":"/",
       "recipe":{"entryTemplates":["/watch/{segment}","/series/{segment}/season/{number}/episode/{number}","/archive/{path}"],
        "queryKeys":[],"playlistFile":"master.m3u8","script":"void 0"}}}""")

    @Test fun packageCanDescribeMultipleNestedRoutesWithoutANewNativeProfile() {
        val policy=checkNotNull(EmbeddedPlaybackPolicy.fromManifest(site()))
        for(path in listOf("/watch/film-1","/series/example/season/2/episode/19","/archive/a/b/c"))
            assertTrue(path,policy.acceptsPlayer("https://player.example.com$path"))
        for(path in listOf("/watch/film/stream","/series/example/season/two/episode/1","/archive/","/unrelated/a"))
            assertFalse(path,policy.acceptsPlayer("https://player.example.com$path"))
        assertFalse(policy.acceptsPlayer("https://other.example.com/watch/film-1"))
        assertTrue(policy.isMasterPath("/master.m3u8"))
        assertTrue(policy.isMasterPath("/new/location/master.m3u8"))
        assertFalse(policy.isMasterPath("/new/location/audio.m3u8"))
    }

    @Test fun malformedTemplatesCannotChangeTheOriginOrInsertAnArbitraryRegex() {
        for(template in listOf("//other.example/a","/watch/../{segment}","/watch/{unknown}","/watch/(a+)+","/watch/{path}/tail")) {
            val site=site()
            site.getJSONObject("embeddedPlayback").getJSONObject("recipe").put("entryTemplates",org.json.JSONArray(listOf(template)))
            assertThrows(IllegalArgumentException::class.java) { EmbeddedPlaybackPolicy.fromManifest(site) }
        }
    }
}
