package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.Sites
import app.filmmerkezi.tv.tv.UiPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Installs the already signed local P021 set into the isolated QA app. */
class DizipalLocalInstall {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val embeddedProfile get() = InstrumentationRegistry.getArguments().getString("p021EmbeddedProfile") == "yes"

    private fun requireOptIn() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("p021LocalInstall") == "yes")
        check(context.packageName == "app.filmmerkezi.tv.qa")
    }

    @Test fun install() = runBlocking {
        requireOptIn()
        val folderName = if (embeddedProfile) "p021-embedded-profile" else "dizipalizm-qa-browser"
        val folder = File(context.getExternalFilesDir(null), folderName).canonicalFile
        val origin = "p021-local.invalid"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.url.host == origin)
            val file = File(folder, request.url.encodedPath.removePrefix("/")).canonicalFile
            check(file.toPath().startsWith(folder.toPath()) && file.isFile)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Local signed package")
                .body(file.readBytes().toResponseBody()).build()
        }.build()
        val manager = DistributionManager(context, UpdateTransport(context, client))
        check(!manager.store.restartRequired && !manager.store.hasInstallJob && !manager.store.snapshot().has("pending"))
        val before = manager.store.snapshot().getJSONObject("packages")
        val probe = manager.probe("https://$origin/${UpdateProtocol.INDEX}")
        assertEquals(setOf("p021", "r021"), probe.index.packages.map { it.id }.toSet())
        manager.trust(probe)
        val installer = PackageInstaller(manager)
        val key = "${probe.fingerprint}/${probe.index.id}"
        suspend fun enable(value: Boolean) {
            manager.store.commit { state -> state.getJSONObject("repositories").getJSONObject(key).put("enabled", value) }
        }
        enable(true)
        try {
            val plan = installer.plan(key, "p021")
            assertEquals(listOf("r021", "p021"), plan.map { it.manifest.id })
            val siteKey = plan.last().identity
            if (embeddedProfile) {
                val resolver = plan.first()
                assertEquals(before.getJSONObject(resolver.identity).getString("manifest"), String(resolver.raw, Charsets.UTF_8))
            }
            installer.install(plan)
            installer.activate()
            if (embeddedProfile) {
                val after = manager.store.snapshot().getJSONObject("packages")
                for (id in before.keys().asSequence().filter { it != siteKey }) {
                    assertEquals(before.getJSONObject(id).getString("manifest"), after.getJSONObject(id).getString("manifest"))
                }
            }
        } finally {
            // The QA bundle is local. Installed entries stay active.
            enable(false)
        }
        val ui = UiPreferences(context)
        if (!ui.configured) check(ui.classic())
    }

    @Test fun verifyAfterRestart() = runBlocking {
        requireOptIn()
        ModuleRuntime.prepare(context)
        val manager = DistributionManager.get(context)
        val client = PluginWorkerClient(context, manager)
        try {
            client.verifyBoot()
            assertFalse(manager.store.restartRequired)
            val state = manager.store.snapshot()
            val modules = PackageSets.validate(state, state.getJSONObject("packages"), manager.installedCode, android.os.Build.VERSION.SDK_INT)
            val pair = modules.values.filter { it.id == "p021" || it.id == "r021" }.associate { it.id to it.version }
            assertEquals(mapOf("p021" to if (embeddedProfile) "1.0.90" else "1.0.1", "r021" to "1.0.0"), pair)
            check(Sites.isInstalled("p021"))
            assertEquals("https://japierdolevid.com", Sites.browserPlaybackOrigin("p021"))
            if (embeddedProfile) assertEquals(Sites.browserPlaybackOrigin("p021"), Sites.embeddedPlayback("p021")?.origin)
        } finally {
            client.stop()
        }
    }
}
