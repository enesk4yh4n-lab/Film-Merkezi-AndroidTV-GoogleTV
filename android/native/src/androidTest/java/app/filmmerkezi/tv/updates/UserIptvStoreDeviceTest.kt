package app.filmmerkezi.tv.updates

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class UserIptvStoreDeviceTest {
    @Test fun xtreamSyncCanPauseResumeAndHonoursThreeDayExpiry(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val disk = File(context.cacheDir, "iptv-sync-" + UUID.randomUUID())
        var clock = System.currentTimeMillis()
        val calls = mutableListOf<String>()
        val secondCategoryStarted = CompletableDeferred<Unit>()
        val releaseSecondCategory = CompletableDeferred<Unit>()
        val store = UserIptv(context, disk, now = { clock }) { _, _, categoryId ->
            synchronized(calls) { calls.add(categoryId) }
            if (categoryId == "2") {
                secondCategoryStarted.complete(Unit)
                releaseSecondCategory.await()
            }
            listOf(XtreamChannelCache.Entry(categoryId, "Kanal $categoryId", "", ""))
        }
        try {
            val list = store.newList("Sync QA").copy(
                address = "https://xtream-sync.invalid",
                xtream = XtreamAccount("sync-user", "sync-secret")
            )
            store.saveIndexed(list, listOf(XtreamIptv.Category("1", "A kategori"), XtreamIptv.Category("2", "B kategori")))

            store.startXtreamSync(list.id)
            withTimeout(5_000) { secondCategoryStarted.await() }
            store.pauseXtreamSync(list.id)
            val paused = store.xtreamSyncProgress.value.getValue(list.id)
            assertFalse(paused.running)
            assertTrue(paused.paused)
            assertEquals(1, paused.completedCategories)
            assertEquals(2, paused.totalCategories)
            assertEquals(listOf("1", "2"), synchronized(calls) { calls.toList() })

            releaseSecondCategory.complete(Unit)
            store.startXtreamSync(list.id)
            withTimeout(5_000) {
                store.xtreamSyncProgress.first { progress ->
                    progress[list.id]?.let { !it.running && !it.paused && it.completedCategories == 1 } == true
                }
            }
            assertEquals(listOf("1", "2", "2"), synchronized(calls) { calls.toList() })

            clock += 3L * 24 * 60 * 60 * 1000 - 1
            store.startXtreamSync(list.id)
            assertEquals(3, synchronized(calls) { calls.size })

            clock += 1
            store.startXtreamSync(list.id)
            withTimeout(5_000) {
                store.xtreamSyncProgress.first { progress ->
                    progress[list.id]?.let { !it.running && !it.paused && it.completedCategories == 2 } == true
                }
            }
            assertEquals(listOf("1", "2", "2", "1", "2"), synchronized(calls) { calls.toList() })
        } finally {
            store.pauseXtreamSync(store.state.value.lists.firstOrNull()?.id.orEmpty())
            context.deleteDatabase(disk.nameWithoutExtension + "-channels.db")
            disk.delete()
        }
    }

    @Test fun importedFileSurvivesReopenAndFailedReplacement(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val disk = File(context.cacheDir, "iptv-import-" + UUID.randomUUID())
        val store = UserIptv(context, disk)
        try {
            val draft = store.newList("My file")
            val playlist = "#EXTM3U\n#EXTINF:-1,Example\nhttps://example.org/live.m3u8\n"
            store.importFile(draft, playlist)
            val saved = store.state.value.lists.single()
            val channel = UserIptvParser.playlist(saved.playlist, saved.id, saved.name).channels.single()
            store.toggle(channel.id, hidden = false)
            val reopened = UserIptv(context, disk)
            reopened.load()
            reopened.refreshList(saved.id)
            val before = reopened.state.value
            assertTrue(channel.id in before.favourites)
            assertNotNull(runCatching { reopened.importFile(saved, "#EXTM3U\n#EXT-X-ENDLIST") }.exceptionOrNull())
            assertEquals(before, reopened.state.value)
            reopened.importFile(saved, playlist.replace("/live.m3u8", "/updated.m3u8"))
            assertEquals(saved.id, reopened.state.value.lists.single().id)
            assertTrue(channel.id in reopened.state.value.favourites)
            assertTrue(reopened.state.value.lists.single().playlist.contains("/updated.m3u8"))
        } finally { disk.delete() }
    }

    @Test fun largeXtreamCatalogueUsesPagedRowsAndSurvivesRestart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "iptv-cache-qa-" + UUID.randomUUID()
        val account = IptvList("fixture", "Xtream QA", "https://account.example.org", "", "", 0,
            xtream = XtreamAccount("fixture-user", "fixture-secret", transportStream = true), xtreamCacheKey = "owner")
        val groups = (1..229).map { XtreamIptv.Category(it.toString(), "Kategori $it") }
        try {
            fun withCache(block: (XtreamChannelCache) -> Unit) {
                val db = XtreamChannelCache(context, name)
                try { block(db) } finally { db.close() }
            }
            withCache { db ->
                db.replaceCategories(account.xtreamCacheKey, groups)
                for ((index, group) in db.groups(listOf(account.xtreamCacheKey)).withIndex()) {
                    val channels = (1..75).map { offset ->
                        val id = (index * 75 + offset).toString()
                        XtreamChannelCache.Entry(id, "Kanal $id", "guide.$id", "")
                    }
                    db.replaceChannels(group, account.id, channels, 1000)
                }
            }
            val readStart = android.os.SystemClock.elapsedRealtime()
            withCache { db ->
                val accounts = listOf(account)
                assertEquals(201, db.channels(accounts, null, emptyList(), null, emptySet(), 201).size)
                println("Xtream cache reopened and first 201 rows read in ${android.os.SystemClock.elapsedRealtime() - readStart} ms")
                assertEquals(229, db.groups(listOf("owner")).size)
                assertEquals(17_175, db.identities("owner").size)
                val match = db.channels(accounts, null, listOf("17175"), null, emptySet(), 10).single()
                assertEquals("Kanal 17175", match.name)
                assertEquals("17175.ts", match.url.substringAfterLast('/'))
                assertEquals(75, db.channels(accounts, match.group, emptyList(), null, emptySet(), 100).size)
                assertEquals(match.id, db.channels(accounts, null, emptyList(), setOf(match.id), emptySet(), 10).single().id)
                assertTrue(db.channels(accounts, null, listOf("17175"), null, setOf(match.id), 10).isEmpty())
                assertFalse(context.getDatabasePath(name).readBytes().toString(Charsets.ISO_8859_1).contains("fixture-secret"))
            }
        } finally { context.deleteDatabase(name) }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun authorizedXtreamAccountImportsAndPlays(): Unit = runBlocking {
        val secret = InstrumentationRegistry.getArguments().getString("xtreamFixture")
        org.junit.Assume.assumeNotNull(secret)
        val fixture = org.json.JSONObject(android.util.Base64.decode(secret, android.util.Base64.DEFAULT).toString(Charsets.UTF_8))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val server = requireNotNull(XtreamIptv.server(fixture.getString("server")))
        val account = XtreamAccount(fixture.getString("username"), fixture.getString("password"))
        val session = XtreamIptv.login(server, account)
        val category = session.categories.firstOrNull { it.name.contains("ulusal", ignoreCase = true) }
            ?: session.categories.first()
        val selected = XtreamAccount(account.username, account.password, category.name, session.transportStream, category.id)
        val disk = File(context.cacheDir, "iptv-provider-test-" + UUID.randomUUID())
        val store = UserIptv(context, disk)
        try {
            store.save(store.newList("Provider QA").copy(address = server.toString(), xtream = selected))
            check(!disk.readText().contains(account.password))
            val restored = UserIptv(context, disk).also { it.load() }.state.value.lists.single()
            val channels = UserIptvParser.playlist(restored.playlist, restored.id, restored.name, xtreamServer = server).channels
            check(channels.isNotEmpty())
            val upstream = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(
                UserIptvNetwork.xtreamClient(server, media = true))
            val player = withContext(Dispatchers.Main) {
                androidx.media3.exoplayer.ExoPlayer.Builder(context)
                    .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(upstream)).build()
            }
            val screen = androidx.test.core.app.ActivityScenario.launch(app.filmmerkezi.tv.tv.TvActivity::class.java)
            try {
                screen.onActivity { activity ->
                    activity.setContentView(androidx.media3.ui.PlayerView(activity).apply {
                        useController = false
                        this.player = player
                    })
                }
                var passed = false
                for (channel in channels.take(3)) {
                    withContext(Dispatchers.Main) {
                        player.setMediaItem(androidx.media3.common.MediaItem.fromUri(channel.url))
                        player.prepare()
                        player.play()
                    }
                    val start = withTimeoutOrNull(13_000) {
                        while (true) {
                            val state = withContext(Dispatchers.Main) {
                                Triple(player.isPlaying, player.currentPosition, player.playerError != null)
                            }
                            if (state.third) return@withTimeoutOrNull null
                            if (state.first) return@withTimeoutOrNull state.second
                            delay(200)
                        }
                        @Suppress("UNREACHABLE_CODE") null
                    } ?: continue
                    passed = withTimeoutOrNull(22_000) {
                        while (true) {
                            val state = withContext(Dispatchers.Main) {
                                val counters = player.videoDecoderCounters
                                counters?.ensureUpdated()
                                Triple(counters?.renderedOutputBufferCount ?: 0, player.currentPosition, player.playerError != null)
                            }
                            if (state.third) return@withTimeoutOrNull false
                            if (state.first > 1 && state.second - start >= 15_000) return@withTimeoutOrNull true
                            delay(300)
                        }
                        @Suppress("UNREACHABLE_CODE") false
                    } == true
                    if (passed) break
                }
                assertTrue("Xtream first video frame and 15 seconds of playback", passed)
            } finally {
                withContext(Dispatchers.Main) { player.release() }
                screen.close()
            }
        } finally { disk.delete() }
    }

    @Test fun authorizedXtreamAccountLoadsCategoriesWithoutPlayback(): Unit = runBlocking {
        val secret = InstrumentationRegistry.getArguments().getString("xtreamFixture")
        org.junit.Assume.assumeNotNull(secret)
        val fixture = org.json.JSONObject(
            android.util.Base64.decode(secret, android.util.Base64.DEFAULT).toString(Charsets.UTF_8))
        val server = requireNotNull(XtreamIptv.server(fixture.getString("server")))
        require(server.isHttps) { "Provider QA requires HTTPS" }
        val account = XtreamAccount(fixture.getString("username"), fixture.getString("password"))

        val session = XtreamIptv.login(server, account)
        assertTrue("Xtream account returned no categories", session.categories.isNotEmpty())
        val category = session.categories.firstOrNull { it.name.contains("ulusal", ignoreCase = true) }
            ?: session.categories.first()
        val channels = XtreamIptv.readCategory(server, account, category.id)

        println("Xtream provider check: authentication=accepted, categories=${session.categories.size}, " +
            "sampledCategoryLoaded=true, channels=${channels.size}, playback=not-tested")
    }

    @Test fun githubFindsTurkeyAndChannelNames() = runBlocking {
        val search = GitHubIptvSearch()
        val general = search.discover("")
        assertTrue(general.rows.any { it.repository == "iptv-org/iptv" && it.path == "streams/tr.m3u" })
        assertTrue(general.rows.all { it.channelCount > 0 && it.matches.isEmpty() })
        val country = search.search("Turkiye")
        assertTrue(country.any { it.repository == "iptv-org/iptv" && it.path == "streams/tr.m3u" })
        val channel = search.search("A Spor")
        assertTrue(channel.any { row -> row.matches.any { it.contains("A Spor", ignoreCase = true) } })
    }

    @Test fun xtreamRecordCredentialsAreEncryptedAndBoundToTheList() {
        val id = UUID.randomUUID().toString()
        val content = """{"password":"device-fixture-secret","playlist":"https://example.org/live/user/device-fixture-secret/1.m3u8"}"""
        val sealed = XtreamRecordCipher.seal(id, content)
        assertFalse(sealed.contains("device-fixture-secret"))
        assertEquals(content, XtreamRecordCipher.open(id, sealed))
        assertTrue(runCatching { XtreamRecordCipher.open(UUID.randomUUID().toString(), sealed) }.isFailure)
    }

    @Test fun refreshOnlyRequestsTheSelectedPlaylist() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val disk = File(context.cacheDir, "iptv-scope-" + UUID.randomUUID())
        val requests = mutableListOf<String>()
        val store = UserIptv(context, disk, { address, _ ->
            requests += address.encodedPath
            "#EXTM3U\n#EXTINF:-1,Demo\nhttps://cdn.example.org/live.m3u8" to address
        })
        try {
            val first = store.newList("First").copy(address = "https://list.example.org/first.m3u")
            val second = store.newList("Second").copy(address = "https://list.example.org/second.m3u")
            store.save(first)
            store.save(second)
            requests.clear()
            assertTrue(store.refresh(true, setOf(second.id)))
            assertEquals(listOf("/second.m3u"), requests)
            assertTrue(store.refresh(true, emptySet()))
            assertEquals(listOf("/second.m3u"), requests)
        } finally {
            disk.deleteRecursively()
        }
    }

    @Test fun refreshAndEditingKeepThePreviousValidSnapshotOnFailureAndCancellation() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val disk = File(context.cacheDir, "iptv-test-" + UUID.randomUUID())
        val endpoint = "https://list.example.org/channels.m3u"
        val guide = "https://epg.example.org/guide.xml"
        fun fixture(token: String) = "#EXTM3U\n#EXTINF:-1 tvg-id=\"id\",Demo\nhttps://cdn.example.org/live.m3u8?t=$token"
        var body = fixture("one")
        var clock = 1_800_000_000_000L
        var failed = false
        var playlistRequests = 0
        var slow: CompletableDeferred<Unit>? = null
        var entered: CompletableDeferred<Unit>? = null
        val store = UserIptv(context, disk, { address, _ ->
            if (address.host == "epg.example.org") "<bad xml" to address else {
                playlistRequests++
                entered?.complete(Unit)
                slow?.await()
                if (failed) throw IOException()
                body to address
            }
        }, { clock })
        try {
            val input = store.newList("Fixture").copy(address = endpoint, guideAddress = guide)
            store.save(input)
            val first = store.state.value.lists.single()
            assertTrue(first.guideXml.isEmpty())
            val key = UserIptvParser.playlist(first.playlist, first.id, first.name).channels.single().id
            store.toggle(key, false)
            store.toggle(key, true)
            assertTrue(store.refresh(false))
            assertEquals(1, playlistRequests)
            clock += 3 * 24 * 60 * 60 * 1000 - 1
            body = fixture("two")
            assertTrue(store.refresh(false))
            assertEquals(1, playlistRequests)
            clock += 1
            body = fixture("two")
            assertTrue(store.refresh(false))
            assertEquals(2, playlistRequests)
            assertEquals(key, UserIptvParser.playlist(store.state.value.lists.single().playlist, first.id, first.name).channels.single().id)
            assertTrue(key in store.state.value.favourites)
            assertTrue(key in store.state.value.hidden)
            val valid = store.state.value
            body = "#EXTM3U\ninvalid"
            assertFalse(store.refresh(true))
            assertEquals(valid, store.state.value)
            failed = true
            assertFalse(store.refresh(true))
            assertEquals(valid, store.state.value)
            failed = false
            body = fixture("late")
            slow = CompletableDeferred()
            entered = CompletableDeferred()
            val attempt = async { runCatching { store.refreshList(input.id) } }
            entered.await()
            val requests = playlistRequests
            store.refreshList(input.id)
            assertEquals(requests, playlistRequests)
            store.enabled(input.id, false)
            slow.complete(Unit)
            assertTrue(attempt.await().isFailure)
            slow = CompletableDeferred()
            entered = CompletableDeferred()
            val cancelled = launch { store.refreshList(input.id) }
            entered.await()
            cancelled.cancelAndJoin()
            assertEquals(valid.lists.single().playlist, store.state.value.lists.single().playlist)
            assertFalse(store.state.value.lists.single().enabled)
            val reloaded = UserIptv(context, disk)
            reloaded.load()
            assertEquals(store.state.value, reloaded.state.value)
            val edited = reloaded.state.value.lists.single().copy(name = "Renamed", guideAddress = "", offsetMinutes = 120)
            val editor = UserIptv(context, disk, { url, _ -> fixture("three") to url })
            editor.load()
            editor.save(edited.copy(address = "https://list.example.org/next.m3u"))
            assertEquals("Renamed", editor.state.value.lists.single().name)
            assertEquals(120, editor.state.value.lists.single().offsetMinutes)
            editor.remove(input.id)
            assertTrue(editor.state.value.lists.isEmpty())
            assertFalse(key in editor.state.value.favourites)
        } finally { disk.delete() }
    }
}
