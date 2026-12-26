package app.filmmerkezi.tv.updates

import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import app.filmmerkezi.tv.NativeMainActivity
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(markerClass=[androidx.media3.common.util.UnstableApi::class])
class UnifiedRuntimeSmokeTest {
    @Test fun installedSinglePackageResolverAndMediaGate()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("unifiedRuntimeSmoke")=="yes")
        val ins=InstrumentationRegistry.getInstrumentation();val context=ins.targetContext
        check(context.packageName=="app.filmmerkezi.tv.qa")
        val folder=File(context.getExternalFilesDir(null),"unified-qa-repository").canonicalFile
        val local=OkHttpClient.Builder().addInterceptor{chain->
            var rel=chain.request().url.encodedPath.removePrefix("/")
            if(rel==UpdateProtocol.INDEX)rel="fixtures/media-test-index.json"
            if(rel==UpdateProtocol.INDEX.removeSuffix(".json")+".sig")rel="fixtures/media-test-index.sig"
            val file=File(folder,rel).canonicalFile
            check(chain.request().url.host=="unified-local.invalid"&&file.path.startsWith(folder.path+File.separator))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("QA fixture")
                .body(file.readBytes().toResponseBody()).build()
        }.build()
        val manager=DistributionManager(context,UpdateTransport(context,local))
        manager.trust(manager.probe("https://unified-local.invalid/${UpdateProtocol.INDEX}"))
        ModuleRuntime.register(manager.store.snapshot())
        val state=manager.store.snapshot()
        val modules=PackageSets.validate(state,state.getJSONObject("packages"),46,android.os.Build.VERSION.SDK_INT)
        assertEquals(20,modules.size)
        val worker=PluginWorkerClient(context,manager)
        try {
            val module=modules.values.first{it.id=="p006"}
            val site=PluginWire.site(module.site!!)
            val option=SourceOption("denied-fixture",ContentRef(site.id,site.base+"/fixture.htm"),"Denied fixture","https://unlisted.invalid/master.m3u8")
            try {
                worker.call(site.id,"resolver","resolve",JSONObject().put("site",module.site).put("option",Contracts.option(option)))
                fail("Unlisted media must fail")
            } catch(e:DataFailure){assertEquals(FailureKind.ACCESS,e.kind);assertEquals("network-policy",e.stage)}
        } finally {worker.stop()}
        val activity=ins.startActivitySync(Intent(context,NativeMainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val firstFrame=CountDownLatch(1)
        var error:String?=null
        var player:ExoPlayer?=null
        try {
            val mediaClient=NetworkPermissionGate.client(OkHttpClient(),"playback")
            ins.runOnMainSync {
                val view=PlayerView(activity)
                activity.setContentView(view)
                player=ExoPlayer.Builder(activity).setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(mediaClient))).build().also{p->
                    view.player=p
                    p.addListener(object:Player.Listener {
                        override fun onRenderedFirstFrame(){firstFrame.countDown()}
                        override fun onPlayerError(e:androidx.media3.common.PlaybackException){error=e.toString();firstFrame.countDown()}
                    })
                    p.setMediaItem(MediaItem.fromUri("https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4"))
                    p.prepare();p.play()
                }
            }
            assertTrue("First frame timed out",firstFrame.await(30,TimeUnit.SECONDS))
            assertNull(error)
            val start=SystemClock.elapsedRealtime();var position=0L
            while(SystemClock.elapsedRealtime()-start<16000){
                ins.runOnMainSync{position=player!!.currentPosition}
                assertNull(error);SystemClock.sleep(500)
            }
            assertTrue("Playback did not advance: $position",position>=15000)
            File(context.getExternalFilesDir(null),"unified-runtime-smoke.json").writeText(JSONObject()
                .put("api",android.os.Build.VERSION.SDK_INT).put("abi",android.os.Build.SUPPORTED_ABIS.first())
                .put("packageCount",modules.size).put("firstFrame",true).put("positionMs",position)
                .put("media","public-reference-sample-not-site-playback").toString(2))
            val ui=app.filmmerkezi.tv.tv.UiPreferences(context)
            if(!ui.configured)check(ui.classic())
        } finally {ins.runOnMainSync{player?.release();activity.finish()}}
    }
}
