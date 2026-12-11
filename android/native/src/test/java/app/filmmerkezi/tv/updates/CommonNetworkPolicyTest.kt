package app.filmmerkezi.tv.updates

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature

class CommonNetworkPolicyTest {
    private fun document(host: String = "blueflix.top", match: String = "subdomains", extra: String = "") =
        """{"schemaVersion":1,"revision":2,"rules":[{"id":"cdn","host":"$host","match":"$match","uses":["media"]$extra}]}""".toByteArray()

    @Test fun subdomainsDoNotGrantApexOrLookalikeHosts() {
        val p = CommonNetworkPolicy.parse(document())
        assertTrue(p.allows("https://cdn5.blueflix.top/master.m3u8?t=abc", CommonNetworkPolicy.Use.MEDIA))
        for (u in listOf("https://blueflix.top/a", "https://blueflix.top.evil.com/a", "https://evilblueflix.top/a",
            "http://cdn5.blueflix.top/a", "https://user@cdn5.blueflix.top/a", "https://cdn5.blueflix.top:8443/a", "https://cdn5.blueflix.top/a#x")) {
            assertFalse(u, p.allows(u, CommonNetworkPolicy.Use.MEDIA))
        }
        assertFalse(p.allows("https://cdn5.blueflix.top/a", CommonNetworkPolicy.Use.SCRIPT))
    }

    @Test fun numberedHostsHaveExplicitBoundaries() {
        val p = CommonNetworkPolicy.parse(document("streambox{n}.xyz", "numbered"))
        assertTrue(p.allows("https://streambox25.xyz/a", CommonNetworkPolicy.Use.MEDIA))
        assertFalse(p.allows("https://streambox.xyz/a", CommonNetworkPolicy.Use.MEDIA))
        assertFalse(p.allows("https://streambox1234567.xyz/a", CommonNetworkPolicy.Use.MEDIA))
    }

    @Test fun scriptPathsArePreserved() {
        val p = CommonNetworkPolicy.parse(document("code.jquery.com", "exact", ""","exactPaths":["/jquery-3.7.1.min.js"]"""))
        assertTrue(p.allows("https://code.jquery.com/jquery-3.7.1.min.js", CommonNetworkPolicy.Use.MEDIA))
        assertFalse(p.allows("https://code.jquery.com/other.js", CommonNetworkPolicy.Use.MEDIA))
    }

    @Test fun twoNumericFieldsAreIndependentAndBounded() {
        val p = CommonNetworkPolicy.parse(document("ok{n}-{n}.vkuser.net", "numbered"))
        for (host in listOf("ok1-123", "ok6-31", "ok20-456", "ok21-987", "ok999999-999999")) {
            assertTrue(host, p.allows("https://$host.vkuser.net/video", CommonNetworkPolicy.Use.MEDIA))
        }
        for (host in listOf("ok-31", "ok6-", "okx-31", "ok6-x", "ok1000000-31", "ok6-1000000")) {
            assertFalse(host, p.allows("https://$host.vkuser.net/video", CommonNetworkPolicy.Use.MEDIA))
        }
        assertFalse(p.allows("https://ok6-31.vkuser.net.evil.com/video", CommonNetworkPolicy.Use.MEDIA))
        assertThrows(Exception::class.java) { CommonNetworkPolicy.parse(document("ok{n}-{n}-{n}.vkuser.net", "numbered")) }
    }

    @Test fun middleWildcardMatchesExactlyOneDnsLabel() {
        for (prefix in listOf("delta", "epsilon", "gamma")) {
            val p = CommonNetworkPolicy.parse(document("$prefix.*.click", "label-wildcard"))
            for (name in listOf("8e422ccca560b1", "new-server", "x", "a".repeat(63))) {
                assertTrue(p.allows("https://$prefix.$name.click/video", CommonNetworkPolicy.Use.MEDIA))
            }
            for (address in listOf("https://$prefix.click/video", "https://other.abc.click/video",
                "https://$prefix.a.b.click/video", "https://$prefix.abc.click.evil.com/video",
                "https://$prefix.${"a".repeat(64)}.click/video", "https://$prefix.-abc.click/video")) {
                assertFalse(address, p.allows(address, CommonNetworkPolicy.Use.MEDIA))
            }
        }
        for (host in listOf("delta.*.*.click", "delta.a*.click", "delta.example.*", "*.click")) {
            assertThrows(Exception::class.java) { CommonNetworkPolicy.parse(document(host, "label-wildcard")) }
        }
    }

    @Test fun numericPrefixAndWildcardShareOneLabel() {
        for ((domain, examples) in listOf(
            "97bf1.com" to listOf("s10-s501740", "s11-s1001604", "s25-new-server"),
            "s1q2105.com" to listOf("s10-5042yyg", "s12-next"),
        )) {
            val p = CommonNetworkPolicy.parse(document("s{n}-*.$domain", "numbered-label"))
            for (host in examples) assertTrue(host, p.allows("https://$host.$domain/a", CommonNetworkPolicy.Use.MEDIA))
            for (host in listOf("s-abc", "s1-", "sx-abc", "s1000000-abc", "s1-a.b", "s1-abc-", "s1-${"a".repeat(61)}")) {
                assertFalse(host, p.allows("https://$host.$domain/a", CommonNetworkPolicy.Use.MEDIA))
            }
            assertFalse(p.allows("https://s10-abc.$domain.evil.com/a", CommonNetworkPolicy.Use.MEDIA))
        }
        for (host in listOf("s{n}-*.com", "s{n}-**.example.com", "s{n}.example.*", "s{n}.*.example.com")) {
            assertThrows(Exception::class.java) { CommonNetworkPolicy.parse(document(host, "numbered-label")) }
        }
    }

    @Test fun numericFieldsCanBeInSeparateDnsLabels() {
        val p = CommonNetworkPolicy.parse(document("storage{n}.storagedomain{n}.cfd", "numbered"))
        for (host in listOf("storage3.storagedomain1.cfd", "storage12.storagedomain25.cfd")) {
            assertTrue(host, p.allows("https://$host/a", CommonNetworkPolicy.Use.MEDIA))
        }
        for (host in listOf("storage3.storagedomain.cfd", "storagedomain.cfd", "storagedomain3.cfd",
            "storage.storagedomain3.cfd", "storage3.storagedomainx.cfd", "storage3.storagedomain1.cfd.evil.com")) {
            assertFalse(host, p.allows("https://$host/a", CommonNetworkPolicy.Use.MEDIA))
        }
    }

    @Test fun additionalCdnFamiliesKeepLiteralDomainBoundaries() {
        for ((pattern, valid) in listOf(
            "hs{n}.nodedatastream.top" to "hs12.nodedatastream.top",
            "hs{n}.storagegridlink.top" to "hs4.storagegridlink.top",
            "eu{n}.tabii.com" to "eu2.tabii.com",
            "puhu4k-p{n}.mncdn.com" to "puhu4k-p5.mncdn.com",
            "s{n}.cdnimage4487.shop" to "s5.cdnimage4487.shop",
            "s{n}.images9202.shop" to "s3.images9202.shop",
            "s{n}.cdnstatic5675.shop" to "s28.cdnstatic5675.shop",
            "s{n}.imgcdn4936.shop" to "s42.imgcdn4936.shop",
        )) {
            val p = CommonNetworkPolicy.parse(document(pattern, "numbered"))
            assertTrue(valid, p.allows("https://$valid/a", CommonNetworkPolicy.Use.MEDIA))
            assertFalse(p.allows("https://$valid.evil.com/a", CommonNetworkPolicy.Use.MEDIA))
            assertFalse(p.allows("https://${valid.replace(Regex("[0-9]+"), "x")}/a", CommonNetworkPolicy.Use.MEDIA))
        }
    }

    @Test fun suffixWildcardSeparatesApexAndSubdomains() {
        val apex = CommonNetworkPolicy.parse(document("vidmoly.*", "suffix-wildcard"))
        val sub = CommonNetworkPolicy.parse(document("*.vidmoly.*", "suffix-wildcard"))
        for (suffix in listOf("biz", "me", "net", "org", "to", "online")) {
            assertTrue(apex.allows("https://vidmoly.$suffix/a", CommonNetworkPolicy.Use.MEDIA))
            assertFalse(sub.allows("https://vidmoly.$suffix/a", CommonNetworkPolicy.Use.MEDIA))
            assertTrue(sub.allows("https://srt.vidmoly.$suffix/a", CommonNetworkPolicy.Use.MEDIA))
            assertTrue(sub.allows("https://a.b.vidmoly.$suffix/a", CommonNetworkPolicy.Use.MEDIA))
            assertFalse(apex.allows("https://srt.vidmoly.$suffix/a", CommonNetworkPolicy.Use.MEDIA))
        }
        for (u in listOf("https://vidmoly.com.tr/a", "https://vidmoly.biz.evil.com/a",
            "https://evilvidmoly.biz/a", "https://vidmoly.123/a")) {
            assertFalse(apex.allows(u, CommonNetworkPolicy.Use.MEDIA))
            assertFalse(sub.allows(u, CommonNetworkPolicy.Use.MEDIA))
        }
        for (host in listOf("*.*", "vid*.com", "vidmoly.*.*.*", "*.vidmoly.*.com")) {
            assertThrows(Exception::class.java) { CommonNetworkPolicy.parse(document(host, "suffix-wildcard")) }
        }
    }

    @Test fun dizi89MediaFamilyAllowsRotatingSubdomainsOnlyForMediaAndSubtitles() {
        val p = CommonNetworkPolicy.parse("""{"schemaVersion":1,"revision":2,"rules":[{"id":"cdn","host":"makesomthingup.click","match":"subdomains","uses":["media","subtitle"]}]}""".toByteArray())
        for (host in listOf("one.makesomthingup.click", "cdn4.makesomthingup.click", "cdn5.makesomthingup.click")) {
            assertTrue(host, p.allows("https://$host/video/master.m3u8", CommonNetworkPolicy.Use.MEDIA))
            assertTrue(host, p.allows("https://$host/video/subtitle.vtt", CommonNetworkPolicy.Use.SUBTITLE))
            assertFalse(host, p.allows("https://$host/player/index.html", CommonNetworkPolicy.Use.PLAYER))
        }
        for (host in listOf("makesomthingup.click", "one.makesomthingup.click.evil.com", "evil-makesomthingup.click")) {
            assertFalse(host, p.allows("https://$host/video/master.m3u8", CommonNetworkPolicy.Use.MEDIA))
        }
    }

    @Test fun twoSuffixLabelsRequireExactlyTwoSections() {
        val p = CommonNetworkPolicy.parse(document("*.vidmoly.*.*", "suffix-wildcard"))
        for (host in listOf("srt.vidmoly.com.tr", "cdn.vidmoly.co.uk", "a.b.vidmoly.com.tr")) {
            assertTrue(host, p.allows("https://$host/a", CommonNetworkPolicy.Use.MEDIA))
        }
        for (host in listOf("vidmoly.com.tr", "srt.vidmoly.biz", "srt.vidmoly.com.tr.evil",
            "srt.evilvidmoly.com.tr", "srt.vidmoly.123.tr")) {
            assertFalse(host, p.allows("https://$host/a", CommonNetworkPolicy.Use.MEDIA))
        }
        val apex = CommonNetworkPolicy.parse(document("vidmoly.*.*", "suffix-wildcard"))
        assertTrue(apex.allows("https://vidmoly.com.tr/a", CommonNetworkPolicy.Use.MEDIA))
        assertFalse(apex.allows("https://srt.vidmoly.com.tr/a", CommonNetworkPolicy.Use.MEDIA))
    }

    @Test fun invalidDocumentsFailClosed() {
        for (raw in listOf(document("co.uk"), document("127.0.0.1", "exact"), document("localhost", "exact"),
            document("*.example.com", "exact"), document("example.com", "anything"),
            document("example.com", "exact", ""","exactPaths":["/a/../b"]"""),
            JSONObject(String(document())).put("revision", 2.5).toString().toByteArray(),
            JSONObject(String(document())).put("unknown", true).toString().toByteArray())) {
            assertThrows(Exception::class.java) { CommonNetworkPolicy.parse(raw) }
        }
    }

    @Test fun signaturePinnedKeyAndRevisionAreRequired() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val raw = document()
        val sig = Signature.getInstance("SHA256withRSA").run { initSign(pair.private); update(raw); sign() }
        assertEquals(2L, CommonNetworkPolicy.verify(raw, sig, pair.public, 1).revision)
        assertThrows(Exception::class.java) { CommonNetworkPolicy.verify(raw, sig, pair.public, 2) }
        assertThrows(Exception::class.java) { CommonNetworkPolicy.verify(document("other.net"), sig, pair.public, 1) }
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertThrows(Exception::class.java) { CommonNetworkPolicy.verify(raw, sig, other.public, 1) }
    }
}
