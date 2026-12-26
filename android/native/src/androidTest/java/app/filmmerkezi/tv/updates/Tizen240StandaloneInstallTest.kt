package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Explicit local QA publisher only; does not fetch any real repository or catalogue. */
class Tizen240StandaloneInstallTest {
    @Test fun fourChangedAdaptersInstallAndStartOutsideTheApk():Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        require(".qa." in context.packageName)
        val root=File(context.getExternalFilesDir(null),"tizen240-addons").canonicalFile
        val http=OkHttpClient.Builder().addInterceptor { chain->
            val request=chain.request()
            if(request.url.host!="qa-tizen240.invalid")throw java.io.IOException("Unexpected QA repository host")
            val file=File(root,request.url.encodedPath.removePrefix("/")).canonicalFile
            if(!file.path.startsWith(root.path+File.separator)||!file.isFile)throw java.io.IOException("Missing local QA fixture: ${file.name}")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Local QA")
                .body(file.readBytes().toResponseBody()).build()
        }.build()
        val manager=DistributionManager(context,UpdateTransport(context,http))
        val probe=manager.probe("https://qa-tizen240.invalid/"+UpdateProtocol.INDEX)
        assertEquals(3,probe.index.schema)
        manager.trust(probe)
        val repository=probe.fingerprint+"/"+probe.index.id
        val installer=PackageInstaller(manager)
        val expected=setOf("p007","p014","p015","p019")
        val plan=installer.planBatch(expected.map{repository to it},"QA seçim çakışması")
        assertEquals(expected,plan.map{it.manifest.id}.toSet())
        assertTrue(plan.all{it.manifest.version=="3.0.0"&&it.manifest.standalone})
        if(manager.store.restartRequired){
            val installed=manager.store.snapshot().getJSONObject("packages")
            check(plan.all{installed.optJSONObject(it.identity)?.optString("artifact")==it.manifest.hash})
            println("Inspecting the already committed local QA set before boot acknowledgement")
        }else{installer.install(plan);installer.activate()}
        // The real process restart handoff in ModuleRuntime.prepare moves needsBoot to
        // bootPending before verifyBoot. Merely calling describe does not acknowledge a boot.
        manager.store.commit { state ->
            if(state.optBoolean("needsBoot")){state.remove("needsBoot");state.put("bootPending",true)}
        }
        val worker=PluginWorkerClient(context,manager)
        try {
            worker.verifyBoot()
            val times=JSONObject()
            for(candidate in plan){
                val started=android.os.SystemClock.elapsedRealtime()
                val result=worker.probe(candidate.identity,JSONObject().put("site",candidate.manifest.site))
                times.put(candidate.manifest.id,android.os.SystemClock.elapsedRealtime()-started)
                assertTrue(result.getInt("sdk") in setOf(1,3))
            }
            assertFalse(manager.store.restartRequired)
            File(context.getExternalFilesDir(null),"tizen240-standalone-startup.json").writeText(JSONObject()
                .put("codes",org.json.JSONArray(expected.toList())).put("probeMs",times)
                .put("restartRequired",manager.store.restartRequired).toString(2))
            println("Local QA v3 adapters: P007, P014, P015, P019 installed; four worker probes successful")
        }finally{worker.stop()}
    }
}
