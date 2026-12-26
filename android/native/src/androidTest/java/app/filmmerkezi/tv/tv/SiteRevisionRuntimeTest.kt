package app.filmmerkezi.tv.tv

import android.widget.FrameLayout
import androidx.media3.ui.PlayerView
import app.filmmerkezi.tv.PlaybackSession
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.updates.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SiteRevisionRuntimeTest {
    @Test fun installChangedStandaloneAdaptersAndPlayCurrentP013():Unit=runBlocking {
        val f=Settings110Fixture()
        val context=f.context
        val root=File(context.getExternalFilesDir(null),"revision-addons").canonicalFile
        val http=OkHttpClient.Builder().addInterceptor{chain->
            val request=chain.request()
            require(request.url.host=="qa-site-revision.invalid")
            val file=File(root,request.url.encodedPath.removePrefix("/")).canonicalFile
            require(file.path.startsWith(root.path+File.separator)&&file.isFile)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Local QA")
                .body(file.readBytes().toResponseBody()).build()
        }.build()
        val manager=DistributionManager(context,UpdateTransport(context,http))
        val probe=manager.probe("https://qa-site-revision.invalid/"+UpdateProtocol.INDEX)
        assertTrue(probe.index.packages.none{it.id in setOf("p016","p017","p018","p022")})
        manager.trust(probe)
        val repo=probe.fingerprint+"/"+probe.index.id
        val installer=PackageInstaller(manager)
        check(context.packageName.endsWith(".qa.iptv"))
        installer.clearPending()
        val installed=manager.store.snapshot().optJSONObject("packages")?:JSONObject()
        for(key in installed.keys().asSequence().toList()) {
            val module=UpdateProtocol.module(installed.getJSONObject(key).getString("manifest").toByteArray())
            if(module.id in setOf("p004","p013","p023")&&!key.startsWith(probe.fingerprint+"/"))installer.remove(key)
        }
        if(manager.store.snapshot().optJSONObject("pending")!=null)installer.activate()
        val plan=installer.planBatch(listOf("p004","p013","p023").map{repo to it},"Local QA")
        installer.install(plan);installer.activate()
        manager.store.commit{if(it.optBoolean("needsBoot")){it.remove("needsBoot");it.put("bootPending",true)}}
        val worker=PluginWorkerClient(context,manager)
        val original=PluginGateway.remote
        val result=JSONObject()
        var session:PlaybackSession?=null
        val sessionScope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        val status=AtomicInteger();val closed=AtomicInteger()
        val leases=PluginPlaybackSession(sessionScope,{site,op,id->
            worker.call(site,"site",op,JSONObject().put("site",PluginWire.site(Sites.get(site))).put("sessionId",id))
            if(op=="sessionStatus")status.incrementAndGet()
            if(op=="sessionClose")closed.incrementAndGet()
        })
        try {
            worker.verifyBoot();ModuleRuntime.register(manager.store.snapshot())
            PluginGateway.remote={site,type,op,payload->worker.call(site,type,op,payload)}
            for(candidate in plan) {
                val expected=mapOf("p004" to "https://filmizlefull.click","p013" to "https://dizifilmnow.com","p023" to "https://dizi91.life")
                assertEquals(expected[candidate.manifest.id],candidate.manifest.site!!.getString("base"))
                worker.probe(candidate.identity,JSONObject().put("site",candidate.manifest.site))
            }
            // These domains are checked separately; HTTP access errors are recorded, never counted as playback.
            for(code in listOf("p004","p023")) {
                val target=plan.single{it.manifest.id==code}.manifest.site!!
                try {
                    val response=worker.call(target.getString("id"),"site","browse",JSONObject().put("site",target).put("kind","MOVIE"))
                    result.put(code,JSONObject().put("catalogCards",PluginWire.page(response).cards.size).put("playbackTested",false))
                }catch(e:DataFailure){result.put(code,JSONObject().put("errorKind",e.kind.name).put("http",e.httpCode?:JSONObject.NULL).put("playbackTested",false))}
            }
            val site=requireNotNull(plan.single{it.manifest.id=="p013"}.manifest.site)
            fun input()=JSONObject().put("site",site)
            val page=PluginWire.page(worker.call("filmizlebabam","site","search",input().put("query","Oppenheimer")))
            val card=page.cards.first{it.ref.pageUrl.endsWith("/oppenheimer")}
            val detail=PluginWire.detail(worker.call("filmizlebabam","site","detail",input().put("card",Contracts.card(card))))
            assertTrue(detail.options.isNotEmpty());assertTrue(detail.card.originalTitle.isNotBlank())
            val raw=worker.call("filmizlebabam","site","resolve",input().put("option",Contracts.option(detail.options.first())))
            assertTrue(PluginWire.source(raw).sessionCookies.any{it.name=="movie_viewer"})
            f.start(customData=UpdateTestData.empty())
            f.main {
                val host=FrameLayout(f.activity);val video=PlayerView(f.activity).apply{useController=false}
                host.addView(video,FrameLayout.LayoutParams(-1,-1));f.activity.setContentView(host)
                session=PlaybackSession(f.activity,object:PlaybackSession.Listener {
                    override fun onEngineChanged(player:androidx.media3.exoplayer.ExoPlayer?){video.player=player}
                    override fun onMessage(resource:Int,label:String){}
                    override fun onActiveSource(source:JSONObject?){leases.activate(source)}
                })
                session!!.start(listOf(raw),ProviderNetwork(f.activity).client)
            }
            try { f.waitFor(120_000){
                session!!.player?.playerError?.let{throw AssertionError("P013 media failed",it)}
                session!!.player?.let{it.currentPosition>=15_000&&it.videoDecoderCounters?.renderedOutputBufferCount?.let{n->n>0}==true}==true
            }} catch(e:Exception) {
                f.main {result.put("p013Diagnostic",session!!.snapshot())}
                File(context.getExternalFilesDir(null),"site-revision-failure.json").writeText(result.toString(2))
                throw e
            }
            f.main {result.put("p013",JSONObject().put("search",page.cards.size).put("options",detail.options.size)
                .put("positionMs",session!!.player!!.currentPosition).put("renderedFrames",session!!.player!!.videoDecoderCounters!!.renderedOutputBufferCount)
                .put("statusPolls",status.get()).put("validSessionCookie",true))}
            assertTrue("Provider session must remain alive",status.get()>0)
            f.screenshot("p013-native-playback.png")
            f.main{session!!.close();session=null}
            withTimeout(9000){while(closed.get()==0)delay(100)}
            result.getJSONObject("p013").put("closed",true)
            File(context.getExternalFilesDir(null),"site-revision-runtime.json").writeText(result.toString(2))
        }finally {
            session?.let{f.main{it.close()}};leases.activate(null);sessionScope.cancel()
            PluginGateway.remote=original;worker.stop();f.close()
        }
    }
}
