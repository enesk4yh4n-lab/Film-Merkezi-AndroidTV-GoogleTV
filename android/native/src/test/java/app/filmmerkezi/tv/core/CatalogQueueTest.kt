package app.filmmerkezi.tv.core

import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogQueueTest {
    @Test fun duplicateProviderWaitsOutsideSlotsAndLetsAnotherSiteRun() = runBlocking {
        val queue = CatalogQueue()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) { queue.withSlot("a") { order.add("a1"); release.await() } }
        val duplicate = launch(start = CoroutineStart.UNDISPATCHED) { queue.withSlot("a") { order.add("a2") } }
        val other = launch(start = CoroutineStart.UNDISPATCHED) { queue.withSlot("b") { order.add("b") } }
        withTimeout(2000) { other.join() }
        assertEquals(listOf("a1", "b"), order)
        release.complete(Unit)
        withTimeout(2000) { joinAll(first, duplicate) }
        assertEquals(listOf("a1", "b", "a2"), order)
    }
    @Test fun firstCardArrivesBeforeBlockedProviderCompletes() = runBlocking {
        suspend fun firstCard(spreadColdRequests: Boolean): Pair<Long, Boolean> = coroutineScope {
            val queue = CatalogQueue()
            val movies = CatalogVisit(true)
            val series = CatalogVisit(true)
            val release = CompletableDeferred<Unit>()
            val firstCard = CompletableDeferred<Unit>()
            var duplicateFinished = false
            fun start(provider: String, visit: CatalogVisit, action: suspend () -> Unit) =
                launch(visit, start = CoroutineStart.UNDISPATCHED) {
                    queue.withSlot(provider.takeIf { spreadColdRequests }, action)
                }
            val startTime = System.nanoTime()
            val slow = start("slow", movies) { release.await() }
            val busy = start("busy", movies) { delay(80) }
            val duplicate = start("slow", series) { delay(500); duplicateFinished = true }
            val fast = start("fast", movies) { delay(30); firstCard.complete(Unit) }
            val result = try {
                withTimeout(3000) { firstCard.await() }
                (System.nanoTime() - startTime) / 1_000_000 to duplicateFinished
            } finally {
                release.complete(Unit)
                listOf(slow, busy, duplicate, fast).joinAll()
            }
            result
        }
        val (oldMillis, waitedBefore) = firstCard(false)
        val (newMillis, waitedAfter) = firstCard(true)
        println("Controlled first card: previous=${oldMillis}ms, current=${newMillis}ms")
        assertEquals(true, waitedBefore)
        assertEquals(false, waitedAfter)
    }

    @Test fun coldShelvesGiveUntestedProviderAFreeSlotBeforeRepeatingSlowProvider() = runBlocking {
        val queue = CatalogQueue()
        val release = CompletableDeferred<Unit>()
        val firstResult = CompletableDeferred<String>()
        val movies = CatalogVisit(true)
        val series = CatalogVisit(true)
        val started = kotlinx.coroutines.channels.Channel<String>(2)
        fun request(name: String, provider: String, visit: CatalogVisit, wait: Boolean = false) =
            launch(visit, start = CoroutineStart.UNDISPATCHED) {
                queue.withSlot(provider) {
                    if (wait) {
                        started.send(name)
                        release.await()
                    } else firstResult.complete(name)
                }
            }
        val slow = request("slow movies", "slow", movies, wait = true)
        val control = request("busy", "busy", movies, wait = true)
        val duplicate = request("slow series", "slow", series)
        val fast = request("fast movies", "fast", movies)
        assertEquals(setOf("slow movies", "busy"), withTimeout(3000) { setOf(started.receive(),started.receive()) })
        control.cancelAndJoin()
        assertEquals("fast movies", withTimeout(3000) { firstResult.await() })
        release.complete(Unit)
        withTimeout(3000) { listOf(slow, duplicate, fast).joinAll() }
    }
    @Test fun playbackCancelsInFlightReadAndOnlyRestartsItOnReturn()=runBlocking{
        val queue=CatalogQueue()
        val first=CompletableDeferred<Unit>()
        val parked=CompletableDeferred<Unit>()
        var calls=0
        val read=async {
            queue.withSlot {
                calls++
                if(calls==1){
                    first.complete(Unit)
                    try{awaitCancellation()}finally{parked.complete(Unit)}
                }
                42
            }
        }
        withTimeout(3000){first.await()}
        queue.prioritizePlayback(true)
        withTimeout(3000){parked.await()}
        assertEquals(1,calls)
        queue.prioritizePlayback(false)
        assertEquals(42,withTimeout(3000){read.await()})
        assertEquals(2,calls)
    }
    @Test fun nextFreeSlotGoesToTheNewlyVisibleScreen()=runBlocking{
        val queue=CatalogQueue()
        val home=CatalogVisit(true)
        val movies=CatalogVisit(false)
        val release=CompletableDeferred<Unit>()
        val order=mutableListOf<String>()
        fun request(name:String,visit:CatalogVisit,hold:Boolean=false)=launch(visit,start=CoroutineStart.UNDISPATCHED){
            queue.withSlot {order.add(name);if(hold)release.await()}
        }
        val active=listOf(request("home 1",home,true),request("home 2",home,true))
        val nextHome=request("home 3",home)
        val nextMovies=request("movies",movies)
        val cancelled=request("cancelled",movies)
        home.visible=false;movies.visible=true
        cancelled.cancelAndJoin()
        assertEquals(listOf("home 1","home 2"),order)
        release.complete(Unit)
        withTimeout(3000){(active+listOf(nextHome,nextMovies)).joinAll()}
        assertEquals(listOf("home 1","home 2","movies","home 3"),order)
    }
    @Test fun equalPriorityShelvesTakeTurnsBeforeRepeating()=runBlocking{
        val queue=CatalogQueue(capacity=1)
        val release=CompletableDeferred<Unit>()
        val movies=CatalogVisit(true)
        val series=CatalogVisit(true)
        val genre=CatalogVisit(true)
        val order=mutableListOf<String>()
        fun request(name:String,visit:CatalogVisit,hold:Boolean=false)=launch(visit,start=CoroutineStart.UNDISPATCHED){
            queue.withSlot{order.add(name);if(hold)release.await()}
        }
        val tasks=listOf(request("movie 1",movies,true),request("movie 2",movies),
            request("series 1",series),request("genre 1",genre),request("series 2",series))
        release.complete(Unit)
        withTimeout(3000){tasks.joinAll()}
        assertEquals(listOf("movie 1","series 1","genre 1","movie 2","series 2"),order)
    }
}
