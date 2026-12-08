package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.PluginWire
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Explicit local QA only. Never writes the production app's data. */
class UnifiedLocalInstallTest {
    @Test fun installTwentySinglePackagesAndBootTheirActualDex()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("unifiedLocalInstall")=="yes")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName=="app.filmmerkezi.tv.qa")
        val folder=File(context.getExternalFilesDir(null),"unified-qa-repository").canonicalFile
        var updated=false
        var tamper=false
        val http=OkHttpClient.Builder().addInterceptor{chain->
            check(chain.request().url.host=="unified-local.invalid")
            var relative=chain.request().url.encodedPath.removePrefix("/")
            if(updated&&relative==UpdateProtocol.INDEX)relative="fixtures/policy-update-index.json"
            if(updated&&relative==UpdateProtocol.INDEX.removeSuffix(".json")+".sig")relative="fixtures/policy-update-index.sig"
            val file=File(folder,relative).canonicalFile
            check(file.path.startsWith(folder.path+File.separator)&&file.isFile)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Local QA")
                .body((if(tamper&&relative.endsWith("network-policy.json"))"{}".toByteArray()else file.readBytes()).toResponseBody()).build()
        }.build()
        val manager=DistributionManager(context,UpdateTransport(context,http))
        check(manager.store.snapshot().getJSONObject("packages").length()==0){"Use a fresh isolated QA installation"}
        val probe=manager.probe("https://unified-local.invalid/${UpdateProtocol.INDEX}")
        assertEquals(20,probe.index.packages.size)
        manager.trust(probe)
        val repoKey="${probe.fingerprint}/${probe.index.id}"
        val installer=PackageInstaller(manager)
        val plan=probe.index.packages.flatMap{entry->installer.plan(repoKey,entry.id).also{assertEquals(1,it.size);assertEquals(entry.id,it.single().manifest.id)}}
        installer.install(plan);installer.activate()
        ModuleRuntime.register(manager.store.snapshot())
        val client=PluginWorkerClient(context,manager)
        try {
            val state=manager.store.snapshot()
            val modules=PackageSets.validate(state,state.getJSONObject("packages"),46,android.os.Build.VERSION.SDK_INT)
            assertEquals(20,modules.size)
            assertTrue(modules.values.all{it.unified&&it.dependencies.isEmpty()&&it.origins.isEmpty()})
            for((identity,module)in modules){
                val result=client.probe(identity,JSONObject().put("site",module.site))
                assertEquals(module.id,1,result.getInt("sdk"))
                val site=PluginWire.site(module.site!!)
                assertNotNull(site.id)
            }
            // A malformed resolve must reach the P package (missing option), not fail
            // in the old host path that demanded a separate resolver dependency.
            val sample=modules.values.first{it.id=="p002"}
            try {
                client.call(sample.site!!.getString("id"),"resolver","resolve",JSONObject().put("site",sample.site))
                fail("Missing option must fail")
            } catch(e:app.filmmerkezi.tv.core.DataFailure){
                assertFalse(e.message.orEmpty().contains("bağımlılığı yok"))
                assertTrue(e.message.orEmpty(),e.message.orEmpty().contains("option"))
            }
            assertTrue(app.filmmerkezi.tv.NetworkPermissionGate.allows("https://cdn5.blueflix.top/hls/videos/1/master.m3u8","media"))
            assertFalse(app.filmmerkezi.tv.NetworkPermissionGate.allows("https://unlisted.invalid/a","media"))
            val oldPackages=manager.store.snapshot().getJSONObject("packages").toString()
            val oldState=manager.store.snapshot().toString()
            tamper=true;updated=true
            try{manager.trust(manager.probe("https://unified-local.invalid/${UpdateProtocol.INDEX}"));fail("Tampered policy must fail")}catch(_:IllegalArgumentException){}
            assertEquals(oldState,manager.store.snapshot().toString())
            tamper=false;updated=true
            manager.refresh(repoKey)
            assertEquals(oldPackages,manager.store.snapshot().getJSONObject("packages").toString())
            assertTrue(app.filmmerkezi.tv.NetworkPermissionGate.allows("https://future.example.net/a","media"))
            // Refresh survives a store reload; no package reinstall/restart is required.
            val reloaded=DistributionStore(context).snapshot()
            assertEquals(3L,CommonPolicyRuntime.policy(reloaded.getJSONObject("repositories").getJSONObject(repoKey)).revision)
            try{manager.trust(probe);fail("Downgrade must fail")}catch(_:IllegalArgumentException){}
            assertEquals(3L,CommonPolicyRuntime.policy(manager.store.snapshot().getJSONObject("repositories").getJSONObject(repoKey)).revision)
        } finally {client.stop()}
    }
}
