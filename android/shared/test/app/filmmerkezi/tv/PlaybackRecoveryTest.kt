package app.filmmerkezi.tv

import org.junit.Assert.*
import org.junit.Test

class PlaybackRecoveryTest {
    @Test fun mediaProgressKeepsSlowStartupAliveButNotForever() {
        val g = PlaybackGuard(); g.reset(0)
        for (now in 10000L..50000L step 10000L) {
            g.mediaProgress(now)
            assertNull(g.observe(now + 1000, true, false, 0, 0))
        }
        g.mediaProgress(59999)
        assertEquals(PlaybackRecovery.Failure.STARTUP, g.observe(60000, true, false, 0, 0))
    }
    @Test fun inactiveTransferCannotKeepStartupAlive() {
        val g = PlaybackGuard(); g.reset(0); g.mediaProgress(19000)
        assertNull(g.observe(30999, true, false, 0, 0))
        assertEquals(PlaybackRecovery.Failure.STARTUP, g.observe(31000, true, false, 0, 0))
    }
    @Test fun mediaProgressRespectsFiniteStallBudgetAndPauseReset() {
        val g = PlaybackGuard(); g.reset(0, 1000, 10)
        g.mediaProgress(29000)
        assertNull(g.observe(40000, true, true, 1000, 10))
        g.mediaProgress(59999)
        assertEquals(PlaybackRecovery.Failure.STALL, g.observe(60000, true, true, 1000, 10))
        assertNull(g.observe(90000, false, true, 1000, 10))
        assertEquals(PlaybackRecovery.Failure.STALL, g.observe(120000, true, true, 1000, 10))
    }
    @Test fun permanentFailureMovesForwardWithoutLooping() {
        val r = PlaybackRecovery(3)
        assertEquals(PlaybackRecovery.Action.NEXT, r.failed(PlaybackRecovery.Failure.HTTP, false))
        assertEquals(1, r.index)
        assertEquals(PlaybackRecovery.Action.NEXT, r.failed(PlaybackRecovery.Failure.DECODER, true))
        assertEquals(PlaybackRecovery.Action.STOP, r.failed(PlaybackRecovery.Failure.AUDIO, true))
    }
    @Test fun connectionCanRestartOnlyOnceAfterProgress() {
        val r = PlaybackRecovery(2)
        assertEquals(PlaybackRecovery.Action.RETRY, r.failed(PlaybackRecovery.Failure.NETWORK, true))
        assertEquals(PlaybackRecovery.Action.NEXT, r.failed(PlaybackRecovery.Failure.NETWORK, true))
        assertEquals(PlaybackRecovery.Action.RETRY, r.failed(PlaybackRecovery.Failure.STALL, true))
        assertEquals(PlaybackRecovery.Action.STOP, r.failed(PlaybackRecovery.Failure.STALL, true))
    }
    @Test fun aDeadStartupUrlNeverRestartsTheSameSession() {
        val r = PlaybackRecovery(1)
        assertEquals(PlaybackRecovery.Action.STOP, r.failed(PlaybackRecovery.Failure.NETWORK, false))
        assertEquals(0, r.retryCount)
    }
    @Test fun manualModeStopsAndAutomaticModeSkipsDisabledCandidates(){
        val r=PlaybackRecovery(4)
        assertEquals(PlaybackRecovery.Action.STOP,r.failed(PlaybackRecovery.Failure.HTTP,true,allowNext=false){error("Unexpected candidate lookup")})
        assertEquals(0,r.index)
        assertEquals(PlaybackRecovery.Action.NEXT,r.failed(PlaybackRecovery.Failure.HTTP,true){it==2})
        assertEquals(2,r.index)
        assertEquals(PlaybackRecovery.Action.STOP,r.failed(PlaybackRecovery.Failure.HTTP,true){false})
        assertEquals(2,r.index)
    }
    @Test fun startupUsesElapsedTimeRatherThanSampleCount() {
        val g = PlaybackGuard(20000, 30000); g.reset(1000)
        assertNull(g.observe(20999, true, false, 0, 0))
        assertEquals(PlaybackRecovery.Failure.STARTUP, g.observe(21000, true, false, 0, 0))
    }
    @Test fun pauseAndAudioFocusLossDoNotConsumeStartupBudget() {
        val g = PlaybackGuard(20000, 30000); g.reset(0)
        assertNull(g.observe(90000, false, false, 0, 0))
        assertNull(g.observe(109999, true, false, 0, 0))
    }
    @Test fun advancingAudioDoesNotHideFrozenVideo() {
        val g = PlaybackGuard(20000, 30000); g.reset(0, 1000, 10)
        assertNull(g.observe(29000, true, true, 30000, 10))
        assertEquals(PlaybackRecovery.Failure.STALL, g.observe(30000, true, true, 31000, 10))
    }
    @Test fun realFramesAndPositionResetTheStallClock() {
        val g = PlaybackGuard(20000, 30000); g.reset(0)
        assertNull(g.observe(29000, true, true, 28000, 700))
        assertNull(g.observe(58000, true, true, 57000, 1400))
        assertEquals(PlaybackRecovery.Failure.STALL, g.observe(88000, true, true, 57000, 1400))
    }
    @Test fun seekAndPausedPlaybackResetTheReferencePoint() {
        val g = PlaybackGuard(); g.reset(1000, 60000, 1200)
        g.reset(29000, 10000, 1200)
        assertNull(g.observe(30000, true, true, 11000, 1220))
        assertNull(g.observe(90000, false, true, 11000, 1220))
        assertNull(g.observe(91000, true, true, 12000, 1240))
    }
    @Test fun seekWaitsForBoundedMedia3LoadRetriesBeforeStallRecovery() {
        val g = PlaybackGuard(); g.reset(0, 1000, 10); g.deferFailuresUntil(45000)
        assertNull(g.observe(30000, true, true, 1000, 10))
        assertNull(g.observe(44999, true, true, 1000, 10))
        assertEquals(PlaybackRecovery.Failure.STALL, g.observe(45000, true, true, 1000, 10))
    }
    @Test fun seekProgressClearsTheGraceAndRestartsTheStallClock() {
        val g = PlaybackGuard(); g.reset(0, 1000, 10); g.deferFailuresUntil(45000)
        assertNull(g.observe(10000, true, true, 2000, 20))
        assertNull(g.observe(39999, true, true, 2000, 20))
        assertEquals(PlaybackRecovery.Failure.STALL, g.observe(40000, true, true, 2000, 20))
    }
}
