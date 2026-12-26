package app.filmmerkezi.tv.tv

import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import app.filmmerkezi.tv.updates.UserIptv
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class IptvMediaUiTest {
    private fun views(view:View):Sequence<View> = sequence {
        yield(view);if(view is ViewGroup)for(i in 0 until view.childCount)yieldAll(views(view.getChildAt(i)))
    }
    private suspend fun choice(f:Settings110Fixture,text:String,exact:Boolean=true):AccessibilityNodeInfo {
        val end=android.os.SystemClock.elapsedRealtime()+5000
        while(android.os.SystemClock.elapsedRealtime()<end){
            val nodes=f.ins.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text).orEmpty()
            nodes.firstOrNull{if(exact)it.text?.toString()?.removePrefix("✓ ")==text else it.text?.toString()?.startsWith(text)==true}?.let{return it}
            delay(100)
        }
        f.screenshot("iptv-choice-timeout.png")
        error("Missing native player choice: $text")
    }
    private fun clickChoice(node:AccessibilityNodeInfo){
        var target=node
        while(!target.isClickable&&target.parent!=null)target=target.parent
        assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
    @Test fun separateKindsSeekAndKeepTrackChoicesUntilModeChanges():Unit=runBlocking {
        val f=Settings110Fixture()
        val disk=File(f.context.cacheDir,"iptv-media-ui-${UUID.randomUUID()}.json")
        val store=UserIptv(f.context,disk)
        val sample="https://storage.googleapis.com/shaka-demo-assets/angel-one-hls/hls.m3u8"
        lateinit var screen:LiveTv
        var attached=false
        try {
            store.importFile(store.newList("Media QA"),"""
                #EXTM3U
                #EXTINF:-1 media-type="live",QA live
                $sample
                #EXTINF:-1 media-type="vod",QA movie
                $sample
                #EXTINF:-1 media-type="series",QA episode
                $sample
            """.trimIndent())
            f.start(customData=UpdateTestData.empty())
            f.main {
                val host=FrameLayout(f.activity);f.activity.setContentView(host)
                screen=LiveTv(f.activity,host,{},{},store);attached=true
                host.addView(screen,0,FrameLayout.LayoutParams(-1,-1))
            }
            fun rows()=views(screen).filter{it.tag=="live:channel"}.map{it.contentDescription.toString()}.toList()
            f.waitFor{rows()==listOf("QA live")}
            f.main{screen.findViewWithTag<View>("iptv:kind:VOD").performClick()}
            f.waitFor{rows()==listOf("QA movie")}
            f.main{views(screen).single{it.tag=="live:channel"}.performClick()}
            var player:ExoPlayer?=null
            f.waitFor(50_000){
                player=views(f.activity.window.decorView).filterIsInstance<PlayerView>().firstOrNull{it.player!=null}?.player as? ExoPlayer
                player?.playerError?.let{throw AssertionError("IPTV sample failed",it)}
                player?.let{it.currentPosition>=15_000 && it.videoDecoderCounters?.renderedOutputBufferCount?.let{n->n>0}==true}==true
            }
            f.main {
                assertTrue(player!!.isCurrentMediaItemSeekable)
                assertTrue(player!!.duration>30_000)
                assertEquals("QA movie",screen.findViewWithTag<android.widget.TextView>("live:info-title").text.toString())
                assertEquals(f.activity.getString(app.filmmerkezi.tv.R.string.iptv_media_result_count,1),screen.findViewWithTag<android.widget.TextView>("live:state").text.toString())
                player!!.seekTo(25_000)
            }
            f.waitFor{player!!.currentPosition>=27_000}
            f.main{
                screen.setFullscreenForTest(true)
                views(f.activity.window.decorView).filterIsInstance<PlayerView>().first{it.player!=null}
                    .findViewById<View>(app.filmmerkezi.tv.R.id.fm_player_subtitles).performClick()
            }
            clickChoice(choice(f,f.activity.getString(app.filmmerkezi.tv.R.string.tv_player_off)))
            f.main{
                assertTrue(androidx.media3.common.C.TRACK_TYPE_TEXT in player!!.trackSelectionParameters.disabledTrackTypes)
                views(f.activity.window.decorView).filterIsInstance<PlayerView>().first{it.player!=null}
                    .findViewById<View>(app.filmmerkezi.tv.R.id.fm_player_quality).performClick()
            }
            clickChoice(choice(f,f.activity.getString(app.filmmerkezi.tv.R.string.tv_player_auto)))
            f.main{
                views(f.activity.window.decorView).filterIsInstance<PlayerView>().first{it.player!=null}
                    .findViewById<View>(app.filmmerkezi.tv.R.id.fm_player_subtitles).performClick()
            }
            assertTrue(choice(f,f.activity.getString(app.filmmerkezi.tv.R.string.tv_player_off)).text.toString().startsWith("✓"))
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            f.main{screen.setFullscreenForTest(false)}
            f.main {
                assertSame(player,views(f.activity.window.decorView).filterIsInstance<PlayerView>().first{it.player!=null}.player)
            }
            f.screenshot("iptv-media-movie-playing.png")
            val memory=android.os.Debug.MemoryInfo().also{android.os.Debug.getMemoryInfo(it)}
            println("IPTV QA PSS KiB=${memory.totalPss}, heap max=${Runtime.getRuntime().maxMemory()}")
            f.main{screen.findViewWithTag<View>("iptv:kind:SERIES").performClick()}
            f.waitFor{rows()==listOf("QA episode")}
            f.main {
                assertFalse(views(f.activity.window.decorView).filterIsInstance<PlayerView>().any{it.player!=null})
                assertTrue(screen.findViewWithTag<View>("iptv:kind:SERIES").hasFocus())
            }
            f.screenshot("iptv-media-series.png")
        }finally{
            if(attached)f.main{screen.dispose()}
            f.close();disk.delete()
        }
    }
}
