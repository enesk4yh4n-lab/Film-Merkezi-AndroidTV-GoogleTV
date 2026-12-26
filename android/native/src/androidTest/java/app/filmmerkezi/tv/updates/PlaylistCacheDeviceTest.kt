package app.filmmerkezi.tv.updates

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PlaylistCacheDeviceTest {
    @Test fun thirtyThousandRowsReopenPageFilterAndPreservePreviousOnFailure(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val disk = File(context.cacheDir, "playlist-qa-${UUID.randomUUID()}.json")
        val name = disk.nameWithoutExtension + "-playlists.db"
        val store = UserIptv(context, disk, fetch = { _, _ -> error("No request expected") })
        try {
            val content = buildString {
                append("#EXTM3U\n")
                repeat(30_000) { index ->
                    append("#EXTINF:-1 tvg-id=\"$index\" group-title=\"Group ${index % 3}\"")
                    if (index == 29_999) append(" live-kind=\"event\"")
                    append(",Channel $index\nhttps://media.example.org/$index.m3u8?token=")
                    append("a".repeat(130)).append('\n')
                }
            }
            assertTrue(content.toByteArray().size > 3 * 1024 * 1024)
            val start = android.os.SystemClock.elapsedRealtime()
            store.importFile(store.newList("Large QA"), content)
            println("M3U 30000 import ms=" + (android.os.SystemClock.elapsedRealtime() - start))
            val list = store.state.value.lists.single()
            assertTrue(list.playlist.isEmpty())
            assertTrue(list.playlistCacheKey.isNotBlank())
            assertTrue(disk.length() < 4096)
            val reopened = UserIptv(context, disk, fetch = { _, _ -> error("Offline reopen must not fetch") })
            reopened.load()
            assertEquals(3, reopened.indexedGroups().size)
            val page = reopened.indexedChannels(null, null, emptyList(), null, emptySet(), 201, false)
            assertEquals(201, page.size)
            assertEquals("Channel 0", page.first().name)
            val last = reopened.indexedChannels(null, null, listOf("29999"), null, emptySet(), 201, false).single()
            assertTrue(last.event)
            assertEquals(1, reopened.indexedChannels(null, null, emptyList(), null, emptySet(), 201, false,
                eventsOnly = true).size)
            reopened.toggle(last.id, hidden = false)
            assertEquals(last.id, reopened.indexedChannels(null, null, emptyList(), setOf(last.id), emptySet(), 201,
                false).single().id)
            // Name-level false does not override an event's independent saved identity.
            assertEquals(last.id, reopened.indexedChannels(null, null, emptyList(), setOf(last.id), emptySet(), 201,
                false, mapOf(LiveChannels.channelNameKey(last.name) to false)).single().id)
            assertTrue(reopened.indexedChannels(null, null, listOf("29999"), null, setOf(last.id), 201, false).isEmpty())
            val previous = reopened.state.value
            assertTrue(runCatching { reopened.importFile(list, "#EXTM3U\n#EXT-X-ENDLIST") }.isFailure)
            assertEquals(previous, reopened.state.value)
            // Metadata-only edits keep the immutable generation and do not inline the body again.
            reopened.save(list.copy(name = "Renamed QA"))
            assertEquals(list.playlistCacheKey, reopened.state.value.lists.single().playlistCacheKey)
            assertTrue(disk.length() < 4096)
            reopened.refreshList(list.id)
            assertEquals("Channel 29999", reopened.indexedChannels(null, null, listOf("29999"), null, emptySet(), 1, false).single().name)
            reopened.remove(list.id)
            assertTrue(reopened.state.value.lists.isEmpty())
        } finally {
            disk.delete()
            context.deleteDatabase(name)
            val bodies = File(disk.parentFile, "$name-bodies")
            bodies.listFiles()?.forEach { it.delete() }
            bodies.delete()
        }
    }
}
