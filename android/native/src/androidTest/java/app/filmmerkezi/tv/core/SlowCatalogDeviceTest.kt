package app.filmmerkezi.tv.core

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

class SlowCatalogDeviceTest {
    @Test fun partialFailureAndOfflineReopenKeepSuccessfulCards()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val directory=File(context.cacheDir,"slow-${UUID.randomUUID()}")
        val original=Sites.all;val oldRemote=PluginGateway.remote
        val sites=listOf("slow-good","slow-fail").map{id->SiteSpec(id,id,"https://$id.example","/","/","a","h2",seriesPath="/")}
        var online=true;val requests=java.util.concurrent.atomic.AtomicInteger()
        val transport=object:WebTransport{
            override suspend fun request(request:WebRequest)=withContext(Dispatchers.IO){
                requests.incrementAndGet()
                val connection=URL("http://10.0.2.2:8777/catalog?fail=${request.url.contains("slow-fail")}").openConnection()as HttpURLConnection
                connection.connectTimeout=3000;connection.readTimeout=5000
                try{
                    val code=connection.responseCode
                    val body=(if(code>=400)connection.errorStream else connection.inputStream).bufferedReader().use{it.readText()}
                    WebResponse(request.url,body,code)
                }finally{connection.disconnect()}
            }
        }
        fun repo()=CatalogRepository(transport,snapshots=CatalogSnapshots(directory),networkAvailable={online})
        try{
            Sites.installed(sites,sites.associate{it.id to CatalogPluginMetadata("fixture",mapOf(CatalogSection.DRAMA_SHORT to listOf(SectionRoute("/catalog",setOf(ContentKind.SERIES)))))})
            PluginGateway.remote={id,_,op,_->check(op=="parseList");val site=Sites.get(id)
                PluginWire.page(CatalogPage(listOf(Card(ContentRef(id,site.base+"/dizi/",ContentKind.SERIES),"Yavaş ağ örneği"))))}
            val start=SystemClock.elapsedRealtime()
            val pages=repo().observeSection(CatalogSection.DRAMA_SHORT).toList()
            val elapsed=SystemClock.elapsedRealtime()-start
            assertEquals(1,pages.last().items.size);assertEquals(503,pages.last().failures.single().code)
            assertEquals(2,requests.get())
            online=false
            val offlineStart=SystemClock.elapsedRealtime()
            val cached=repo().observeSection(CatalogSection.DRAMA_SHORT).toList()
            val reopen=SystemClock.elapsedRealtime()-offlineStart
            assertEquals(2,requests.get());assertEquals(1,cached.first().items.size);assertEquals(1,cached.last().items.size)
            File(context.getExternalFilesDir(null),"slow-catalog.json").writeText(JSONObject()
                .put("profile","loopback HTTP, 250ms + 4096 bytes/33ms, approx 1Mbps per response")
                .put("scanMs",elapsed).put("offlineReopenMs",reopen).put("httpRequests",requests.get())
                .put("retainedItems",cached.last().items.size).put("failedHttpCode",503).toString(2))
        }finally{PluginGateway.remote=oldRemote;Sites.installed(original);CatalogSnapshots(directory).clear();directory.resolve("providers").delete();directory.delete()}
    }
}
