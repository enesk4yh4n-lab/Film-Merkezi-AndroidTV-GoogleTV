package app.filmmerkezi.tv.tv

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.Assert.*
import org.json.JSONObject
import java.io.File

/** Uses only platform accessibility APIs, so R8 names and test hooks are irrelevant. */
class P024ReleaseUiTest {
 @Test fun installedShrunkApkSearchToPlayback()=runBlocking {
  val ins=InstrumentationRegistry.getInstrumentation();val c=ins.targetContext;assertTrue(c.packageName.endsWith(".qa"))
  ins.startActivitySync(Intent().setClassName(c.packageName,"app.filmmerkezi.tv.tv.TvActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
  fun nodes(n:AccessibilityNodeInfo?):List<AccessibilityNodeInfo> = if(n==null)emptyList() else listOf(n)+(0 until n.childCount).flatMap{nodes(n.getChild(it))}
  fun all()=nodes(ins.uiAutomation.rootInActiveWindow)
  fun text(s:String)=all().firstOrNull{it.text?.toString()==s&&it.className?.toString()!="android.widget.EditText"}
  fun click(n:AccessibilityNodeInfo){check(generateSequence(n){it.parent}.first{it.isClickable}.performAction(AccessibilityNodeInfo.ACTION_CLICK))}
  suspend fun waitFor(ms:Long=45000,p:()->Boolean){val end=SystemClock.elapsedRealtime()+ms;while(SystemClock.elapsedRealtime()<end){if(p())return;delay(250)};error(all().mapNotNull{it.text}.joinToString(" | "))}
  waitFor{all().any{it.viewIdResourceName?.endsWith(":id/tv_query")==true}}
  val query=all().first{it.viewIdResourceName?.endsWith(":id/tv_query")==true}
  assertTrue(query.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply{putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,"Arafta")}))
  click(all().first{it.viewIdResourceName?.endsWith(":id/tv_search_submit")==true})
  waitFor{text("Arafta")!=null};click(text("Arafta")!!)
  waitFor{text("1. Bölüm")!=null};click(text("1. Bölüm")!!)
  waitFor(75000){text("Baştan başlat")?.let(::click);all().any{val desc=it.contentDescription?.toString().orEmpty();desc.contains("Duraklat",true)||desc.contains("Pause",true)}}
  var start=0L;var end=0L;val limit=SystemClock.elapsedRealtime()+30000
  while(SystemClock.elapsedRealtime()<limit){
   // Reveal controls without seeking; accessibility focus does not change playback.
   ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
   delay(300)
   val value=all().firstOrNull{it.viewIdResourceName?.endsWith(":id/exo_position")==true}?.text?.toString()
   val seconds=value?.split(':')?.mapNotNull{it.toLongOrNull()}?.fold(0L){a,b->a*60+b}?:0L
   if(start==0L&&seconds>0)start=seconds
   end=seconds
   if(start>0&&end-start>=15)break
   delay(1000)
  }
  assertTrue("Position did not advance: $start → $end",start>0&&end-start>=15)
  File(c.getExternalFilesDir(null),"p024-shrunk-ui.json").writeText(JSONObject().put("startSeconds",start).put("endSeconds",end).put("advancedSeconds",end-start).toString(2))
  ins.uiAutomation.takeScreenshot()?.let{b->File(c.getExternalFilesDir(null),"p024-shrunk-ui.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}
  Unit
 }
}
