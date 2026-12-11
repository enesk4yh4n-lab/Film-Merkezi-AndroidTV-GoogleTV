package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.core.Sites
import app.filmmerkezi.tv.core.EmbeddedPlaybackPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class EmbeddedPlaybackManifestTest {
    @Test fun interactiveEpisodePolicyOnlyAcceptsProviderEpisodeAndHlsFamily() {
        val manifest = JSONObject("""{"id":"p018","browserPlaybackOrigin":"https://liderfilmizle.vip",
            "embeddedPlayback":{"profile":"interactive-episode-hls-v1","commonNetwork":true,
            "mediaPathPrefix":"/hls2/","playlistQuery":"t"}}""")
        val policy = checkNotNull(EmbeddedPlaybackPolicy.fromManifest(manifest))
        assertTrue(policy.interactive)
        assertTrue(policy.acceptsPlayer("https://liderfilmizle.vip/dizi/example/sezon-1/bolum-10"))
        assertFalse(policy.acceptsPlayer("https://liderfilmizle.vip/dizi/example/sezon-1/bolum-10?test=1"))
        assertFalse(policy.acceptsPlayer("https://liderfilmizle.vip/film/example"))
        assertFalse(policy.acceptsPlayer("https://other.example/dizi/example/sezon-1/bolum-10"))
        assertTrue(policy.isMasterPath("/hls2/fixture/master.m3u8"))
        assertFalse(policy.isMasterPath("/hls2/fixture/index-v1.m3u8"))
        assertFalse(policy.allowsMedia("https", "diziroom.com", "/hls2/fixture/master.m3u8"))
        assertFalse(policy.allowsMedia("https", "o3zr.uk-traffic-076.com.example", "/hls2/fixture/master.m3u8"))
        assertThrows(IllegalArgumentException::class.java) { EmbeddedPlaybackPolicy.fromManifest(manifest.put("id", "p016")) }
    }

    @Test fun standaloneRecipeLimitsTheEntryAndPostSuffix() {
        val site = JSONObject("""
            {"browserPlaybackOrigin":"https://player.example.com","embeddedPlayback":{
              "profile":"browser-hls-v1","commonNetwork":true,"mediaPathPrefix":"/videos/",
              "recipe":{"entryPath":"/v/","pathIsPrefix":true,"queryKeys":[],"playlistFile":"master.m3u8",
                        "sameOriginPostSuffix":"/stream","script":"void 0"}}}
        """.trimIndent())
        val policy = checkNotNull(EmbeddedPlaybackPolicy.fromManifest(site))
        assertTrue(policy.acceptsPlayer("https://player.example.com/v/episode-1"))
        assertFalse(policy.acceptsPlayer("https://player.example.com/v/episode-1/stream"))
        assertFalse(policy.acceptsPlayer("https://player.example.com/v/episode-1?extra=true"))
        assertEquals("/stream", policy.recipe?.postSuffix)
        val recipe = site.getJSONObject("embeddedPlayback").getJSONObject("recipe")
        for (path in listOf("/../api", "//other.example", "/stream?redirect=1")) {
            recipe.put("sameOriginPostSuffix", path)
            assertThrows(IllegalArgumentException::class.java) { EmbeddedPlaybackPolicy.fromManifest(site) }
        }
    }

    private fun module() = JSONObject("""
        {"schemaVersion":1,"platform":"android","runtime":"kotlin-dex-v1","sdkMin":1,"sdkMax":2,
         "id":"test-site","version":"1.0.0","type":"site","name":"Test site","entryClass":"app.filmmerkezi.addon.Example",
         "minAppVersionCode":36,"minSdk":23,"origins":["https://example.com"],
         "site":{"id":"future-site","name":"Test site","base":"https://example.com","browserPlaybackOrigin":"https://player.example.com"},
         "artifact":{"path":"packages/test-site/1.0.0/plugin.jar","size":1,"sha256":"${"a".repeat(64)}"}}
    """.trimIndent())

    private fun rules() = JSONObject("""
        {"profile":"jwplayer-hls-v1","mediaOrigins":["https://*.example.net","https://player.example.com"],
         "mediaPathPrefix":"/streams/videos/","playlistQuery":"token"}
    """.trimIndent())


    @Test fun legacyPackageKeepsItsBrowserOriginWithoutActivatingEmbeddedPlayback() {
        val parsed = UpdateProtocol.module(module().toString().toByteArray())
        assertNull(parsed.embeddedPlayback)
        assertEquals("https://player.example.com", parsed.site?.getString("browserPlaybackOrigin"))
    }

    @Test fun manifestRejectsInvalidProfileWildcardAndPaths() {
        for (policy in listOf(
            rules().put("profile", "custom"),
            rules().put("script", "fixture"),
            rules().put("mediaOrigins", JSONArray(listOf("https://*.co.uk"))),
            rules().put("mediaOrigins", JSONArray(listOf("https://127.0.0.1"))),
            rules().put("mediaOrigins", JSONArray(listOf("https://player.example.net:443"))),
            rules().put("mediaPathPrefix", "/stream/../"),
            rules().put("playlistQuery", "t=x"),
        )) {
            val candidate = module().apply { getJSONObject("site").put("embeddedPlayback", policy) }
            assertThrows(IllegalArgumentException::class.java) { UpdateProtocol.module(candidate.toString().toByteArray()) }
        }
    }

    @Test fun onlyVerifiedActiveSiteProvidesItsOwnRules() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val key = Base64.getEncoder().encodeToString(keyPair.public.encoded)
        val fingerprint = UpdateProtocol.fingerprint(key)
        val packageKey = "$fingerprint/test-site"
        val repo = "$fingerprint/test-repo"
        val manifest = module().apply { getJSONObject("site").put("embeddedPlayback", rules()) }
        val raw = manifest.toString().toByteArray()
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keyPair.private)
            update(raw)
            Base64.getEncoder().encodeToString(sign())
        }
        val record = JSONObject().put("manifest", String(raw, Charsets.UTF_8)).put("signature", signature)
            .put("artifact", "a".repeat(64)).put("repo", repo)
        val packages = JSONObject().put(packageKey, record)
        val state = JSONObject().put("packages", packages).put("repositories",
            JSONObject().put(repo, JSONObject().put("publicKey", key).put("fingerprint", fingerprint)))
        val before = Sites.all
        try {
            val verified = PackageSets.validate(state, packages, 45, 28)
            PackageSets.registerSites(state, verified)
            assertNull(Sites.embeddedPlayback("other-site"))
            val policy = checkNotNull(Sites.embeddedPlayback("future-site"))
            assertEquals("token", policy.playlistQuery)
            val path = "/streams/videos/film-123/master.m3u8"
            assertTrue(policy.isMasterPath(path))
            assertTrue(policy.allowsMedia("https", "cdn4.example.net", path))
            assertTrue(policy.allowsMedia("https", "player.example.com", path))
            assertFalse(policy.allowsMedia("https", "example.net", path))
            assertFalse(policy.allowsMedia("https", "cdn4.example.net.other.com", path))
            assertFalse(policy.allowsMedia("http", "cdn4.example.net", path))
            assertFalse(policy.allowsMedia("https", "cdn4.example.net", "/streams/videos/%2e%2e/file.ts"))
            record.put("enabled", false)
            PackageSets.registerSites(state, verified)
            assertNull(Sites.embeddedPlayback("future-site"))
            record.put("manifest", String(raw, Charsets.UTF_8).replace("*.example.net", "*.other.net"))
            assertThrows(IllegalArgumentException::class.java) { PackageSets.validate(state, packages, 45, 28) }
        } finally {
            Sites.installed(before)
        }
    }

    @Test fun dailymotionProfileIsLimitedToIzle7PlayerAndManifestRoute() {
        val policy = checkNotNull(EmbeddedPlaybackPolicy.fromManifest(JSONObject("""
            {"browserPlaybackOrigin":"https://geo.dailymotion.com","embeddedPlayback":{
              "profile":"dailymotion-hls-v1","mediaPathPrefix":"/cdn/manifest/video/","commonNetwork":true}}
        """.trimIndent())))
        val embedder = "https://www.izle7.com/kanal7/izle-82001-arafta-100-bolum-final-21-nisan-sali.html"
        assertTrue(policy.acceptsPlayer(
            "https://geo.dailymotion.com/player/x7tmt.html?video=k4pb9VrJdjckDjFCKGm&embedder=" + java.net.URLEncoder.encode(embedder, "UTF-8")))
        assertFalse(policy.acceptsPlayer(
            "https://geo.dailymotion.com/player/x7tmt.html?video=k4pb9VrJdjckDjFCKGm&embedder=https%3A%2F%2Fevil.example%2Fepisode"))
        assertFalse(policy.acceptsPlayer(
            "https://geo.dailymotion.com/player/x7tmt.html?video=k4pb9VrJdjckDjFCKGm&video=other&embedder=" + java.net.URLEncoder.encode(embedder, "UTF-8")))
        assertTrue(policy.isMasterPath("/cdn/manifest/video/xa66zq2.m3u8"))
        assertFalse(policy.isMasterPath("/cdn/manifest/video/../../master.m3u8"))
        assertFalse(policy.isMasterPath("/cdn/manifest/video/xa66zq2.m3u8/child"))
    }
}
