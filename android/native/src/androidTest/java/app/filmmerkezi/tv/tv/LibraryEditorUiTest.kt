package app.filmmerkezi.tv.tv

import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class LibraryEditorUiTest {
    @Test fun historyHeadingRemoveUndoAndBackKeepProgress(): Unit = runBlocking {
        val f = Settings110Fixture()
        val name = "editor-ui-${UUID.randomUUID()}.db"
        val views = LibraryVisibilityStore(f.context, name)
        val card = Card(ContentRef("qa", "https://example.org/qa-movie"), "Kayıt denemesi")
        val record = LibraryRecord(ContentIdentity.key(card), card, true, 25_000, 600_000, 1)
        val data = object : TvData by UpdateTestData.empty() {
            override suspend fun records() = listOf(record)
            override suspend fun recordsPage(listedOnly: Boolean, offset: Int, limit: Int): List<LibraryRecord> =
                records().filter { listedOnly || views.snapshot().visible(it, LibraryView.HISTORY) }.drop(offset).take(limit)
            override suspend fun libraryVisibility() = views.snapshot()
            override suspend fun hideLibrary(view: LibraryView, cards: List<Card>, latestPlayback: Long) = views.hide(view, cards, latestPlayback)
            override suspend fun undoLibrary(removal: LibraryRemoval) = views.undo(removal)
        }
        try {
            f.start(customData = data)
            f.main { f.activity.render(TvNav(TvScreen.HOME)) }
            f.waitFor { f.activity.library.any { it.identity==record.identity } }
            f.main {
                f.activity.rows!!.restore(1,record.identity)
                f.activity.rows!!.focusContent()
            }
            println("Library DPAD: enter continue cards")
            f.waitFor { f.tag(record.identity)?.hasFocus()==true }
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            println("Library DPAD: up to continue edit")
            f.waitFor { f.tag("library:edit:continue")?.hasFocus()==true }
            f.screenshot("library-continue-heading.png")
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            println("Library DPAD: down to continue cards")
            f.waitFor { f.tag(record.identity)?.hasFocus()==true }
            f.main { f.activity.render(TvNav(TvScreen.HISTORY)) }
            f.waitFor { f.tag("library:heading-edit") != null }
            f.main {
                val title = f.activity.homeStatus!!.findViewWithTag<TextView>("catalog:title")
                val edit = f.tag("library:heading-edit")
                assertSame(title.parent, edit.parent)
                assertTrue(edit.parent is LinearLayout)
                (f.activity.navigation[TvScreen.HISTORY] ?: f.activity.navigation[TvScreen.LIBRARY])!!.requestFocus()
            }
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            f.waitFor { f.tag("library:heading-edit")?.hasFocus()==true }
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor { f.activity.classicOverlay?.rowKeys()?.contains(record.identity) == true }
            f.main { f.activity.classicOverlay!!.select(record.identity) }
            f.waitFor { f.activity.classicOverlay?.rowKeys()?.contains("undo") == true }
            assertFalse(views.snapshot().visible(record, LibraryView.HISTORY))
            assertTrue(views.snapshot().visible(record, LibraryView.CONTINUE))
            assertEquals(listOf(record), data.records())
            f.screenshot("library-history-undo.png")
            f.main { f.activity.classicOverlay!!.select("undo") }
            f.waitFor { f.activity.classicOverlay?.rowKeys()?.contains(record.identity) == true }
            assertTrue(views.snapshot().visible(record, LibraryView.HISTORY))
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            f.waitFor { f.tag("library:heading-edit")?.hasFocus() == true }
            assertEquals(25_000L, data.records().single().positionMs)
            assertTrue(data.records().single().listed)
            // Removing the last continue item must leave an accessible direct Undo.
            f.main { f.activity.render(TvNav(TvScreen.HOME)) }
            f.waitFor { f.tag("library:edit:continue") != null }
            f.main { f.tag("library:edit:continue")!!.performClick() }
            f.waitFor { f.activity.classicOverlay?.rowKeys()?.contains(record.identity) == true }
            f.main { f.activity.classicOverlay!!.select(record.identity) }
            f.waitFor { f.activity.classicOverlay?.rowKeys()?.contains("undo") == true }
            assertFalse(views.snapshot().visible(record, LibraryView.CONTINUE))
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            f.waitFor { f.tag("library:undo-notice")?.isShown == true }
            f.waitFor { f.activity.hasWindowFocus() }
            f.main { f.tag("library:undo-notice")!!.requestFocus() }
            f.waitFor { f.tag("library:undo-notice")?.hasFocus()==true }
            println("Library DPAD: activate last-record Undo")
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor { f.tag(record.identity)?.hasFocus()==true && f.tag("library:undo-notice") == null }
            assertTrue(views.snapshot().visible(record, LibraryView.CONTINUE))
            assertEquals(listOf(record), data.records())
        } finally { f.close(); views.close(); f.context.deleteDatabase(name) }
    }
}
