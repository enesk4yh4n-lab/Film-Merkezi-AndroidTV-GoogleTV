package app.filmmerkezi.tv.updates

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID

/** Local metadata only: old preferences, new sources and SQLite pages, without provider requests. */
class LiveChannelPreferencesTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun channel(id: String, name: String = "TRT 1", event: Boolean = false) =
        LiveChannel(id, name, "TV", "https://media.example.org/$id.m3u8", false, event = event)

    @Test fun failedWriteDoesNotPublishNewPreferences(): Unit = runBlocking {
        val parentFile = File.createTempFile("channel-preference-error-", ".file", context.cacheDir)
        val store = UserIptv(context, File(parentFile, "state.json"))
        try {
            store.load()
            val before = store.state.value
            try {
                store.channelPreference(channel("first"), hidden = true, value = true)
                fail("The invalid storage directory must fail the write")
            } catch (_: IOException) { }
            assertEquals(before, store.state.value)
        } finally { parentFile.delete() }
    }

    @Test fun oldPreferencesRemainAndExplicitDecisionsCoverNewSources(): Unit = runBlocking {
        val disk = File(context.cacheDir, "channel-preferences-${UUID.randomUUID()}.json")
        val first = channel("first", "TRT 1 HD")
        val second = channel("second", "TRT 1 (1080p)")
        val group = LiveChannels.groupChannels(listOf(first, second)).single()
        val late = channel("late", "trt 1 FHD")
        try {
            // The previous schema did not contain channel-level preferences.
            disk.writeText(JSONObject().put("lists", JSONArray())
                .put("favourites", JSONArray(listOf(first.id)))
                .put("hidden", JSONArray(listOf(first.id, second.id))).toString())
            val store = UserIptv(context, disk)
            store.load()
            assertTrue(store.state.value.isFavourite(group))
            assertTrue(store.state.value.isHidden(group))
            assertFalse(store.state.value.isFavourite(late))
            assertFalse(store.state.value.isHidden(late))

            store.channelPreference(group, hidden = false, value = true)
            store.channelPreference(group, hidden = true, value = true)
            val reopened = UserIptv(context, disk).also { it.load() }
            assertTrue(reopened.state.value.isFavourite(late))
            assertTrue(reopened.state.value.isHidden(late))
            assertEquals(setOf(first.id), reopened.state.value.favourites)
            assertEquals(setOf(first.id, second.id), reopened.state.value.hidden)

            // False is persisted, not removed: otherwise old source records would win again.
            reopened.channelPreference(group, hidden = false, value = false)
            reopened.channelPreference(group, hidden = true, value = false)
            val restored = UserIptv(context, disk).also { it.load() }.state.value
            assertFalse(restored.isFavourite(group))
            assertFalse(restored.isHidden(group))
            assertFalse(restored.isFavourite(late))
            assertFalse(restored.isHidden(late))
            assertTrue(restored.favourites.contains(first.id))
            assertTrue(restored.hidden.contains(first.id))

            // Events remain separate, even when their title matches a channel.
            val event = channel("match", "TRT 1 HD", event = true)
            reopened.channelPreference(event, hidden = false, value = true)
            assertTrue(reopened.state.value.isFavourite(event))
            assertFalse(reopened.state.value.isFavourite(late))
            assertFalse(reopened.state.value.isFavourite(event.copy(id = "different-match")))

            coroutineScope {
                repeat(10) { launch { reopened.toggleChannelPreference(group, hidden = false) } }
            }
            assertFalse(reopened.state.value.isFavourite(late))
            assertFalse(UserIptv(context, disk).also { it.load() }.state.value.isFavourite(group))
        } finally {
            disk.delete()
            File(disk.path + ".bak").delete()
        }
    }

    @Test fun xtreamFilteringAppliesBeforePageLimitAndHandlesLargePreferenceSets() {
        val name = "channel-preferences-${UUID.randomUUID()}.db"
        val account = IptvList("fixture", "Local QA", "https://account.example.org", "", "", 0,
            xtream = XtreamAccount("local-user", "local-password"), xtreamCacheKey = "owner")
        val db = XtreamChannelCache(context, name)
        try {
            db.replaceCategories("owner", listOf(XtreamIptv.Category("1", "TV")))
            val group = db.groups(listOf("owner")).single()
            val entries = (1..1200).map { XtreamChannelCache.Entry("$it", "Kanal $it", "", "") } + listOf(
                XtreamChannelCache.Entry("1201", "TRT 1 HD", "", ""),
                XtreamChannelCache.Entry("1202", "TRT 1 (1080p)", "", "")
            )
            db.replaceChannels(group, account.id, entries, 1000)
            val key = LiveChannels.channelNameKey("TRT 1")
            val legacy = XtreamChannelCache.identity(account.id, "1201")
            fun rows(allowed: Set<String>?, hidden: Set<String> = emptySet(),
                flags: Map<String, Boolean> = emptyMap(), hiddenFlags: Map<String, Boolean> = emptyMap()) =
                db.channels(listOf(account), null, emptyList(), allowed, hidden, 2,
                    allowedChannels = flags, hiddenChannels = hiddenFlags)

            // Both sources are beyond the first 1200 rows and neither ID is in the old set.
            val favourites = rows(emptySet(), flags = mapOf(key to true))
            assertEquals(listOf("TRT 1 HD", "TRT 1 (1080p)"), favourites.map { it.name })
            assertTrue(rows(setOf(legacy), flags = mapOf(key to false)).isEmpty())
            assertTrue(rows(emptySet(), flags = mapOf(key to true), hiddenFlags = mapOf(key to true)).isEmpty())
            assertEquals(2, rows(emptySet(), setOf(legacy), mapOf(key to true), mapOf(key to false)).size)

            val large = (1..1100).associate { "other $it" to true } + (key to true)
            // The cursor fallback must not stop after one 400-row page or exceed SQLite's bind limit.
            assertEquals(favourites, rows(emptySet(), flags = large))
            val excluded = (1..1200).associate { "kanal $it" to true }
            assertEquals(favourites, rows(null, hiddenFlags = excluded))
            assertEquals(1, db.groups(listOf("owner")).size)
            assertEquals(1202, db.identities("owner").size)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun v1XtreamCacheUpgradesWithoutDroppingChannels() {
        val name = "channel-migration-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile!!.mkdirs()
        val stable = XtreamChannelCache.identity("fixture", "7")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE category(owner TEXT NOT NULL,id TEXT NOT NULL,title TEXT NOT NULL,updated INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(owner,id))")
            db.execSQL("CREATE TABLE channel(owner TEXT NOT NULL,category TEXT NOT NULL,stream TEXT NOT NULL,stable TEXT NOT NULL,name TEXT NOT NULL,searchable TEXT NOT NULL,guide TEXT NOT NULL,logo TEXT NOT NULL,position INTEGER NOT NULL,PRIMARY KEY(owner,category,stream),FOREIGN KEY(owner,category) REFERENCES category(owner,id) ON DELETE CASCADE)")
            db.execSQL("INSERT INTO category VALUES ('owner','tv','TV',1234)")
            db.insertOrThrow("channel", null, ContentValues().apply {
                put("owner", "owner"); put("category", "tv"); put("stream", "7"); put("stable", stable)
                put("name", "İstanbul TV (1080p)"); put("searchable", "istanbul tv 1080p")
                put("guide", "guide-seven"); put("logo", ""); put("position", 0)
            })
            db.version = 1
        }
        try {
            val account = IptvList("fixture", "Local QA", "https://account.example.org", "", "", 0,
                xtream = XtreamAccount("local-user", "local-password"), xtreamCacheKey = "owner")
            val cache = XtreamChannelCache(context, name)
            try {
                val rows = cache.channels(listOf(account), null, emptyList(), emptySet(), emptySet(), 2,
                    allowedChannels = mapOf(LiveChannels.channelNameKey("İstanbul TV") to true))
                assertEquals(2, cache.readableDatabase.version)
                assertEquals(stable, rows.single().id)
                assertEquals("İstanbul TV (1080p)", rows.single().name)
                assertEquals("guide-seven", rows.single().tvgId)
                assertEquals(1234L, cache.groups(listOf("owner")).single().updated)
            } finally { cache.close() }
        } finally { context.deleteDatabase(name) }
    }
}
