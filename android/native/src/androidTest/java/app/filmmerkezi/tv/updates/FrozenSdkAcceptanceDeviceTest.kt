package app.filmmerkezi.tv.updates

import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.NativeMainActivity
import app.filmmerkezi.tv.core.Contracts
import app.filmmerkezi.tv.core.PluginWire
import app.filmmerkezi.tv.core.Sites
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** No provider class, site name or component method is compiled into this harness. */
class FrozenSdkAcceptanceDeviceTest {
    @Test fun browserPreparationForDiagnostics()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".qa"))
        val folder=File(context.getExternalFilesDir(null),"frozen-acceptance")
        PilotWorkerTest().withSet(folder=folder){client->
            val module=PluginInventory.modules(DistributionManager.get(context).store.packageSnapshot()).values.single{it.module.type=="site"}.module
            val site=Sites.get(checkNotNull(module.site).getString("id"))
            fun input()=JSONObject().put("site",PluginWire.site(site))
            val page=PluginWire.page(client.call(site.id,"site","browse",input().put("kind","MOVIE")))
            val detail=PluginWire.detail(client.call(site.id,"site","detail",input().put("card",Contracts.card(page.cards.single()))))
            client.call(site.id,"resolver","resolve",input().put("option",Contracts.option(detail.options.single())))
        }
    }
    @Test fun inspectExistingQaPackageSet() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".qa"))
        val manager=DistributionManager.get(context)
        val state=manager.store.snapshot()
        val records=state.getJSONObject("packages")
        val summary=org.json.JSONArray()
        val invalid=mutableListOf<String>()
        for(key in records.keys()) {
            val record=records.getJSONObject(key)
            val raw=record.getString("manifest").toByteArray(Charsets.UTF_8)
            val declared=JSONObject(raw.toString(Charsets.UTF_8))
            val result=JSONObject().put("key",key)
            for(field in listOf("id","type","schemaVersion","runtime"))result.put(field,declared.opt(field))
            val failure=runCatching{UpdateProtocol.module(raw)}.exceptionOrNull()
            if(failure!=null)invalid.add(key)
            result.put("error",failure?.toString()?:JSONObject.NULL)
            summary.put(result)
        }
        File(context.getExternalFilesDir(null),"qa-installed-modules-api${android.os.Build.VERSION.SDK_INT}.json").writeText(summary.toString(2))
        if(InstrumentationRegistry.getArguments().getString("repairQaState")=="true"&&invalid.isNotEmpty())runBlocking {
            // Explicit QA-only repair. Preserve the entire pre-test state privately;
            // never modify the user's production package, databases or AVD snapshot.
            val backup=File(manager.store.directory,"qa-invalid-state-${System.currentTimeMillis()}.json")
            backup.writeText(state.toString());check(backup.setReadOnly())
            manager.store.commit{next->invalid.forEach{next.getJSONObject("packages").remove(it)}}
        }
    }
    @Test fun pluginBuiltAfterHostFreezeInstallsAndPlaysOnTheSameBinary()=runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation();val context=ins.targetContext
        check(context.packageName.endsWith(".qa"))
        val external=checkNotNull(context.getExternalFilesDir(null))
        val freeze=JSONObject(File(external,"frozen-host.json").readText())
        val host=File(context.applicationInfo.sourceDir)
        assertEquals(freeze.getString("sha256"),UpdateProtocol.sha(host.readBytes()))
        val folder=File(external,"frozen-acceptance")
        val proof=JSONObject(File(folder,"build-proof.json").readText())
        assertEquals(freeze.getString("sha256"),proof.getString("hostSha256"))
        assertTrue(proof.getLong("sourceCreatedAt")>freeze.getLong("frozenAt"))
        assertTrue(proof.getBoolean("compiledWithoutNativeClasses"))
        val report=JSONObject().put("hostSha256",freeze.getString("sha256")).put("api",android.os.Build.VERSION.SDK_INT)
            .put("abi",android.os.Build.SUPPORTED_ABIS[0]).put("sourceCreatedAfterFreeze",true)
        PilotWorkerTest().withSet(folder=folder) { client->
            val manager=DistributionManager.get(context)
            val staged=manager.store.snapshot()
            val installed=PluginInventory.modules(staged.getJSONObject("packages"))
            val provider=installed.values.single{it.module.type=="site"}
            val module=provider.module
            assertTrue(installed.values.any{it.module.type=="resolver"})
            val repo=staged.getJSONObject("repositories").getJSONObject(provider.repo)
            val plan=installed.values.map { entry->
                val record=staged.getJSONObject("packages").getJSONObject(entry.key)
                PackageInstaller.Candidate(repo,entry.module,record.getString("manifest").toByteArray(Charsets.UTF_8),record.getString("signature"))
            }
            // A real empty -> download verification -> stage -> activation -> startup path.
            manager.store.commit{it.put("packages",JSONObject());it.remove("pending");it.remove("previous")}
            ModuleRuntime.register(manager.store.snapshot())
            val installer=PackageInstaller(manager);installer.beginJob(plan)
            for(entry in plan) {
                val file=File(manager.store.directory,"objects/${entry.manifest.hash}.jar")
                if(!file.exists())file.outputStream().use{output->assertTrue(file.setReadOnly());output.write(File(folder,entry.manifest.artifact).readBytes())}
            }
            installer.downloadJob{};installer.stageReady(requireAll=true);installer.activate()
            manager.store.commit{it.remove("needsBoot");it.put("bootPending",true)}
            ModuleRuntime.register(manager.store.snapshot());client.verifyBoot()
            val site=Sites.get(checkNotNull(module.site).getString("id"))
            fun payload()=JSONObject().put("site",PluginWire.site(site))
            val page=client.call(site.id,"site","browse",payload().put("kind","MOVIE"))
            val cards=PluginWire.page(page).cards
            assertEquals(1,cards.size);assertTrue(page.getBoolean("networkFetched"))
            val detail=PluginWire.detail(client.call(site.id,"site","detail",payload().put("card",Contracts.card(cards.single()))))
            assertEquals(cards.single().ref,detail.card.ref);assertEquals(1,detail.options.size)
            val raw=client.call(site.id,"resolver","resolve",payload().put("option",Contracts.option(detail.options.single())))
            val source=Contracts.source(PluginWire.source(raw))
            assertEquals(detail.options.single().id,source.getString("id"))
            val token=source.getJSONObject("navigation").getJSONObject("pluginGeneration").getString("token")
            val virtualHost=source.getString("url").toHttpUrl().host
            val loopback=OkHttpClient()
            val local=OkHttpClient.Builder().addInterceptor{chain->
                val request=chain.request()
                if(request.url.host!=virtualHost&&(request.url.host!="10.0.2.2"||request.url.port!=8769))
                    throw java.io.IOException("Frozen fixture rejected target")
                // Test-only media transport, not a policy/TLS acceptance claim. Keep the
                // virtual origin in the response so relative HLS requests retain its scope.
                loopback.newCall(request.newBuilder().url(request.url.newBuilder().scheme("http").host("10.0.2.2").port(8769).build()).build()).execute()
                    .newBuilder().request(request).build()
            }.build()
            val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
            val sessions=PluginPlaybackSession(scope,claim={client.generationControl(it,true)},release={client.generationControl(it,false)},
                pinnedRequest={generation,op,id->client.callGeneration(generation,op,id)})
            val activity=ins.startActivitySync(Intent(context,NativeMainActivity::class.java).putExtra("live",true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
            fun snapshot():JSONObject {var value=JSONObject();ins.runOnMainSync{value=activity.playbackSnapshotForTest()};return value}
            try {
                ins.runOnMainSync{sessions.activate(source);activity.startSourcesWithClientForTest(listOf(source),local)}
                var first:JSONObject?=null;val deadline=SystemClock.elapsedRealtime()+35000
                while(SystemClock.elapsedRealtime()<deadline) {
                    delay(200);val state=snapshot()
                    assertTrue(state.toString(),state.isNull("error"))
                    if(first==null&&state.optBoolean("firstFrame"))first=state
                    if(state.optBoolean("firstFrame")&&state.optBoolean("isPlaying")&&state.optLong("positionMs")>=15000)break
                }
                val last=snapshot();assertNotNull(last.toString(),first)
                assertTrue(last.toString(),last.optLong("positionMs")>=15000)
                assertEquals(first!!.getInt("engineIdentity"),last.getInt("engineIdentity"))
                assertEquals(1,last.getInt("engineInstancesUsed"));assertEquals(0,last.getInt("sourceSwitches"));assertEquals(0,last.getInt("sourceRestarts"))
                report.put("installed",true).put("catalog",page).put("detailVerified",true).put("componentResolved",true)
                    .put("first",first).put("last",last).put("localMediaFixture",true).put("realWorkerHttp",true)
                ins.runOnMainSync{activity.stopSourcesForTest();sessions.activate(null)}
                withTimeout(10000){while(File(manager.store.directory,"generations/$token").exists())delay(100)}
                report.put("leaseReleased",true)
            } finally {
                ins.runOnMainSync{sessions.activate(null);activity.stopSourcesForTest();activity.finish()}
                scope.cancel()
            }
        }
        assertEquals(freeze.getString("sha256"),UpdateProtocol.sha(host.readBytes()))
        File(external,"frozen-acceptance-api${android.os.Build.VERSION.SDK_INT}.json").writeText(report.put("hostUnchanged",true).toString(2))
    }
}
