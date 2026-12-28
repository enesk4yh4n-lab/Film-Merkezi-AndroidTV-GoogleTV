package app.filmmerkezi.tv.updates

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Opt-in updater test against the user's existing emulator installation. No site or stream requests. */
class ExistingInstallationUpgradeTest {
    private fun userHashes(context:Context):Map<String,String> {
        val files=context.getDatabasePath("film-library.db").parentFile?.listFiles().orEmpty().filter{it.isFile}+
            DataTransferStore.PREFERENCES.map{File(context.applicationInfo.dataDir,"shared_prefs/$it.xml")}+
            File(context.filesDir,"user-iptv.json")
        return files.associate { file -> file.path to if(file.isFile)UpdateProtocol.sha(file.readBytes())else "absent" }
    }

    @Test fun updateExistingPluginsPreservesUserStorage()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("existingInstallation")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val manager=DistributionManager.get(context)
        val installer=PackageInstaller(manager)
        val before=userHashes(context)
        val installedBefore=manager.store.snapshot().getJSONObject("packages").length()
        assertTrue("This test requires an existing plugin installation",installedBefore>0)
        for(repo in manager.repositories().filter{it.optBoolean("enabled",true)})manager.refresh(repo.getString("key"))
        val updates=manager.catalog().updates
        assertTrue("No compatible update or recovery candidates",updates.isNotEmpty())
        val plan=installer.planBatch(updates.map{it.repository to it.entry.id},"Conflicting installed plugin dependencies")
        installer.beginJob(plan)
        installer.downloadJob{}
        val job=installer.jobSummary()
        assertTrue("Some packages could not be downloaded or verified: "+job.items.filter{it.status!="ready"},job.complete)
        installer.stageReady(true)
        installer.activate()
        assertEquals("User storage changed during plugin update",before,userHashes(context))
        val proof=JSONObject().put("installedBefore",installedBefore).put("plannedProviders",updates.size)
            .put("installedAfter",manager.store.snapshot().getJSONObject("packages").length())
            .put("userStoragePreserved",true).put("awaitingRestart",true)
        File(context.getExternalFilesDir(null),"existing-plugin-upgrade.json").writeText(proof.toString(2))
    }

    @Test fun resetExistingPluginsPreservesUserStorage()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("existingReset")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val manager=DistributionManager.get(context)
        val before=userHashes(context)
        val repositories=manager.repositories().associate{it.getString("key") to it.optBoolean("enabled",true)}
        assertTrue(manager.store.snapshot().getJSONObject("packages").length()>0)
        manager.startPluginRepair(true){true}
        withTimeout(120000){while(manager.pluginInstall.value.busy)delay(50)}
        assertNull(manager.lastIssue,manager.pluginInstall.value.failure)
        val installer=PackageInstaller(manager)
        assertTrue("Some plugin files could not be restored",installer.jobSummary().complete)
        val planned=installer.jobSummary().total
        installer.stageReady(true)
        installer.activate()
        assertEquals("User storage changed during plugin reset",before,userHashes(context))
        assertEquals(repositories,manager.repositories().associate{it.getString("key") to it.optBoolean("enabled",true)})
        val proof=JSONObject().put("plannedProviders",planned).put("userStoragePreserved",true)
            .put("repositorySelectionPreserved",true).put("awaitingRestart",true)
        File(context.getExternalFilesDir(null),"existing-plugin-reset.json").writeText(proof.toString(2))
    }
}
