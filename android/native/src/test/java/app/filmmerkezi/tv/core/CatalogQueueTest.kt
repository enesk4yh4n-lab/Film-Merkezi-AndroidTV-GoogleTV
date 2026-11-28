package app.filmmerkezi.tv.core

import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogQueueTest {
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
