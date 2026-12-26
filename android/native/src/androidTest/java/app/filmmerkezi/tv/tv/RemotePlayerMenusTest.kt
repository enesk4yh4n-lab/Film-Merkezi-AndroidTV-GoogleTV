package app.filmmerkezi.tv.tv

import android.view.*
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.PlaybackSettings
import app.filmmerkezi.tv.settings.AppSettings
import kotlinx.coroutines.*
import org.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RemotePlayerMenusTest {
    @Test fun realPlayerButtonsPanelsAndExitUseRemoteWithoutReplacingEngine()=runBlocking {
        val f=Settings110Fixture(continuous=true,resume=true);val results=JSONArray()
        val sites=app.filmmerkezi.tv.core.Sites.all
        fun key(code:Int){f.ins.sendKeyDownUpSync(code);f.ins.waitForIdleSync()}
        suspend fun check(name:String,block:suspend()->Unit){try{block();results.put(JSONObject().put("case",name).put("passed",true))}catch(e:Throwable){results.put(JSONObject().put("case",name).put("passed",false).put("error",e.toString()))}}
        suspend fun button(id:Int){
            f.waitFor(6000){f.activity.hasWindowFocus()&&f.activity.snapshotForUiTest().optBoolean("controllerVisible")}
            f.main{assertTrue(f.activity.findViewById<View>(id).requestFocus())}
            key(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        try {
            app.filmmerkezi.tv.core.Sites.installed(app.filmmerkezi.tv.core.Sites.defaults.filter{it.id==f.card.ref.siteId})
            f.start(AppSettings(entry="ASK",player=PlaybackSettings(controlsSeconds=0)))
            f.main{f.activity.findViewById<View>(R.id.tv_nav_series).requestFocus()};key(KeyEvent.KEYCODE_DPAD_CENTER);f.waitFor{f.tag(f.card.workId)!=null}
            f.main{f.tag(f.card.workId).requestFocus()};key(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor{f.activity.classicOverlayForTest()?.focusedKey()=="continue"}
            check("entry_actions_direction_and_no_early_engine") {
                assertEquals(0,f.snap().optInt("enginesCreated"));key(KeyEvent.KEYCODE_DPAD_LEFT);assertEquals("continue",f.activity.classicOverlayForTest()?.focusedKey())
                key(KeyEvent.KEYCODE_DPAD_RIGHT);assertEquals("restart",f.activity.classicOverlayForTest()?.focusedKey());key(KeyEvent.KEYCODE_DPAD_RIGHT);assertEquals("exit",f.activity.classicOverlayForTest()?.focusedKey())
                key(KeyEvent.KEYCODE_DPAD_RIGHT);assertEquals("exit",f.activity.classicOverlayForTest()?.focusedKey());key(KeyEvent.KEYCODE_DPAD_LEFT);key(KeyEvent.KEYCODE_DPAD_CENTER)
            }
            f.waitFor{f.activity.snapshotForUiTest().optBoolean("firstFrame")};val engine=f.snap().getInt("engineIdentity")
            check("local_playback_twenty_seconds") {f.waitFor(30000){f.activity.snapshotForUiTest().optLong("positionMs")>=20000};assertEquals(engine,f.snap().getInt("engineIdentity"))}
            key(KeyEvent.KEYCODE_MEDIA_PAUSE);f.waitFor{!f.activity.snapshotForUiTest().optBoolean("isPlaying")}
            val position=f.snap().getLong("positionMs")
            check("button_order_edges_skip_unavailable_episodes") {
                val ids=listOf(R.id.fm_player_rewind,androidx.media3.ui.R.id.exo_play_pause,R.id.fm_player_forward,R.id.fm_player_sources,R.id.fm_player_quality,R.id.fm_player_audio,R.id.fm_player_subtitles,R.id.fm_player_settings,R.id.fm_player_exit)
                f.main{f.activity.findViewById<View>(ids.first()).requestFocus()};key(KeyEvent.KEYCODE_DPAD_LEFT);f.main{assertEquals(ids.first(),f.activity.currentFocus?.id)}
                for(id in ids.drop(1)){key(KeyEvent.KEYCODE_DPAD_RIGHT);f.main{assertEquals(id,f.activity.currentFocus?.id)}}
                key(KeyEvent.KEYCODE_DPAD_RIGHT);f.main{assertEquals(ids.last(),f.activity.currentFocus?.id)}
                for(id in ids.dropLast(1).reversed()){key(KeyEvent.KEYCODE_DPAD_LEFT);f.main{assertEquals(id,f.activity.currentFocus?.id)}}
                assertTrue(kotlin.math.abs(f.snap().getLong("positionMs")-position)<250)
            }
            for(id in listOf(R.id.fm_player_sources,R.id.fm_player_quality,R.id.fm_player_audio,R.id.fm_player_subtitles,R.id.fm_player_settings))check("actual_panel_$id") {
                button(id);f.waitFor(6000){f.activity.playerOverlayForTest()?.hasWindowFocus()==true&&f.activity.playerOverlayForTest()?.focusedKey()!=null};val panel=f.activity.playerOverlayForTest()!!
                val selected=panel.focusedKey();assertNotNull(selected)
                key(KeyEvent.KEYCODE_DPAD_LEFT);assertEquals(selected,panel.focusedKey());key(KeyEvent.KEYCODE_DPAD_RIGHT);assertEquals(selected,panel.focusedKey())
                key(KeyEvent.KEYCODE_DPAD_DOWN);key(KeyEvent.KEYCODE_DPAD_UP);delay(80);assertNotNull(panel.focusedKey())
                key(KeyEvent.KEYCODE_BACK);f.waitFor(6000){f.activity.hasWindowFocus()&&f.activity.currentFocus?.id==id};assertEquals(engine,f.snap().getInt("engineIdentity"))
            }
            check("timebar_up_and_down_restore_opening_button") {
                f.main{assertTrue(f.activity.findViewById<View>(R.id.fm_player_audio).requestFocus())}
                key(KeyEvent.KEYCODE_DPAD_UP);f.waitFor(6000){f.activity.currentFocus?.id==androidx.media3.ui.R.id.exo_progress}
                key(KeyEvent.KEYCODE_DPAD_DOWN);f.waitFor(6000){f.activity.currentFocus?.id==R.id.fm_player_audio}
            }
            check("media_fast_forward") {
                val start=f.snap().getLong("positionMs")
                key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
                f.waitFor(6000){kotlin.math.abs(f.activity.snapshotForUiTest().optLong("positionMs")-(start+10000))<250}
            }
            check("media_rewind") {
                val start=f.snap().getLong("positionMs")
                key(KeyEvent.KEYCODE_MEDIA_REWIND)
                f.waitFor(6000){kotlin.math.abs(f.activity.snapshotForUiTest().optLong("positionMs")-(start-10000))<250}
            }
            check("media_stop_opens_exit") {
                f.waitFor(6000){f.activity.hasWindowFocus()}
                key(KeyEvent.KEYCODE_MEDIA_STOP)
                f.waitFor(6000){f.activity.snapshotForUiTest().optBoolean("exit")}
                f.waitFor(6000){f.activity.classicOverlayForTest()?.hasWindowFocus()==true}
                assertEquals("continue",f.activity.classicOverlayForTest()?.focusedKey())
            }
            check("exit_four_actions_and_cancel_restores_paused") {
                key(KeyEvent.KEYCODE_MEDIA_STOP)
                f.waitFor(5000){f.activity.classicOverlayForTest()?.hasWindowFocus()==true&&f.activity.classicOverlayForTest()?.focusedKey()=="continue"}
                for(name in listOf("restart","save","discard")){key(KeyEvent.KEYCODE_DPAD_RIGHT);assertEquals(name,f.activity.classicOverlayForTest()?.focusedKey())}
                key(KeyEvent.KEYCODE_DPAD_RIGHT);assertEquals("discard",f.activity.classicOverlayForTest()?.focusedKey());key(KeyEvent.KEYCODE_BACK);f.waitFor{!f.activity.snapshotForUiTest().optBoolean("exit")};assertFalse(f.snap().getBoolean("isPlaying"))
            }
            check("exit_button_continue_and_restart_keep_engine") {
                button(R.id.fm_player_exit);f.waitFor(6000){f.activity.classicOverlayForTest()?.hasWindowFocus()==true};key(KeyEvent.KEYCODE_DPAD_CENTER);f.waitFor(6000){f.activity.snapshotForUiTest().optBoolean("isPlaying")}
                button(R.id.fm_player_exit);f.waitFor(6000){f.activity.classicOverlayForTest()?.hasWindowFocus()==true};key(KeyEvent.KEYCODE_DPAD_RIGHT);key(KeyEvent.KEYCODE_DPAD_CENTER);f.waitFor(6000){f.activity.snapshotForUiTest().optLong("positionMs")<1500};assertEquals(engine,f.snap().getInt("engineIdentity"))
            }
            f.screenshot("remote-player-menus.png");f.stop()
        }finally{File(f.context.getExternalFilesDir(null),"remote-player-menus.json").writeText(results.toString(2));f.close();app.filmmerkezi.tv.core.Sites.installed(sites)}
        assertTrue(results.toString(2),(0 until results.length()).all{results.getJSONObject(it).getBoolean("passed")})
    }
}
