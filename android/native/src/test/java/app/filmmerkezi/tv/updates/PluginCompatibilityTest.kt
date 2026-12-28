package app.filmmerkezi.tv.updates

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginCompatibilityTest {
    private val publisher="a".repeat(64)
    private fun manifest(id:String)=JSONObject().put("schemaVersion",1).put("platform","android")
        .put("runtime",UpdateProtocol.RUNTIME).put("sdkMin",1).put("sdkMax",2).put("id",id)
        .put("version","3.0.0").put("type","site").put("name",id).put("minAppVersionCode",38)
        .put("minSdk",23).put("entryClass","app.filmmerkezi.addon.FixtureEntry")
        .put("site",JSONObject().put("id",id).put("name",id).put("base","https://fixture.example"))
        .put("origins",JSONArray().put("https://fixture.example"))
        .put("artifact",JSONObject().put("path","packages/$id/3.0.0/plugin.jar")
            .put("sha256","0".repeat(64)).put("size",1))
    private fun record(raw:JSONObject,enabled:Boolean)=JSONObject().put("repo","fixture")
        .put("manifest",raw.toString()).put("signature","unchanged-signature")
        .put("artifact","0".repeat(64)).put("enabled",enabled)
    private fun state(packages:JSONObject)=JSONObject().put("packages",packages)
        .put("repositories",JSONObject().put("fixture",JSONObject().put("enabled",true)))
        .put("knownSites",JSONArray().put(JSONObject().put("id","remembered")))

    @Test fun obsoleteBrowserProfileDoesNotBlockTheRemainingInstalledSet() {
        val old=manifest("p002").put("schemaVersion",3).put("runtime",UpdateProtocol.STANDALONE_RUNTIME)
            .put("sdkMin",3).put("sdkMax",4).put("minNetworkPolicyRevision",1)
        old.remove("origins")
        old.getJSONObject("site").put("embeddedPlayback",JSONObject().put("profile","old-browser-profile"))
        val legacy=record(old,false)
        val valid=record(manifest("valid"),true)
        val snapshot=state(JSONObject().put("$publisher/p002",legacy).put("$publisher/valid",valid))
            .put("runtimeError","browser profile mismatch").put("bootPending",true)
        val original=legacy.toString()
        assertTrue(PluginCompatibility.prepare(snapshot))
        assertEquals(1,snapshot.getJSONObject("packages").length())
        assertEquals(valid.toString(),snapshot.getJSONObject("packages").getJSONObject("$publisher/valid").toString())
        assertEquals(original,snapshot.getJSONObject("quarantinedPackages").getJSONObject("$publisher/p002").toString())
        val selection=PluginRepairState.selection(snapshot)
        assertEquals(2,selection.length())
        assertFalse(snapshot.getJSONObject("pluginRepair").getJSONObject("enabled").getBoolean("$publisher/p002"))
        assertFalse(snapshot.has("runtimeError"))
        assertFalse(snapshot.has("bootPending"))
        assertEquals("remembered",snapshot.getJSONArray("knownSites").getJSONObject(0).getString("id"))
        assertFalse(PluginCompatibility.prepare(JSONObject(snapshot.toString())))
    }

    @Test fun supportedRecordsAreLeftUnmodified() {
        val snapshot=state(JSONObject().put("$publisher/valid",record(manifest("valid"),true)))
        val before=snapshot.toString()
        assertFalse(PluginCompatibility.prepare(snapshot))
        assertEquals(before,snapshot.toString())
    }

    @Test fun incompleteRepairDoesNotForgetUnrestoredSelection() {
        val snapshot=state(JSONObject().put("$publisher/valid",record(manifest("valid"),true)))
        val selection=JSONArray().put(JSONObject().put("repo","fixture").put("publisher",publisher)
            .put("id","missing").put("site","missing"))
        snapshot.put("pluginRepair",JSONObject().put("selection",selection))
        assertFalse(PluginRepairState.completed(snapshot))
        snapshot.getJSONObject("packages").put("$publisher/missing",record(manifest("missing"),true))
        assertTrue(PluginRepairState.completed(snapshot))
    }

    @Test fun damagedManifestRetainsTheStablePackageIdentityForRepair() {
        val broken=JSONObject().put("repo","fixture").put("manifest","{broken")
            .put("signature","unchanged").put("artifact","0".repeat(64)).put("enabled",false)
        val snapshot=state(JSONObject().put("$publisher/p002",broken))
        assertTrue(PluginCompatibility.prepare(snapshot))
        val desired=PluginRepairState.selection(snapshot).getJSONObject(0)
        assertEquals("p002",desired.getString("id"))
        assertFalse(desired.getBoolean("enabled"))
        assertEquals(broken.toString(),snapshot.getJSONObject("quarantinedPackages").getJSONObject("$publisher/p002").toString())
    }

    @Test fun preparedOldFormatIsNotMistakenForTheNewReadyPackage() {
        val module=UpdateProtocol.module(manifest("p002").toString().toByteArray())
        val installed=InstalledModule("$publisher/p002","fixture",module,true)
        val entry=UpdateProtocol.Entry("p002","3.0.0","site","P002","packages/p002/3.0.0/manifest.json","0".repeat(64),60)
        val row=CatalogPlugin(installed.key,"fixture","Fixture",entry,true,installed,installed,60,
            formatUpgrade=true,repositorySchema=3)
        assertFalse(row.ready)
        assertTrue(row.update)
        val next=installed.copy(module=module.copy(unified=true,standalone=true))
        assertTrue(row.copy(prepared=next).ready)
    }

    @Test fun quarantinedInstallationIsOfferedAsAnUpdate() {
        val entry=UpdateProtocol.Entry("p002","3.0.0","site","P002","packages/p002/3.0.0/manifest.json","0".repeat(64),60)
        val row=CatalogPlugin("$publisher/p002","fixture","Fixture",entry,true,null,null,60,
            recovering=true,repositorySchema=3)
        assertTrue(row.update)
        assertFalse(row.fresh)
    }
}
