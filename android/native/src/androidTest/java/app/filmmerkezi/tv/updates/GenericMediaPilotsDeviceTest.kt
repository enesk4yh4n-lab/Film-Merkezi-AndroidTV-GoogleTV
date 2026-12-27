package app.filmmerkezi.tv.updates

import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.NativeMainActivity
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.core.Contracts
import app.filmmerkezi.tv.core.PluginWire
import app.filmmerkezi.tv.tv.RecipeBrowserNetwork
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.URL

/** Deterministic local media. Browser HTTP responses are injected, not live-site evidence. */
class GenericMediaPilotsDeviceTest {
    private val ins=InstrumentationRegistry.getInstrumentation()
    private val context=ins.targetContext
    private val base="http://10.0.2.2:8769"
    private fun client()=OkHttpClient.Builder().addInterceptor{chain->
        if(chain.request().url.host!="10.0.2.2"||chain.request().url.port!=8769)throw java.io.IOException("Local fixture client rejected target")
        chain.proceed(chain.request())
    }.build()
    private fun source(id:String,mode:String="healthy")=JSONObject().put("id",id).put("label",id)
        .put("url","$base/case/$id/master.m3u8?mode=$mode").put("type","hls")
    private fun virtualClient(host:String)=OkHttpClient.Builder().addInterceptor{chain->
        val request=chain.request()
        if(request.url.host!=host&&(request.url.host!="10.0.2.2"||request.url.port!=8769))
            throw java.io.IOException("Virtual fixture client rejected target: "+request.url.host)
        val address=request.url.newBuilder().scheme("http").host("10.0.2.2").port(8769).build()
        chain.proceed(request.newBuilder().url(address).build())
    }.build()
    private suspend fun play(source:JSONObject,http:OkHttpClient=client(),live:Boolean=false,parts:Int=1):JSONObject {
        check(context.packageName.endsWith(".qa"))
        assertEquals("ok",withContext(Dispatchers.IO){URL("$base/health").readText()})
        val oldGate=NetworkPermissionGate.checker
        val activity=ins.startActivitySync(Intent(context,NativeMainActivity::class.java).putExtra("live",true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
        NetworkPermissionGate.checker=null // Isolated exact-loopback client; production rules are unchanged.
        fun snapshot():JSONObject {var result=JSONObject();ins.runOnMainSync{result=activity.playbackSnapshotForTest()};return result}
        try {
            // Exercise the same typed wire round trip used by provider results.
            val wire=Contracts.source(PluginWire.source(source))
            ins.runOnMainSync{activity.startSourcesWithClientForTest(listOf(wire),http)}
            var first:JSONObject?=null
            var previousAt=SystemClock.elapsedRealtime();var previousPlaying=false;var playedMs=0L
            val end=previousAt+45000
            var state=snapshot()
            while(SystemClock.elapsedRealtime()<end) {
                delay(200);state=snapshot()
                assertTrue(state.toString(),state.isNull("error"))
                val now=SystemClock.elapsedRealtime()
                if(previousPlaying&&state.optBoolean("isPlaying"))playedMs+=now-previousAt
                previousAt=now;previousPlaying=state.optBoolean("isPlaying")
                if(first==null&&state.optBoolean("firstFrame"))first=state
                if(playedMs>=15000&&(live||state.optLong("positionMs")>=15000)&&state.optInt("partNumber")==parts)break
            }
            assertNotNull(state.toString(),first)
            assertTrue(state.toString(),playedMs>=15000)
            assertTrue(state.toString(),state.optInt("renderedBuffers")-first!!.optInt("renderedBuffers")>=30)
            assertEquals(first.getInt("engineIdentity"),state.getInt("engineIdentity"))
            assertEquals(1,state.getInt("engineInstancesUsed"));assertEquals(0,state.getInt("sourceSwitches"))
            assertEquals(0,state.getInt("sourceRestarts"))
            assertEquals(parts,state.getInt("partCount"));assertEquals(parts,state.getInt("partNumber"))
            // Live behavior is verified from successful repeated media-playlist
            // requests below. Do not depend on an unused Media3 interface method
            // that R8 can remove from the release host.
            if(live)assertTrue(state.toString(),state.optBoolean("isPlaying")&&state.optInt("state")==3)
            return JSONObject().put("first",first).put("last",state).put("observedPlayingMs",playedMs).put("liveExpected",live)
        } finally {
            ins.runOnMainSync{activity.stopSourcesForTest();activity.finish()}
            NetworkPermissionGate.checker=oldGate
        }
    }
    private fun save(name:String,value:JSONObject) {
        File(context.getExternalFilesDir(null),"pilot-$name-api${android.os.Build.VERSION.SDK_INT}.json")
            .writeText(value.put("localFixture",true).put("api",android.os.Build.VERSION.SDK_INT).toString(2))
    }
    @Test fun sequentialPartsCrossIntoSecondPartWithOneEngine()=runBlocking {
        val id="parts-"+SystemClock.elapsedRealtime()
        fun part(suffix:String,mode:String)=source(id).put("url","https://parts.fixture.test/case/$id-$suffix/master.m3u8?mode=$mode")
        val first=part("a","short-part").put("followingParts",JSONArray().put(part("b","healthy")))
        save("parts",play(first,http=virtualClient("parts.fixture.test"),parts=2))
    }
    @Test fun livePlaylistRefreshesAndRendersForFifteenSeconds()=runBlocking {
        val id="live-"+SystemClock.elapsedRealtime()
        val result=play(source(id,"live-window"),live=true)
        val log=JSONArray(withContext(Dispatchers.IO){URL("$base/log").readText()})
        val requests=(0 until log.length()).map{log.getJSONObject(it)}.filter{it.optString("path")=="/case/$id/playlist.m3u8"}
        assertTrue(requests.toString(),requests.size>=2)
        assertTrue(requests.toString(),requests.all{it.optInt("status")==200})
        save("live",result.put("playlistRefreshes",requests.size))
    }
    @Test fun extensionlessBrowserPreparationFeedsTheNativePlayerAndClosesResources()=runBlocking {
        org.junit.Assume.assumeTrue("The direct DI fixture uses private debug constructors; release browser acceptance runs through the signed worker SDK",app.filmmerkezi.tv.BuildConfig.DEBUG)
        val id="browser-"+SystemClock.elapsedRealtime()
        val media="https://cdn.fixture.test/case/$id/master?id=77"
        val old=NetworkPermissionGate.checker
        NetworkPermissionGate.checker={url,_->url.startsWith("https://player.fixture.test/")||url.startsWith("https://cdn.fixture.test/")}
        val captured=java.util.concurrent.CopyOnWriteArrayList<String>()
        val http=OkHttpClient.Builder().addInterceptor{chain->
            captured.add(chain.request().url.toString())
            check(chain.request().url.toString()==media)
            Response.Builder().request(chain.request()).code(200).message("Fixture").protocol(Protocol.HTTP_1_1)
                .header("Access-Control-Allow-Origin","*")
                .body("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720\nplaylist.m3u8\n".toResponseBody("application/vnd.apple.mpegurl".toMediaType())).build()
        }.build()
        val source=try {
            val service=PluginBrowserService(context,networkFactory={_,cookies->
                RecipeBrowserNetwork(permitted={it.scheme=="https"&&it.host=="cdn.fixture.test"},initialCookies=cookies,baseClient=http)
            })
            val request=JSONObject().put("url","https://player.fixture.test/watch/fixture")
                .put("document","<html><head></head><body>Local browser fixture</body></html>")
                .put("script","if(!window.sent){window.sent=true;var r=new XMLHttpRequest();r.open('GET',"+JSONObject.quote(media)+");r.send();}null")
                .put("match",JSONObject().put("hosts",JSONArray().put("cdn.fixture.test")).put("pathPrefix","/case/$id/")
                    .put("playlistFile","master").put("query",JSONObject().put("id","77")))
            JSONObject(service.call("prepare",request.toString(),mutableListOf()))
        } finally {NetworkPermissionGate.checker=old}
        assertEquals(media,source.getString("url"));assertEquals("hls",source.getString("type"))
        assertTrue(captured.contains(media));assertTrue(http.dispatcher.executorService.isShutdown)
        val mediaHttp=virtualClient("cdn.fixture.test")
        save("browser-prepare",play(source,http=mediaHttp).put("browserRequests",JSONArray(captured))
            .put("injectedBrowserHttp",true).put("workerPrepareTested",false).put("browserTransportClosed",true))
    }
}
