package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.ContentKind
import app.filmmerkezi.tv.core.DataFailure
import app.filmmerkezi.tv.core.PluginWire
import app.filmmerkezi.tv.core.Sites
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SinetopyaInstallTest {
    @Test
    fun installsSignedPackageAndReadsPublicCatalog() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.packageName.endsWith(".qa"))
        val root = File(context.filesDir, "p025-sinetopya-qa").canonicalFile
        assertTrue(File(root, UpdateProtocol.INDEX).isFile)

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            require(request.url.host == "qa-sinetopya.invalid")
            val file = File(root, request.url.encodedPath.removePrefix("/")).canonicalFile
            require(file.path.startsWith(root.path + File.separator) && file.isFile)
            Response.Builder().request(request).code(200).protocol(Protocol.HTTP_1_1)
                .message("Local signed test repository").body(file.readBytes().toResponseBody()).build()
        }.build()
        val manager = DistributionManager(context, UpdateTransport(context, client))
        val probe = manager.probe("https://qa-sinetopya.invalid/" + UpdateProtocol.INDEX)
        manager.trust(probe)
        val repo = "${probe.fingerprint}/${probe.index.id}"
        val installer = PackageInstaller(manager)
        val plan = installer.plan(repo, "p025")
        assertTrue(plan.any { it.manifest.id == "p025" })
        assertTrue(plan.all { it.manifest.id in setOf("p025", "component-youtube") })
        installer.beginJob(plan)
        installer.downloadJob {}
        assertTrue(manager.lastIssue, installer.job().all { it.status == "ready" })
        installer.stageReady(requireAll = true)
        installer.activate()
        ModuleRuntime.register(manager.store.snapshot())

        val worker = PluginWorkerClient(context, DistributionManager.get(context))
        val report = JSONObject()
        try {
            worker.verifyBoot()
            val site = Sites.get("p025")
            fun payload() = JSONObject().put("site", PluginWire.site(site))
            val film = PluginWire.page(worker.call(site.id, "site", "search", payload().put("query", "Yarımada")))
                .cards.single { it.ref.pageUrl.endsWith("/581392-yarimada") }
            assertEquals(ContentKind.MOVIE, film.ref.kind)
            assertEquals(2020, film.year)
            val series = PluginWire.page(worker.call(site.id, "site", "search", payload().put("query", "Kurtlar Vadisi Pusu")))
                .cards.single { it.ref.pageUrl.endsWith("/49071-kurtlar-vadisi-pusu") }
            assertEquals(ContentKind.SERIES, series.ref.kind)
            report.put("search", 2)
            for (kind in listOf(ContentKind.MOVIE, ContentKind.SERIES)) {
                val request = payload().put("kind", kind.name)
                val page = PluginWire.page(worker.call(site.id, "site", "browse", request))
                val cards = page.cards
                assertTrue(cards.isNotEmpty() && cards.all { it.ref.kind == kind })
                report.put(kind.name, cards.size)
                val next = page.next
                if (next != null) {
                    val following = PluginWire.page(worker.call(site.id, "site", "browse",
                        request.put("next", app.filmmerkezi.tv.core.Contracts.cursor(next)))).cards
                    assertTrue(following.any { item -> cards.none { it.ref.id == item.ref.id } })
                    report.put(kind.name + "Page2", following.size)
                }
            }
            for ((label, card) in listOf("filmDetail" to film, "seriesDetail" to series)) {
                val result = try {
                    val detail = PluginWire.detail(worker.call(site.id, "site", "detail", payload().put("card",
                        app.filmmerkezi.tv.core.Contracts.card(card))))
                    JSONObject().put("sources", detail.options.size).put("episodes", detail.episodes.size)
                        .put("seasons", detail.seasons.size).put("imdbId", detail.card.imdbId)
                } catch (error: DataFailure) {
                    JSONObject().put("error", error.kind.name).put("status", error.httpCode).put("message", error.message)
                }
                report.put(label, result)
            }
            try {
                val collections = worker.call(site.id, "site", "collections", payload()).getJSONArray("cards")
                report.put("collections", collections.length())
                val first = (0 until collections.length()).map(collections::getJSONObject).firstOrNull {
                    it.getJSONObject("ref").getString("pageUrl").contains("/128-sokagin-kanunu")
                }
                if (first != null) {
                    val detail = PluginWire.detail(worker.call(site.id, "site", "detail", payload().put("card", first)))
                    assertEquals("Sıfır Bir", detail.collectionItems.first().title)
                    report.put("collectionMembers", detail.collectionItems.size)
                }
            } catch (error: DataFailure) {
                report.put("collectionsError", error.message)
            }
        } finally {
            worker.stop()
            File(context.filesDir, "p025-device-result.json").writeText(report.toString(2))
        }
    }
}
