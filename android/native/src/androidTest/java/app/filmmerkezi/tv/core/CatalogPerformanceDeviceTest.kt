package app.filmmerkezi.tv.core

import android.os.Debug
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class CatalogPerformanceDeviceTest {
    @Test fun twentyProvidersUseStableSqlIdentitiesAndReopenWithoutHttp()=runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation();val context=ins.targetContext
        val suffix=UUID.randomUUID().toString();val directory=File(context.cacheDir,"speed-$suffix")
        val database="speed-$suffix.db";val works=WorkStore(context,database)
        val installed=Sites.all;val previous=PluginGateway.remote;val calls=AtomicInteger()
        val sites=(1..20).map{n->SiteSpec("speed-$n","P%03d".format(n),"https://site$n.example","/","/films","a","h2")}
        val net=object:WebTransport{override suspend fun request(request:WebRequest):WebResponse=error("Unexpected HTTP")}
        fun repo()=CatalogRepository(net,works,snapshots=CatalogSnapshots(directory))
        try{
            Sites.installed(sites)
            PluginGateway.remote={id,_,operation,_->
                check(operation=="browse");calls.incrementAndGet();delay(30)
                val site=Sites.get(id)
                PluginWire.page(CatalogPage((1..20).map{n->Card(ContentRef(id,site.base+"/film-$n/",ContentKind.MOVIE),
                    "Fixture film $n",year=2000+n,imdbId="tt${1_000_000+n}")}))
            }
            val start=SystemClock.elapsedRealtime();val pages=repo().observeBrowse().toList()
            val scanMs=SystemClock.elapsedRealtime()-start
            assertEquals(20,calls.get());assertEquals(20,pages.last().items.size)
            assertTrue(pages.last().items.all{it.alternatives.size==20})
            val identities=pages.last().items.associate{it.card.imdbId to it.identity}
            val samples=List(10){
                val before=SystemClock.elapsedRealtime();val cached=repo().observeBrowse().toList()
                assertEquals(identities,cached.last().items.associate{it.card.imdbId to it.identity})
                SystemClock.elapsedRealtime()-before
            }
            assertEquals(20,calls.get())
            val sorted=samples.sorted();assertTrue("Cached first page p95=${sorted.last()}ms",sorted.last()<=2000)
            val report=JSONObject().put("scenario","20 fixture providers, 400 cards, real SQLite; no live HTTP or DEX")
                .put("scanMs",scanMs).put("cachedMs",JSONArray(samples)).put("cachedP95Ms",sorted.last())
                .put("additionalRequests",calls.get()-20).put("mainPssKiB",Debug.getPss())
            val label=InstrumentationRegistry.getArguments().getString("measurementLabel","after")
            require(label in setOf("before","after"))
            File(context.getExternalFilesDir(null),"catalog-performance-$label.json").writeText(report.toString(2))
        }finally{PluginGateway.remote=previous;Sites.installed(installed);works.close();context.deleteDatabase(database)
            CatalogSnapshots(directory).clear();directory.resolve("providers").delete();directory.delete()}
    }
}
