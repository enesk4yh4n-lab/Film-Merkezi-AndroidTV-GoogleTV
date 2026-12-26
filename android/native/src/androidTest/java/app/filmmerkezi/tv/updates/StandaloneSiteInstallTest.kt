package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.CatalogRepository
import app.filmmerkezi.tv.core.ContentKind
import app.filmmerkezi.tv.core.ProviderNetwork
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

class StandaloneSiteInstallTest {
    @Test fun signedStandaloneProvidersRunInTheRealWorker() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val allPackages = arguments.getString("allPackages") == "true"
        val componentUpdate = arguments.getString("componentUpdate") == "true"
        assertTrue(context.packageName.endsWith(".qa"))
        val fixtureParent = if (arguments.getString("privateFixtureDir") == "true") context.filesDir
            else context.getExternalFilesDir(null)
        val root = File(fixtureParent, "standalone-qa").canonicalFile
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("standalone-qa.invalid", request.url.host)
            val file = File(root, request.url.encodedPath.removePrefix("/")).canonicalFile
            assertTrue("Missing local QA fixture: ${request.url.encodedPath}",
                file.path.startsWith(root.path + File.separator) && file.isFile)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("Local QA repository").body(file.readBytes().toResponseBody()).build()
        }.build()
        val distribution = DistributionManager(context, UpdateTransport(context, transport))
        val probe = distribution.probe("https://standalone-qa.invalid/" + UpdateProtocol.INDEX)
        assertEquals(3, probe.index.schema)
        val repository = probe.fingerprint + "/" + probe.index.id
        val snapshot = distribution.store.snapshot()
        distribution.trust(probe)
        if (InstrumentationRegistry.getArguments().getString("policyOnly") == "true") {
            val current = distribution.store.snapshot()
            assertEquals(snapshot.getJSONObject("packages").toString(), current.getJSONObject("packages").toString())
            val previous = snapshot.getJSONObject("repositories").getJSONObject(repository)
            val next = current.getJSONObject("repositories").getJSONObject(repository)
            assertTrue(CommonPolicyRuntime.policy(next).revision > CommonPolicyRuntime.policy(previous).revision)
            assertTrue(distribution.catalog().updates.isEmpty())
            return@runBlocking
        }
        val installer = PackageInstaller(distribution)
        val sites = probe.index.packages.filter { it.type == "site" }
        val expected = if (allPackages) (2..24).filter { it != 10 }.map { "p" + it.toString().padStart(3, '0') }.toSet()
            else setOf("p002", "p021", "p024")
        assertEquals(expected, sites.map { it.id }.toSet())
        val requested = InstrumentationRegistry.getArguments().getString("installCodes")?.split(',')?.toSet()
        val selected = if (componentUpdate) sites.filter { it.id == "p017" }
            else if (requested == null) sites else sites.filter { it.id in requested }.also { assertEquals(requested, it.map { e -> e.id }.toSet()) }
        val plan = selected.flatMap { installer.plan(repository, it.id) }.distinctBy { it.identity }
        if (componentUpdate) {
            val candidate = distribution.catalog().updates.single { it.entry.id == "p017" }
            assertEquals(candidate.installed?.module?.version, candidate.entry.version)
            assertEquals(probe.index.packages.single { it.type == "resolver" }.version, candidate.componentUpdates.single().version)
            assertEquals(setOf("p017", "component-youtube"), plan.map { it.manifest.id }.toSet())
        }
        installer.install(plan)
        installer.activate()

        ModuleRuntime.prepare(context)
        val catalog = CatalogRepository(ProviderNetwork(context))
        val p024 = catalog.provider("izle7")
        val arafta = p024.search("Arafta", null).cards.single()
        assertEquals(ContentKind.SERIES, arafta.ref.kind)
        assertEquals("Arafta", arafta.title)
        assertTrue(p024.detail(arafta).episodes.isNotEmpty())
        assertTrue(catalog.provider("p002").browse(ContentKind.SERIES, null).cards.isNotEmpty())
        if (allPackages) {
            val worker = PluginWorkerClient(context, distribution)
            try {
                val fallbackSite = checkNotNull(plan.first { it.manifest.type == "site" }.manifest.site)
                for (candidate in plan) {
                    val description = worker.probe(candidate.identity, JSONObject().put("site", candidate.manifest.site ?: fallbackSite))
                    if (candidate.manifest.id == "component-youtube") assertEquals(3, description.getInt("sdk"))
                }
                if (requested == null) assertEquals(1, plan.count { it.manifest.id == "component-youtube" })
                if (componentUpdate) assertTrue(distribution.catalog().updates.isEmpty())
            } finally {
                worker.stop()
            }
        }
        Unit
    }
}
