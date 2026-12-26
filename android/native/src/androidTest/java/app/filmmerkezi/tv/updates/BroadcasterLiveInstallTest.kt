package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import android.view.View
import android.view.ViewGroup
import androidx.media3.ui.PlayerView
import androidx.media3.exoplayer.ExoPlayer
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.tv.TvActivity
import kotlinx.coroutines.delay

class BroadcasterLiveInstallTest {
    @Test fun installsBothDirectLiveSources() = install("broadcaster-live", listOf("p003", "p005"))

    @Test fun installsArdaSpor() = install("c001-live", listOf("c001"))

    private fun install(directory: String, ids: List<String>): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        require(context.packageName == "app.filmmerkezi.tv.qa.iptv")
        val fixture = File(context.filesDir, directory).canonicalFile
        val host = if ("c001" in ids) "qa-c001.invalid" else "qa-broadcaster.invalid"
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            require(req.url.host == host)
            val file = File(fixture, req.url.encodedPath.trimStart('/')).canonicalFile
            require(file.path.startsWith(fixture.path + File.separator))
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                .code(if (file.isFile) 200 else 404).message("Fixture")
                .body((if (file.isFile) file.readBytes() else byteArrayOf()).toResponseBody()).build()
        }.build()
        val manager = DistributionManager(context, UpdateTransport(context, transport))
        val probe = manager.probe("https://$host/" + UpdateProtocol.INDEX)
        manager.trust(probe)
        val key = "${probe.fingerprint}/${probe.index.id}"
        val installer = PackageInstaller(manager)
        if ("c001" in ids) {
            val previous = PluginInventory.modules(manager.store.snapshot().getJSONObject("packages")).values
                .singleOrNull { it.module.id == "c001" && it.repo != key }
            if (previous != null) {
                require(previous.repo.endsWith("/qa-standalone"))
                installer.remove(previous.key)
                installer.activate()
            }
        }
        installer.install(ids.flatMap { installer.plan(key, it) })
        installer.activate()
        val worker = PluginWorkerClient(context, manager)
        try {
            worker.verifyBoot()
            if ("c001" in ids) {
                ModuleRuntime.prepare(context)
                val channels = LiveChannels.installed(manager).filter { it.repository == key }
                val trt = channels.single { it.name == "TRT SPOR" }
                val stream = worker.call("c001", "site", "liveResolve", org.json.JSONObject().put("url", trt.url))
                assertTrue(stream.getString("url").substringBefore('?').endsWith(".m3u8"))
            } else {
                val rows = LiveChannels.installed(manager).filter { it.repository == key }
                assertEquals(setOf("P003", "P005"), rows.map { it.source }.toSet())
                assertTrue(rows.all { it.sitePackage && !it.web && !it.event })
            }
        } finally { worker.stop() }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun bothOfficialStreamsRenderAndAdvance() = verifyPlayback(listOf("NOW", "Star TV"))

    @Test fun ardaSporRendersAndAdvances() = verifyPlayback(listOf("TRT SPOR"))

    @Test fun trtOneRendersAndAdvances() = verifyPlayback(listOf("TRT 1"))

    @Test fun otherArdaSporChannelsRenderAndAdvance() =
        verifyPlayback(listOf("TRT 1", "A SPOR", "BEIN SPORTS 1"))

    @Test fun ardaSporMatchRendersAndAdvances() = verifyPlayback(listOf("C001 canlı maç"), matches = true)

    @Test fun resolvesCurrentArdaSporMatch(): Unit = runBlocking {
        val registry = InstrumentationRegistry.getInstrumentation()
        val url = InstrumentationRegistry.getArguments().getString("matchPage")
        org.junit.Assume.assumeNotNull(url)
        val context = registry.targetContext
        val worker = PluginWorkerClient(context, DistributionManager.get(context))
        try {
            val media = worker.call("c001", "site", "liveResolve", org.json.JSONObject().put("url", url))
            assertTrue(media.getString("url").substringBefore('?').endsWith(".m3u8"))
        } finally {
            worker.stop()
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun verifyPlayback(names: List<String>, matches: Boolean = false): Unit = runBlocking {
        fun views(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(views(view.getChildAt(i)))
        }
        ActivityScenario.launch(TvActivity::class.java).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.tv_nav_live_tv).performClick() }
            if (matches) scenario.onActivity { activity ->
                views(activity.window.decorView).filterIsInstance<android.widget.Button>()
                    .first { it.text == activity.getString(R.string.live_matches) }.performClick()
            }
            for (name in names) {
                var clicked = false
                var nextRow = 0
                repeat(if (matches || name in setOf("TRT SPOR", "TRT 1", "A SPOR", "BEIN SPORTS 1")) 185 else 85) {
                    if (!clicked) {
                        scenario.onActivity { activity ->
                            clicked = views(activity.window.decorView).firstOrNull {
                                it.tag == "live:channel" && if (matches) {
                                    views(it).filterIsInstance<android.widget.TextView>()
                                        .any { label -> label.text.startsWith("C001") }
                                } else it.contentDescription?.toString() == name
                            }?.let { row ->
                                if (matches) println("C001 live match: ${row.contentDescription}")
                                row.performClick()
                            } == true
                            if (!clicked) views(activity.window.decorView)
                                .filterIsInstance<androidx.recyclerview.widget.RecyclerView>()
                                .firstOrNull { view -> (0 until view.childCount).any { view.getChildAt(it).tag == "live:channel" } }
                                ?.let { list ->
                                    val count = list.adapter?.itemCount ?: 0
                                    if (count > 0) list.scrollToPosition(nextRow++ % count)
                                }
                        }
                        if (!clicked) delay(200)
                    }
                }
                assertTrue("$name is absent from CANLI", clicked)
                var start = -1L
                var initialFrames = 0
                var advanced = false
                repeat(130) {
                    if (!advanced) {
                        scenario.onActivity { activity ->
                            val player = views(activity.window.decorView).filterIsInstance<PlayerView>()
                                .mapNotNull { it.player as? ExoPlayer }.firstOrNull { it.videoSize.width > 0 && it.isPlaying }
                            val counters = player?.videoDecoderCounters
                            if (counters != null) {
                                counters.ensureUpdated()
                                if (start < 0 && counters.renderedOutputBufferCount > 0) {
                                    start = SystemClock.elapsedRealtime()
                                    initialFrames = counters.renderedOutputBufferCount
                                }
                                advanced = start >= 0 && SystemClock.elapsedRealtime() - start >= 15_000 &&
                                    counters.renderedOutputBufferCount - initialFrames >= 150
                            }
                        }
                        if (!advanced) delay(200)
                    }
                }
                assertTrue("$name did not render and advance for 15 seconds", advanced)
            }
        }
    }
}
