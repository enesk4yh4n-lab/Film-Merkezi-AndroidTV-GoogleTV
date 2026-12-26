package app.filmmerkezi.tv.tv

import app.filmmerkezi.tv.updates.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

/** Hold verification past the notification timer to reproduce a slow installed-set boot. */
class UpdateRestartUiTest {
    @org.junit.Test fun restartProgressHasIndeterminateSpinner() {
        androidx.test.core.app.ActivityScenario.launch(TvActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dialog = RestartProgress.show(activity)
                try {
                    check(dialog.isShowing)
                    val body = dialog.findViewById<android.view.ViewGroup>(android.R.id.content)
                        .getChildAt(0) as android.widget.LinearLayout
                    check((body.getChildAt(0) as android.widget.ProgressBar).isIndeterminate)
                    check((body.getChildAt(1) as android.widget.TextView).text ==
                        activity.getString(app.filmmerkezi.tv.R.string.updates_restarting))
                } finally {
                    dialog.dismiss()
                }
            }
        }
    }

    @org.junit.Test fun slowVerificationDoesNotOfferAnotherRestart()=runBlocking {
        val f=Settings110Fixture()
        val manager=DistributionManager.get(f.context)
        val original=manager.store.snapshot()
        try{
            manager.store.commit{it.remove("pending");it.remove("installJob");it.remove("needsBoot");it.put("bootPending",true)}
            manager.restartPromptShown=false
            f.start(customData=UpdateTestData.empty())
            f.main{f.activity.noticesForTest()}
            delay(3500)
            check(!manager.restartPromptShown){"Verification incorrectly offered a second restart"}
            check(!manager.applyPreparedPlugins()){"Verification was treated as a fresh apply"}
            f.main{f.activity.settingsForTest();f.tag("settings-category:updates").requestFocus()}
            f.waitFor{f.activity.updateCenterForTest()?.keys()?.contains("install-job")==true}
            f.main{
                val center=checkNotNull(f.activity.updateCenterForTest())
                check(!center.row("install-job").enabled)
                check(f.activity.settingsDialogForTest()?.isShowing!=true)
            }
            f.screenshot("restart-verifying.png")
            manager.store.commit{it.put("bootPending",false)}
            f.waitFor{f.activity.updateCenterForTest()?.keys()?.contains("install-job")==false}
            delay(2500)
            check(!manager.restartPromptShown)
            check(!manager.applyPreparedPlugins()){"Accepted boot incorrectly applied again"}
            File(f.context.getExternalFilesDir(null),"restart-phase-test.json").writeText(JSONObject()
                .put("heldVerificationMs",3500).put("repeatPrompt",false).put("verificationRowDisabled",true)
                .put("acceptedApply",false).put("packagesPreserved",original.getJSONObject("packages").toString()==manager.store.snapshot().getJSONObject("packages").toString()).toString(2))
        }finally{
            f.main{f.activity.noticesForTest(false)}
            manager.store.commit{state->val keys=state.keys().asSequence().toList();keys.forEach{state.remove(it)};original.keys().forEach{state.put(it,original.get(it))}}
            f.close()
        }
    }
}
