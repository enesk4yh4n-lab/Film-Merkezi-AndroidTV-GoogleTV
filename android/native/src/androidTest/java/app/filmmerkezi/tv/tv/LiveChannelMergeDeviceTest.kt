package app.filmmerkezi.tv.tv

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.updates.LiveChannel
import app.filmmerkezi.tv.updates.UserIptv
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class LiveChannelMergeDeviceTest {
    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }

    @Test fun brokenPrimarySourceFallsBackWithoutLeavingFullscreen(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val valid = "https://storage.googleapis.com/shaka-demo-assets/angel-one-hls/hls.m3u8"
        val broken = LiveChannel("broken-fallback", "Fallback Kanal", "Test",
            "https://fallback.invalid/broken.m3u8", false, listId = "fallback-fixture",
            source = "Fallback QA", publicOnly = true)
        val alternative = LiveChannel("valid-fallback", "Fallback Kanal", "Test",
            valid, false, listId = "fallback-fixture", source = "Fallback QA", publicOnly = true)
        UiPreferences(context).classic()
        ActivityScenario.launch(TvActivity::class.java).use { scenario ->
            lateinit var screen: LiveTv
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.tv_nav_live_tv).performClick()
                screen = views(activity.window.decorView).filterIsInstance<LiveTv>().single()
                screen.playFallbackForTest(listOf(broken, alternative))
            }
            var playingUrl = ""
            var sourceIndex = -1
            var sourceTotal = -1
            withTimeout(20_000) {
                while (true) {
                    scenario.onActivity {
                        playingUrl = screen.playingForTest()?.url.orEmpty()
                        screen.sourceAttemptForTest()?.let { (index, total) ->
                            sourceIndex = index
                            sourceTotal = total
                        }
                    }
                    if (playingUrl == valid) break
                    delay(100)
                }
            }
            scenario.onActivity {
                assertEquals(valid, playingUrl)
                assertEquals(1, sourceIndex)
                assertEquals(2, sourceTotal)
                assertTrue(screen.isFullscreenForTest())
            }
        }
    }

    @Test fun qualityVariantsShareARowAndKeepOriginalChoices(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        instrument.setInTouchMode(false)
        val store = UserIptv.get(context)
        val name = "Merge QA ${UUID.randomUUID()}"
        val entry = store.newList(name)
        val otherName = "Alternative QA ${UUID.randomUUID()}"
        val other = store.newList(otherName)
        val playlist = """
            #EXTM3U
            #EXTINF:-1 tvg-id="trt.one" group-title="TV",TRT 1
            https://media.example.org/trt-one.m3u8
            #EXTINF:-1 tvg-id="trt.one" group-title="TV",TRT 1 HD
            https://media.example.org/trt-one-hd.m3u8
            #EXTINF:-1 tvg-id="trt.one" group-title="TV",TRT 1 (1080p)
            https://media.example.org/trt-one-1080.m3u8
            #EXTINF:-1 tvg-id="match" group-title="Events" live-kind="event",Match
            https://media.example.org/match.m3u8
            #EXTINF:-1 tvg-id="match" group-title="Events" live-kind="event",Match HD
            https://media.example.org/match-hd.m3u8
        """.trimIndent()
        store.importFile(entry, playlist)
        UiPreferences(context).classic()
        try {
            store.importFile(other, "#EXTM3U\n#EXTINF:-1 group-title=\"TV\",TRT 1 FHD\nhttps://media.example.org/trt-other.m3u8")
            ActivityScenario.launch(TvActivity::class.java).use { scenario ->
                lateinit var screen: LiveTv
                scenario.onActivity { activity ->
                    activity.findViewById<View>(R.id.tv_nav_live_tv).performClick()
                    screen = views(activity.window.decorView).filterIsInstance<LiveTv>().single()
                    screen.firstEntry.requestFocus()
                }
                val key = instrument::sendKeyDownUpSync
                withTimeout(10_000) {
                    while (true) {
                        var ready = false
                        scenario.onActivity { ready = views(screen).any { it.tag == "live:channel" } }
                        if (ready) break
                        delay(100)
                    }
                }
                scenario.onActivity {
                    assertTrue(views(screen).single { it.tag == "live:sources" }.requestFocus())
                }
                key(KeyEvent.KEYCODE_DPAD_CENTER)
                withTimeout(10_000) {
                    while (true) {
                        var count = 0
                        scenario.onActivity { count = screen.dialogForTest()?.choiceCount ?: 0 }
                        if (count > 1) break
                        delay(100)
                    }
                }
                var sourceOption: Button? = null
                scenario.onActivity {
                    val sourceDialog = screen.dialogForTest()
                    assertNotNull(sourceDialog)
                    sourceOption = views(sourceDialog!!.window!!.decorView).filterIsInstance<Button>()
                        .firstOrNull { it.contentDescription == name }
                }
                assertNotNull("The imported source should be selectable", sourceOption)
                scenario.onActivity { sourceOption!!.performClick() }

                var channelList: RecyclerView? = null
                withTimeout(10_000) {
                    scenario.onActivity {
                        channelList = views(screen).filterIsInstance<RecyclerView>()
                            .firstOrNull { it.adapter?.itemCount == 3 }
                    }
                    while (channelList == null) {
                        delay(100)
                        scenario.onActivity {
                            channelList = views(screen).filterIsInstance<RecyclerView>()
                                .firstOrNull { it.adapter?.itemCount == 3 }
                        }
                    }
                }
                val list = requireNotNull(channelList) { "Expected one merged channel and two distinct events" }
                scenario.onActivity {
                    list.findViewHolderForAdapterPosition(0)!!.itemView.requestFocus()
                }
                key(KeyEvent.KEYCODE_DPAD_RIGHT)
                scenario.onActivity {
                    assertEquals("live:channel-sources", it.currentFocus?.tag)
                }
                key(KeyEvent.KEYCODE_DPAD_CENTER)
                withTimeout(10_000) {
                    while (true) {
                        var count = 0
                        scenario.onActivity { count = screen.dialogForTest()?.choiceCount ?: 0 }
                        if (count == 3) break
                        delay(100)
                    }
                }
                var sourceNames = emptyList<String>()
                scenario.onActivity {
                    val choices = requireNotNull(screen.dialogForTest())
                    assertEquals(3, choices.choiceCount)
                    sourceNames = views(choices.window!!.decorView).filterIsInstance<Button>()
                        .map { it.text.toString() }.toList()
                }
                assertTrue(sourceNames.any { "TRT 1 HD" in it })
                assertTrue(sourceNames.any { "TRT 1 (1080p)" in it })
                assertFalse(sourceNames.any { otherName in it })
                scenario.onActivity { it.onBackPressed() }
                assertNull(screen.dialogForTest()?.takeIf { it.isShowing })
            }
        } finally {
            store.remove(other.id)
            store.remove(entry.id)
        }
    }
}
