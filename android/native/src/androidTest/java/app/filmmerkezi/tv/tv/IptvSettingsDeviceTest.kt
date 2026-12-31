package app.filmmerkezi.tv.tv

import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.os.Environment
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.settings.AppSettings
import app.filmmerkezi.tv.updates.UserIptv
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class IptvSettingsDeviceTest {
    @Test fun missingSystemPickerOpensReadableLocation(): Unit = runBlocking {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        val fileName = args.getString("fallbackPlaylist")
        org.junit.Assume.assumeNotNull(fileName)
        val fixture = Settings110Fixture()
        val appFile = if (android.os.Build.VERSION.SDK_INT > 28) {
            File(checkNotNull(fixture.context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)), requireNotNull(fileName))
                .apply { writeText("#EXTM3U\n#EXTINF:-1,Example\nhttps://example.org/live.m3u8\n") }
        } else null
        try {
            fixture.start()
            fixture.waitFor { fixture.activity.hasWindowFocus() }
            fixture.main {
                fixture.activity.settingsForTest()
                fixture.tag("settings-category:iptv").performClick()
            }
            fixture.waitFor { fixture.tag("setting:iptv-lists") != null }
            fixture.main { fixture.tag("setting:iptv-lists").performClick() }
            val automation = fixture.ins.uiAutomation
            suspend fun click(text: String) = withTimeout(8_000) {
                while (automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)
                        ?.firstOrNull { it.text?.toString() == text && it.isClickable }
                        ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) delay(100)
            }
            click(fixture.activity.getString(R.string.iptv_add_list))
            click(fixture.activity.getString(R.string.iptv_add_file))
            for (choice in listOf(R.string.iptv_select_folder, R.string.iptv_select_file)) {
                click(fixture.activity.getString(choice))
                click(requireNotNull(fileName))
                withTimeout(8_000) {
                    while (automation.rootInActiveWindow
                            ?.findAccessibilityNodeInfosByText(fixture.activity.getString(R.string.iptv_name))
                            .orEmpty().isEmpty()) delay(100)
                }
                fixture.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                withTimeout(8_000) {
                    while (automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(fileName).orEmpty().isEmpty()) delay(100)
                }
                fixture.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            }
        } finally {
            appFile?.delete()
            fixture.close()
        }
    }

    @Test fun fileBrowserFiltersAndImportsPlaylist(): Unit = runBlocking {
        val fixture = Settings110Fixture()
        val name = "QA IPTV ${System.nanoTime()}"
        val dir = checkNotNull(fixture.context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS))
        val playlist = File(dir, "$name.M3U8").apply {
            writeText("#EXTM3U\n#EXTINF:-1,Example\nhttps://example.org/live.m3u8\n")
        }
        val excluded = File(dir, "$name.txt").apply { writeText("not a playlist") }
        val store = UserIptv.get(fixture.context)
        try {
            fixture.start()
            fixture.waitFor { fixture.activity.hasWindowFocus() }
            fixture.main {
                fixture.activity.settingsForTest()
                fixture.tag("settings-category:iptv").performClick()
            }
            fixture.waitFor { fixture.tag("setting:iptv-lists") != null }
            fixture.main { fixture.tag("setting:iptv-lists").performClick() }
            val automation = fixture.ins.uiAutomation
            suspend fun click(label: String) = withTimeout(8_000) {
                while (automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)
                        ?.firstOrNull { it.text?.toString() == label && it.isClickable }
                        ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) delay(100)
            }
            click(fixture.activity.getString(R.string.iptv_add_list))
            click(fixture.activity.getString(R.string.iptv_add_file))
            click(fixture.activity.getString(R.string.iptv_app_files))
            withTimeout(8_000) {
                while (automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(playlist.name).orEmpty().isEmpty()) delay(100)
            }
            assertTrue(automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(excluded.name).orEmpty().isEmpty())
            click(playlist.name)
            click(fixture.activity.getString(R.string.live_apply))
            withTimeout(8_000) {
                while (store.state.value.lists.none { it.name == name && it.playlistCacheKey.isNotEmpty() }) delay(100)
            }
            org.junit.Assert.assertEquals(1,store.indexedPlaylistCount(store.state.value.lists.first{it.name==name}))
        } finally {
            store.state.value.lists.firstOrNull { it.name == name }?.let { store.remove(it.id) }
            playlist.delete()
            excluded.delete()
            fixture.close()
        }
    }

    @Test fun addListUsesOneRowAndRestoresFocus(): Unit = runBlocking {
        val fixture = Settings110Fixture()
        val large = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("largeText") == "true"
        try {
            fixture.start(AppSettings(largeText = large))
            fixture.waitFor { fixture.activity.hasWindowFocus() }
            fixture.main {
                fixture.activity.settingsForTest()
                fixture.tag("settings-category:iptv").performClick()
            }
            fixture.waitFor { fixture.tag("setting:iptv-lists") != null }
            fixture.main { fixture.tag("setting:iptv-lists").performClick() }
            val automation = fixture.ins.uiAutomation
            fun s(id: Int) = fixture.activity.getString(id)
            fun key(code: Int) = fixture.ins.sendKeyDownUpSync(code)
            suspend fun focused(label: Int) = withTimeout(8_000) {
                while (automation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                        ?.text?.toString() != s(label)) delay(100)
            }
            focused(R.string.iptv_add_list)
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            focused(R.string.iptv_github_tab)
            val root = checkNotNull(automation.rootInActiveWindow)
            assertFalse(root.findAccessibilityNodeInfosByText(s(R.string.iptv_github_general)).isEmpty())
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            withTimeout(8_000) {
                while (automation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                        ?.className != "android.widget.EditText") delay(100)
            }
            val field = checkNotNull(automation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))
            assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "TRT")
            }))
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            focused(R.string.iptv_github_submit)
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            withTimeout(8_000) {
                while (automation.rootInActiveWindow?.findAccessibilityNodeInfosByText("TRT ·").orEmpty().isEmpty()) delay(100)
            }
            key(KeyEvent.KEYCODE_DPAD_UP)
            focused(R.string.iptv_github_tab)
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            focused(R.string.iptv_add_address)
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            focused(R.string.iptv_add_file)
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            focused(R.string.iptv_select_folder)
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            focused(R.string.iptv_select_file)
            key(KeyEvent.KEYCODE_BACK)
            focused(R.string.iptv_add_file)
            key(KeyEvent.KEYCODE_DPAD_UP)
            val back = checkNotNull(automation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))
            assertTrue(back.contentDescription.toString() == s(R.string.tv_back))
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            focused(R.string.iptv_add_list)
            key(KeyEvent.KEYCODE_BACK)
            fixture.waitFor { fixture.tag("setting:iptv-lists")?.hasFocus() == true }
        } finally {
            fixture.close()
        }
    }
}
