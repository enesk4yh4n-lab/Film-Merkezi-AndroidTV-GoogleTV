package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Installs the current P023 DEX in the isolated local QA app only. */
class P023LocalUpdateTest {
    @Test fun installCurrentP023() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.filmmerkezi.tv.qa", context.packageName)
        val folder = File(context.getExternalFilesDir(null), "p023-game-of-thrones-live-qa-repo").canonicalFile
        val origin = "p023-local.invalid"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals(origin, request.url.host)
            val file = File(folder, request.url.encodedPath.removePrefix("/")).canonicalFile
            assertTrue(file.path.startsWith(folder.path + File.separator) && file.isFile)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("P023 local QA package").body(file.readBytes().toResponseBody()).build()
        }.build()
        val manager = DistributionManager(context, UpdateTransport(context, client))
        assertTrue(!manager.store.hasInstallJob && !manager.store.restartRequired)
        val before = manager.store.snapshot().getJSONObject("packages")
        val probe = manager.probe("https://$origin/${UpdateProtocol.INDEX}")
        assertEquals(3, probe.index.revision)
        assertEquals("be5494a2ffe561cacab5cd02605512984cab3118cf39fbbbc9c6d65356f4ffcc", probe.fingerprint)
        manager.trust(probe)
        val installer = PackageInstaller(manager)
        val repository = "${probe.fingerprint}/${probe.index.id}"
        manager.store.commit { it.getJSONObject("repositories").getJSONObject(repository).put("enabled", true) }
        try {
            val plan = installer.plan(repository, "p023")
            assertEquals(listOf("p023"), plan.map { it.manifest.id })
            assertEquals("0.0.2", plan.single().manifest.version)
            installer.install(plan)
            installer.activate()
        } finally {
            manager.store.commit { it.getJSONObject("repositories").getJSONObject(repository).put("enabled", false) }
        }
        val after = manager.store.snapshot().getJSONObject("packages")
        assertEquals(before.length(), after.length())
        val p023 = after.getJSONObject("${probe.fingerprint}/p023")
        assertTrue(p023.getString("manifest").contains("\"version\": \"0.0.2\""))
        File(context.getExternalFilesDir(null), "p023-live-qa-install.json").writeText(
            """{"package":"P023","version":"0.0.2","indexRevision":3,"policyRevision":7,"otherPackagesPreserved":true}"""
        )
    }
}
