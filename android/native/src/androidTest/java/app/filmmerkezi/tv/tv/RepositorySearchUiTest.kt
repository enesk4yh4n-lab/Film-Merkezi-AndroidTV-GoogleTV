package app.filmmerkezi.tv.tv

import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.*
import android.widget.EditText
import android.widget.TextView
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.settings.AppSettings
import app.filmmerkezi.tv.updates.CheckState
import app.filmmerkezi.tv.updates.DistributionManager
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Explicit live probe of the real native Options flow; no site or playback traffic. */
class RepositorySearchUiTest {
    @Test fun liveFeedAndDefaultRepositoryAreReachable()=runBlocking<Unit> {
        val fixture=Settings110Fixture()
        val manager=DistributionManager.get(fixture.context)
        val report=JSONObject().put("packageName",fixture.context.packageName)
            .put("androidApi",android.os.Build.VERSION.SDK_INT).put("installedCode",manager.installedCode)
        val repository="enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV-Eklentiler"
        try{
            fixture.start(AppSettings(),UpdateTestData.empty())
            fixture.main{fixture.activity.settingsForTest();fixture.tag("settings-category:updates").requestFocus()}
            fixture.waitFor{fixture.activity.hasWindowFocus()&&fixture.tag("updates:application")?.isClickable==true}
            var checkingShown=false
            fixture.main{
                val status=fixture.tag("updates:application-status") as TextView
                val checking=fixture.activity.getString(R.string.updates_app_checking)
                status.addTextChangedListener(object:TextWatcher {
                    override fun beforeTextChanged(text:CharSequence?,start:Int,count:Int,after:Int)=Unit
                    override fun onTextChanged(text:CharSequence?,start:Int,before:Int,count:Int){
                        if(text?.toString()==checking)checkingShown=true
                    }
                    override fun afterTextChanged(text:Editable?)=Unit
                })
                fixture.tag("updates:application").requestFocus()
            }
            fixture.waitFor{fixture.tag("updates:application")?.hasFocus()==true}
            val checkedAt=manager.status.value.checkedAt
            fixture.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            fixture.waitFor(30_000){
                assertEquals("Focus must stay on the app update action", "updates:application", fixture.activity.currentFocus?.tag)
                manager.status.value.checkedAt>checkedAt&&fixture.tag("updates:application").isClickable
            }
            val app=manager.status.value
            report.put("check",app.appCheck.name).put("appError",app.appError).put("availableCode",app.release?.code?:JSONObject.NULL)
                .put("signedFeedCode",manager.store.snapshot().optInt("appHighestCode"))
            fixture.main{
                val message=(fixture.tag("updates:application-status") as TextView).text.toString()
                val expected=if(app.appCheck==CheckState.AVAILABLE)
                    fixture.activity.getString(R.string.updates_version_available,app.release?.name.orEmpty())
                else fixture.activity.getString(R.string.updates_app_current)
                report.put("checkingShown",checkingShown).put("appStatusText",message).put("focusAfterCheck",fixture.activity.currentFocus?.tag)
                assertTrue(report.toString(),message.startsWith(expected))
                assertTrue(report.toString(),checkingShown)
            }
            fixture.screenshot("updates-live-app-result.png")
            fun center()=checkNotNull(fixture.activity.updateCenterForTest())
            fixture.main{center().select("repositories")}
            fixture.waitFor{center().keys().contains("search")||center().actionKeys().contains("add")}
            if(center().actionKeys().contains("add"))fixture.main{center().select("add")}
            fixture.main{center().select("search")}
            fixture.waitFor(36_000){
                center().keys().contains(repository)||center().actionKeys().contains("retry")||
                    center().actionKeys().contains("refresh")
            }
            fixture.main{
                report.put("repositoryFound",center().keys().contains(repository))
                report.put("searchStatus",(fixture.tag("updates:status") as android.widget.TextView).text.toString())
            }
            assertTrue(report.toString(),report.optBoolean("repositoryFound"))
            assertTrue(report.toString(),app.appCheck in setOf(CheckState.CURRENT,CheckState.AVAILABLE))
        }finally{
            File(fixture.context.getExternalFilesDir(null),"updates-live-connectivity.json").writeText(report.toString(2))
            fixture.close()
        }
    }

    @Test fun setupSearchFocusesVerifiedRepositoryAndCanSkipByRemote()=runBlocking<Unit> {
        val f=Settings110Fixture()
        val expected="updates:enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV-Eklentiler"
        fun press(code:Int)=f.ins.sendKeyDownUpSync(code)
        val store=DistributionManager.get(f.context).store
        val repositoryCount=store.repositoryCount
        try {
            check(UiPreferences(f.context).step(2))
            TvActivity.forceSetupForTests=true
            f.start(AppSettings(),UpdateTestData.empty(),configured=false)
            f.waitFor(35000){f.activity.currentFocus?.tag==expected}
            f.screenshot("setup-repository-results.png")
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            f.waitFor{f.activity.currentFocus?.tag==expected}
            press(KeyEvent.KEYCODE_DPAD_UP)
            f.waitFor{f.tag("updates:back")?.hasFocus()==true}
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            f.waitFor{f.activity.currentFocus?.tag==expected}
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            f.waitFor{f.tag("updates:edit")?.hasFocus()==true}
            repeat(4){press(KeyEvent.KEYCODE_DPAD_RIGHT)}
            f.waitFor{f.tag("updates:setup-skip")?.hasFocus()==true}
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor{UiPreferences(f.context).step==3}
            assertEquals(repositoryCount,store.repositoryCount)
        }finally{
            TvActivity.forceSetupForTests=false
            f.close()
        }
    }

    @Test fun defaultSearchVerifiesAndroidRepositoryAndCanBeCancelled()=runBlocking<Unit> {
        val f=Settings110Fixture();val result=JSONObject();val manager=DistributionManager.get(f.context)
        val packagesBefore=manager.store.snapshot().getJSONObject("packages").toString()
        val repositoriesBefore=manager.store.repositoryCount
        val expected="enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV-Eklentiler"
        val choices=listOf("search","search-user","address")
        fun center()=checkNotNull(f.activity.updateCenterForTest())
        fun press(code:Int)=f.ins.sendKeyDownUpSync(code)
        try {
            f.start(AppSettings(),UpdateTestData.empty())
            f.main{f.activity.findViewById<View>(R.id.tv_nav_about).performClick()}
            f.waitFor{f.tag("settings-category:updates")!=null}
            f.main{f.tag("settings-category:updates").requestFocus()}
            f.waitFor{f.activity.updateCenterForTest()?.actionKeys()?.contains("repositories")==true}
            f.main{center().select("repositories")}
            f.waitFor{center().keys()==choices||center().actionKeys().contains("add")}
            if(center().actionKeys().contains("add"))f.main{center().select("add")}
            f.waitFor{center().keys()==choices}
            f.main{center().select("search");assertEquals(View.VISIBLE,f.tag("updates:loading").visibility);assertNull(f.activity.settingsDialogForTest())}
            // Back cancels pending network work and cannot be overwritten by a late reply.
            press(KeyEvent.KEYCODE_BACK)
            f.waitFor{center().keys()==choices}
            delay(800)
            f.main{assertEquals(choices,center().keys());assertEquals(View.GONE,f.tag("updates:loading").visibility)}
            result.put("cancelledSearchKeepsParent",true)
            val started=SystemClock.elapsedRealtime()
            f.main{center().select("search")}
            f.waitFor(35000){center().keys().contains(expected)}
            result.put("liveSearchMs",SystemClock.elapsedRealtime()-started).put("verifiedResults",center().keys().filter{it.contains('/')})
            f.main{assertEquals(View.GONE,f.tag("updates:loading").visibility);assertFalse(center().keys().any{it.contains("Tizen")});center().requestKey(expected)}
            f.waitFor{f.tag("updates:$expected")?.hasFocus()==true}
            f.screenshot("repository-search-results.png")
            f.main{center().select("edit")}
            f.waitFor{f.activity.settingsDialogForTest()?.isShowing==true}
            f.main{val input=f.activity.settingsDialogForTest()!!.findViewById<View>(android.R.id.content).findViewWithTag<EditText>("updates:input");assertEquals("film-merkezi",input.text.toString())}
            press(KeyEvent.KEYCODE_BACK)
            f.main{center().select(expected)}
            f.waitFor{f.activity.settingsDialogForTest()?.isShowing==true}
            f.screenshot("repository-search-trust.png")
            press(KeyEvent.KEYCODE_BACK)
            f.waitFor{f.activity.settingsDialogForTest()?.isShowing!=true&&center().keys().contains(expected)}
            assertEquals(packagesBefore,manager.store.snapshot().getJSONObject("packages").toString())
            assertEquals(repositoriesBefore,manager.store.repositoryCount)
            result.put("trustRequiresConfirmation",true)
            f.main{center().requestKey(expected)}
            f.waitFor{f.tag("updates:$expected")?.hasFocus()==true}
            press(KeyEvent.KEYCODE_DPAD_UP)
            f.waitFor{f.tag("updates:back")?.hasFocus()==true}
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor{center().keys()==choices}
            f.waitFor{f.tag("updates:search")?.hasFocus()==true}
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor(3000){center().keys().contains(expected)}
            result.put("cachedSearchWorks",true)
            f.main{center().select("refresh");f.tag("updates:back").performClick()}
            f.waitFor{center().keys()==choices}
            delay(300)
            f.main{assertEquals(choices,center().keys())}
            result.put("refreshCanBeCancelled",true).put("passed",true)
        }finally{File(f.context.getExternalFilesDir(null),"repository-search-ui.json").writeText(result.toString(2));f.close()}
    }
}
