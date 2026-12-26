package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.Sites
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class Release01310InstallTest {
    @Test fun signedReleaseMigratesSiteRepositoryAndOpensSeparateIptv() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "app.filmmerkezi.tv.qa.iptv.release")
        val root = File(context.filesDir, "release-01310").canonicalFile
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.url.host == "qa-release.invalid")
            val file = File(root, request.url.encodedPath.trimStart('/')).canonicalFile
            check(file.path.startsWith(root.path + File.separator))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (file.isFile) 200 else 404).message("Fixture")
                .body((if (file.isFile) file.readBytes() else byteArrayOf()).toResponseBody()).build()
        }.build()
        val distribution = DistributionManager(context, UpdateTransport(context, transport))
        val base = "https://qa-release.invalid/"
        val legacy = distribution.probe(base + UpdateProtocol.INDEX)
        assertEquals(2, legacy.index.schema)
        distribution.trust(legacy)
        val siteKey = "${legacy.fingerprint}/${legacy.index.id}"
        distribution.refresh(siteKey)
        val siteRepo = distribution.repositories().single { it.getString("key") == siteKey }
        val v3 = distribution.index(siteRepo)
        assertEquals(3, v3.schema)
        assertEquals(107, v3.revision)
        val live = distribution.probe(base + "iptv/" + UpdateProtocol.INDEX)
        assertEquals(UpdateProtocol.IPTV_SCHEMA, live.index.schema)
        distribution.trust(live)
        val installer = PackageInstaller(distribution)
        val sitePlans = v3.packages.filter { it.type == "site" }.flatMap { installer.plan(siteKey, it.id) }
        val plan = (sitePlans + installer.plan("${live.fingerprint}/${live.index.id}", "iptv001")).distinctBy { it.identity }
        assertEquals(25, plan.size)
        installer.install(plan)
        installer.activate()
        ModuleRuntime.prepare(context)
        val worker = PluginWorkerClient(context, distribution)
        try {
            worker.verifyBoot()
            assertEquals(23, Sites.all.size)
            assertTrue(Sites.all.any { it.id == "p025" })
            val liveChannels = LiveChannels.installed(distribution).filter { it.repository == "${live.fingerprint}/${live.index.id}" }
            assertEquals(setOf("TRT Belgesel", "Star TV", "atv"), liveChannels.map { it.name }.toSet())
        } finally {
            worker.stop()
        }
    }
}
