package app.filmmerkezi.tv.tv

import android.view.KeyEvent
import app.filmmerkezi.tv.updates.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class WithdrawalNoticeUiTest {
    @Test fun signedWithdrawalIsAcknowledgedOnceAndKeepsInstalledPackage()=runBlocking {
        val f=Settings110Fixture()
        val large=androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("largeText")=="true"
        check(f.context.packageName.endsWith(".qa"))
        val manager=DistributionManager.get(f.context)
        val original=manager.notices.value
        val folder=File(f.context.getExternalFilesDir(null),"generation-qa-withdrawal")
        try {
            manager.notices.update{NoticeState()}
            PilotWorkerTest().withSet(folder=folder) { _->
                val before=manager.store.packageSnapshot().toString()
                f.start(settings=app.filmmerkezi.tv.settings.AppSettings(entry="RESTART",largeText=large),customData=UpdateTestData.empty())
                f.main{f.activity.noticesForTest(true)}
                f.waitFor{f.activity.withdrawalPopupForTest()?.showing==true}
                val tokens=WithdrawalNotices.pending(manager.store.snapshot(),emptySet()).map{it.token}
                assertEquals(1,tokens.size)
                f.screenshot("withdrawal-notice-api${android.os.Build.VERSION.SDK_INT}${if(large)"-large"else""}.png")
                f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                f.waitFor{f.activity.withdrawalPopupForTest()==null}
                assertTrue(manager.notices.value.ignored.containsAll(tokens))
                assertEquals(before,manager.store.packageSnapshot().toString())
                f.main{f.activity.noticesForTest(false);f.activity.noticesForTest(true)}
                delay(2200)
                f.main{assertNull(f.activity.withdrawalPopupForTest())}
                assertTrue(WithdrawalNotices.pending(manager.store.snapshot(),manager.notices.value.ignored).isEmpty())
            }
        } finally {f.close();manager.notices.update{original}}
    }
}
