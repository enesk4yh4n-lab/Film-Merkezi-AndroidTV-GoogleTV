package app.filmmerkezi.tv.updates

import org.junit.Assert.assertEquals
import org.junit.Test

class ApkDownloadProgressTest {
    @Test fun displayedPercentDoesNotRegressWhenRangeDownloadRestarts() {
        var state = ApkDownload(code = 57, phase = ApkDownloadPhase.DOWNLOADING, bytes = 800, total = 1000)
        val updates = mutableListOf(state.withProgress(800).percent)
        state = state.withProgress(800).copy(restarted = true).withProgress(0)
        updates += state.percent
        state = state.withProgress(250)
        updates += state.percent
        state = state.withProgress(900)
        updates += state.percent
        assertEquals(listOf(80, 80, 80, 90), updates)
    }
}
