package app.filmmerkezi.tv.tv

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.updates.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.io.File

class SiteCodeUiTest {
    @Test fun siteManagementShowsPackageCodes()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("siteCodes")=="yes")
        val f=Settings110Fixture();check(f.context.packageName=="app.filmmerkezi.tv.qa")
        ModuleRuntime.register(DistributionManager.get(f.context).store.snapshot())
        fun texts(v:View):String=when(v){is TextView->v.text.toString();is ViewGroup->(0 until v.childCount).joinToString(" "){texts(v.getChildAt(it))};else->""}
        try {
            f.start(customData=UpdateTestData.empty());f.waitFor{f.activity.hasWindowFocus()}
            f.main{f.activity.settingsForTest();f.tag("settings-category:catalog").performClick()}
            f.waitFor{f.tag("setting:site-management")!=null}
            f.main{f.tag("setting:site-management").performClick()}
            f.waitFor{f.activity.settingsDialogForTest()?.isShowing==true}
            f.main{
                val dialog=f.activity.settingsDialogForTest()!!
                val visible=texts(dialog.window!!.decorView)
                @Suppress("UNCHECKED_CAST")
                val choices=ClassicDialog::class.java.getDeclaredField("choices").apply{isAccessible=true}.get(dialog)as List<String>
                assertTrue(choices.contains("P009"));assertTrue(choices.contains("P022"));assertTrue(choices.all{it.matches(Regex("P[0-9]{3}"))})
                assertFalse(visible.contains("HDFilmDelisi"));assertFalse(visible.contains("Dizipal"));assertFalse(visible.contains("https://"))
                dialog.choose(choices.indexOf("P009"))
            }
            f.waitFor{f.activity.settingsDialogForTest()?.window?.decorView?.findViewWithTag<View>("site-manager-name")!=null}
            f.main{val code=f.activity.settingsDialogForTest()!!.window!!.decorView.findViewWithTag<TextView>("site-manager-name");assertEquals("P009",code.text.toString());assertFalse(code.isEnabled)}
            f.screenshot("site-codes-editor.png")
            File(f.context.getExternalFilesDir(null),"site-codes-results.txt").writeText("PASS: management P009/P022 codes, no names/URLs in list, fixed P009 code in editor")
        }finally{f.close()}
    }
}
