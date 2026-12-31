package app.filmmerkezi.tv.updates

import org.junit.Assert.*
import org.junit.Test

class IptvFileSyncTest {
    @Test fun unknownTotalsStayIndeterminateAndOnlyCommittedWorkReaches100() {
        val unknown=IptvFileSync("qa","QA",records=500)
        assertNull(unknown.percent);assertTrue(unknown.running)
        val half=unknown.copy(bytes=512,totalBytes=1024)
        assertEquals(50,half.percent)
        assertEquals(99,half.copy(bytes=2048).percent)
        assertEquals(100,unknown.copy(phase=IptvSyncPhase.COMPLETE).percent)
        assertFalse(unknown.copy(phase=IptvSyncPhase.FAILED).running)
        assertFalse(unknown.copy(phase=IptvSyncPhase.CANCELLED).running)
    }
}
