package app.filmmerkezi.tv.core

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class LibraryVisibilityDeviceTest {
    @Test fun visibilityIsScopedPersistentUndoableAndNewProgressReturnsTheItem(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "visibility-qa-${UUID.randomUUID()}.db"
        val progressName = "progress-$name"
        val card = Card(ContentRef("qa", "https://example.org/movie", ContentKind.MOVIE), "QA movie")
        try {
            LibraryStore(context, progressName).use { library ->
                library.update(card, true, 25_000, 600_000)
                val record = library.records().single()
                lateinit var removal: LibraryRemoval
                LibraryVisibilityStore(context, name).use { views ->
                    removal = views.hide(LibraryView.HISTORY, listOf(card), record.playbackUpdatedAt)
                    assertFalse(views.snapshot().visible(record, LibraryView.HISTORY))
                    assertTrue(views.snapshot().visible(record, LibraryView.CONTINUE))
                }
                LibraryVisibilityStore(context, name).use { views ->
                    assertFalse(views.snapshot().visible(record, LibraryView.HISTORY))
                    library.update(card, listed = false)
                    val metadataChanged = library.records().single()
                    assertFalse(views.snapshot().visible(metadataChanged, LibraryView.HISTORY))
                    assertEquals(25_000L, metadataChanged.positionMs)
                    assertTrue(views.snapshot().visible(metadataChanged.copy(playbackUpdatedAt = removal.at + 1), LibraryView.HISTORY))
                    views.undo(removal)
                    assertTrue(views.snapshot().visible(record, LibraryView.HISTORY))
                    assertEquals(metadataChanged, library.records().single())
                    // Continue removal does not remove or hide the History entry.
                    views.hide(LibraryView.CONTINUE, listOf(card), record.playbackUpdatedAt)
                    assertFalse(views.snapshot().visible(record, LibraryView.CONTINUE))
                    assertTrue(views.snapshot().visible(record, LibraryView.HISTORY))
                }
            }
        } finally { context.deleteDatabase(name); context.deleteDatabase(progressName) }
    }
    @Test fun undoFollowingPreservesManualMarksAddedAfterRemoval(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "tracking-qa-${UUID.randomUUID()}.db"
        val card = Card(ContentRef("qa", "https://example.org/series", ContentKind.SERIES), "QA series")
        try {
            SeriesTrackingStore(context, name).use { store ->
                // Seed real tracking via observe/mark without manufacturing playback positions.
                val before = store.state(card).copy(following = true, known = setOf("1:1"), pending = setOf("1:2"), checkedAt = 123)
                store.restoreFollowing(before)
                store.follow(card, emptyList(), false)
                store.mark(card, listOf(EpisodeNumber(1, 1)), true, manual = true)
                store.restoreFollowing(before)
                val restored = store.state(card)
                assertTrue(restored.following)
                assertEquals(before.known, restored.known)
                assertEquals(before.pending, restored.pending)
                assertEquals(123L, restored.checkedAt)
                assertEquals(true, restored.marks["1:1"])
                store.follow(card,emptyList(),false)
                store.mark(card,listOf(EpisodeNumber(1,2)),true,manual=true)
                store.restoreFollowing(before)
                assertTrue(store.state(card).pending.isEmpty())
                assertEquals(true,store.state(card).marks["1:2"])
            }
        } finally { context.deleteDatabase(name) }
    }
}
