package app.filmmerkezi.tv.updates

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginRepairStateTest {
    private fun record(id:String,enabled:Boolean=true,type:String="site")=JSONObject()
        .put("repo","publisher/repo").put("enabled",enabled)
        .put("manifest",JSONObject().put("id",id).put("type",type)
            .put("site",JSONObject().put("id",id)).toString())
    private fun state()=JSONObject().put("repositories",JSONObject().put("publisher/repo",JSONObject().put("enabled",true)))
        .put("packages",JSONObject().put("publisher/p002",record("p002",false))
            .put("publisher/r002",record("r002",type="resolver")))
        .put("knownSites",JSONArray().put(JSONObject().put("id","p002")))
        .put("appFeed","verified-feed").put("appHighestCode",60)

    @Test fun resetPreservesRepositoriesKnownIdentitiesAndUnrelatedState() {
        val state=state().put("pending",JSONObject().put("publisher/p002",record("p002",false)))
            .put("previous",JSONObject()).put("bootPending",true).put("needsBoot",true)
            .put("runtimeError","old failure").put("unrelatedSetting","preserve")
        val repositories=state.getJSONObject("repositories").toString()
        val known=state.getJSONArray("knownSites").toString()
        val selection=PluginRepairState.selection(state)
        assertEquals(1,selection.length())
        PluginRepairState.reset(state,selection,JSONObject().put("publisher/p002",false))
        assertEquals(0,state.getJSONObject("packages").length())
        assertEquals(repositories,state.getJSONObject("repositories").toString())
        assertEquals(known,state.getJSONArray("knownSites").toString())
        assertEquals("verified-feed",state.getString("appFeed"))
        assertEquals(60,state.getInt("appHighestCode"))
        assertEquals("preserve",state.getString("unrelatedSetting"))
        for(key in listOf("pending","previous","bootPending","needsBoot","runtimeError"))assertFalse(state.has(key))
    }

    @Test fun interruptedRepairRetainsSelectionAndDisabledPreference() {
        val state=state()
        val selection=PluginRepairState.selection(state)
        PluginRepairState.reset(state,selection,JSONObject().put("publisher/p002",false))
        selection.getJSONObject(0).put("enabled",true)
        val reopened=JSONObject(state.toString())
        val restored=PluginRepairState.selection(reopened)
        assertEquals("p002",restored.getJSONObject(0).getString("id"))
        assertFalse(restored.getJSONObject(0).getBoolean("enabled"))
        val next=JSONObject().put("publisher/p002",record("p002",true))
        PluginRepairState.applyEnabled(reopened,next)
        assertFalse(next.getJSONObject("publisher/p002").getBoolean("enabled"))
    }

    @Test fun partialInstallProvidersAreRememberedWithoutResolverDuplicates() {
        val state=state().put("installJob",JSONObject().put("publisher/p005",record("p005"))
            .put("publisher/r005",record("r005",type="resolver")))
        assertEquals(2,PluginRepairState.selection(state).length())
    }

    @Test fun emptySelectionCannotResetAnInstallation() {
        val state=state()
        val before=state.toString()
        try {
            PluginRepairState.reset(state,JSONArray(),JSONObject())
            fail("Empty reset must not modify state")
        } catch(_:IllegalArgumentException) {}
        assertEquals(before,state.toString())
    }
}
