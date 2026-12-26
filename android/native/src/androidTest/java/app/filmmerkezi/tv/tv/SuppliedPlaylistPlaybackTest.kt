package app.filmmerkezi.tv.tv

import android.widget.FrameLayout
import androidx.media3.common.MediaItem
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.updates.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SuppliedPlaylistPlaybackTest {
 @Test fun representativeMediaSamplesRenderAndAdvance():Unit=runBlocking {
  val f=Settings110Fixture();val context=f.context
  val input=File(context.getExternalFilesDir(null),"revision-inputs")
  val sampleFile=androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("sampleFile")
  val results=JSONArray();var player:ExoPlayer?=null
  try {
   f.start(customData=UpdateTestData.empty())
   val video=withContext(Dispatchers.Main){PlayerView(f.activity).apply{useController=false;f.activity.setContentView(this)}}
   for(file in input.listFiles().orEmpty().filter{it.extension=="m3u"&&(sampleFile==null||it.name==sampleFile)}.sortedBy{it.name}) {
    val parsed=withContext(Dispatchers.Default){UserIptvParser.playlist(file.readText(),"qa-"+file.name,file.name)}
    val candidates=if(file.name=="power-sinema.m3u")listOf("Oppenheimer","Alien Abduction","Taxi 4","Alien Sniperess").mapNotNull{name->parsed.channels.firstOrNull{it.name.contains(name,true)}}
      else {
       val names=when(file.name){"16501-kanal.m3u"->listOf("TRT 1 (1440p)","8NTV (1080p)");"geil_playlist.m3u"->listOf("4K TR: TRT 1 HD (1)","4K TR: NTV HD (1)");else->listOf("TRT 1","NTV")}
       names.mapNotNull{name->parsed.channels.firstOrNull{it.name==name}}
      }
    for(channel in candidates) {
     val row=JSONObject().put("file",file.name).put("name",channel.name).put("firstFrame",false).put("advanced15s",false)
     try {
      val source=IptvEmbeddedSources.resolve(context,channel.url)?:UserIptvMedia.probe(channel)
      val url=requireNotNull(UserIptvNetwork.userMediaAddress(source?.url?:channel.url))
      val base=UserIptvNetwork.userMediaClient(url)
      val http=if(source?.sessionCookies?.isNotEmpty()==true)base.newBuilder().cookieJar(app.filmmerkezi.tv.SessionCookies(Contracts.source(source))).build()else base
      val factory=OkHttpDataSource.Factory(http).setDefaultRequestProperties(channel.requestHeaders+source?.headers.orEmpty()+
       (if(source?.userAgent?.isNotBlank()==true)mapOf("User-Agent" to source.userAgent)else emptyMap())+
       (if(source?.referer?.isNotBlank()==true)mapOf("Referer" to source.referer)else emptyMap()))
      val item=MediaItem.Builder().setUri(url.toString())
      (if(source?.type==StreamType.HLS)androidx.media3.common.MimeTypes.APPLICATION_M3U8 else UserIptvParser.mediaMime(url))?.let(item::setMimeType)
      f.main{player=ExoPlayer.Builder(f.activity).setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build();video.player=player;player!!.setMediaItem(item.build());player!!.prepare();player!!.play()}
      var firstPosition:Long?=null
      withTimeout(40_000){while(true){
       val done=withContext(Dispatchers.Main){
        player!!.playerError?.let{throw it}
        val frames=player!!.videoDecoderCounters?.renderedOutputBufferCount?:0
        val absolute=player!!.currentPosition+player!!.currentTimeline.getWindow(player!!.currentMediaItemIndex,androidx.media3.common.Timeline.Window()).positionInFirstPeriodMs
        if(frames>0&&firstPosition==null)firstPosition=absolute
        val advance=absolute-(firstPosition?:absolute)
        row.put("durationMs",player!!.duration).put("positionMs",player!!.currentPosition).put("advanceMs",advance).put("frames",frames).put("firstFrame",frames>0)
        frames>1&&advance>=15_000
       };if(done)break;delay(200)
      }}
      if(file.name=="power-sinema.m3u")assertTrue("Expected a film, not a short clip",withContext(Dispatchers.Main){player!!.duration>60_000})
      row.put("advanced15s",true)
     }catch(e:Exception){row.put("error",e.javaClass.simpleName).put("causeTypes",JSONArray(generateSequence<Throwable>(e){it.cause}.map{it.javaClass.simpleName}.toList()));if(e is DataFailure)row.put("http",e.httpCode?:JSONObject.NULL)
      if(e is androidx.media3.common.PlaybackException)row.put("mediaError",e.errorCodeName)
      generateSequence<Throwable>(e){it.cause}.filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.let{row.put("http",it.responseCode)}}
     finally{f.main{video.player=null;player?.release();player=null};results.put(row)
      File(context.getExternalFilesDir(null),if(sampleFile==null)"supplied-playlist-playback.json"else"powersinema-playback.json").writeText(results.toString(2))}
    }
   }
   assertEquals(if(sampleFile==null)5 else 1,results.let{(0 until it.length()).map{n->it.getJSONObject(n).getString("file")}.distinct().size})
  }finally {f.main{player?.release()};f.close()}
 }
}
