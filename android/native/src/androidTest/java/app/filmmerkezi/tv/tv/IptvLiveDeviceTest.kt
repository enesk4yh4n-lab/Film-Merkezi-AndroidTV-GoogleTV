package app.filmmerkezi.tv.tv

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.content.FileProvider
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.updates.UserIptv
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class IptvLiveDeviceTest {
    @Test fun trtHaberManifestAndPlayback(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val manifest = requireNotNull(app.filmmerkezi.tv.updates.UserIptvNetwork.address(
            "https://tv-trthaber.medya.trt.com.tr/master.m3u8"))
        val (body, _) = app.filmmerkezi.tv.updates.UserIptvNetwork.fetch(manifest, 1024 * 1024)
        assertTrue(body.startsWith("#EXTM3U"))
        println("TRT Haber master size: ${body.toByteArray().size} bytes")
        ActivityScenario.launch(TvActivity::class.java).use { scenario ->
            lateinit var player: androidx.media3.exoplayer.ExoPlayer
            scenario.onActivity { activity ->
                val network = app.filmmerkezi.tv.updates.UserIptvNetwork.client
                player = androidx.media3.exoplayer.ExoPlayer.Builder(activity).setMediaSourceFactory(
                    androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                        androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(network))).build()
                activity.setContentView(PlayerView(context).apply { this.player = player })
                player.setMediaItem(androidx.media3.common.MediaItem.fromUri(manifest.toString()))
                player.prepare()
                player.play()
            }
            try {
                kotlinx.coroutines.withTimeout(55_000) {
                    var lastFrameCount = 0
                    var lastSample = android.os.SystemClock.elapsedRealtime()
                    var shownFor = 0L
                    while (true) {
                        scenario.onActivity {
                            player.playerError?.let { throw AssertionError("TRT Haber playback error", it) }
                            val counters = player.videoDecoderCounters
                            counters?.ensureUpdated()
                            val frames = counters?.renderedOutputBufferCount ?: 0
                            val now = android.os.SystemClock.elapsedRealtime()
                            // A sliding live window can reset currentPosition while video advances.
                            if (lastFrameCount > 0 && frames > lastFrameCount && player.isPlaying) shownFor += now - lastSample
                            lastSample = now
                            lastFrameCount = frames
                        }
                        if (shownFor >= 15_000) {
                            println("TRT Haber: $lastFrameCount rendered frames, ${shownFor} ms advancing")
                            break
                        }
                        delay(250)
                    }
                }
            } finally { scenario.onActivity { player.release() } }
        }
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(views(view.getChildAt(i)))
    }

    @Test fun dpadPreviewsAndTogglesOneContinuingPlayer(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        assertEquals("app.filmmerkezi.tv.qa.iptv", context.packageName)
        val sample = "https://storage.googleapis.com/shaka-demo-assets/angel-one-hls/hls.m3u8"
        val fixture = File(context.filesDir, "distribution/iptv-ui-test.m3u").apply {
            parentFile!!.mkdirs()
            writeText(buildString {
                appendLine("#EXTM3U")
                for (i in 0 until 1602) {
                    appendLine("#EXTINF:-1 tvg-id=\"c$i\" group-title=\"000 Demo\",Channel ${i.toString().padStart(4, '0')}")
                    appendLine(sample)
                }
            })
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", fixture)
        val store = UserIptv.get(context)
        val entry = store.newList("000 Device QA", uri.toString())
        store.save(entry)
        UiPreferences(context).classic()
        try {
            ActivityScenario.launch(TvActivity::class.java).use { scenario ->
                lateinit var screen: LiveTv
                scenario.onActivity { activity ->
                    activity.findViewById<View>(R.id.tv_nav_live_tv).performClick()
                    screen = views(activity.window.decorView).filterIsInstance<LiveTv>().single()
                    screen.firstEntry.requestFocus()
                }
                suspend fun until(message: String, timeout: Int = 100, condition: (TvActivity) -> Boolean) {
                    repeat(timeout) {
                        var done = false
                        scenario.onActivity { done = condition(it) }
                        if (done) return
                        delay(150)
                    }
                    fail(message)
                }
                fun playerViews(a: TvActivity) = views(a.window.decorView).filterIsInstance<PlayerView>().filter { it.player != null }.toList()
                val initialPss = android.os.Debug.getPss()
                until("Large list did not reach the RecyclerView") {
                    views(screen).filterIsInstance<RecyclerView>().any { (it.adapter?.itemCount ?: 0) >= 1602 && it.childCount in 1..25 }
                }
                val key: (Int) -> Unit = instrument::sendKeyDownUpSync
                until("Search did not receive initial focus") { it.currentFocus?.tag == "live:search" }
                scenario.onActivity {
                    assertFalse(androidx.core.view.ViewCompat.getRootWindowInsets(screen)
                        ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) ?: false)
                    val sort = views(screen).single { it.tag == "live:sort" }
                    val refresh = views(screen).single { it.tag == "live:refresh" }
                    assertSame(sort.parent, refresh.parent)
                    assertTrue(refresh.left >= sort.right)
                }
                key(KeyEvent.KEYCODE_DPAD_RIGHT)
                until("Search Right must reach sources") { it.currentFocus?.tag == "live:sources" }
                key(KeyEvent.KEYCODE_DPAD_CENTER)
                until("Source choices did not show the fixture") {
                    val dialog = screen.dialogForTest()?.takeIf { it.isShowing }
                    dialog?.window?.decorView?.let { root ->
                        views(root).filterIsInstance<android.widget.Button>()
                            .firstOrNull { button -> button.contentDescription == "000 Device QA" }
                    }?.performClick() == true
                }
                until("Choosing a source did not restore toolbar focus") { it.currentFocus?.tag == "live:sources" }
                key(KeyEvent.KEYCODE_DPAD_LEFT)
                until("Sources Left must restore search focus") { it.currentFocus?.tag == "live:search" }
                for (index in 0..2) {
                    key(KeyEvent.KEYCODE_DPAD_DOWN)
                    until("DPAD did not reach category shortcut $index") { it.currentFocus?.tag == "live:tab:$index" }
                }
                key(KeyEvent.KEYCODE_DPAD_DOWN)
                until("DPAD did not reach the category list") { it.currentFocus?.tag == "live:category" }
                key(KeyEvent.KEYCODE_DPAD_CENTER)
                until("DPAD did not select the test category and show its channels") {
                    (it.currentFocus as? android.widget.TextView)?.let { row ->
                        row.isSelected && row.text.toString() == "000 Demo"
                    } == true && views(screen).filterIsInstance<RecyclerView>().any { list -> list.adapter?.itemCount == 1602 }
                }
                key(KeyEvent.KEYCODE_DPAD_RIGHT)
                until("Category Right must reach channels") { it.currentFocus?.tag == "live:channel" }
                key(KeyEvent.KEYCODE_DPAD_LEFT)
                until("Channel Left must restore category focus") { it.currentFocus?.tag == "live:category" }
                key(KeyEvent.KEYCODE_DPAD_RIGHT)
                key(KeyEvent.KEYCODE_DPAD_UP)
                until("Channel Up must reach sort") { it.currentFocus?.tag == "live:sort" }
                key(KeyEvent.KEYCODE_DPAD_RIGHT)
                until("Sort Right must reach refresh") { it.currentFocus?.tag == "live:refresh" }
                key(KeyEvent.KEYCODE_DPAD_DOWN)
                until("Refresh Down must reach channels") { it.currentFocus?.tag == "live:channel" }
                repeat(18) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
                scenario.onActivity {
                    val recycler = views(screen).filterIsInstance<RecyclerView>().single { (it.adapter?.itemCount ?: 0) >= 1602 }
                    assertTrue((recycler.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition() > 3)
                    assertTrue(recycler.childCount < 25)
                    println("IPTV RecyclerView: ${recycler.childCount} attached / ${recycler.adapter?.itemCount} rows")
                }
                println("IPTV PSS, before/after DPAD (KiB): $initialPss/${android.os.Debug.getPss()}")
                key(KeyEvent.KEYCODE_DPAD_DOWN)
                scenario.onActivity { assertTrue(playerViews(it).isEmpty()) }
                key(KeyEvent.KEYCODE_DPAD_CENTER)
                until("Test video's first frame and progression were not observed", 150) {
                    val playing = playerViews(it).singleOrNull()?.player
                    playing != null && playing.currentPosition > 1200 && playing.videoSize.width > 0
                }
                instrument.uiAutomation.takeScreenshot()?.let { screenshot ->
                    File(context.cacheDir, "canli-qa.png").outputStream().use {
                        screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                    }
                    screenshot.recycle()
                }
                var player: androidx.media3.common.Player? = null
                var before = 0L
                scenario.onActivity { player = playerViews(it).single().player; before = player!!.currentPosition }
                key(KeyEvent.KEYCODE_DPAD_CENTER)
                until("Full screen replaced or disconnected the player") {
                    val view = playerViews(it).singleOrNull()
                    view?.player === player && view!!.width >= it.window.decorView.width - 4 &&
                        player!!.currentPosition > before + 500
                }
                scenario.onActivity {
                    val view = playerViews(it).single()
                    assertTrue(view.useController)
                    assertTrue(view.findViewById<View>(R.id.fm_player_quality).isShown)
                    assertTrue(view.findViewById<View>(R.id.fm_player_audio).isShown)
                    assertFalse(view.findViewById<View>(R.id.fm_player_next).isShown)
                    assertTrue(view.findViewById<View>(androidx.media3.ui.R.id.exo_progress).isShown)
                    view.findViewById<View>(R.id.fm_player_quality).performClick()
                }
                key(KeyEvent.KEYCODE_BACK)
                until("Closing the quality menu affected the video session") {
                    val view = playerViews(it).singleOrNull()
                    view?.player === player && view!!.width >= it.window.decorView.width - 4
                }
                key(KeyEvent.KEYCODE_CHANNEL_UP)
                until("Channel Up did not stay in full screen") {
                    val view = playerViews(it).singleOrNull()
                    view != null && view.width >= it.window.decorView.width - 4
                }
                key(KeyEvent.KEYCODE_CHANNEL_DOWN)
                until("Channel Down did not stay in full screen") {
                    val view = playerViews(it).singleOrNull()
                    view != null && view.width >= it.window.decorView.width - 4
                }
                scenario.onActivity {
                    player = playerViews(it).single().player
                    playerViews(it).single().findViewById<View>(R.id.fm_player_audio).performClick()
                }
                key(KeyEvent.KEYCODE_BACK)
                scenario.onActivity {
                    val view = playerViews(it).single()
                    assertSame(player, view.player)
                    assertTrue(view.findViewById<View>(R.id.fm_player_settings).performClick())
                    assertSame(player, view.player)
                }
                key(KeyEvent.KEYCODE_BACK)
                until("Back did not restore preview with the same player") {
                    val view = playerViews(it).singleOrNull()
                    view?.player === player && view!!.width < it.window.decorView.width
                }
                key(KeyEvent.KEYCODE_BACK)
                until("Back did not close playback and restore the channel list") {
                    playerViews(it).isEmpty() && it.currentFocus?.tag == "live:channel"
                }
                scenario.onActivity { assertNull(it.classicOverlayForTest()?.takeIf { overlay -> overlay.showing }) }
                key(KeyEvent.KEYCODE_DPAD_CENTER)
                until("Preview did not restart") { playerViews(it).singleOrNull()?.player != null }
                scenario.onActivity { it.findViewById<View>(R.id.tv_nav_home).performClick() }
                until("Leaving Live did not release the session") {
                    playerViews(it).isEmpty() && views(it.window.decorView).none { view -> view is LiveTv }
                }
            }
        } finally {
            store.remove(entry.id)
            fixture.delete()
        }
    }
}
