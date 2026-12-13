package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.core.DataFailure
import app.filmmerkezi.tv.core.FailureKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PluginStartupRetryTest {
    @Test fun transientFailureReconnectsAndRetriesOnce() = runBlocking {
        var calls = 0
        var reconnects = 0
        verifyPluginStartup({ reconnects++ }) {
            if (++calls == 1) throw DataFailure(FailureKind.TIMEOUT, "Binding stalled", "plugin")
        }
        assertEquals(2, calls)
        assertEquals(1, reconnects)
    }

    @Test fun repeatedFailureReachesRollbackWithoutAnotherReconnect() = runBlocking {
        val first = DataFailure(FailureKind.NETWORK, "Worker disconnected", "plugin")
        val second = DataFailure(FailureKind.TIMEOUT, "Worker timed out", "plugin")
        var calls = 0
        var reconnects = 0
        val failure = runCatching {
            verifyPluginStartup({ reconnects++ }) { throw if (++calls == 1) first else second }
        }.exceptionOrNull()
        assertSame(second, failure)
        assertEquals(2, calls)
        assertEquals(1, reconnects)
    }

    @Test fun invalidPackageAndCancellationDoNotRetry() = runBlocking {
        for (expected in listOf(DataFailure(FailureKind.PARSE, "Invalid plugin", "plugin"), CancellationException())) {
            var calls = 0
            val failure = runCatching {
                verifyPluginStartup({ error("Unexpected reconnect") }) { calls++; throw expected }
            }.exceptionOrNull()
            assertSame(expected, failure)
            assertEquals(1, calls)
        }
    }
}
