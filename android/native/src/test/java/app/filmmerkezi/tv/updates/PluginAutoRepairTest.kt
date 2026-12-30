package app.filmmerkezi.tv.updates

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginAutoRepairTest {
    private val publisher="a".repeat(64)
    private fun manifest(id:String,type:String="site",dependency:String?=null)=JSONObject()
        .put("schemaVersion",1).put("platform","android").put("runtime",UpdateProtocol.RUNTIME)
        .put("sdkMin",1).put("sdkMax",2).put("id",id).put("version","3.0.0").put("type",type)
        .put("name",id).put("minAppVersionCode",38).put("minSdk",23)
        .put("entryClass","app.filmmerkezi.addon.FixtureEntry")
        .put("origins",JSONArray().put("https://fixture.example"))
        .put("artifact",JSONObject().put("path","packages/$id/3.0.0/plugin.jar").put("sha256","0".repeat(64)).put("size",1))
        .apply {
            if(type=="site")put("site",JSONObject().put("id",id).put("name",id).put("base","https://fixture.example"))
            if(dependency!=null)put("dependencies",JSONArray().put(JSONObject().put("publisher",publisher)
                .put("id",dependency).put("minVersion","3.0.0").put("maxVersion","4.0.0")))
        }
    private fun record(id:String,dependency:String?=null,type:String="site")=JSONObject()
        .put("repo","repo").put("enabled",false).put("manifest",manifest(id,type,dependency).toString())
    private fun state()=JSONObject().put("repositories",JSONObject().put("repo",JSONObject().put("enabled",true)))
        .put("packages",JSONObject().put("$publisher/p002",record("p002")).put("$publisher/p005",record("p005")))

    @Test fun healthyFilesAndSiteErrorsNeverTriggerRepair() {
        val s=state().put("runtimeError","HTTP 403: source unavailable")
        assertFalse(PluginAutoRepair.scan(s){_,_->true}.needed)
    }
    @Test fun onlyDamagedProviderIsSelectedAndDisabledStateSurvives() {
        val s=state()
        val scan=PluginAutoRepair.scan(s){key,_->key!="$publisher/p002"}
        assertEquals(setOf("$publisher/p002"),scan.broken)
        assertEquals(1,scan.selection.length())
        assertEquals("p002",scan.selection.getJSONObject(0).getString("id"))
        assertFalse(scan.selection.getJSONObject(0).getBoolean("enabled"))
    }
    @Test fun missingQuarantinedSelectionIsRecoveredWithoutReinstallingHealthySites() {
        val s=state()
        val selection=PluginRepairState.selection(s)
        s.getJSONObject("packages").remove("$publisher/p002")
        s.put("pluginRepair",JSONObject().put("selection",selection))
        val result=PluginAutoRepair.scan(s){_,_->true}
        assertEquals(1,result.selection.length())
        assertEquals("p002",result.selection.getJSONObject(0).getString("id"))
    }
    @Test fun damagedSharedResolverSelectsItsUsersButNotUnrelatedProviders() {
        val s=state()
        s.getJSONObject("packages").put("$publisher/p002",record("p002","r002"))
            .put("$publisher/r002",record("r002",type="resolver"))
        val scan=PluginAutoRepair.scan(s){key,_->key!="$publisher/r002"}
        assertEquals(setOf("$publisher/r002","$publisher/p002"),scan.broken)
        assertEquals(1,scan.selection.length())
        assertEquals("p002",scan.selection.getJSONObject(0).getString("id"))
    }
    @Test fun disabledRepositoriesAreNotUsedForAutomaticRepair() {
        val s=state();s.getJSONObject("repositories").getJSONObject("repo").put("enabled",false)
        assertFalse(PluginAutoRepair.scan(s){_,_->false}.needed)
    }
    @Test fun retriesArePersistentBoundedAndNewSignedRevisionUnlocksNewCandidate() {
        var journal=JSONObject().put("token","same").put("attempts",0)
        assertTrue(PluginAutoRepair.eligible(journal,"same",0))
        journal=PluginAutoRepair.failed(journal,UpdateProblem.NETWORK,0)
        assertFalse(PluginAutoRepair.eligible(JSONObject(journal.toString()),"same",59999))
        assertTrue(PluginAutoRepair.eligible(journal,"same",60000))
        journal=PluginAutoRepair.failed(journal,UpdateProblem.NETWORK,60000)
        journal=PluginAutoRepair.failed(journal,UpdateProblem.NETWORK,360000)
        assertFalse(PluginAutoRepair.eligible(journal,"same",Long.MAX_VALUE))
        assertTrue(PluginAutoRepair.eligible(journal,"new-signed-revision",Long.MAX_VALUE))
    }
    @Test fun integrityFailureDoesNotCreateDownloadLoop() {
        val failed=PluginAutoRepair.failed(JSONObject().put("token","bad"),UpdateProblem.INTEGRITY,0)
        assertEquals("failed",failed.getString("phase"))
        assertFalse(PluginAutoRepair.eligible(failed,"bad",Long.MAX_VALUE))
    }
    @Test fun planningSuppressesOffersAndFailedRepairExposesRecovery() {
        for(phase in listOf("planning","downloading","prepared","verifying")){
            val s=state().put(PluginAutoRepair.FIELD,JSONObject().put("phase",phase))
            assertTrue(PluginAutoRepair.quietNotices(s));assertNull(PluginAutoRepair.failureMessage(s))
        }
        val s=state().put(PluginAutoRepair.FIELD,JSONObject().put("phase","failed"))
        assertFalse(PluginAutoRepair.quietNotices(s));assertNotNull(PluginAutoRepair.failureMessage(s))
    }
    @Test fun automaticPreparationSuppressesRestartPromptOnlyUntilAccepted() {
        val s=state().put(PluginAutoRepair.FIELD,JSONObject().put("phase","prepared"))
        assertTrue(PluginAutoRepair.quietRestart(s))
        s.remove(PluginAutoRepair.FIELD)
        assertFalse(PluginAutoRepair.quietRestart(s))
    }
}
