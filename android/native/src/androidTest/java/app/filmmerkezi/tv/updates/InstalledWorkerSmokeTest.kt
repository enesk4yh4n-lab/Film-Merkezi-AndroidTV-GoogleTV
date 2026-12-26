package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Uses the existing signed v3 packages; no repository, package or trust changes. */
class InstalledWorkerSmokeTest {
    @Test fun twoClientsCanProbeInstalledV3PackagesConcurrently(): Unit = runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        require(context.packageName.endsWith(".qa")||".qa." in context.packageName)
        val manager=DistributionManager.get(context)
        val original=manager.store.snapshot()
        check(!manager.store.restartRequired&&!original.has("pending")&&!manager.store.hasInstallJob)
        val packages=original.getJSONObject("packages")
        val sites=packages.keys().asSequence().map { key -> key to packages.getJSONObject(key) }
            .filter { it.second.optBoolean("enabled",true) }
            .map { (key,record) -> key to UpdateProtocol.module(record.getString("manifest").toByteArray()) }
            .filter { it.second.type=="site"&&it.second.standalone }.take(2).toList()
        assertEquals("Install two v3 sites in the isolated QA package",2,sites.size)
        val clients=listOf(PluginWorkerClient(context,manager),PluginWorkerClient(context,manager))
        try {
            val results=withTimeout(15000) {
                (0 until 6).map { i -> async {
                    val (key,module)=sites[i%2]
                    clients[i%2].probe(key,JSONObject().put("site",checkNotNull(module.site)))
                } }.awaitAll()
            }
            // The v3 package format retains the v1 JSON call contract in BuiltinEntry.
            // Native v3 entries may describe SDK 3; these are independent version fields.
            results.forEach { assertTrue(it.getInt("sdk") in setOf(1,3)) }
            assertEquals(packages.toString(),manager.store.snapshot().getJSONObject("packages").toString())
            File(context.getExternalFilesDir(null),"installed-worker-smoke.json").writeText(JSONObject()
                .put("clients",2).put("calls",6).put("runtime","kotlin-dex-v3")
                .put("describeSdk",org.json.JSONArray(results.map { it.getInt("sdk") }))
                .put("codes",sites.map { it.second.id }).put("packagesUnchanged",true).toString(2))
        } finally { clients.forEach { it.stop() } }
    }
}
