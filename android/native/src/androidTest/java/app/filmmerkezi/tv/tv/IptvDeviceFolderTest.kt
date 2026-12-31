package app.filmmerkezi.tv.tv

import android.os.Environment
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.updates.UserIptv
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class IptvDeviceFolderTest {
    @Test fun folderAndSingleFileFallbackCanBrowseOutsideDownloads():Unit=runBlocking {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT<=28)
        for(choice in listOf(R.string.iptv_select_folder,R.string.iptv_select_file)) {
            val f=Settings110Fixture()
            val name=requireNotNull(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("outsideFolder"))
            require(name.matches(Regex("FM-folder-[a-f0-9-]+")))
            val root=File(Environment.getExternalStorageDirectory(),name)
            val store=UserIptv.get(f.context)
            try {
                f.ins.uiAutomation.executeShellCommand("pm grant ${f.context.packageName} android.permission.READ_EXTERNAL_STORAGE").close()
                f.waitFor{f.context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)==android.content.pm.PackageManager.PERMISSION_GRANTED}
                val nested=File(root,"Arsiv")
                check(nested.isDirectory&&File(nested,"$name.m3u").isFile){"Host-created outside-Downloads fixture missing"}
                f.start();f.waitFor{f.activity.hasWindowFocus()}
                f.main{f.activity.settingsForTest();f.tag("settings-category:iptv").performClick()}
                f.waitFor{f.tag("setting:iptv-lists")!=null}
                f.main{f.tag("setting:iptv-lists").performClick()}
                suspend fun click(label:String) {
                    println("Folder QA click: $label")
                    try {withTimeout(8000){
                        while(true) {
                            val nodes=f.ins.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label).orEmpty()
                            val node=nodes.firstOrNull{it.text?.toString()?.removePrefix("\u203a  ")==label}
                            val target=generateSequence(node){it.parent}.firstOrNull{it.isClickable}
                            if(target?.performAction(AccessibilityNodeInfo.ACTION_CLICK)==true)break
                            if(label==name) {
                                fun scroll(node:AccessibilityNodeInfo?):Boolean {
                                    if(node==null)return false
                                    if(node.isScrollable&&node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))return true
                                    return (0 until node.childCount).any{scroll(node.getChild(it))}
                                }
                                scroll(f.ins.uiAutomation.rootInActiveWindow)
                            }
                            delay(250)
                        }
                    }}catch(e:kotlinx.coroutines.TimeoutCancellationException){
                        f.screenshot("folder-qa-failure.png")
                        throw AssertionError("Folder action unavailable: $label",e)
                    }
                }
                click(f.activity.getString(R.string.iptv_add_list));click(f.activity.getString(R.string.iptv_add_file))
                click(f.activity.getString(choice))
                click(name);click("Arsiv")
                assertTrue(f.ins.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("excluded.txt").orEmpty().isEmpty())
                click("$name.m3u");click(f.activity.getString(R.string.live_apply))
                f.waitFor{store.state.value.lists.any{it.name==name&&it.playlistCacheKey.isNotEmpty()}}
                assertEquals(1,store.indexedPlaylistCount(store.state.value.lists.first{it.name==name}))
            }finally {
                store.state.value.lists.firstOrNull{it.name==name}?.let{store.remove(it.id)}
                f.close()
                check(root.parentFile.canonicalFile==Environment.getExternalStorageDirectory().canonicalFile&&root.name==name)
            }
        }
    }
}
