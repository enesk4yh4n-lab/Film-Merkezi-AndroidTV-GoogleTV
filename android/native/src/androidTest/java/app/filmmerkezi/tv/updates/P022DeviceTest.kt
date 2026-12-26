package app.filmmerkezi.tv.updates

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.NativeMainActivity
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.tv.UiPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class P022DeviceTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val context = ins.targetContext
    private val files = context.getExternalFilesDir(null)
    private val folder = File(files, "p022-qa")

    private fun optIn() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("p022Qa") == "yes")
        check(context.packageName == "app.filmmerkezi.tv.qa")
    }

    @Test fun install() = runBlocking {
        optIn()
        val origin = "p022-local.invalid"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.url.host == origin)
            val file = File(folder, request.url.encodedPath.trimStart('/')).canonicalFile
            check(file.toPath().startsWith(folder.canonicalFile.toPath()) && file.isFile)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("QA package").body(file.readBytes().toResponseBody()).build()
        }.build()
        val manager = DistributionManager(context, UpdateTransport(context, client))
        check(!manager.store.hasInstallJob && !manager.store.restartRequired)
        val probe = manager.probe("https://$origin/${UpdateProtocol.INDEX}")
        assertEquals(setOf("p022", "r022"), probe.index.packages.map { it.id }.toSet())
        val before = manager.store.snapshot().getJSONObject("packages").keys().asSequence().toSet()
        manager.trust(probe)
        val installer = PackageInstaller(manager)
        val repo = "${probe.fingerprint}/${probe.index.id}"
        suspend fun enable(value: Boolean) {
            manager.store.commit { it.getJSONObject("repositories").getJSONObject(repo).put("enabled", value) }
        }
        enable(true)
        try {
            val plan = installer.plan(repo, "p022")
            assertEquals(listOf("r022", "p022"), plan.map { it.manifest.id })
            installer.install(plan)
            installer.activate()
        } finally { enable(false) }
        val after = manager.store.snapshot().getJSONObject("packages").keys().asSequence().toSet()
        assertTrue(after.containsAll(before))
        val ui = UiPreferences(context)
        if (!ui.configured) check(ui.classic())
    }

    @Test fun catalogAndPlayback() = runBlocking<Unit> {
        optIn()
        val manager = DistributionManager.get(context)
        ModuleRuntime.prepare(context)
        val worker = PluginWorkerClient(context, manager)
        val rows = JSONArray()
        val report = JSONObject().put("api", Build.VERSION.SDK_INT).put("abi", Build.SUPPORTED_ABIS.first())
            .put("appCode", manager.installedCode).put("sources", rows)
        try {
            worker.verifyBoot()
            assertFalse(manager.store.restartRequired)
            val site = Sites.get("dizipal")
            assertTrue(Sites.isInstalled(site.id))
            assertEquals("https://dizipalorjinal24.com", site.base)
            suspend fun call(op: String, data: JSONObject = JSONObject(), type: String = "site") =
                worker.call(site.id, type, op, data.put("site", PluginWire.site(site)))
            suspend fun detail(card: Card) = PluginWire.detail(call("detail", JSONObject().put("card", Contracts.card(card))))
            val search = PluginWire.page(call("search", JSONObject().put("query", "Gibi")))
            assertTrue(search.cards.any { it.ref.kind == ContentKind.SERIES && it.title == "Gibi" })
            report.put("searchCards", search.cards.size)
            for (kind in listOf(ContentKind.SERIES, ContentKind.MOVIE)) {
                val input = JSONObject().put("kind", kind.name)
                val page = PluginWire.page(call("browse", input))
                val next = checkNotNull(page.next)
                val more = PluginWire.page(call("browse", input.put("next", Contracts.cursor(next))))
                assertTrue(page.cards.isNotEmpty() && more.cards.isNotEmpty())
                assertTrue((page.cards + more.cards).all { it.ref.kind == kind })
                assertFalse(page.cards.first().ref == more.cards.first().ref)
                report.put(kind.name, JSONArray(listOf(page.cards.size, more.cards.size)))
            }
            val filter = PluginWire.options(call("options"))
            assertTrue(filter.values["genre"].orEmpty().any { it.label == "Animasyon" })
            val genre = PluginWire.page(call("filtered", JSONObject().put("query", PluginWire.query(CatalogQuery(ContentKind.MOVIE, genre = "Animasyon")))))
            assertTrue(genre.cards.isNotEmpty())
            assertTrue(checkNotNull(genre.coverage).remote.contains("genre"))
            report.put("animationMovies", genre.cards.size).put("collections", call("collections").getJSONArray("cards").length())

            val house = detail(Card(ContentRef(site.id, site.base + "/diziler/house-of-the-dragon", ContentKind.SERIES), "House of the Dragon"))
            assertEquals(2022, house.card.year)
            assertTrue(house.card.identityEvidence?.yearVerified == true)
            assertTrue(house.seasons.containsAll(listOf(1, 2, 3)))
            assertTrue(house.episodes.all { it.series == house.card.ref && it.card.episodeNumber == it.number })
            report.put("episodesBySeason", JSONObject(house.episodes.groupingBy { it.number.season.toString() }.eachCount()))
            val samples = listOf(EpisodeNumber(1,1), EpisodeNumber(1,3), EpisodeNumber(2,1)).map { number ->
                detail(house.episodes.single { it.number == number }.card).also {
                    assertEquals(number, it.card.episodeNumber)
                    assertEquals(house.card.ref, it.card.seriesRef)
                }
            } + detail(Card(ContentRef(site.id, site.base + "/filmler/ferrari", ContentKind.MOVIE), "Ferrari")).also {
                assertEquals(2023, it.card.year)
            }
            check(samples.all { it.options.isNotEmpty() })
            val onlySource = InstrumentationRegistry.getArguments().getString("p022OnlySource")
            for (sample in samples) for (option in sample.options) {
                if (onlySource != null && option.label.substringBefore(" · ") != onlySource) continue
                val result = JSONObject().put("sample", sample.card.title)
                    .put("episode", sample.card.episodeNumber?.let { "${it.season}x${it.number}" } ?: "")
                    .put("page", sample.card.ref.pageUrl).put("label", option.label).put("state", option.state.name)
                    .put("resolved", false).put("firstFrame", false).put("positionMs", 0)
                rows.put(result)
                if (option.state != OptionState.AVAILABLE) {
                    result.put("reason", option.reason)
                    continue
                }
                try {
                    val source = call("resolve", JSONObject().put("option", Contracts.option(option.scoped())), "resolver")
                    val media = PluginWire.source(source)
                    result.put("resolved", true).put("type", media.type.name).put("subtitles", media.subtitles.size)
                    val activity = ins.startActivitySync(Intent(context, NativeMainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
                    try {
                        ins.runOnMainSync { activity.startSourcesForTest(listOf(source)) }
                        val deadline = SystemClock.elapsedRealtime() + 35_000
                        while (SystemClock.elapsedRealtime() < deadline) {
                            lateinit var state: JSONObject
                            ins.runOnMainSync { state = activity.playbackSnapshotForTest() }
                            val position = state.optLong("positionMs")
                            result.put("firstFrame", state.optBoolean("firstFrame")).put("positionMs", position)
                                .put("httpStatus", state.optInt("httpStatus").takeIf { it > 0 } ?: JSONObject.NULL)
                            if (!state.isNull("error") || state.optBoolean("firstFrame") && position >= 15_000) break
                            delay(200)
                        }
                    } finally { ins.runOnMainSync { activity.finish() } }
                } catch (e: DataFailure) {
                    result.put("error", e.kind.name).put("stage", e.stage).put("httpStatus", e.httpCode ?: JSONObject.NULL)
                }
            }
        } finally {
            File(files, "p022-device-result.json").writeText(report.toString(2))
            worker.stop()
        }
    }
}
