package app.filmmerkezi.tv.updates

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import org.junit.Assert.*
import org.junit.Test

class PluginAutoRepairDeviceTest {
    @Test fun healthyInstallationDoesNotDownloadOrCreateJournal()=runBlocking {
        val f=PluginRepairDeviceTest.Fixture()
        try {
            val manager=f.manager();f.installOld(manager)
            manager.autoRepairPass{true}
            assertEquals(0,f.artifactDownloads)
            assertFalse(manager.store.snapshot().has(PluginAutoRepair.FIELD))
            f.assertPreserved()
        } finally{f.close()}
    }
    @Test fun damagedSubsetIsPreparedSilentlyWithoutResettingHealthyPackages()=runBlocking {
        val f=PluginRepairDeviceTest.Fixture()
        try {
            val manager=f.manager();f.installOld(manager);val healthy=f.addHealthy(manager)
            val before=manager.store.snapshot().getJSONObject("packages").toString()
            f.corruptOld(manager)
            manager.autoRepairPass{true}
            val snapshot=manager.store.snapshot()
            assertEquals(before,snapshot.getJSONObject("packages").toString())
            assertEquals(manager.autoRepairError?.stackTraceToString()?:manager.lastIssue,1,f.artifactDownloads)
            assertEquals("prepared",snapshot.getJSONObject(PluginAutoRepair.FIELD).getString("phase"))
            assertTrue(PluginAutoRepair.quietRestart(snapshot))
            val pending=snapshot.getJSONObject("pending")
            assertEquals(snapshot.getJSONObject("packages").getJSONObject(healthy).toString(),pending.getJSONObject(healthy).toString())
            assertFalse(pending.getJSONObject(f.identity).getBoolean("enabled"))
            assertEquals("2.0.0",org.json.JSONObject(pending.getJSONObject(f.identity).getString("manifest")).getString("version"))
            // Download/preparation must not report acceptance before an actual boot acceptance.
            assertTrue(snapshot.has(PluginAutoRepair.FIELD))
            f.assertPreserved()
            val installer=PackageInstaller(manager)
            installer.activate()
            assertEquals("verifying",manager.store.snapshot().getJSONObject(PluginAutoRepair.FIELD).getString("phase"))
            installer.accept()
            assertFalse(manager.store.snapshot().has(PluginAutoRepair.FIELD))
        } finally{f.close()}
    }
    @Test fun damagedLocalManifestCanBeRestoredFromSameSignedVersion()=runBlocking {
        val f=PluginRepairDeviceTest.Fixture()
        try {
            val manager=f.manager();f.installOld(manager);f.corruptCurrentMetadata(manager)
            manager.autoRepairPass{true}
            assertEquals(manager.autoRepairError?.stackTraceToString(),"prepared",manager.store.snapshot().getJSONObject(PluginAutoRepair.FIELD).getString("phase"))
            assertEquals(0,f.artifactDownloads)
            val entry=manager.store.snapshot().getJSONObject("pending").getJSONObject(f.identity)
            assertEquals("Repair fixture",org.json.JSONObject(entry.getString("manifest")).getString("name"))
            f.assertPreserved()
        } finally{f.close()}
    }
    @Test fun activePlaybackOrManualJobPreventsAutomaticChanges()=runBlocking {
        val f=PluginRepairDeviceTest.Fixture()
        try {
            val manager=f.manager();f.installOld(manager);f.corruptOld(manager)
            val before=manager.store.snapshot().toString()
            manager.autoRepairPass{false}
            assertEquals(before,manager.store.snapshot().toString())
            assertEquals(0,f.artifactDownloads)
            val plan=PackageInstaller(manager).plan(f.repoKey,"repair-site")
            PackageInstaller(manager).beginJob(plan)
            manager.autoRepairPass{true}
            assertEquals(0,f.artifactDownloads)
            assertFalse(manager.store.snapshot().has(PluginAutoRepair.FIELD))
        } finally{f.close()}
    }
    @Test fun failedDownloadResumesAfterManagerRecreationWithBoundedRetry()=runBlocking {
        val f=PluginRepairDeviceTest.Fixture()
        try {
            val first=f.manager();f.installOld(first);f.corruptOld(first);f.failArtifact=true
            first.autoRepairPass{true}
            val failed=first.store.snapshot().getJSONObject(PluginAutoRepair.FIELD)
            assertEquals("retry",failed.getString("phase"))
            assertEquals(1,failed.getInt("attempts"))
            first.autoRepairPass{true}
            assertEquals(1,f.artifactDownloads)
            first.store.commit{it.getJSONObject(PluginAutoRepair.FIELD).put("nextAttempt",0)}
            f.failArtifact=false
            val second=f.manager();second.autoRepairPass{true}
            assertEquals(2,f.artifactDownloads)
            assertEquals("prepared",second.store.snapshot().getJSONObject(PluginAutoRepair.FIELD).getString("phase"))
            f.assertPreserved()
        } finally{f.close()}
    }
    @Test fun playbackStartingDuringPreparationDefersStaging()=runBlocking {
        val f=PluginRepairDeviceTest.Fixture()
        try {
            val manager=f.manager();f.installOld(manager);f.corruptOld(manager)
            var checks=0
            manager.autoRepairPass{++checks<4}
            assertFalse(manager.store.snapshot().has("pending"))
            f.assertPreserved()
        } finally{f.close()}
    }
    @Test fun noDiskSpaceLeavesCurrentSetAndUserDataUntouched()=runBlocking {
        val f=PluginRepairDeviceTest.Fixture()
        try{
            val manager=f.manager{0};f.installOld(manager);f.corruptOld(manager)
            val before=manager.store.snapshot().getJSONObject("packages").toString()
            manager.autoRepairPass{true}
            val state=manager.store.snapshot()
            assertEquals(before,state.getJSONObject("packages").toString());assertFalse(state.has("pending"))
            val journal=state.getJSONObject(PluginAutoRepair.FIELD)
            assertEquals("failed",journal.getString("phase"));assertEquals("STORAGE",journal.getString("problem"))
            assertEquals(0,f.artifactDownloads)
            manager.autoRepairPass{true};assertEquals(0,f.artifactDownloads)
            f.assertPreserved()
        }finally{f.close()}
    }
    @Test fun newerSignedRevisionCanRetryAfterTheOldCandidateExhaustsItsBudget()=runBlocking {
        val f=PluginRepairDeviceTest.Fixture()
        try{
            val manager=f.manager();f.installOld(manager);f.corruptOld(manager);f.failArtifact=true
            repeat(3){
                manager.autoRepairPass{true}
                manager.store.commit{it.getJSONObject(PluginAutoRepair.FIELD).put("nextAttempt",0)}
            }
            assertEquals("failed",manager.store.snapshot().getJSONObject(PluginAutoRepair.FIELD).getString("phase"))
            assertEquals(3,f.artifactDownloads)
            manager.autoRepairPass{true};assertEquals(3,f.artifactDownloads)
            f.advanceRevision(2);manager.refresh(f.repoKey);f.failArtifact=false
            manager.autoRepairPass{true}
            val journal=manager.store.snapshot().getJSONObject(PluginAutoRepair.FIELD)
            assertEquals("prepared",journal.getString("phase"));assertEquals(0,journal.getInt("attempts"))
            assertEquals(4,f.artifactDownloads);f.assertPreserved()
        }finally{f.close()}
    }
    @Test fun simultaneousAutomaticRequestsPrepareOnlyOneJob()=runBlocking {
        val f=PluginRepairDeviceTest.Fixture()
        try{
            val manager=f.manager();f.installOld(manager);f.corruptOld(manager)
            kotlinx.coroutines.coroutineScope{
                val first=async{manager.autoRepairPass{true}}
                val second=async{manager.autoRepairPass{true}}
                first.await();second.await()
            }
            assertEquals(1,f.artifactDownloads)
            assertEquals("prepared",manager.store.snapshot().getJSONObject(PluginAutoRepair.FIELD).getString("phase"))
            assertFalse(manager.pluginInstall.value.busy);f.assertPreserved()
        }finally{f.close()}
    }
    @Test fun realSharedPlaybackPreparationDefersRepairEvenWhenUiPredicateAllowsIt()=runBlocking {
        val f=PluginRepairDeviceTest.Fixture();val ins=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        var session:app.filmmerkezi.tv.PlaybackSession?=null
        try{
            val manager=f.manager();f.installOld(manager);f.corruptOld(manager)
            ins.runOnMainSync{
                session=app.filmmerkezi.tv.PlaybackSession(f.context,object:app.filmmerkezi.tv.PlaybackSession.Listener{
                    override fun onEngineChanged(player:androidx.media3.exoplayer.ExoPlayer?){}
                    override fun onMessage(resource:Int,label:String){}
                })
                session!!.start(listOf(org.json.JSONObject().put("id","waiting").put("label","Preparing fixture").put("lazyOptionId","waiting")),okhttp3.OkHttpClient(),
                    lookup=app.filmmerkezi.tv.PlaybackSession.SourceLookup{_,_->AutoCloseable{}})
            }
            assertTrue(app.filmmerkezi.tv.PlaybackSession.hasActivePlayback())
            manager.autoRepairPass{true};assertEquals(0,f.artifactDownloads)
            assertFalse(manager.store.snapshot().has(PluginAutoRepair.FIELD))
            ins.runOnMainSync{session!!.close()};session=null
            manager.autoRepairPass{true};assertEquals(1,f.artifactDownloads)
            assertEquals("prepared",manager.store.snapshot().getJSONObject(PluginAutoRepair.FIELD).getString("phase"));f.assertPreserved()
        }finally{session?.let{value->ins.runOnMainSync{value.close()}};f.close()}
    }

    @Test fun offlineCoordinatorDefersWithoutBudgetAndRetriesWhenNetworkReturns()=runBlocking {
        val f=PluginRepairDeviceTest.Fixture()
        val online=java.util.concurrent.atomic.AtomicBoolean(false)
        val checked=kotlinx.coroutines.CompletableDeferred<Unit>()
        try{
            val manager=f.manager();f.installOld(manager);f.corruptOld(manager)
            val context=object:android.content.ContextWrapper(f.context){
                override fun getSystemService(name:String):Any?{
                    if(name==android.content.Context.CONNECTIVITY_SERVICE){checked.complete(Unit);if(!online.get())return null}
                    return super.getSystemService(name)
                }
            }
            val coordinator=PluginAutoRepairCoordinator(manager,context)
            coordinator.foreground{true};kotlinx.coroutines.withTimeout(5000){checked.await()};kotlinx.coroutines.delay(50)
            assertEquals(0,f.artifactDownloads);assertFalse(manager.store.snapshot().has(PluginAutoRepair.FIELD))
            online.set(true);assertTrue("QA emulator needs an active network capability",coordinator.connected())
            kotlinx.coroutines.withTimeout(10000){
                while(manager.store.snapshot().optJSONObject(PluginAutoRepair.FIELD)?.optString("phase")!="prepared"){
                    coordinator.foreground{true};kotlinx.coroutines.delay(30)
                }
            }
            assertEquals(1,f.artifactDownloads);assertEquals(0,manager.store.snapshot().getJSONObject(PluginAutoRepair.FIELD).getInt("attempts"));f.assertPreserved()
        }finally{f.close()}
    }

}
