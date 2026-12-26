package app.filmmerkezi.tv.tv

import android.content.Context
import android.net.Uri
import android.webkit.*
import android.widget.FrameLayout
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EmbeddedLifecycleTest {
    /** Real WebViews; synthetic request callbacks, no live site or network traffic. */
    private class Probe(context:Context,val emitMedia:Boolean,val mainFrameFailure:Boolean=false):WebView(context){
        lateinit var client:WebViewClient
        var destroyed=false
        override fun setWebViewClient(value:WebViewClient){client=value;super.setWebViewClient(value)}
        override fun loadUrl(url:String){if(emitMedia||mainFrameFailure)post{val request=object:WebResourceRequest{
            override fun getUrl()=Uri.parse("https://media.example/hls/videos/1/master.m3u8?t=fixture")
            override fun isForMainFrame()=mainFrameFailure
            override fun isRedirect()=false
            override fun hasGesture()=false
            override fun getMethod()="GET"
            override fun getRequestHeaders()=emptyMap<String,String>()
        };if(mainFrameFailure)client.onReceivedHttpError(this,request,WebResourceResponse("text/plain","UTF-8",503,"Fixture",emptyMap(),java.io.ByteArrayInputStream(byteArrayOf())))
            else client.shouldInterceptRequest(this,request)}}
        override fun destroy(){destroyed=true;super.destroy()}
    }
    @Test fun successAndCancellationAlwaysDetachAndDestroy()=runBlocking {
        val f=Settings110Fixture()
        try{
            f.start(customData=UpdateTestData.empty())
            withContext(Dispatchers.Main){
                val host=FrameLayout(f.activity)
                val decor=f.activity.window.decorView as android.view.ViewGroup
                decor.addView(host,android.view.ViewGroup.LayoutParams(-1,-1))
                try{
                val policy=checkNotNull(EmbeddedPlaybackPolicy.fromManifest(JSONObject("""{
                    "browserPlaybackOrigin":"https://player.example",
                    "embeddedPlayback":{"profile":"jwplayer-hls-v1","mediaOrigins":["https://media.example"],"mediaPathPrefix":"/hls/videos/","playlistQuery":"t"}}
                """)))
                val ref=ContentRef("fixture","https://site.example/film/",ContentKind.MOVIE)
                val option=SourceOption("fixture",ref,"Fixture","https://player.example/v/abc123")
                repeat(10){
                    lateinit var view:Probe
                    val source=EmbeddedHlsPlayback.resolve(host,option,policy){Probe(it,true).also{p->view=p}}
                    assertNotNull(source);assertTrue(view.destroyed);assertNull(view.parent);assertEquals(0,host.childCount)
                }
                lateinit var cancelled:Probe
                val created=CompletableDeferred<Unit>()
                val job=launch{EmbeddedHlsPlayback.resolve(host,option,policy){Probe(it,false).also{p->cancelled=p;created.complete(Unit)}}}
                created.await();job.cancelAndJoin()
                assertTrue(cancelled.destroyed);assertNull(cancelled.parent);assertEquals(0,host.childCount)
                lateinit var failed:Probe
                assertNull(EmbeddedHlsPlayback.resolve(host,option,policy){Probe(it,false,true).also{p->failed=p}})
                assertTrue(failed.destroyed);assertNull(failed.parent);assertEquals(0,host.childCount)
                lateinit var expired:Probe
                assertNull(EmbeddedHlsPlayback.resolve(host,option,policy,timeoutMs=100){Probe(it,false).also{p->expired=p}})
                assertTrue(expired.destroyed);assertNull(expired.parent);assertEquals(0,host.childCount)
                }finally{decor.removeView(host)}
            }
        }finally{f.close()}
    }
}
