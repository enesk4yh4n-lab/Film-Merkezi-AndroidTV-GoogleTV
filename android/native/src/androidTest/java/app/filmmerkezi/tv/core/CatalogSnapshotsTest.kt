package app.filmmerkezi.tv.core

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogSnapshotsTest {
    @Test fun offlineStaleCatalogIsReusedDuringTheRetryWindow()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.cacheDir,"offline-stale-${UUID.randomUUID()}")
        val previous=Sites.all
        val original=PluginGateway.remote
        val site=SiteSpec("fixture-offline","Fixture","https://offline.example","/","/films","a","h2")
        val card=Card(ContentRef(site.id,site.base+"/film/",ContentKind.MOVIE),"Saved film")
        var clock=System.currentTimeMillis()-CatalogCachePolicy.FRESH_MS-1000
        val store=CatalogSnapshots(dir,now={clock})
        val transport=object:WebTransport{override suspend fun request(request:WebRequest):WebResponse=error("Unexpected HTTP")}
        var calls=0
        var connectivityChecks=0
        val scope=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+kotlinx.coroutines.Dispatchers.Default)
        val reads=app.filmmerkezi.tv.tv.CatalogReads(scope)
        try {
            Sites.installed(listOf(site))
            PluginGateway.remote={_,_,_,_->calls++;PluginWire.page(CatalogPage(listOf(card)))}
            CatalogRepository(transport,snapshots=store).observeBrowse().last()
            assertEquals(1,calls)
            clock=System.currentTimeMillis()
            val offline=CatalogRepository(transport,snapshots=store,networkAvailable={connectivityChecks++;false})
            repeat(2) {
                val page=reads.observe("offline"){offline.observeBrowse()}.last()
                assertEquals(listOf(card.title),page.items.map{it.card.title})
                assertEquals(FailureKind.NETWORK,page.failures.single().kind)
                assertTrue(page.cached)
                assertFalse("A failed stale read must keep its short retry window",reads.expired("offline"))
            }
            assertEquals("Returning to a screen must not rebuild the stale offline feed",1,connectivityChecks)
            assertEquals(1,calls)
            assertEquals(0L,offline.pausedFor(site.id))
        } finally {
            reads.clear()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            PluginGateway.remote=original
            Sites.installed(previous)
            store.clear();dir.resolve("providers").delete();dir.delete()
        }
    }
    @Test fun newRepositoryShowsSavedCatalogBeforeRefreshAndKeepsItOnFailure()=runBlocking{
        val dir=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"catalog-test-${UUID.randomUUID()}")
        val installed=Sites.all
        val remote=PluginGateway.remote
        val site=Sites.defaults.first{it.id=="diziboxum"}
        val card=Card(ContentRef(site.id,"${site.base}/dizi/test/",ContentKind.SERIES),"Kayıtlı katalog")
        var parsed=listOf(card)
        var responseCode=200
        var time=1_000L
        var calls=0
        val transport=object:WebTransport{
            override suspend fun request(request:WebRequest):WebResponse{
                calls++
                return WebResponse(request.url,"<main></main>",responseCode)
            }
        }
        val store=CatalogSnapshots(dir){time}
        fun repository()=CatalogRepository(transport,snapshots=CatalogSnapshots(dir){time})
        fun results(repo:CatalogRepository)=repo.observeSection(CatalogSection.DRAMA_SHORT)
        try{
            Sites.installed(listOf(site))
            PluginGateway.remote={_,_,operation,_->
                assertEquals("parseList",operation)
                PluginWire.page(CatalogPage(parsed))
            }
            assertFalse(results(repository()).last().cached)
            assertTrue(store.bytes()>0)
            responseCode=503
            assertEquals(listOf(card.title),results(repository()).last().items.map{it.card.title})
            assertEquals(1,calls)
            time=1_000L+CatalogCachePolicy.FRESH_MS-1
            assertEquals(listOf(card.title),results(repository()).last().items.map{it.card.title})
            assertEquals(1,calls)
            time++
            val offline=results(repository()).toList()
            assertTrue(offline.first().cached)
            assertEquals(0,offline.first().completedSites)
            assertEquals(listOf(card.title),offline.first().items.map{it.card.title})
            assertTrue(offline.last().cached)
            assertEquals(503,offline.last().failures.single().code)
            assertTrue(offline.last().next.isEmpty())
            assertEquals(2,calls)

            Sites.installed(listOf(site),mapOf(site.id to CatalogPluginMetadata("p007@updated",null)))
            assertFalse(results(repository()).toList().any{it.cached})
            Sites.installed(listOf(site))
            time+=8*24*60*60*1000L
            assertFalse(results(repository()).toList().any{it.cached})

            time=1_000L+CatalogCachePolicy.FRESH_MS+1;responseCode=200;parsed=emptyList()
            val empty=results(repository()).toList()
            assertTrue(empty.first().cached)
            assertFalse(empty.last().cached)
            assertTrue(empty.last().items.isEmpty())
            val before=calls
            assertTrue(results(repository()).last().items.isEmpty())
            assertEquals(before,calls)
        }finally{PluginGateway.remote=remote;Sites.installed(installed);store.clear();dir.delete()}
    }

    @Test fun successfulSiteSurvivesInterruptedScanAndIsSharedWithSingleSiteView()=runBlocking{
        val directory=File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir,"catalog-partial-${UUID.randomUUID()}")
        val previous=Sites.all
        val remote=PluginGateway.remote
        val first=SiteSpec("fixture-one","Bir","https://one.example","/","/films","a","h2")
        val second=first.copy(id="fixture-two",name="İki",base="https://two.example")
        val card=Card(ContentRef(first.id,"${first.base}/movie-fixture/",ContentKind.MOVIE),"Kayıtlı film")
        val cursor=PageCursor(first.id,"${first.base}/films?page=2",2)
        var goodRequests=0
        val transport=object:WebTransport{override suspend fun request(request:WebRequest):WebResponse=error("Unexpected HTTP")}
        fun repository()=CatalogRepository(transport,snapshots=CatalogSnapshots(directory))
        try{
            Sites.installed(listOf(first,second))
            PluginGateway.remote={id,_,operation,_->
                assertEquals("browse",operation)
                if(id==second.id)awaitCancellation()
                goodRequests++
                PluginWire.page(CatalogPage(listOf(card),cursor))
            }
            val partial=repository().observeBrowse().first{it.items.isNotEmpty()}
            assertEquals(listOf(card.title),partial.items.map{it.card.title})
            assertEquals(1,partial.completedSites)
            assertEquals(1,goodRequests)
            val reopened=repository().observeBrowse(siteId=first.id).last()
            assertEquals(listOf(card.title),reopened.items.map{it.card.title})
            assertEquals(cursor,reopened.next[first.id])
            assertEquals(1,goodRequests)
            Sites.installed(listOf(first,second),mapOf(second.id to CatalogPluginMetadata("unrelated-update",null)))
            assertEquals(listOf(card.title),repository().observeBrowse(siteId=first.id).last().items.map{it.card.title})
            assertEquals("Updating another plugin must not discard this provider's page",1,goodRequests)
            kotlinx.coroutines.withContext(CatalogVisit(true,refresh=true)){
                repository().observeBrowse(siteId=first.id).last()
            }
            assertEquals(2,goodRequests)
        }finally{PluginGateway.remote=remote;Sites.installed(previous);CatalogSnapshots(directory).clear();directory.resolve("providers").delete();directory.delete()}
    }

    @Test fun cacheIsBoundedAndAClearInvalidatesPendingWrites()=runBlocking{
        val dir=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"catalog-test-${UUID.randomUUID()}")
        val store=CatalogSnapshots(dir)
        val card=Card(ContentRef("diziboxum","https://diziboxum.com/dizi/test/",ContentKind.SERIES),"Fixture")
        val page=CatalogPage(listOf(card))
        val oldGeneration=store.generation
        try{
            repeat(150){store.writeProvider(it.toString(),card.ref.siteId,page,oldGeneration)}
            assertEquals(144,dir.resolve("providers").listFiles()!!.count{it.extension=="json"})
            assertTrue(store.bytes() in 1..(8*1024*1024L))
            store.clear()
            store.writeProvider("pending",card.ref.siteId,page,oldGeneration)
            assertEquals(0L,store.bytes())
        }finally{store.clear();dir.resolve("providers").delete();dir.delete()}
    }

    @Test fun offlineCatalogDoesNotCallProvidersOrPauseThemOnReconnect()=runBlocking<Unit>{
        val installed=Sites.all
        val original=PluginGateway.remote
        val dir=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"offline-${UUID.randomUUID()}")
        val store=CatalogSnapshots(dir)
        val site=SiteSpec("fixture-net","Fixture","https://net.example","/","/films","a","h2")
        val card=Card(ContentRef(site.id,site.base+"/film/",ContentKind.MOVIE),"Film")
        var online=true
        var requests=0
        val transport=object:WebTransport{override suspend fun request(request:WebRequest):WebResponse=error("Unexpected HTTP")}
        val repository=CatalogRepository(transport,snapshots=store,networkAvailable={online})
        try{
            Sites.installed(listOf(site))
            PluginGateway.remote={_,_,_,_->requests++;PluginWire.page(CatalogPage(listOf(card)))}
            assertEquals(1,repository.observeBrowse().last().items.size)
            online=false
            repeat(2){
                val page=repository.observeBrowse(cursors=mapOf(site.id to PageCursor(site.id,site.base+"/films?page=2",2))).last()
                assertEquals(FailureKind.NETWORK,page.failures.single().kind)
            }
            assertEquals(1,requests)
            assertEquals(0L,repository.pausedFor(site.id))
            assertEquals(1,repository.observeBrowse().last().items.size)
            online=true
            val next=repository.observeBrowse(cursors=mapOf(site.id to PageCursor(site.id,site.base+"/films?page=2",2))).last()
            assertEquals(1,next.items.size)
            assertEquals(2,requests)
        }finally{PluginGateway.remote=original;Sites.installed(installed);store.clear();dir.resolve("providers").delete();dir.delete()}
    }

    @Test fun reopeningSeventeenSitesUsesDiskWithoutWaitingForNetwork()=runBlocking<Unit>{
        val directory=File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir,"catalog-17-${UUID.randomUUID()}")
        val previous=Sites.all
        val remote=PluginGateway.remote
        val providers=(1..17).map{n->SiteSpec("fixture-$n","Site $n","https://site$n.example","/","/films","a","h2")}
        val requested=mutableListOf<String>()
        val transport=object:WebTransport{override suspend fun request(request:WebRequest):WebResponse=error("Unexpected HTTP")}
        fun repository()=CatalogRepository(transport,snapshots=CatalogSnapshots(directory))
        try{
            Sites.installed(providers)
            PluginGateway.remote={id,_,operation,_->
                assertEquals("browse",operation)
                synchronized(requested){requested.add(id)}
                delay(120)
                val site=Sites.get(id)
                PluginWire.page(CatalogPage(listOf(Card(ContentRef(id,"${site.base}/film-$id/",ContentKind.MOVIE),"Film $id"))))
            }
            val coldStart=SystemClock.elapsedRealtime()
            val cold=repository().observeBrowse().toList()
            val coldMs=SystemClock.elapsedRealtime()-coldStart
            assertTrue(cold.any{it.items.isNotEmpty()&&it.completedSites<providers.size})
            assertEquals(providers.size,cold.last().items.size)
            assertEquals(providers.size,requested.size)

            val cachedStart=SystemClock.elapsedRealtime()
            val cached=repository().observeBrowse().toList()
            val cachedMs=SystemClock.elapsedRealtime()-cachedStart
            assertEquals(providers.size,cached.first().items.size)
            assertEquals(providers.size,cached.last().completedSites)
            assertEquals(providers.size,requested.size)
            Log.i("CatalogSpeed","17 fixture providers: full scan ${coldMs}ms; disk reopen ${cachedMs}ms; zero additional requests")
        }finally{PluginGateway.remote=remote;Sites.installed(previous);CatalogSnapshots(directory).clear();directory.resolve("providers").delete();directory.delete()}
    }
}
