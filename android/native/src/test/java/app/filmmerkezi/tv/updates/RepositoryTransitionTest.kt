package app.filmmerkezi.tv.updates

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RepositoryTransitionTest {
    private fun index(schema:Int,revision:Int,hash:String)=UpdateProtocol.Index("test","Test","key",revision,
        listOf(UpdateProtocol.Entry("p002","3.0.0","site","P002","packages/p002/3.0.0/manifest.json",hash,60)),schema=schema)

    @Test fun formatUpgradeKeepsSeparateVersionHistory() {
        val old=index(2,106,"old")
        val next=index(3,1,"new")
        val versions=RepositoryTransition.versions(old,next,JSONObject().put("p002@3.0.0","old"))
        assertEquals("old",versions.getString("2/p002@3.0.0"))
        assertEquals("new",versions.getString("3/p002@3.0.0"))
        RepositoryTransition.requireRevision(old,next,"old-index","new-index")
    }

    @Test fun sameFormatCannotRewritePublishedPackage() {
        try {
            RepositoryTransition.versions(index(3,1,"old"),index(3,2,"changed"),null)
            fail("A published version must remain immutable")
        } catch(_:IllegalArgumentException) {}
    }

    @Test fun unscopedLegacyHistoryRemainsProtected() {
        val saved=JSONObject().put("p002@3.0.0","old").put("2/p005@1.0.0","other")
        val versions=RepositoryTransition.versions(index(3,112,"old"),index(3,113,"old"),saved)
        assertEquals("old",versions.getString("3/p002@3.0.0"))
        assertEquals("other",versions.getString("2/p005@1.0.0"))
        assertFalse(versions.has("p002@3.0.0"))
    }

    @Test fun revisionAndFormatRollbackStayRejected() {
        for(next in listOf(index(3,111,"old"),index(2,999,"old"))) {
            try {
                RepositoryTransition.requireRevision(index(3,112,"old"),next,"same","same")
                fail("Rollback must be rejected")
            } catch(_:IllegalArgumentException) {}
        }
        try {
            RepositoryTransition.requireRevision(index(3,112,"old"),index(3,112,"old"),"a","b")
            fail("Same revision cannot change")
        } catch(_:IllegalArgumentException) {}
    }
}
