package app.filmmerkezi.tv.tv

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.updates.LiveChannels
import app.filmmerkezi.tv.updates.UserIptv
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class LiveChannelPreferencesUiTest {
    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }

    @Test fun lateSourcesKeepFavouriteHiddenAndRestoreDecisions(): Unit = runBlocking {
        val f = Settings110Fixture()
        val disk = File(f.context.cacheDir, "live-ui-preferences-${UUID.randomUUID()}.json")
        val store = UserIptv(f.context, disk)
        val name = "Film Merkezi QA Kanal"
        val key = LiveChannels.channelNameKey(name)
        fun playlist(count: Int) = "#EXTM3U\n" + (1..count).joinToString("\n") { i ->
            "#EXTINF:-1 group-title=\"QA\",$name ${if (i == 1) "HD" else if (i == 2) "(1080p)" else "FHD"}\nhttps://media.example.org/$i.m3u8"
        }
        val entry = store.newList("Local channel preference fixture")
        lateinit var screen: LiveTv
        var attached = false
        fun row() = views(screen).firstOrNull { it.tag == "live:channel" && it.contentDescription == name }
        fun click(tag: String) = f.main { checkNotNull(views(screen).singleOrNull { it.tag == tag }) { "Missing action $tag" }.performClick() }
        fun starred() = row()?.let { views(it).filterIsInstance<TextView>().any { text -> text.text.toString() == "★" } } == true
        try {
            store.importFile(entry, playlist(1))
            f.start(customData = UpdateTestData.empty())
            f.main {
                val host = FrameLayout(f.activity)
                f.activity.setContentView(host)
                screen = LiveTv(f.activity, host, {}, {}, store)
                attached = true
                host.addView(screen, FrameLayout.LayoutParams(-1, -1))
            }
            f.waitFor { views(screen).any { it.tag == "live:channel" } }
            click("live:sources")
            f.waitFor { screen.dialogForTest()?.choiceCount?.let { it > 1 } == true }
            f.main {
                checkNotNull(views(screen.dialogForTest()!!.window!!.decorView).filterIsInstance<Button>()
                    .singleOrNull { it.contentDescription == entry.name }) { "Missing fixture source choice" }.performClick()
            }
            f.waitFor { row() != null }
            f.main { row()!!.performLongClick() }
            f.waitFor { store.state.value.channelFavourites[key] == true && starred() }
            click("live:tab:2")
            f.waitFor { row() != null && starred() }

            store.importFile(store.state.value.lists.single(), playlist(2))
            f.waitFor { views(screen).single { it.tag == "live:channel-sources" }.isEnabled && starred() }
            f.main {
                checkNotNull(views(screen).filterIsInstance<Button>().singleOrNull { it.text.toString() == f.activity.getString(R.string.live_hide) }) {
                    "Missing hide action; buttons=" + views(screen).filterIsInstance<Button>().map { it.text }.toList()
                }.performClick()
            }
            f.waitFor { store.state.value.channelHidden[key] == true && row() == null }
            click("live:hidden")
            f.waitFor { row() != null && starred() }

            store.importFile(store.state.value.lists.single(), playlist(3))
            f.waitFor {
                (views(screen).single { it.tag == "live:channel-sources" } as Button).text.toString().endsWith("(3)") && starred()
            }
            f.screenshot("channel-preferences-hidden.png")
            f.main {
                checkNotNull(views(screen).filterIsInstance<Button>().singleOrNull { it.text.toString() == f.activity.getString(R.string.live_unhide) }) {
                    "Missing restore action; buttons=" + views(screen).filterIsInstance<Button>().map { it.text }.toList()
                }.performClick()
            }
            f.waitFor { store.state.value.channelHidden[key] == false && row() == null }
            click("live:tab:0")
            f.waitFor { row() != null }
            f.main { row()!!.performLongClick() }
            f.waitFor { store.state.value.channelFavourites[key] == false && !starred() }
            click("live:tab:2")
            f.waitFor { row() == null }
            val reopened = UserIptv(f.context, disk).also { it.load() }.state.value
            assertEquals(false, reopened.channelFavourites[key])
            assertEquals(false, reopened.channelHidden[key])
            assertTrue(reopened.favourites.isEmpty())
            assertTrue(reopened.hidden.isEmpty())
        } finally {
            if (attached) f.main { screen.dispose() }
            f.close()
            disk.delete()
            File(disk.path + ".bak").delete()
        }
    }
}
