package app.filmmerkezi.tv.tv

import android.content.DialogInterface
import android.view.KeyEvent
import android.view.View
import app.filmmerkezi.tv.R
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportQrTest {
    @Test fun playerExitShowsTheWholeQrAndKeepsItsFourActions() = runBlocking {
        val f = Settings110Fixture()
        try {
            f.start()
            f.play()
            val engine = f.snap().getInt("engineIdentity")
            f.main { f.activity.findViewById<View>(R.id.fm_player_exit).performClick() }
            f.waitFor(6000) {
                val overlay = f.activity.classicOverlayForTest()
                overlay?.hasWindowFocus() == true && overlay.focusedKey() == "continue"
            }
            val overlay = checkNotNull(f.activity.classicOverlayForTest())
            f.main {
                val root = overlay.navigationRootForTest()
                val qr = root.findViewWithTag<View>("support:qr")
                val visible = android.graphics.Rect()
                assertTrue(qr.getGlobalVisibleRect(visible))
                assertEquals(qr.height, visible.height())
                assertFalse(qr.isFocusable)
            }
            f.screenshot("support-player-exit.png")
            for (action in listOf("restart", "save", "discard")) {
                f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
                f.waitFor(5000) { overlay.focusedKey() == action }
            }
            f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            f.waitFor(6000) { !f.activity.snapshotForUiTest().optBoolean("exit") }
            assertEquals(engine, f.snap().getInt("engineIdentity"))
        } finally {
            f.close()
        }
    }

    @Test fun supportEntriesAndExitKeepRemoteFocusOnButtons() = runBlocking {
        val f = Settings110Fixture()
        fun key(code: Int) {
            f.ins.sendKeyDownUpSync(code)
            f.ins.waitForIdleSync()
        }
        fun visibleQr(dialog: ClassicDialog?): Boolean =
            dialog?.window?.decorView?.findViewWithTag<View>("support:qr")?.let {
                it.isShown && it.width > 0 && !it.isFocusable
            } == true
        try {
            f.start(customData = RemoteAuditData())
            f.waitFor(6000) { f.activity.hasWindowFocus() }
            f.main { assertTrue(f.activity.findViewById<View>(R.id.tv_support).requestFocus()) }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor(6000) { visibleQr(f.activity.siteDialogForTest()) }
            f.screenshot("support-window.png")
            key(KeyEvent.KEYCODE_BACK)
            f.waitFor(6000) { f.activity.hasWindowFocus() && f.activity.currentFocus?.id == R.id.tv_support }

            f.main {
                f.activity.settingsForTest()
                assertTrue(f.tag("settings-category:about").requestFocus())
            }
            for (category in listOf("about", "support")) {
                f.waitFor(6000) { f.activity.hasWindowFocus() && f.tag("settings-category:$category")?.hasFocus() == true }
                key(KeyEvent.KEYCODE_DPAD_RIGHT)
                f.waitFor(6000) { f.tag("setting:support")?.hasFocus() == true }
                key(KeyEvent.KEYCODE_DPAD_CENTER)
                f.waitFor(6000) {
                    val dialog = f.activity.settingsDialogForTest()
                    visibleQr(dialog) && dialog?.window?.decorView?.hasWindowFocus() == true
                }
                key(KeyEvent.KEYCODE_BACK)
                f.waitFor(6000) { f.activity.hasWindowFocus() && f.tag("setting:support")?.hasFocus() == true }
                key(KeyEvent.KEYCODE_DPAD_LEFT)
                f.waitFor(6000) { f.tag("settings-category:$category")?.hasFocus() == true }
                if (category == "about") key(KeyEvent.KEYCODE_DPAD_DOWN)
            }
            key(KeyEvent.KEYCODE_BACK)
            f.waitFor(6000) { f.activity.hasWindowFocus() && f.tag("settings-category:support") == null }
            key(KeyEvent.KEYCODE_BACK)
            f.waitFor(6000) {
                val dialog = f.activity.siteDialogForTest()
                visibleQr(dialog) && dialog?.getButton(DialogInterface.BUTTON_POSITIVE)?.hasFocus() == true
            }
            f.screenshot("support-app-exit.png")
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            f.waitFor(6000) { f.activity.siteDialogForTest()?.getButton(DialogInterface.BUTTON_NEGATIVE)?.hasFocus() == true }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor(6000) { f.activity.hasWindowFocus() }
            f.main {
                assertFalse(f.activity.isFinishing)
                assertEquals(R.id.tv_nav_home, f.activity.currentFocus?.id)
            }
        } finally {
            f.close()
        }
    }
}
