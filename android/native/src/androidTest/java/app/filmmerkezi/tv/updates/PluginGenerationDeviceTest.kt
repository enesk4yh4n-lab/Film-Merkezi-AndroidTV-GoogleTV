package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.Sites
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PluginGenerationDeviceTest {
    @Test fun playingGenerationSurvivesUpdateTrimCleanupAndWorkerRestart()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".qa"))
        val old=File(context.getExternalFilesDir(null),"generation-qa-v1")
        val next=File(context.getExternalFilesDir(null),"generation-qa-v2")
        val manager=DistributionManager.get(context)
        PilotWorkerTest().withSet(folder=old) { client->
            val payload=JSONObject().put("site",JSONObject().put("id","generation-p002").put("name","P002 QA").put("base","https://example.com"))
            val source=client.call("generation-p002","resolver","resolve",payload)
            val nav=source.getJSONObject("navigation");val token=nav.getJSONObject("pluginGeneration").getString("token")
            val id=nav.getJSONObject("pluginSession").getString("id")
            client.generationControl(token,true)
            try {
                val initial=client.callGeneration(token,"fixture.status",id)
                assertEquals("3.0.0",initial.getString("version"));assertFalse(initial.getBoolean("restored"))
                for(site in listOf("generation-p003","generation-p005"))client.call(site,"site","describe",JSONObject().put("site",JSONObject().put("id",site).put("name",site).put("base","https://example.com")))
                client.trim()
                assertFalse(client.callGeneration(token,"fixture.status",id).getBoolean("restored"))
                val state=manager.store.snapshot();val repoKey=state.getJSONObject("repositories").keys().asSequence().single()
                val repo=state.getJSONObject("repositories").getJSONObject(repoKey)
                val raw=File(next,UpdateProtocol.INDEX).readBytes();val index=UpdateProtocol.index(raw)
                val signature=File(next,"filmmerkezi-android-repository.sig").readText().trim()
                UpdateProtocol.verify(raw,signature,repo.getString("publicKey"))
                assertEquals(2,index.revision)
                repo.put("index",raw.toString(Charsets.UTF_8)).put("signature",signature).put("revision",index.revision).put("indexHash",UpdateProtocol.sha(raw))
                manager.store.commit{it.getJSONObject("repositories").put(repoKey,repo)}
                val plan=index.packages.map { entry->
                    val bytes=File(next,entry.manifest).readBytes();assertEquals(entry.hash,UpdateProtocol.sha(bytes))
                    val sig=File(next,entry.manifest.replace(".json",".sig")).readText().trim()
                    UpdateProtocol.verify(bytes,sig,index.publicKey)
                    PackageInstaller.Candidate(repo,UpdateProtocol.module(bytes),bytes,sig)
                }
                val installer=PackageInstaller(manager);installer.beginJob(plan)
                for(candidate in plan) {
                    val target=File(manager.store.directory,"objects/${candidate.manifest.hash}.jar")
                    if(!target.exists())target.outputStream().use{out->assertTrue(target.setReadOnly());out.write(File(next,candidate.manifest.artifact).readBytes())}
                }
                installer.downloadJob{};installer.stageReady(requireAll=true);installer.activate()
                manager.store.commit{it.remove("needsBoot");it.put("bootPending",true)}
                ModuleRuntime.register(manager.store.snapshot());client.verifyBoot()
                assertEquals("3.0.1",client.call("generation-p002","site","describe",payload).getString("version"))
                assertEquals("3.0.0",client.callGeneration(token,"fixture.status",id).getString("version"))
                val pinned=PluginGenerationStore(manager.store.directory).load(token,android.os.Process.myPid())
                val oldHash=pinned.state.getJSONObject("packages").getJSONObject(pinned.owner).getString("artifact")
                manager.store.commit{it.remove("previous")};installer.collectGarbage()
                assertFalse(File(manager.store.directory,"objects/$oldHash.jar").exists())
                assertTrue(File(pinned.objects,"$oldHash.jar").isFile)
                assertEquals("3.0.0",client.callGeneration(token,"fixture.renew",id).getString("version"))
                client.stop()
                val restored=client.callGeneration(token,"fixture.status",id)
                assertEquals("3.0.0",restored.getString("version"));assertTrue(restored.getBoolean("restored"))
                assertEquals("3.0.1",client.call("generation-p002","site","describe",payload).getString("version"))
                assertTrue(client.callGeneration(token,"fixture.close",id).getBoolean("closed"))
                File(context.getExternalFilesDir(null),"generation-device-result.json").writeText(JSONObject()
                    .put("api",android.os.Build.VERSION.SDK_INT).put("oldSessionVersion","3.0.0").put("newCatalogVersion","3.0.1")
                    .put("trimPreservedState",true).put("originalArtifactRemoved",true).put("workerRestartUsedPinnedCode",true)
                    .put("installerJob",true).toString(2))
            } finally {client.generationControl(token,false)}
            assertFalse(File(manager.store.directory,"generations/$token").exists())
        }
    }
}
