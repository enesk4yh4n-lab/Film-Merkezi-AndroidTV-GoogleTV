package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.DataFailure
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File

class PlaylistSourceDiagnosticsTest {
 @Test fun providerFailuresAreReportedSeparatelyFromImport():Unit=runBlocking {
  val context=InstrumentationRegistry.getInstrumentation().targetContext
  val root=File(context.getExternalFilesDir(null),"revision-inputs");val results=JSONArray()
  for(name in listOf("geil_playlist.m3u","power-sinema.m3u")) {
   val parsed=UserIptvParser.playlist(File(root,name).readText(),"qa-"+name,name)
   val channel=parsed.channels.first{if(name.startsWith("power"))it.name.contains("Oppenheimer",true)else it.name=="4K TR: TRT 1 HD (1)"}
   val row=JSONObject().put("file",name)
   try {
    val source=IptvEmbeddedSources.resolve(context,channel.url)?:UserIptvMedia.probe(channel)
    row.put("resolved",source!=null).put("playbackTested",false)
   }catch(e:Exception) {
    row.put("error",e.javaClass.simpleName).put("redirectPolicy",e.message?.contains("redirect",true)==true)
     .put("causeTypes",JSONArray(generateSequence<Throwable>(e){it.cause}.map{it.javaClass.simpleName}.toList()))
     .put("frames",JSONArray(e.stackTrace.take(8).map{it.className+":"+it.lineNumber}))
    if(e is DataFailure)row.put("http",e.httpCode?:JSONObject.NULL).put("kind",e.kind.name)
   }
   results.put(row)
  }
  File(context.getExternalFilesDir(null),"playlist-source-diagnostics.json").writeText(results.toString(2))
 }
}
