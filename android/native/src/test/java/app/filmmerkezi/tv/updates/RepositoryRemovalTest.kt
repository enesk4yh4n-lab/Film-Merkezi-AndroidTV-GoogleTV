package app.filmmerkezi.tv.updates

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RepositoryRemovalTest {
    private val repo="publisher/removed"
    private val other="publisher/kept"
    private fun record(owner:String=repo)=JSONObject().put("repo",owner).put("manifest","obsolete manifest")
    private fun state()=JSONObject().put("repositories",JSONObject().put(repo,JSONObject()).put(other,JSONObject()))
        .put("packages",JSONObject().put("publisher/p002",record()).put("publisher/p003",record(other)))
        .put("knownSites",JSONArray().put(JSONObject().put("id","stable-site")))
        .put("appHighestCode",61).put("unrelated","keep")

    @Test fun unsupportedOldPackagesAreRemovedFromEverySnapshot() {
        val state=state()
        for(name in listOf("pending","previous","installJob","quarantinedPackages"))
            state.put(name,JSONObject(state.getJSONObject("packages").toString()))
        RepositoryRemoval.apply(state,repo)
        for(name in listOf("packages","pending","previous","installJob","quarantinedPackages")) {
            assertFalse(name,state.getJSONObject(name).has("publisher/p002"))
            assertTrue(name,state.getJSONObject(name).has("publisher/p003"))
        }
        assertFalse(state.getJSONObject("repositories").has(repo))
        assertTrue(state.getJSONObject("repositories").has(other))
        assertEquals("stable-site",state.getJSONArray("knownSites").getJSONObject(0).getString("id"))
        assertEquals(61,state.getInt("appHighestCode"))
        assertEquals("keep",state.getString("unrelated"))
    }

    @Test fun removedProvidersCannotBeResurrectedByRepair() {
        val state=state().put("pluginRepair",JSONObject().put("selection",JSONArray()
            .put(JSONObject().put("repo",repo).put("publisher","publisher").put("id","p002"))
            .put(JSONObject().put("repo",other).put("publisher","publisher").put("id","p003")))
            .put("enabled",JSONObject().put("publisher/p002",false).put("publisher/p003",true)))
            .put(PluginAutoRepair.FIELD,JSONObject().put("phase","prepared").put("ownsJob",true)
                .put("enabled",JSONObject().put("publisher/p002",false)))
        RepositoryRemoval.apply(state,repo)
        assertFalse(state.has(PluginAutoRepair.FIELD))
        val repair=state.getJSONObject("pluginRepair")
        assertEquals(1,repair.getJSONArray("selection").length())
        assertEquals(other,repair.getJSONArray("selection").getJSONObject(0).getString("repo"))
        assertFalse(repair.getJSONObject("enabled").has("publisher/p002"))
        assertTrue(repair.getJSONObject("enabled").getBoolean("publisher/p003"))
    }

    @Test fun lastRepositoryClearsStaleRestartAndDownloadState() {
        val state=state()
        state.getJSONObject("packages").remove("publisher/p003")
        for(name in listOf("pending","previous","installJob","quarantinedPackages"))
            state.put(name,JSONObject(state.getJSONObject("packages").toString()))
        state.put("needsBoot",true).put("bootPending",true).put("runtimeError","old")
        state.put("pluginRepair",JSONObject().put("selection",JSONArray().put(JSONObject()
            .put("repo",repo).put("publisher","publisher").put("id","p002"))))
        RepositoryRemoval.apply(state,repo)
        assertEquals(0,state.getJSONObject("packages").length())
        for(name in listOf("pending","previous","installJob","quarantinedPackages","needsBoot","bootPending","runtimeError","pluginRepair"))
            assertFalse(name,state.has(name))
    }

    @Test fun staleHistoryAloneDoesNotBlockRemoval() {
        val state=state()
        state.getJSONObject("packages").remove("publisher/p002")
        state.put("previous",JSONObject().put("publisher/p002",record()))
        RepositoryRemoval.apply(state,repo)
        assertFalse(state.has("previous"))
        assertEquals(1,state.getJSONObject("packages").length())
    }

    @Test fun anotherRepositoryUsingSharedResolverIsNotSilentlyBroken() {
        val state=state()
        state.getJSONObject("packages").getJSONObject("publisher/p003").put("manifest",JSONObject()
            .put("dependencies",JSONArray().put(JSONObject().put("publisher","publisher").put("id","p002"))).toString())
        val before=state.toString()
        try { RepositoryRemoval.apply(state,repo);fail("Shared user must be preserved") }
        catch(e:IllegalStateException){assertTrue(e.message!!.contains("P003"))}
        assertEquals(before,state.toString())
    }

    @Test fun emptyPendingRemovalOfOtherPackagesIsPreserved() {
        val state=state().put("pending",JSONObject())
        RepositoryRemoval.apply(state,repo)
        assertTrue(state.has("pending"))
        assertEquals(0,state.getJSONObject("pending").length())
        assertTrue(state.getJSONObject("packages").has("publisher/p003"))
    }

    @Test fun removalIsIdempotentAndDoesNotMatchPublisherPrefix() {
        val state=state()
        RepositoryRemoval.apply(state,repo)
        val once=state.toString()
        RepositoryRemoval.apply(state,repo)
        assertEquals(once,state.toString())
        assertTrue(state.getJSONObject("packages").has("publisher/p003"))
    }
}
