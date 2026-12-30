package app.filmmerkezi.tv.updates

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RepositoryRemovalDeviceTest {
    @Test fun obsoleteRepositoryPackagesAreRemovedDurablyWithoutUserDataLoss()=runBlocking {
        val fixture=PluginRepairDeviceTest.Fixture()
        try {
            val manager=fixture.manager()
            fixture.installOld(manager)
            manager.store.commit { state ->
                val current=state.getJSONObject("packages")
                for(name in listOf("pending","previous","installJob","quarantinedPackages"))
                    state.put(name,JSONObject(current.toString()))
                current.getJSONObject(fixture.identity).put("manifest","unsupported old package")
                state.put("needsBoot",true).put("bootPending",true)
            }
            manager.removeRepository(fixture.repoKey)
            val reopened=fixture.manager().store.snapshot()
            assertEquals(0,reopened.getJSONObject("packages").length())
            assertFalse(reopened.getJSONObject("repositories").has(fixture.repoKey))
            for(name in listOf("pending","previous","installJob","quarantinedPackages","needsBoot","bootPending"))
                assertFalse(name,reopened.has(name))
            assertTrue(File(manager.store.directory,"objects").listFiles().orEmpty().isEmpty())
            fixture.assertPreserved()
            val downloads=fixture.artifactDownloads
            fixture.manager().autoRepairPass{true}
            assertEquals(downloads,fixture.artifactDownloads)
            assertEquals(0,fixture.manager().store.snapshot().getJSONObject("packages").length())
        } finally { fixture.close() }
    }

    @Test fun otherRepositoryAndSharedArtifactStayInstalled()=runBlocking {
        val fixture=PluginRepairDeviceTest.Fixture()
        try {
            val manager=fixture.manager()
            fixture.installOld(manager)
            val other=fixture.repoKey+"-other"
            manager.store.commit { state ->
                state.getJSONObject("repositories").put(other,JSONObject(state.getJSONObject("repositories").getJSONObject(fixture.repoKey).toString()).put("key",other))
                state.getJSONObject("packages").put("other/keep",JSONObject(state.getJSONObject("packages").getJSONObject(fixture.identity).toString()).put("repo",other))
            }
            manager.removeRepository(fixture.repoKey)
            val reopened=fixture.manager().store.snapshot()
            assertEquals(1,reopened.getJSONObject("packages").length())
            assertTrue(reopened.getJSONObject("packages").has("other/keep"))
            assertTrue(reopened.getJSONObject("repositories").has(other))
            assertEquals(1,File(manager.store.directory,"objects").listFiles().orEmpty().size)
            fixture.assertPreserved()
        } finally { fixture.close() }
    }
}
