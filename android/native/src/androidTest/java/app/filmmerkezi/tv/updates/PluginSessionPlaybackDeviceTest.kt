package app.filmmerkezi.tv.updates

import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.NativeMainActivity
import app.filmmerkezi.tv.NetworkPermissionGate
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.URL

/** Local Media3 playback; no live website or production package is involved. */
class PluginSessionPlaybackDeviceTest {
    @Test fun workerRenewalUpdatesMediaRequestsWithoutRecreatingEngine() = runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation()
        val context=ins.targetContext
        check(context.packageName.endsWith(".qa"))
        val folder=File(context.getExternalFilesDir(null),"generation-qa-media")
        val base="http://10.0.2.2:8766"
        assertEquals("ok",withContext(Dispatchers.IO){URL("$base/health").readText()})
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
        var controller:PluginPlaybackSession?=null
        val activity=ins.startActivitySync(Intent(context,NativeMainActivity::class.java)
            .putExtra("live",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
        val originalGate=NetworkPermissionGate.checker
        fun snapshot():JSONObject {var value=JSONObject();ins.runOnMainSync{value=activity.playbackSnapshotForTest()};return value}
        try {
            PilotWorkerTest().withSet(folder=folder) { client->
                val sessions=PluginPlaybackSession(scope,claim={client.generationControl(it,true)},
                    release={client.generationControl(it,false)},pinnedRequest={token,op,id->client.callGeneration(token,op,id)})
                controller=sessions
                val case="generation-"+SystemClock.elapsedRealtime()
                val payload=JSONObject().put("site",JSONObject().put("id","generation-p002").put("name","P002 QA").put("base","https://example.com"))
                    .put("fixtureMediaUrl","$base/case/$case/master.m3u8?mode=renew-session")
                val source=client.call("generation-p002","resolver","resolve",payload)
                source.put("headers",JSONObject().put("Accept","*/*"))
                val token=source.getJSONObject("navigation").getJSONObject("pluginGeneration").getString("token")
                // Production policies intentionally reject private IPs. Only this isolated
                // local-media test disables that checker, with an exact loopback-only client.
                NetworkPermissionGate.checker=null
                val localClient=OkHttpClient.Builder().addInterceptor { chain->
                    check(chain.request().url.host=="10.0.2.2"&&chain.request().url.port==8766)
                    chain.proceed(chain.request())
                }.build()
                ins.runOnMainSync {
                    sessions.activate(source)
                    activity.startSourcesWithClientForTest(listOf(source),localClient)
                }
                var first:JSONObject?=null
                val deadline=SystemClock.elapsedRealtime()+40000
                while(SystemClock.elapsedRealtime()<deadline) {
                    delay(200)
                    val state=snapshot()
                    assertTrue(state.toString(),state.isNull("error"))
                    if(first==null&&state.optBoolean("firstFrame"))first=state
                    if(state.optBoolean("firstFrame")&&state.optBoolean("isPlaying")&&state.optLong("positionMs")>=22000)break
                }
                val last=snapshot()
                assertNotNull("Media3 did not render a frame: $last",first)
                assertTrue(last.toString(),last.optLong("positionMs")>=22000)
                assertEquals(first!!.getInt("engineIdentity"),last.getInt("engineIdentity"))
                assertEquals(1,last.getInt("engineInstancesUsed"))
                assertEquals(0,last.getInt("sourceSwitches"))
                val log=JSONArray(withContext(Dispatchers.IO){URL("$base/log").readText()})
                val requests=(0 until log.length()).map{log.getJSONObject(it)}.filter{it.optString("path").startsWith("/case/$case/")}
                assertTrue(requests.toString(),requests.any{it.optString("sessionVersion")=="3.0.0"&&it.optString("sessionHeader")=="3.0.0"})
                assertTrue(requests.toString(),requests.none{it.optInt("status")==403})
                ins.runOnMainSync {activity.stopSourcesForTest();sessions.activate(null)}
                withTimeout(10000){while(File(DistributionManager.get(context).store.directory,"generations/$token").exists())delay(100)}
                File(context.getExternalFilesDir(null),"session-playback-device-result.json").writeText(JSONObject()
                    .put("localFixture",true).put("api",android.os.Build.VERSION.SDK_INT).put("firstFrame",first)
                    .put("last",last).put("requests",JSONArray(requests)).put("leaseReleased",true).toString(2))
            }
        } finally {
            ins.runOnMainSync {controller?.activate(null);activity.stopSourcesForTest();activity.finish()}
            NetworkPermissionGate.checker=originalGate
            scope.cancel()
        }
    }
}
