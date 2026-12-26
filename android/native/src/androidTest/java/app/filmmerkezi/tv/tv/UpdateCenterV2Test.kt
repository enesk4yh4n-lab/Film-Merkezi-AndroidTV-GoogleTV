package app.filmmerkezi.tv.tv

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.updates.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/** Local signed metadata only: no site/player requests, no production application data. */
class UpdateCenterV2Test {
    @Suppress("UNCHECKED_CAST")
    @Test fun singlePackagesPolicyAndRemoteFocus()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("updateCenterV2")=="yes")
        val f=Settings110Fixture();check(f.context.packageName=="app.filmmerkezi.tv.qa")
        val singleton=DistributionManager::class.java.getDeclaredField("singleton").apply{isAccessible=true}
        val previous=DistributionManager.get(f.context);val saved=previous.store.snapshot()
        var mode="offline";val requests=java.util.Collections.synchronizedList(mutableListOf<String>())
        val folder=File(f.context.getExternalFilesDir(null),"update-center-v2-transport").canonicalFile
        val http=OkHttpClient.Builder().addInterceptor{chain->
            val url=chain.request().url;requests.add(url.toString())
            Thread.sleep(120)
            val relative=when{
                url.toString()==DistributionManager.APP_ROOT+"update.json"->"application.json"
                url.toString()==DistributionManager.APP_ROOT+"update.sig"->"application.sig"
                url.host=="unified-local.invalid"->{
                    if(mode=="offline")throw IOException("Local fixture offline")
                    when(url.encodedPath.removePrefix("/")){
                        UpdateProtocol.INDEX->"fixtures/center-index.json"
                        UpdateProtocol.INDEX.removeSuffix(".json")+".sig"->"fixtures/center-index.sig"
                        else->url.encodedPath.removePrefix("/")
                    }
                }
                else->throw IOException("Unexpected network request")
            }
            val file=File(folder,relative).canonicalFile;check(file.path.startsWith(folder.path+File.separator)&&file.isFile)
            val raw=if(mode=="tamper"&&relative=="network-policy/4/network-policy.json")"{}".toByteArray()else file.readBytes()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("QA fixture").body(raw.toResponseBody()).build()
        }.build()
        val m=DistributionManager(f.context,UpdateTransport(f.context,http));singleton.set(null,m)
        val status=DistributionManager::class.java.getDeclaredField("state").apply{isAccessible=true}.get(m)as MutableStateFlow<DistributionStatus>
        status.value=DistributionStatus(checkedAt=System.currentTimeMillis())
        val installer=PackageInstaller(m)
        val results=org.json.JSONArray()
        fun passed(name:String){results.put(name)}
        fun center()=checkNotNull(f.activity.updateCenterForTest())
        fun panel():DistributionPanel {
            val screen=TvActivity::class.java.getDeclaredField("settingsScreen").apply{isAccessible=true}.get(f.activity)
            return SettingsScreen::class.java.getDeclaredField("updates").apply{isAccessible=true}.get(screen)as DistributionPanel
        }
        suspend fun focus(key:String){f.main{center().requestKey(key)};f.waitFor{f.tag("updates:$key")?.hasFocus()==true}}
        fun press(key:Int){f.ins.sendKeyDownUpSync(key);f.ins.waitForIdleSync()}
        fun texts(view:View):String=when(view){is TextView->view.text.toString();is ViewGroup->(0 until view.childCount).joinToString(" "){texts(view.getChildAt(it))};else->""}
        suspend fun finishStaged(){
            f.main{panel().dialogForTest()?.dismiss()}
            if(!m.store.snapshot().has("pending"))installer.stageReady(requireAll=true)
            installer.activate()
            // Boot itself is covered separately. Keep this metadata/UI test in one process.
            m.store.commit{it.remove("needsBoot");it.put("bootPending",false)}
            m.restartPromptShown=true
            f.main{panel().dialogForTest()?.dismiss();panel().open()}
        }
        suspend fun confirmInstall(){
            f.waitFor{panel().dialogForTest()?.isShowing==true}
            f.main{
                val dialog=panel().dialogForTest()!!
                assertFalse(texts(dialog.window!!.decorView).contains("çözümleyiciler otomatik"))
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            }
            f.waitFor{!m.pluginInstall.value.busy&&m.store.hasInstallJob}
            assertEquals(1,installer.jobSummary().total)
            finishStaged()
        }
        try{
            f.start(customData=UpdateTestData.empty());f.waitFor{f.activity.hasWindowFocus()}
            f.main{f.activity.settingsForTest();f.tag("settings-category:updates").requestFocus()}
            f.waitFor{center().keys().size==20}
            press(KeyEvent.KEYCODE_DPAD_RIGHT);f.waitFor{f.tag("updates:application")?.hasFocus()==true}
            press(KeyEvent.KEYCODE_DPAD_DOWN);f.waitFor{f.tag("updates:policy")?.hasFocus()==true}
            press(KeyEvent.KEYCODE_DPAD_DOWN);f.waitFor{f.activity.currentFocus?.tag.toString().endsWith("/p002")}
            press(KeyEvent.KEYCODE_DPAD_UP);f.waitFor{f.tag("updates:policy")?.hasFocus()==true}
            passed("dpad_cards_policy_list_and_back")
            requests.clear();focus("application");press(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor{m.status.value.appCheck==CheckState.CURRENT&&!m.status.value.busy}
            assertEquals(2,requests.size);assertTrue(requests.all{it.startsWith(DistributionManager.APP_ROOT)})
            f.waitFor{f.tag("updates:application")?.hasFocus()==true}
            passed("app_check_does_not_wait_for_repository_and_keeps_focus")
            focus("policy");press(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor{m.networkPolicyStatus().state==PolicyState.FAILED&&!m.status.value.busy}
            assertEquals("3",m.networkPolicyStatus().revisions)
            f.waitFor{f.tag("updates:policy")?.hasFocus()==true}
            f.main{assertTrue(texts(f.tag("updates:policy-status")).contains("kayıtlı liste"))}
            passed("offline_policy_preserves_cache_and_retry_focus")
            mode="tamper";press(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor{m.status.value.busy}
            f.waitFor{m.networkPolicyStatus().state==PolicyState.FAILED&&!m.status.value.busy}
            assertEquals("3",m.networkPolicyStatus().revisions)
            mode="ok";press(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor{m.status.value.busy}
            f.waitFor{m.networkPolicyStatus().state==PolicyState.UPDATED&&!m.status.value.busy}
            assertEquals("4",m.networkPolicyStatus().revisions)
            requests.clear();press(KeyEvent.KEYCODE_DPAD_CENTER)
            f.waitFor{m.status.value.busy}
            f.waitFor{m.networkPolicyStatus().state==PolicyState.CURRENT&&!m.status.value.busy}
            assertEquals(2,requests.size) // Index + signature; identical CDN list is not downloaded again.
            passed("tamper_rejected_policy_update_visible_and_unchanged_download_skipped")
            val key=m.catalog().plugins.single{it.entry.id=="p002"}.key
            f.waitFor{center().row(key).description.contains("0.0.2")}
            f.main{center().select(key)};confirmInstall()
            assertEquals("0.0.2",m.inventory().providers.single{it.current.module.id=="p002"}.current.module.version)
            passed("update_is_one_p_package")
            f.waitFor{center().keys().contains(key)};f.main{center().select(key)}
            f.waitFor{center().actionKeys().contains("remove")};f.main{center().select("remove")}
            f.waitFor{panel().dialogForTest()?.isShowing==true}
            f.main{panel().dialogForTest()!!.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()}
            f.waitFor{m.store.snapshot().has("pending")};finishStaged()
            assertEquals(19,m.inventory().providers.size);assertEquals("4",m.networkPolicyStatus().revisions)
            passed("remove_is_one_p_package_and_keeps_shared_policy")
            f.waitFor{center().keys().contains(key)};f.main{center().select(key)};confirmInstall()
            assertEquals(20,m.inventory().providers.size)
            assertTrue(m.inventory().providers.all{it.resolvers.isEmpty()})
            passed("install_is_one_p_package_without_r_rows")
            f.screenshot("update-center-v2.png")
            File(f.context.getExternalFilesDir(null),"update-center-v2-results.json").writeText(results.toString(2))
        }finally{
            f.close()
            previous.store.commit{s->s.keys().asSequence().toList().forEach(s::remove);saved.keys().forEach{k->s.put(k,saved.get(k))}}
            singleton.set(null,previous);ModuleRuntime.register(saved)
        }
    }
}
