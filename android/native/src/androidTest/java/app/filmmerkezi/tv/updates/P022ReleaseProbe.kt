package app.filmmerkezi.tv.updates

import android.content.Context
import app.filmmerkezi.tv.core.PluginWire
import app.filmmerkezi.tv.core.Sites
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import java.io.File

/** Opt-in publication smoke test for a separate emulator running the signed production APK. */
internal object P022ReleaseProbe {
    private const val origin = "p022-release.invalid"
    private const val publisher = "d31d23cccc49043e3846a9b799e1cea9464f8cd29e04daa55dd5d05c1a96fc1f"

    fun run(context: Context, stage: Boolean) = runBlocking {
        check(context.packageName == "app.filmmerkezi.tv")
        check(android.os.Build.FINGERPRINT.contains("generic"))
        val files = checkNotNull(context.getExternalFilesDir(null))
        val folder = File(files, "p022-production-candidate").canonicalFile
        val snapshot = File(folder, "pre-install-state.json")
        if (stage) {
            val network = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                check(request.url.host == origin)
                val file = File(folder, request.url.encodedPath.trimStart('/')).canonicalFile
                check(file.toPath().startsWith(folder.toPath()) && file.isFile)
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                    .message("Staged release").body(file.readBytes().toResponseBody()).build()
            }.build()
            val manager = DistributionManager(context, UpdateTransport(context, network))
            check(manager.installedCode == 45)
            val before = manager.store.snapshot()
            check(!before.has("pending") && !manager.store.restartRequired)
            val packages = before.getJSONObject("packages")
            check(packages.keys().asSequence().none { it.endsWith("/p022") || it.endsWith("/r022") })
            snapshot.writeText(before.toString())
            val probe = manager.probe("https://$origin/${UpdateProtocol.INDEX}")
            check(probe.fingerprint == publisher && probe.index.revision == 99)
            manager.trust(probe)
            val installer = PackageInstaller(manager)
            val repo = "$publisher/${probe.index.id}"
            manager.store.commit { it.getJSONObject("repositories").getJSONObject(repo).put("enabled", true) }
            try {
                val plan = installer.plan(repo, "p022")
                check(plan.map { it.manifest.id } == listOf("r022", "p022"))
                check(plan.all { it.manifest.version == "1.0.0" && it.manifest.minApp == 45 })
                installer.install(plan)
                installer.activate()
            } finally {
                manager.store.commit { it.getJSONObject("repositories").getJSONObject(repo).put("enabled", false) }
            }
        } else {
            val manager = DistributionManager.get(context)
            val installer = PackageInstaller(manager)
            ModuleRuntime.prepare(context)
            val worker = PluginWorkerClient(context, manager)
            try {
                worker.verifyBoot()
                check(!manager.store.restartRequired)
                val site = Sites.get("dizipal")
                check(Sites.isInstalled(site.id) && site.base == "https://dizipalorjinal24.com")
                val query = JSONObject().put("site", PluginWire.site(site)).put("query", "Gibi")
                val search = PluginWire.page(worker.call(site.id, "site", "search", query))
                check(search.cards.any { it.title == "Gibi" })
            } finally { worker.stop() }
            installer.rollback()
            installer.activate()
            val previous = JSONObject(snapshot.readText())
            val restored = manager.store.snapshot().getJSONObject("packages")
            check(restored.toString() == previous.getJSONObject("packages").toString())
            manager.store.commit { it.put("repositories", previous.getJSONObject("repositories")) }
        }
    }
}
