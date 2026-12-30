package app.filmmerkezi.tv.updates

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.tv.TvActivity
import app.filmmerkezi.tv.tv.UpdateTestData
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.*
import org.junit.Test
import org.junit.Assert.*
import java.io.File

/** Two instrumentation processes separated by force-stop: genuine DEX and normal launcher entry. */
class PluginAutoRepairBootDeviceTest {
    private val ins=InstrumentationRegistry.getInstrumentation()
    private val context=ins.targetContext
    private val args=InstrumentationRegistry.getArguments()
    private val folder get()=File(context.filesDir,"repair-dex-fixture")
    private val memo get()=File(context.filesDir,"repair-acceptance.json")
    private val original get()=File(context.filesDir,"repair-original-distribution.json")
    private val host="https://repair-dex.example/"
    private fun isolated(){check(context.packageName.endsWith(".qa")){"Yalnız yalıtılmış QA uygulamasında çalışır"}}
    private fun text(path:String)=folder.resolve(path).readText()
    private fun payload(id:String)=JSONObject().put("site",JSONObject().put("id",id).put("name","Repair QA").put("base","https://example.com"))
    private suspend fun replace(manager:DistributionManager,value:JSONObject)=manager.store.commit{state->
        state.keys().asSequence().toList().forEach(state::remove);value.keys().forEach{state.put(it,value.get(it))}
    }
    private class Reply(val folder:File){
        var index="old";var artifacts=0
        val client=OkHttpClient.Builder().addInterceptor{chain->
            val path=chain.request().url.encodedPath.removePrefix("/")
            if(path.endsWith("plugin.jar"))artifacts++
            val relative=when(path){UpdateProtocol.INDEX->"indexes/$index.json";UpdateProtocol.INDEX.replace(".json",".sig")->"indexes/$index.sig";else->path}
            val file=folder.resolve(relative);val raw=if(file.isFile)file.readBytes()else byteArrayOf()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if(file.isFile)200 else 404).message("Local signed fixture").body(raw.toResponseBody()).build()
        }.build()
    }
    private val card=Card(ContentRef("repair-fixture","https://example.com/preserved"),"Preserved library",workId="repair-acceptance-work")
    private suspend fun preserveSeed(){
        LibraryStore(context,"repair-acceptance-library.db").use{it.update(card,true,23456,600000)}
        SeriesTrackingStore(context,"repair-acceptance-series.db").use{it.mark(card.copy(ref=card.ref.copy(kind=ContentKind.SERIES)),listOf(EpisodeNumber(1,2)),true)}
        context.getSharedPreferences("repair-acceptance-preferences",0).edit().putString("audio","tr").putBoolean("enabled",false).commit()
        File(context.filesDir,"repair-acceptance-iptv.json").writeText("{\"lists\":[\"preserved\"]}")
    }
    private suspend fun preserved(){
        LibraryStore(context,"repair-acceptance-library.db").use{store->val row=store.records().single();assertTrue(row.listed);assertEquals(23456L,row.positionMs);assertEquals(600000L,row.durationMs)}
        SeriesTrackingStore(context,"repair-acceptance-series.db").use{store->assertTrue("Manual episode mark preserved",store.state(card.copy(ref=card.ref.copy(kind=ContentKind.SERIES))).marks["1:2"]==true)}
        assertEquals("tr",context.getSharedPreferences("repair-acceptance-preferences",0).getString("audio",null))
        assertFalse(context.getSharedPreferences("repair-acceptance-preferences",0).getBoolean("enabled",true))
        assertEquals("{\"lists\":[\"preserved\"]}",File(context.filesDir,"repair-acceptance-iptv.json").readText())
    }
    private suspend fun restore(){
        ModuleRuntime.stop();TvActivity.dataFactoryForTests=null
        if(original.exists()){replace(DistributionManager.get(context),JSONObject(original.readText()));original.delete()}
        memo.delete();context.deleteDatabase("repair-acceptance-library.db");context.deleteDatabase("repair-acceptance-series.db")
        context.getSharedPreferences("repair-acceptance-preferences",0).edit().clear().commit();File(context.filesDir,"repair-acceptance-iptv.json").delete()
    }
    @Test fun restoreFixtureState()=runBlocking{isolated();restore()}
    @Test fun prepareRepairWithoutAcceptingIt()=runBlocking{
        isolated();check(folder.resolve("indexes/good.json").isFile)
        val next=args.getString("candidate")?:"good";require(next in setOf("good","bad"))
        val reply=Reply(folder);var manager=DistributionManager(context,UpdateTransport(context,reply.client))
        check(!original.exists()){ "Önce önceki QA durumunu geri yükleyin" }
        original.writeText(manager.store.snapshot().toString())
        replace(manager,JSONObject().put("schemaVersion",1).put("repositories",JSONObject()).put("packages",JSONObject()))
        val probe=manager.probe(host+UpdateProtocol.INDEX);manager.trust(probe)
        val repo=manager.repositories().single();val publisher=repo.getString("fingerprint");val modules=JSONObject()
        for(entry in probe.index.packages){
            val raw=folder.resolve(entry.manifest).readBytes();assertEquals(entry.hash,UpdateProtocol.sha(raw))
            val module=UpdateProtocol.module(raw);val signature=folder.resolve(entry.manifest.replace(".json",".sig")).readText().trim()
            UpdateProtocol.verify(raw,signature,probe.index.publicKey)
            val file=File(manager.store.directory,"objects/${module.hash}.jar");file.parentFile!!.mkdirs()
            if(!file.exists())file.outputStream().use{output->assertTrue(file.setReadOnly());output.write(folder.resolve(module.artifact).readBytes())}
            assertEquals(module.hash,UpdateProtocol.sha(file.readBytes()))
            modules.put("$publisher/${module.id}",JSONObject().put("repo",repo.getString("key")).put("manifest",raw.toString(Charsets.UTF_8)).put("signature",signature).put("artifact",module.hash).put("enabled",module.id=="p998"))
        }
        manager.store.commit{it.put("packages",modules)}
        val identity="$publisher/p998";val healthy="$publisher/p999"
        // Prove the old package really executes, rather than treating a ZIP as executable evidence.
        val client=PluginWorkerClient(context,manager)
        try{assertEquals("3.0.0",client.probe(identity,payload("repair-fixture")).getString("version"))}finally{client.stop()}
        preserveSeed()
        val old=modules.getJSONObject(identity)
        val migration=args.getString("issue")=="manifest"
        if(migration){
            require(next=="good")
            manager.store.commit{it.getJSONObject("packages").getJSONObject(identity).put("manifest",JSONObject(old.getString("manifest")).put("sdkMin",999).put("sdkMax",1000).toString())}
            // Same compatibility quarantine path used by the normal application entry.
            ModuleRuntime.prepare(context)
            manager=DistributionManager(context,UpdateTransport(context,reply.client))
            assertTrue(manager.store.snapshot().getJSONObject("quarantinedPackages").has(identity))
        }else assertTrue(File(manager.store.directory,"objects/${old.getString("artifact")}.jar").delete())
        reply.index=next;reply.artifacts=0
        manager.autoRepairPass{true}
        val state=manager.store.snapshot()
        assertEquals(manager.autoRepairError?.stackTraceToString(),"prepared",state.getJSONObject(PluginAutoRepair.FIELD).getString("phase"))
        assertEquals(1,reply.artifacts)
        if(migration)assertFalse(state.getJSONObject("packages").has(identity))
        else assertEquals("3.0.0",UpdateProtocol.module(state.getJSONObject("packages").getJSONObject(identity).getString("manifest").toByteArray()).version)
        assertEquals(modules.getJSONObject(healthy).toString(),state.getJSONObject("pending").getJSONObject(healthy).toString())
        assertFalse(state.getJSONObject("pending").getJSONObject(healthy).getBoolean("enabled"))
        assertTrue(PluginAutoRepair.quietNotices(state));preserved()
        memo.writeText(JSONObject().put("candidate",next).put("identity",identity).put("healthy",healthy).put("healthyRecord",modules.getJSONObject(healthy)).put("migration",migration).toString())
    }
    @Test fun naturalReopenVerifiesCodeAndPreservesRecords()=runBlocking{
        isolated();val saved=JSONObject(memo.readText());val candidate=saved.getString("candidate")
        val manager=DistributionManager.get(context)
        assertEquals("prepared",manager.store.snapshot().getJSONObject(PluginAutoRepair.FIELD).getString("phase"))
        val monitor=ins.addMonitor(TvActivity::class.java.name,null,false)
        // Only the catalogue is empty test data. Launcher, package activation and worker are production paths.
        TvActivity.dataFactoryForTests={UpdateTestData.empty()}
        var activity:android.app.Activity?=null
        try{
            // TvServices deliberately skips package loading for fake catalogue data.
            // Exercise the same real startup path before rendering that isolated catalogue.
            ModuleRuntime.prepare(context)
            context.startActivity(Intent(context,TvActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            activity=ins.waitForMonitorWithTimeout(monitor,15000)
            checkNotNull(activity){"Natural launcher did not open the TV screen"}
            withTimeout(20000){while(manager.store.snapshot().optBoolean("bootPending")||manager.store.snapshot().optJSONObject(PluginAutoRepair.FIELD)?.optString("phase") in setOf("prepared","verifying"))delay(50)}
            val state=manager.store.snapshot();val record=state.getJSONObject("packages").getJSONObject(saved.getString("identity"))
            assertEquals(saved.getJSONObject("healthyRecord").toString(),state.getJSONObject("packages").getJSONObject(saved.getString("healthy")).toString())
            if(candidate=="good"){
                assertFalse(state.has(PluginAutoRepair.FIELD));assertFalse(state.optBoolean("needsBoot"))
                if(saved.optBoolean("migration")){assertFalse(state.has("quarantinedPackages"));assertFalse(state.has("pluginRepair"))}
                assertEquals("3.0.1",UpdateProtocol.module(record.getString("manifest").toByteArray()).version)
                val remote=checkNotNull(PluginGateway.remote)
                val output=remote("repair-fixture","site","search",payload("repair-fixture").put("query","fixture"))
                assertEquals("3.0.1",output.getString("version"));assertEquals(1,output.getJSONArray("cards").length())
            }else{
                assertEquals("failed",state.getJSONObject(PluginAutoRepair.FIELD).getString("phase"))
                assertEquals("BOOT",state.getJSONObject(PluginAutoRepair.FIELD).getString("problem"))
                assertTrue(state.getBoolean("recovered"))
                assertEquals("3.0.0",UpdateProtocol.module(record.getString("manifest").toByteArray()).version)
                assertNotNull(PluginAutoRepair.failureMessage(state))
                val reply=Reply(folder).apply{index="bad"};val repeat=DistributionManager(context,UpdateTransport(context,reply.client))
                repeat.autoRepairPass{true};assertEquals("Failed generation must not download repeatedly",0,reply.artifacts)
            }
            preserved()
            File(context.getExternalFilesDir(null),"repair-boot-$candidate-result.json").writeText(JSONObject().put("candidate",candidate).put("workerExecuted",true).put("naturalEntry",true).put("preserved",true).put("api",android.os.Build.VERSION.SDK_INT).toString())
        }finally{
            ins.removeMonitor(monitor)
            activity?.let{ins.runOnMainSync{it.finishAffinity()}}
            // Only named fixture state is removed; ordinary user/QA databases are untouched.
            restore()
        }
    }
}
