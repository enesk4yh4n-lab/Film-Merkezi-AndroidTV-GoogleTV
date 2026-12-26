package app.filmmerkezi.tv.updates

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PluginCallQueueTest {
    @Test fun queuedCallForTheSamePackageDoesNotBlockAnotherSite() = runBlocking {
        val queue = PluginCallQueue()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) { queue.call("a") { order.add("a1"); release.await() } }
        val duplicate = launch(start = CoroutineStart.UNDISPATCHED) { queue.call("a") { order.add("a2") } }
        val other = launch(start = CoroutineStart.UNDISPATCHED) { queue.call("b") { order.add("b") } }
        withTimeout(2000) { other.join() }
        assertEquals(listOf("a1", "b"), order)
        release.complete(Unit)
        withTimeout(2000) { joinAll(first, duplicate) }
        assertEquals(listOf("a1", "b", "a2"), order)
    }

    @Test fun waitingRootDoesNotLockTheDependencyNeededByTheActiveCall() = runBlocking {
        val queue = PluginCallQueue(1)
        val rootStarted = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val active = launch(start = CoroutineStart.UNDISPATCHED) {
            queue.call("site") {
                rootStarted.complete(Unit); proceed.await()
                queue.dependency("resolver") { order.add("dependency") }
            }
        }
        rootStarted.await()
        val queued = launch(start = CoroutineStart.UNDISPATCHED) { queue.call("resolver") { order.add("queued root") } }
        proceed.complete(Unit)
        withTimeout(2000) { joinAll(active, queued) }
        assertEquals(listOf("dependency", "queued root"), order)
    }

    @Test fun cancellationAndFailureReleaseThePackageAndWorker() = runBlocking {
        val queue = PluginCallQueue(1)
        val started = CompletableDeferred<Unit>()
        val active = launch(start = CoroutineStart.UNDISPATCHED) { queue.call("a") { started.complete(Unit); awaitCancellation() } }
        started.await()
        val queued = launch(start = CoroutineStart.UNDISPATCHED) { queue.call("a") { fail("Canceled work ran") } }
        queued.cancelAndJoin(); active.cancelAndJoin()
        try { queue.call("a") { throw IllegalArgumentException("local fixture") } }
        catch (_: IllegalArgumentException) { }
        assertEquals(42, withTimeout(2000) { queue.call("a") { 42 } })
        assertEquals(43, withTimeout(2000) { queue.call("b") { 43 } })
    }

    @Test fun twoRootsRunAndDependenciesKeepTheirOwnPackageSerialized() = runBlocking {
        val queue = PluginCallQueue()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            queue.call("a") { queue.dependency("resolver") { order.add("a"); release.await() } }
        }
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            queue.call("b") { queue.dependency("resolver") { order.add("b") } }
        }
        val third = launch(start = CoroutineStart.UNDISPATCHED) { queue.call("c") { order.add("c") } }
        assertEquals(listOf("a"), order)
        release.complete(Unit)
        withTimeout(2000) { joinAll(first, second, third) }
        assertEquals(setOf("a", "b", "c"), order.toSet())
        assertEquals(3, order.size)
    }
}
