package app.filmmerkezi.tv.tv
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.R
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class P024UiFlowTest {
 @Test fun searchSeriesOpenEpisodeAndPlayInClassicUi()=runBlocking {
  val ins=InstrumentationRegistry.getInstrumentation();val context=ins.targetContext
  val query=InstrumentationRegistry.getArguments().getString("query")?:"Arafta"
  val episodeTitle=InstrumentationRegistry.getArguments().getString("episodeTitle")?:"1. Bölüm"
  assertTrue(context.packageName.endsWith(".qa"))
  context.getSharedPreferences("interface-preferences",0).edit().putString("style","classic").putBoolean("configured",true).commit()
  val activity=ins.startActivitySync(Intent(context,TvActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as TvActivity
  fun main(block:()->Unit){var failure:Throwable?=null;ins.runOnMainSync{try{block()}catch(t:Throwable){failure=t}};failure?.let{throw it}}
  fun views(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{views(v.getChildAt(it))}else emptyList())
  fun text(value:String)=views(activity.window.decorView).filterIsInstance<TextView>().firstOrNull{it !is EditText&&it.text.toString()==value}
  suspend fun waitUntil(timeout:Long=45000,condition:()->Boolean){val end=android.os.SystemClock.elapsedRealtime()+timeout;while(android.os.SystemClock.elapsedRealtime()<end){var yes=false;main{yes=condition()};if(yes)return;delay(200)};var failure="";main{failure=activity.snapshotForUiTest().toString()+" TEXTS="+views(activity.window.decorView).filterIsInstance<TextView>().joinToString(" | "){it.text.toString()}};error(failure)}
  fun clickText(value:String){val v=checkNotNull(text(value));checkNotNull(generateSequence(v as View){it.parent as? View}.firstOrNull{it.isClickable}).performClick()}
  try{
   waitUntil{activity.findViewById<View>(R.id.tv_query)!=null}
   main{activity.findViewById<EditText>(R.id.tv_query).setText(query);activity.findViewById<View>(R.id.tv_search_submit).performClick()}
   waitUntil{text(query)!=null};main{clickText(query)}
   waitUntil{activity.snapshotForUiTest().optString("screen")=="DETAIL"&&text(episodeTitle)!=null}
   assertNotNull(text("Bölümler"))
   main{clickText(episodeTitle)}
   waitUntil(75000){activity.classicOverlayForTest()?.takeIf{it.showing}?.select("restart");activity.snapshotForUiTest().optBoolean("firstFrame")&&activity.snapshotForUiTest().optLong("positionMs")>=15000}
   var state="";main{state=activity.snapshotForUiTest().toString(2)}
   File(context.getExternalFilesDir(null),"p024-classic-ui-playback.json").writeText(state)
   ins.uiAutomation.takeScreenshot()?.let{bitmap->File(context.getExternalFilesDir(null),"p024-classic-ui.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()}
  }finally{main{activity.finish()}}
  Unit
 }
}
