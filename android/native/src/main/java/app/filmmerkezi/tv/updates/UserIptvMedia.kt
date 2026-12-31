package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** A script endpoint may serve HLS without a playlist file extension. */
internal object UserIptvMedia {
    suspend fun probe(channel:LiveChannel):ResolvedSource?=withContext(Dispatchers.IO) {
        val url=UserIptvNetwork.userMediaAddress(channel.url)?:return@withContext null
        if(UserIptvParser.mediaMime(url)!=null||Regex("\\.(mp4|webm|mkv|ts|mp3|aac)$",RegexOption.IGNORE_CASE).containsMatchIn(url.encodedPath))return@withContext null
        val request=Request.Builder().url(url).header("Range","bytes=0-1023").apply{channel.requestHeaders.forEach{(key,value)->header(key,value)}}.build()
        UserIptvNetwork.userMediaClient(url).newBuilder().callTimeout(8,TimeUnit.SECONDS).build().newCall(request).execute().use { response ->
            if(!response.isSuccessful)throw DataFailure(FailureKind.HTTP,"IPTV media HTTP",httpCode=response.code)
            val bytes=ByteArray(1024)
            val count=response.body?.byteStream()?.read(bytes)?:-1
            val prefix=if(count>0)String(bytes,0,count,Charsets.UTF_8).removePrefix("\uFEFF").trimStart()else ""
            val type=when {
                prefix.startsWith("#EXTM3U")->StreamType.HLS
                prefix.startsWith("<?xml")&&prefix.contains("<MPD")||prefix.startsWith("<MPD")->StreamType.DASH
                response.header("Content-Type").orEmpty().substringBefore(';').trim().equals("video/mp4",true) ||
                    count>=8&&String(bytes,4,4,Charsets.US_ASCII)=="ftyp" -> StreamType.MP4
                prefix.startsWith("<!doctype html",true)||prefix.startsWith("<html",true) ->
                    throw DataFailure(FailureKind.UNSUPPORTED,"IPTV link returned a web page; a compatible resolver is required","iptv")
                else->return@withContext null
            }
            ResolvedSource(channel.id,channel.name,response.request.url.toString(),type,headers=channel.requestHeaders)
        }
    }
}
