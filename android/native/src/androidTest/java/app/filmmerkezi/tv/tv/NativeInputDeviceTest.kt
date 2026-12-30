package app.filmmerkezi.tv.tv

import android.os.SystemClock
import android.view.*
import android.widget.*
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.settings.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Real pointer/key injection against the unchanged native TV layout; no site/network traffic. */
class NativeInputDeviceTest {
    private fun tap(f:Settings110Fixture,view:View) {
        val at=IntArray(2);var x=0f;var y=0f
        f.main{view.getLocationOnScreen(at);x=at[0]+view.width/2f;y=at[1]+view.height/2f}
        val time=SystemClock.uptimeMillis()
        for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
            val event=MotionEvent.obtain(time,SystemClock.uptimeMillis(),action,x,y,0)
            event.source=InputDevice.SOURCE_TOUCHSCREEN
            try{f.ins.sendPointerSync(event)}finally{event.recycle()}
        }
        f.ins.waitForIdleSync()
    }

    @Test fun automaticFirstTapUsesTheHitButtonAndRemoteFocusReturns()=runBlocking {
        val f=Settings110Fixture()
        try {
            f.start(AppSettings())
            var count=0;lateinit var first:Button;lateinit var second:Button
            f.main {
                val column=LinearLayout(f.activity).apply{orientation=LinearLayout.VERTICAL}
                first=ClassicUi.button(f.activity,"First"){error("Wrong focused button clicked")}
                second=ClassicUi.button(f.activity,"Second"){count++}
                column.addView(first,LinearLayout.LayoutParams(500,100))
                column.addView(second,LinearLayout.LayoutParams(500,100))
                f.activity.setContentView(column);first.requestFocus()
            }
            f.ins.waitForIdleSync()
            tap(f,second)
            f.main{assertEquals(1,count);assertTrue(f.activity.inputController.touchPreferred);assertFalse(first.hasFocus());assertFalse(second.hasFocus())}
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            f.main{assertFalse(f.activity.inputController.touchPreferred);assertTrue(second.hasFocus());assertTrue(second.isFocusableInTouchMode)}
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            f.main{assertEquals(2,count)}
        } finally {f.close()}
    }

    @Test fun classicDialogAndSidePanelAcceptTheirFirstTouch()=runBlocking {
        val f=Settings110Fixture()
        var dialog:ClassicDialog?=null;var panel:ClassicOverlay?=null
        try {
            f.start(AppSettings(inputMode=InputMode.TOUCH))
            var chosen=-1
            f.main{dialog=ClassicDialog.Builder(f.activity).setTitle("Input fixture")
                .setSingleChoiceItems(arrayOf("One","Two","Three"),0){_,i->chosen=i}.show()}
            f.ins.waitForIdleSync()
            lateinit var target:View
            f.main{target=dialog!!.window!!.decorView.findViewWithTag("classic-dialog-row:1")}
            tap(f,target)
            f.main{assertEquals(1,chosen);dialog!!.dismiss()}
            var selected=""
            f.main{panel=ClassicOverlay(f.activity,"Panel",side=true)
                panel!!.update(listOf(ClassicRow("first","One"),ClassicRow("second","Two"))){selected=it}}
            f.ins.waitForIdleSync()
            f.main{target=panel!!.navigationRootForTest().findViewWithTag("second")}
            tap(f,target)
            f.main{assertEquals("second",selected)}
        } finally {f.main{dialog?.dismiss();panel?.close()};f.close()}
    }

    @Test fun touchScrollDoesNotActivateRowsAndTextEntryKeepsItsKeyboardFocus()=runBlocking {
        val f=Settings110Fixture()
        try {
            f.start(AppSettings(inputMode=InputMode.AUTO))
            var clicks=0;lateinit var scroll:ScrollView;lateinit var input:EditText
            f.main {
                val column=LinearLayout(f.activity).apply{orientation=LinearLayout.VERTICAL}
                input=EditText(f.activity).apply{hint="Input fixture"}
                column.addView(input,LinearLayout.LayoutParams(600,100))
                val rows=LinearLayout(f.activity).apply{orientation=LinearLayout.VERTICAL}
                repeat(30){rows.addView(ClassicUi.button(f.activity,"Row $it"){clicks++},LinearLayout.LayoutParams(600,90))}
                scroll=ScrollView(f.activity).apply{addView(rows)}
                column.addView(scroll,LinearLayout.LayoutParams(600,400));f.activity.setContentView(column)
            }
            f.ins.waitForIdleSync()
            val at=IntArray(2);f.main{scroll.getLocationOnScreen(at)}
            val start=SystemClock.uptimeMillis()
            for(i in 0..12) {
                val action=when(i){0->MotionEvent.ACTION_DOWN;12->MotionEvent.ACTION_UP;else->MotionEvent.ACTION_MOVE}
                val event=MotionEvent.obtain(start,start+i*20,action,at[0]+250f,at[1]+350f-i*22,0)
                event.source=InputDevice.SOURCE_TOUCHSCREEN
                try{f.ins.sendPointerSync(event)}finally{event.recycle()}
            }
            f.ins.waitForIdleSync()
            f.main{assertTrue(scroll.scrollY>0);assertEquals(0,clicks)}
            tap(f,input)
            f.main{assertTrue(input.hasFocus());assertTrue(input.isFocusableInTouchMode);input.setText("Türkçe arama");assertEquals("Türkçe arama",input.text.toString())}
        } finally {f.close()}
    }

    @Test fun wizardAndSettingsShareThePersistedMode()=runBlocking {
        val f=Settings110Fixture()
        try {
            UiPreferences(f.context).step(1)
            TvActivity.forceSetupForTests=true
            f.start(AppSettings(),configured=false)
            f.waitFor{f.activity.findViewById<View>(R.id.setup_input_mode)!=null}
            lateinit var control:View
            f.main{control=f.activity.findViewById(R.id.setup_input_mode);assertTrue((control as Button).text.contains(f.activity.getString(R.string.input_auto)))}
            tap(f,control)
            f.ins.waitForIdleSync()
            f.main{control=f.activity.setupView!!.inputDialogForTest()!!.window!!.decorView.findViewWithTag("classic-dialog-row:1")}
            tap(f,control)
            f.waitFor{f.repo.value.inputMode==InputMode.TOUCH}
            assertEquals(InputMode.TOUCH,SettingsRepository(f.context).value.inputMode)
            f.main{assertTrue((f.activity.findViewById<View>(R.id.setup_input_mode) as Button).text.contains(f.activity.getString(R.string.input_touch)))}
            f.screenshot("input-mode-wizard.png")
        } finally {TvActivity.forceSetupForTests=false;f.close()}
    }

    @Test fun settingsSelectionPersistsAndRemotePreferenceDoesNotSwitchOnTouch()=runBlocking {
        val f=Settings110Fixture()
        suspend fun stage(name:String,check:()->Boolean) {
            try{f.waitFor(check=check)}catch(e:Exception){throw AssertionError("Input setting stage: $name",e)}
        }
        try {
            f.start(AppSettings())
            f.main{f.activity.settingsForTest()}
            f.waitFor{f.tag("settings-category:remote")!=null}
            tap(f,f.tag("settings-category:remote"))
            f.waitFor{f.tag("setting:input-mode")!=null}
            tap(f,f.tag("setting:input-mode"))
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            stage("remote mode saved"){f.repo.value.inputMode==InputMode.REMOTE}
            assertEquals(InputMode.REMOTE,SettingsRepository(f.context).value.inputMode)
            f.screenshot("input-mode-settings.png")
            tap(f,f.tag("setting:input-mode"))
            f.main{assertFalse(f.activity.inputController.touchPreferred)}
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            f.repo.update{it.copy(inputMode=InputMode.AUTO)}
            f.waitFor{f.tag("setting:input-mode")!=null}
            tap(f,f.tag("setting:input-mode"))
            lateinit var choice:View
            f.main{choice=f.activity.settingsDialogForTest()!!.window!!.decorView.findViewWithTag("classic-dialog-row:1")}
            tap(f,choice)
            stage("touch mode saved without category jump"){f.repo.value.inputMode==InputMode.TOUCH&&f.tag("setting:input-mode")!=null}
            f.main{assertTrue(f.tag("settings-category:remote").isSelected)}
            f.screenshot("input-mode-settings.png")
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            stage("physical left returns to category"){f.tag("settings-category:remote")?.hasFocus()==true}
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            stage("physical down changes category in touch preference"){f.tag("settings-category:storage")?.isSelected==true}
        } finally {f.close()}
    }

    @androidx.annotation.OptIn(markerClass=[androidx.media3.common.util.UnstableApi::class])
    @Test fun playerTouchControlsAndTimelineKeepTheSameEngine()=runBlocking {
        val f=Settings110Fixture(continuous=true)
        fun descendants(v:View):Sequence<View> = sequence{yield(v);if(v is ViewGroup)for(i in 0 until v.childCount)yieldAll(descendants(v.getChildAt(i)))}
        try {
            f.start(AppSettings(entry="RESTART",player=app.filmmerkezi.tv.PlaybackSettings(controlsSeconds=0)))
            f.play()
            val initial=f.snap()
            lateinit var player:androidx.media3.ui.PlayerView
            f.main{player=descendants(f.activity.window.decorView).filterIsInstance<androidx.media3.ui.PlayerView>().first();player.showController()}
            f.ins.waitForIdleSync()
            tap(f,player.findViewById(androidx.media3.ui.R.id.exo_play_pause))
            f.waitFor{!f.activity.snapshotForUiTest().optBoolean("isPlaying")}
            tap(f,player.findViewById(androidx.media3.ui.R.id.exo_play_pause))
            f.waitFor{f.activity.snapshotForUiTest().optBoolean("isPlaying")}
            tap(f,player.findViewById(R.id.fm_player_quality))
            f.waitFor{!f.activity.hasWindowFocus()}
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            f.waitFor{f.activity.hasWindowFocus()}
            f.main{player.showController()}
            val bar=player.findViewById<View>(androidx.media3.ui.R.id.exo_progress)
            val at=IntArray(2);var targetX=0f;var middleY=0f
            f.main{bar.getLocationOnScreen(at);targetX=at[0]+bar.width*0.18f;middleY=at[1]+bar.height/2f}
            val start=SystemClock.uptimeMillis()
            for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP)) {
                val event=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,if(action==MotionEvent.ACTION_DOWN)targetX-20 else targetX,middleY,0)
                event.source=InputDevice.SOURCE_TOUCHSCREEN
                try{f.ins.sendPointerSync(event)}finally{event.recycle()}
            }
            f.waitFor{f.activity.snapshotForUiTest().optLong("positionMs")>8000}
            val after=f.snap()
            f.waitFor(25000){f.activity.snapshotForUiTest().optLong("positionMs")>=after.getLong("positionMs")+15000}
            assertEquals(initial.getInt("engineIdentity"),f.snap().getInt("engineIdentity"))
            f.screenshot("input-mode-player.png")
        } finally {f.close()}
    }
}
