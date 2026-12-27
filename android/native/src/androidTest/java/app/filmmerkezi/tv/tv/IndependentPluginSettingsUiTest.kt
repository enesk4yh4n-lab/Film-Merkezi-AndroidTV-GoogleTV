package app.filmmerkezi.tv.tv

import android.content.DialogInterface
import android.view.KeyEvent
import android.widget.EditText
import app.filmmerkezi.tv.updates.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class IndependentPluginSettingsUiTest {
    @Test fun manifestSettingsUseClassicControlsAndKeepRemoteFocus()=runBlocking {
        val f=Settings110Fixture()
        val large=androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("largeText")=="true"
        check(f.context.packageName.endsWith(".qa"))
        val folder=File(f.context.getExternalFilesDir(null),"services-qa-assets-preferences")
        PilotWorkerTest().withSet(folder=folder) { _->
            val manager=DistributionManager.get(f.context)
            val installed=manager.inventory().providers.single().active!!
            val preferences=PluginPreferences(f.context,installed.key,installed.module.serviceContract.settings)
            preferences.set("preferTurkish",true)
            preferences.set("profile","auto")
            var panel:DistributionPanel?=null
            try {
                f.start(settings=app.filmmerkezi.tv.settings.AppSettings(entry="RESTART",largeText=large),customData=UpdateTestData.empty())
                f.main { f.activity.settingsForTest() }
                f.waitFor { f.tag("settings-category:updates")!=null }
                f.main { f.tag("settings-category:updates").requestFocus() }
                f.waitFor { f.activity.updateCenterForTest()?.keys()?.contains(installed.key)==true }
                f.main { f.activity.updateCenterForTest()!!.select(installed.key) }
                f.waitFor { f.activity.updateCenterForTest()?.actionKeys()?.contains("plugin-settings")==true }
                f.main { f.activity.updateCenterForTest()!!.select("plugin-settings") }
                f.waitFor { f.activity.updateCenterForTest()?.keys()==listOf("preferTurkish","profile","account") }
                f.main {
                    panel=SettingsScreen::class.java.getDeclaredField("updates").apply{isAccessible=true}.get(f.activity.settingsScreen) as DistributionPanel
                    panel!!.view.requestKey("preferTurkish")
                }
                val p=checkNotNull(panel)
                f.waitFor { p.view.keys()==listOf("preferTurkish","profile","account")&&f.tag("updates:preferTurkish")?.hasFocus()==true }
                f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                f.waitFor { p.view.row("preferTurkish").description==f.activity.getString(app.filmmerkezi.tv.R.string.settings_off)&&f.tag("updates:preferTurkish")?.hasFocus()==true }
                assertFalse(preferences.values().getBoolean("preferTurkish"))
                f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                f.waitFor { f.tag("updates:profile")?.hasFocus()==true }
                fun dialog():ClassicDialog?=DistributionPanel::class.java.getDeclaredField("dialog").apply{isAccessible=true}.get(p) as? ClassicDialog
                f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                f.waitFor { dialog()?.isShowing==true }
                f.main { dialog()!!.choose(1) }
                f.waitFor { p.view.row("profile").description=="Elle"&&f.tag("updates:profile")?.hasFocus()==true }
                f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                f.waitFor { f.tag("updates:account")?.hasFocus()==true }
                f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                f.waitFor { dialog()?.isShowing==true }
                f.main {
                    dialog()!!.window!!.decorView.findViewWithTag<EditText>("plugin-setting-input").setText("demo")
                    dialog()!!.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
                }
                f.waitFor { p.view.row("account").description=="••••••"&&f.tag("updates:account")?.hasFocus()==true }
                assertEquals("demo",preferences.values().getString("account"))
                f.screenshot("independent-plugin-settings-api${android.os.Build.VERSION.SDK_INT}${if(large)"-large"else""}.png")
            } finally { f.main { panel?.dispose() };f.close() }
        }
    }
}
