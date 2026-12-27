package app.filmmerkezi.tv.updates

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LiveChannelsTest {
    @Test fun liveChannelsMergeOnlyQualitySuffixesAndKeepOriginalSources() {
        fun channel(id: String, name: String, source: String = id, event: Boolean = false) =
            LiveChannel(id, name, "TV", "https://media.example.com/$id.m3u8", false,
                source = source, event = event)

        val original = listOf(
            channel("main", "TRT 1"),
            channel("hd", "TRT 1 HD", "M3U"),
            channel("full", "TRT 1 (1080p)", "Xtream"),
            channel("match-a", "TRT Spor HD", event = true),
            channel("match-b", "TRT Spor", event = true),
            channel("one", "Bein Sports 1"),
            channel("two", "Bein Sports 2"),
            channel("plus", "S Sport Plus 1"),
            channel("plain", "S Sport 1")
        )
        val originalNames = original.map { it.name }
        val merged = LiveChannels.groupChannels(original)

        val trt = merged.single { it.name == "TRT 1" }
        assertEquals(listOf("TRT 1", "TRT 1 HD", "TRT 1 (1080p)"), trt.variants.map { it.name })
        assertEquals(setOf("main", "hd", "full"), trt.variants.map { it.id }.toSet())
        assertEquals(2, merged.count { it.event })
        assertEquals(merged.size, merged.map { it.id }.toSet().size)
        assertEquals(4, merged.count { it.name.startsWith("Bein Sports") || it.name.startsWith("S Sport") })
        assertEquals(originalNames, original.map { it.name })
    }

    @Test fun liveChannelGroupIdentityIsStableAndDistinctiveTokensRemain() {
        fun channel(id: String, name: String) =
            LiveChannel(id, name, "", "https://media.example.com/$id.m3u8", false)

        val first = LiveChannels.groupChannels(listOf(channel("one", "BEIN SPORTS 1")))
        val refreshed = LiveChannels.groupChannels(listOf(
            channel("two", "Bein Sports 2 HD"), channel("one", "BEIN SPORTS 1 FHD")
        ))
        assertEquals(first.single().id, refreshed.single { it.name == "BEIN SPORTS 1" }.id)
        assertEquals("TRT Spor Yildiz", LiveChannels.cleanChannelName("TRT Spor Yildiz"))
        assertEquals("Star TV +1", LiveChannels.cleanChannelName("Star TV +1"))
        assertEquals("TRT 1", LiveChannels.cleanChannelName("TRT 1 (1440p) [Geo-blocked]"))
        assertEquals("Kanal", LiveChannels.cleanChannelName("Kanal 4K"))
        assertEquals(2, LiveChannels.groupChannels(listOf(
            channel("trt1", "TRT1"), channel("trt-space", "TRT 1")
        )).size)
        assertEquals(
            4,
            LiveChannels.groupChannels(listOf(
                channel("plus", "Kanal +1"),
                channel("space", "Kanal 1"),
                channel("accent", "Kanal Çağrı"),
                channel("ascii", "Kanal Cagri")
            )).size
        )
    }

    @Test fun liveManifestReadAcceptsOneMiBAndRejectsLargerBodies() {
        val limit = UserIptvNetwork.liveManifestLimit
        assertEquals(1024 * 1024, limit)
        assertEquals(limit, UserIptvNetwork.read(ByteArray(limit).inputStream(), limit).size)
        assertTrue(runCatching {
            UserIptvNetwork.read(ByteArray(limit + 1).inputStream(), limit)
        }.exceptionOrNull() is java.io.IOException)
    }

    @Test fun m3uAcceptsTenMiBAndRejectsLargerBodies() {
        val prefix = "#EXTM3U\n#"
        val tail = "\n#EXTINF:-1,Kanal\nhttps://media.example.com/channel.m3u8\n"
        val list = prefix + "x".repeat(10 * 1024 * 1024 - prefix.length - tail.length) + tail
        assertEquals("Kanal", UserIptvParser.playlist(list, "fixture", "Fixture").channels.single().name)
        assertTrue(runCatching { UserIptvParser.playlist(list + "x", "fixture", "Fixture") }.isFailure)
    }

    @Test fun publicLiveMediaRelaxesOnlyLiveMediaHostChecks() {
        val policy = CommonNetworkPolicy.parse("""{"schemaVersion":1,"revision":1,"rules":[
            {"id":"fixed","host":"known.example.com","match":"exact","uses":["media"]}]}""".toByteArray())
        val newHost = "https://new.example.com/master.m3u8"
        assertFalse(LiveChannels.mediaAllowed(policy, newHost))
        val enabled = policy.withPublicLiveMedia()
        assertTrue(LiveChannels.mediaAllowed(enabled, newHost))
        assertFalse(enabled.allows(newHost, CommonNetworkPolicy.Use.SITE))
        for (url in listOf("http://new.example.com/live", "https://localhost/live",
            "https://127.0.0.1/live", "https://new.example.com:8443/live", "https://user@new.example.com/live")) {
            assertFalse(LiveChannels.mediaAllowed(enabled, url))
        }
        for (host in listOf("127.0.0.1", "192.168.1.1", "100.64.0.1", "169.254.169.254", "::1", "fd00::1"))
            assertFalse(UserIptvNetwork.isPublic(java.net.InetAddress.getByName(host)))
        assertTrue(UserIptvNetwork.isPublic(java.net.InetAddress.getByName("8.8.8.8")))
    }

    @Test fun githubSearchFindsChannelNamesAndExcludesHlsVideoManifests() = kotlinx.coroutines.runBlocking {
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val search = GitHubIptvSearch { url, _ ->
            requests.incrementAndGet()
            when (url.encodedPath) {
                "/search/repositories" -> if (url.queryParameter("q")?.startsWith("iptv in:") == true)
                    """{"items":[{"full_name":"owner/iptv","default_branch":"main"}]}""" else """{"items":[]}"""
                "/repos/owner/iptv/git/trees/main" -> """{"tree":[
                    {"type":"blob","path":"public.m3u8","size":100},
                    {"type":"blob","path":"trt-hls.m3u8","size":100}]}"""
                "/owner/iptv/main/public.m3u8", "/iptv-org/iptv/master/streams/tr.m3u" ->
                    "#EXTM3U\n#EXTINF:-1 tvg-id=\"trt.tr\",TRT Spor\nhttps://media.example.com/live.m3u8\n"
                else -> "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nsegment.ts\n"
            }
        }
        assertEquals(setOf("streams/tr.m3u", "public.m3u8"), search.search("TRT Spor").map { it.path }.toSet())
        val afterFirst = requests.get()
        assertEquals(2, search.search("trt spor").size)
        assertEquals(afterFirst, requests.get())
        assertEquals(2, search.discover("TRT Spor", force = true).rows.size)
        assertTrue(requests.get() > afterFirst)
        assertEquals("streams/tr.m3u", search.search("Turkiye").single().path)
        val general = search.search("  ")
        assertEquals(setOf("streams/tr.m3u", "public.m3u8"), general.map { it.path }.toSet())
        assertTrue(general.all { it.channelCount == 1 && it.matches.isEmpty() })
    }

    @Test fun githubPreservesVerifiedListsWhenRepositorySearchFails() = kotlinx.coroutines.runBlocking {
        val search = GitHubIptvSearch { url, _ ->
            when (url.encodedPath) {
                "/iptv-org/iptv/master/streams/tr.m3u" ->
                    "#EXTM3U\n#EXTINF:-1,Test Kanal\nhttps://media.example.com/live.m3u8\n"
                else -> throw java.io.IOException("fixture unavailable")
            }
        }
        val found = search.discover("Test Kanal")
        assertTrue(found.partial)
        assertEquals(listOf("Test Kanal"), found.rows.single().matches)
        val unavailable = search.discover("Haber")
        assertTrue(unavailable.partial)
        assertTrue(unavailable.rows.isEmpty())
    }

    @Test fun githubChecksLaterFilesWhenFirstCandidatesAreVideoManifests() = kotlinx.coroutines.runBlocking {
        val search = GitHubIptvSearch { url, _ ->
            when (url.encodedPath) {
                "/search/repositories" -> """{"items":[{"full_name":"owner/iptv","default_branch":"main"}]}"""
                "/repos/owner/iptv/git/trees/main" -> """{"tree":[
                    {"type":"blob","path":"1.m3u8","size":100},
                    {"type":"blob","path":"2.m3u8","size":100},
                    {"type":"blob","path":"3.m3u8","size":100},
                    {"type":"blob","path":"4.m3u","size":100}]}"""
                "/owner/iptv/main/4.m3u" -> "#EXTM3U\n#EXTINF:-1,Kanal\nhttps://media.example.com/live.m3u8\n"
                else -> "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nsegment.ts\n"
            }
        }
        assertEquals("4.m3u", search.search("").single().path)
    }

    @Test fun githubGeneralSearchContinuesWithNewRepositoriesAndRetriesFailedPage() = kotlinx.coroutines.runBlocking {
        var failPageTwo = true
        val search = GitHubIptvSearch { url, _ ->
            when (url.encodedPath) {
                "/search/repositories" -> {
                    val page = url.queryParameter("page")!!.toInt()
                    assertEquals("5", url.queryParameter("per_page"))
                    if (page == 2 && failPageTwo) throw java.io.IOException("fixture unavailable")
                    """{"total_count":6,"items":[{"full_name":"owner/iptv-$page","default_branch":"main"}]}"""
                }
                "/repos/owner/iptv-1/git/trees/main", "/repos/owner/iptv-2/git/trees/main" ->
                    """{"tree":[{"type":"blob","path":"channels.m3u8","size":100}]}"""
                else -> "#EXTM3U\n#EXTINF:-1,Test Kanal\nhttps://media.example.com/live.m3u8\n"
            }
        }
        val first = search.discover("")
        assertEquals(2, first.nextPage)
        assertTrue(first.rows.any { it.repository == "owner/iptv-1" })
        val failed = search.discover("", page = 2)
        assertEquals(2, failed.nextPage)
        assertTrue(failed.partial)
        assertTrue(failed.rows.isEmpty())
        failPageTwo = false
        val next = search.discover("", page = 2)
        assertEquals("owner/iptv-2", next.rows.single().repository)
        assertNull(next.nextPage)
        assertFalse(next.partial)
    }

    @Test fun xtreamUsesExplicitGuideIdsAndCategoryNames() {
        val server = requireNotNull(XtreamIptv.server("https://iptv.example.com/root"))
        val account = XtreamAccount("name/test", "secret?/#", "Spor")
        val xml = account.endpoint(server, "xmltv.php")
        assertEquals("secret?/#", xml.queryParameter("password"))
        assertEquals("/root/xmltv.php", xml.encodedPath)
        val list = XtreamIptv.render(server, account, org.json.JSONArray("""[
            {"category_id":1,"category_name":"Spor"},{"category_id":2,"category_name":"Haber"}]"""),
            org.json.JSONArray("""[
            {"stream_id":41,"name":"Kanal","category_id":"1","epg_channel_id":"one.tr","stream_icon":"https://img.example.com/logo.png"},
            {"stream_id":42,"name":"Haber","category_id":2}]"""))
        val channel = UserIptvParser.playlist(list, "xtream", "Fixture").channels.single()
        assertEquals("Spor", channel.group)
        assertEquals("one.tr", channel.tvgId)
        assertEquals("https://img.example.com/logo.png", channel.logo)
        assertTrue(channel.url.endsWith("/live/name%2Ftest/secret%3F%2F%23/41.m3u8"))
        val ts = XtreamIptv.render(server, XtreamAccount("user", "secret", transportStream = true),
            org.json.JSONArray(), org.json.JSONArray("""[{"stream_id":41,"name":"Kanal"}]"""))
        assertTrue(UserIptvParser.playlist(ts, "xtream", "Fixture").channels.single().url.endsWith("/41.ts"))
        val guide = """<tv><channel id="one.tr"><icon src="https://img.example.com/guide.png"/></channel></tv>"""
        val compressed = java.io.ByteArrayOutputStream().apply {
            java.util.zip.GZIPOutputStream(this).use { it.write(guide.toByteArray()) }
        }.toByteArray()
        val parsed = UserIptvParser.guide(UserIptvNetwork.uncompress(compressed, 1024), setOf(channel.tvgId), 0)
        assertEquals("https://img.example.com/guide.png", parsed.getValue("one.tr").logo)
    }

    @Test fun xtreamLimitsProviderRequestToMatchingCategories() = kotlinx.coroutines.runBlocking {
        val address = requireNotNull(XtreamIptv.server("https://iptv.example.com"))
        val playlist = XtreamIptv.playlist(address, XtreamAccount("user", "secret", category = "Spor")) { url ->
            assertEquals("/player_api.php", url.encodedPath)
            assertEquals("user", url.queryParameter("username"))
            when (url.queryParameter("action")) {
                "get_live_categories" -> org.json.JSONArray("""[
                    {"category_id":1,"category_name":"Spor"},{"category_id":2,"category_name":"Haber"}]""")
                "get_live_streams" -> {
                    assertEquals("1", url.queryParameter("category_id"))
                    org.json.JSONArray("""[{"stream_id":42,"name":"Kanal"}]""")
                }
                else -> error("Unexpected API request")
            }
        }
        assertEquals("Spor", UserIptvParser.playlist(playlist, "xtream", "Fixture").channels.single().group)
    }

    @Test fun xtreamSupportsCustomPortsAndFetchedPlaylistAddressesStillRequireHttps() = kotlinx.coroutines.runBlocking {
        val typed = requireNotNull(XtreamIptv.server("provider.example.org:8080"))
        assertTrue(typed.isHttps)
        assertEquals(8080, typed.port)
        val http = requireNotNull(XtreamIptv.server("http://provider.example.org:8080"))
        assertFalse(http.isHttps)
        assertNull(XtreamIptv.server("http://127.0.0.1:8080"))
        assertNull(XtreamIptv.server("http://169.254.169.254:8080"))
        val account = XtreamAccount("user", "secret", "News", transportStream = true, categoryId = "42")
        val playlist = XtreamIptv.playlist(http, account) { url ->
            assertEquals("42", url.queryParameter("category_id"))
            assertEquals("get_live_streams", url.queryParameter("action"))
            org.json.JSONArray("""[{"stream_id":6,"name":"Channel"}, {"stream_id":7,"name":"Other","category_id":70}]""")
        }
        assertNull(UserIptvNetwork.address("http://provider.example.org:8080/list.m3u"))
        assertEquals(1, UserIptvParser.playlist(playlist, "local", "Fixture").channels.size)
        val channel = UserIptvParser.playlist(playlist, "xtream", "Fixture", xtreamServer = http).channels.single()
        assertEquals("News", channel.group)
        assertTrue(channel.url.endsWith("/6.ts"))
    }

    @Test fun siteSchedulesRequireDatesAndKeepProgrammeOrderAcrossMidnight() {
        val now = """
            <script type="application/ld+json">{"@type":"BroadcastEvent","isLiveBroadcast":true,
                "startDate":"2026-12-11T22:45:00+03:00","endDate":"2026-12-12T01:45:00+03:00"}</script>
            <section class="schedule">
                <div class="schedule-program"><span class="program-time">22.45</span><span class="program-name">Evening</span></div>
                <div class="schedule-program"><span class="program-time">01.45</span><span class="program-name">Late</span></div>
                <div class="schedule-program"><span class="program-time">02.45</span><span class="program-name">Next</span></div>
            </section>
        """.trimIndent()
        val nowRows = SiteLiveGuide.parse(now, "broadcast-event")
        assertEquals(listOf("Evening", "Late"), nowRows.map { it.title })
        assertEquals(nowRows.first().end, nowRows.last().start)
        assertTrue(SiteLiveGuide.parse(now.substringAfter("</script>"), "broadcast-event").isEmpty())

        val row = """{"startTime":"2026-12-11T19:30:00.000Z","endTime":"2026-12-11T21:45:00.000Z","duration":135,"title":"Film","description":"Actual description"}"""
        val script = "<script>self.__next_f.push(" + org.json.JSONArray().put(1).put("7:$row") + ")</script>"
        assertEquals("Actual description", SiteLiveGuide.parse(script, "dated-schedule").single().description)
    }
    private fun list(url:String)="""#EXTM3U
        |#EXTINF:-1 tvg-id="star.tr" group-title="Türkiye, Ulusal",Star TV
        |$url
        |#EXTINF:-1,atv
        |#EXTFM-WEB
        |https://www.atv.com.tr/canli-yayin
        |#EXTINF:-1,HTTP
        |http://example.com/a.m3u8
        |#EXTINF:-1,Credential
        |https://u:p@example.com/a.m3u8
        |#EXTINF:-1,Unmarked web page
        |https://example.com/play
        |""".trimMargin()

    @Test fun playlistSeparatesMediaAndWebAndKeepsIdsAcrossAddressChanges(){
        val a=LiveChannels.parse(list("https://a.example.com/one.m3u8?x=1"),"publisher/iptv001")
        val b=LiveChannels.parse(list("https://b.example.com/two.m3u8"),"publisher/iptv001")
        assertEquals(listOf("Star TV","atv"),a.map{it.name})
        assertEquals("Türkiye, Ulusal",a[0].group)
        assertFalse(a[0].web)
        assertTrue(a[1].web)
        assertEquals(a.map{it.id},b.map{it.id})
    }

    @Test fun dataArchiveCannotContainDex(){
        val file=kotlin.io.path.createTempFile().toFile()
        try {
            fun write(vararg names:String)=ZipOutputStream(file.outputStream()).use{zip->
                names.forEach{
                    zip.putNextEntry(ZipEntry(it))
                    zip.write(list("https://example.com/live.m3u8").toByteArray())
                    zip.closeEntry()
                }
            }
            write("channels.m3u")
            assertEquals(2,LiveChannels.readPackage(file,"iptv001").size)
            write("channels.m3u","classes.dex")
            assertTrue(runCatching{LiveChannels.readPackage(file,"iptv001")}.isFailure)
        } finally { file.delete() }
    }

    @Test fun iptvCannotDeclareExecutableEntryOrUseSiteCode(){
        val m=JSONObject("""{"schemaVersion":1,"platform":"android","runtime":"iptv-m3u-v1","sdkMin":1,"sdkMax":2,
            "id":"iptv001","type":"iptv","version":"3.0.0","name":"iptv001","minAppVersionCode":54,"minSdk":23,
            "minNetworkPolicyRevision":1,"artifact":{"path":"packages/iptv001/3.0.0/channels.zip","size":20,"sha256":"${"0".repeat(64)}"}}""")
        fun read()=UpdateProtocol.module(m.toString().toByteArray())
        val module=read()
        assertEquals("",module.entry)
        assertEquals(UpdateProtocol.IPTV_SCHEMA,module.repositorySchema)
        assertFalse(module.standalone)
        assertFalse(UpdateProtocol.isInstallable("resolver"))
        assertTrue(UpdateProtocol.isInstallable(module.type))
        m.put("entryClass","app.filmmerkezi.addon.Entry")
        assertTrue(runCatching(::read).isFailure)
        m.remove("entryClass")
        val wrongRuntime=JSONObject(m.toString()).put("schemaVersion",3).put("runtime","kotlin-dex-v3")
            .put("sdkMin",3).put("sdkMax",4)
        assertTrue(runCatching{UpdateProtocol.module(wrongRuntime.toString().toByteArray())}.isFailure)
        m.put("id","p001")
        assertTrue(runCatching(::read).isFailure)
    }
}
