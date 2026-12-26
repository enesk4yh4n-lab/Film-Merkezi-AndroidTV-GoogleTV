package app.filmmerkezi.tv.tv
import android.content.Intent
import android.widget.FrameLayout
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.NativeMainActivity
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

@androidx.media3.common.util.UnstableApi
class P024PlaybackTest {
 @Test fun namedStoryArchivePagination()=runBlocking {
  val context=InstrumentationRegistry.getInstrumentation().targetContext
  assertTrue(context.packageName.endsWith(".qa"));app.filmmerkezi.tv.updates.ModuleRuntime.prepare(context)
  val provider=CatalogRepository(ProviderNetwork(context)).provider("izle7")
  val parent=provider.search("Kalp Gözü",null).cards.single()
  val first=provider.episodeArchive(parent,null)
  assertEquals(32,first.cards.size);assertTrue(first.cards.all{it.ref.kind==ContentKind.EPISODE&&it.episodeNumber==null})
  val second=provider.episodeArchive(parent,checkNotNull(first.next))
  assertTrue(second.cards.isNotEmpty());assertTrue(first.cards.map{it.ref.id}.intersect(second.cards.map{it.ref.id}.toSet()).isEmpty())
  File(context.getExternalFilesDir(null),"p024-story-pages.json").writeText(JSONObject().put("first",first.cards.size).put("second",second.cards.size).put("unique",true).put("inventedNumbers",false).toString(2))
 }
 @Test fun officialDailymotionSessionThenExoPlayer()=runBlocking {
  val ins=InstrumentationRegistry.getInstrumentation();val context=ins.targetContext
  assertTrue(context.packageName.endsWith(".qa"))
  val original=NetworkPermissionGate.checker
  val denied=java.util.concurrent.ConcurrentLinkedQueue<String>()
  app.filmmerkezi.tv.updates.ModuleRuntime.prepare(context)
  val gate=checkNotNull(NetworkPermissionGate.checker)
  NetworkPermissionGate.checker={url,use->val yes=gate(url,use);if(!yes)denied.add(url);yes}
  val activity=ins.startActivitySync(Intent(context,NativeMainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
  try{
   val page=InstrumentationRegistry.getArguments().getString("page")?:"https://www.izle7.com/kanal7/izle-82001-arafta-100-bolum-final-21-nisan-sali.html"
   val site=Sites.get("izle7")
   assertEquals("P024",Sites.displayCode(site.id))
   val provider=CatalogRepository(ProviderNetwork(context)).provider(site.id)
   val matches=provider.search("Arafta",null)
   assertTrue(matches.cards.isNotEmpty()&&matches.cards.all{it.ref.kind==ContentKind.SERIES})
   if(page.contains("arafta")) {
    val episodes=provider.episodes(matches.cards.single())
    assertEquals(100,episodes.size)
    assertEquals((1..100).toList(),episodes.map{it.number.number}.sorted())
    assertTrue(episodes.all{it.card.ref.kind==ContentKind.EPISODE&&!it.card.title.contains("fragman",true)})
   }
   val detail=provider.detail(Card(ContentRef(site.id,page,ContentKind.EPISODE),"Bölüm"))
   assertNotNull(detail.card.seriesRef)
   val option=detail.options.single()
   val policy=checkNotNull(Sites.embeddedPlayback(site.id))
   val host=withContext(Dispatchers.Main){FrameLayout(context).also{(activity.window.decorView as ViewGroup).addView(it,ViewGroup.LayoutParams(-1,-1))}}
   val source=withContext(Dispatchers.Main){EmbeddedHlsPlayback.resolve(host,option,policy)}
   File(context.getExternalFilesDir(null),"p024-resolve.json").writeText(JSONObject().put("resolved",source!=null).put("deniedHosts",denied.toList()).put("mediaHost",source?.url?.let{android.net.Uri.parse(it).host}).toString(2))
   assertNotNull("Official session produced no HLS; denied=$denied",source)
   File(context.getExternalFilesDir(null),"p024-resolved-source.json").writeText(Contracts.source(source!!).toString(2))
   ins.runOnMainSync{val m=activity.javaClass.declaredMethods.single{it.name.startsWith("startSourcesWithClientForTest")};m.isAccessible=true;m.invoke(activity,listOf(Contracts.source(source!!)),NetworkPermissionGate.client(OkHttpClient(),"playback"))}
   val end=android.os.SystemClock.elapsedRealtime()+60000;var state=JSONObject()
   while(android.os.SystemClock.elapsedRealtime()<end){delay(500);ins.runOnMainSync{state=activity.playbackSnapshotForTest()};if(state.optBoolean("firstFrame")&&state.optLong("positionMs")>=15000||!state.isNull("error"))break}
   File(context.getExternalFilesDir(null),"p024-playback.json").writeText(state.toString(2))
   assertTrue(state.toString(),state.optBoolean("firstFrame"));assertTrue(state.toString(),state.optLong("positionMs")>=15000)
  }finally{File(context.getExternalFilesDir(null),"p024-denied.json").writeText(org.json.JSONArray(denied.toList()).toString(2));ins.runOnMainSync{activity.finish()};NetworkPermissionGate.checker=original}
 }
}
