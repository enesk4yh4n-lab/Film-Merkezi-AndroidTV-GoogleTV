package app.filmmerkezi.tv.updates

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NetworkPolicyStatusTest {
    private fun repo(enabled:Boolean=true)=JSONObject().put("key","test").put("enabled",enabled)
        .put("networkPolicy",JSONObject().put("revision",3).put("raw","""{"rules":[{},{}]}"""))
    @Test fun cachedDoesNotPretendToBeCheckedOnline() {
        assertEquals(PolicyState.NONE,NetworkPolicyStatus.project(emptyList(),emptyMap()).state)
        val v=NetworkPolicyStatus.project(listOf(repo()),emptyMap())
        assertEquals(PolicyState.CACHED,v.state);assertEquals("3",v.revisions);assertEquals(2,v.ruleCount);assertTrue(v.canCheck)
        assertFalse(NetworkPolicyStatus.project(listOf(repo(false)),emptyMap()).canCheck)
    }
    @Test fun checksUpdatesAndFailureRetainCachedRevision() {
        for((check,expected)in listOf(CheckState.CHECKING to PolicyState.CHECKING,CheckState.CURRENT to PolicyState.CURRENT,
            CheckState.FAILED to PolicyState.FAILED,CheckState.CANCELLED to PolicyState.CANCELLED)){
            val v=NetworkPolicyStatus.project(listOf(repo()),mapOf("test" to RepositoryCheck("test","Test",check)))
            assertEquals(expected,v.state);assertEquals("3",v.revisions);assertEquals(2,v.ruleCount)
        }
        val updated=NetworkPolicyStatus.project(listOf(repo()),mapOf("test" to RepositoryCheck("test","Test",CheckState.CURRENT,policyUpdated=true)))
        assertEquals(PolicyState.UPDATED,updated.state)
    }
}
