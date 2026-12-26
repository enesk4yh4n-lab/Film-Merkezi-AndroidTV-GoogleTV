package app.filmmerkezi.tv

import android.os.SystemClock
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Real Media3 with a throttled local segment, without third-party site requests. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ProgressiveStartupTest {
    @Test fun downloadingMediaOutlivesStartupDeadlineAndPlaysFifteenSeconds() = check(slow = true)
    @Test fun silentManifestStillFallsBackToTheNextSource() = check(slow = false)

    private fun check(slow: Boolean): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        val base = "http://10.0.2.2:8768/case/progressive-${SystemClock.elapsedRealtime()}"
        fun source(id: String, mode: String) = JSONObject().put("id", id).put("label", id).put("type", "hls")
            .put("url", "$base-$id/master.m3u8?mode=$mode")
        ActivityScenario.launch(NativeMainActivity::class.java).use { scenario ->
            lateinit var session: PlaybackSession
            scenario.onActivity { activity ->
                val view = PlayerView(activity)
                activity.setContentView(view)
                session = PlaybackSession(activity, object : PlaybackSession.Listener {
                    override fun onEngineChanged(player: ExoPlayer?) { view.player = player }
                    override fun onMessage(resource: Int, label: String) {}
                }, startupTimeoutMs = 800, stallTimeoutMs = 1500)
                session.diagnosticsEnabled = true
                session.start(if (slow) listOf(source("slow", "slow-media")) else
                    listOf(source("silent", "prepare-stall"), source("fallback", "healthy")), OkHttpClient())
            }
            fun snapshot(): JSONObject {
                var result = JSONObject()
                scenario.onActivity { result = session.snapshot() }
                return result
            }
            try {
                val deadline = SystemClock.elapsedRealtime() + if (slow) 28000 else 10000
                var last = snapshot()
                while (SystemClock.elapsedRealtime() < deadline) {
                    last = snapshot()
                    assertTrue("Playback failed: $last", last.isNull("error"))
                    if (last.optBoolean("firstFrame") && last.optBoolean("isPlaying") &&
                        last.optLong("positionMs") >= if (slow) 15000 else 1000) break
                    delay(100)
                }
                assertTrue("No first picture: $last", last.optBoolean("firstFrame"))
                assertTrue("Playback did not advance: $last", last.optLong("positionMs") >= if (slow) 15000 else 1000)
                assertEquals(1, last.optInt("engineInstancesUsed"))
                if (slow) {
                    assertTrue("The fixture must exceed the original watchdog deadline: $last", last.optLong("firstFrameMs") > 800)
                    assertEquals(0, last.optInt("sourceSwitches"))
                    assertEquals(0, last.optInt("sourceRestarts"))
                } else {
                    assertEquals("fallback", last.optString("sourceId"))
                    assertEquals(1, last.optInt("sourceSwitches"))
                }
                File(ins.targetContext.getExternalFilesDir(null), if (slow) "progressive-startup.json" else "silent-startup.json")
                    .writeText(last.toString(2))
            } finally { scenario.onActivity { session.close() } }
        }
    }
}
