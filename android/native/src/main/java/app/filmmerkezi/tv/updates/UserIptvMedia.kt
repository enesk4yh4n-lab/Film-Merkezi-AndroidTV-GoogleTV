package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** User initiated, bounded container inspection. No catalogue-wide network scan. */
internal object UserIptvMedia {
    data class Inspection(val url:String,val format:IptvMediaFormat)
    private data class Cached(val at:Long,val value:Inspection?)
    private val cache=object:LinkedHashMap<String,Cached>(32,0.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Cached>?)=size>32
    }
    suspend fun inspect(channel:LiveChannel,network:OkHttpClient?=null):Inspection? {
        val url=UserIptvNetwork.userMediaAddress(channel.url)?:return null
        if(UserIptvParser.mediaMime(url)!=null||Regex("\\.(mp4|webm|mkv|ts|mp3|aac)$",RegexOption.IGNORE_CASE).containsMatchIn(url.encodedPath))return null
        val headers=IptvRequestHeaders.build(channel)
        val key=UpdateProtocol.sha((url.toString()+headers.toSortedMap().toString()).toByteArray())
        if(network==null)synchronized(cache){cache[key]?.takeIf{System.nanoTime()-it.at<30_000_000_000L}?.let{return it.value}}
        val request=Request.Builder().url(url).apply{headers.forEach{(k,v)->header(k,v)}}
            .header("Range","bytes=0-${IptvMediaSignature.PREFIX_BYTES-1}").build()
        val http=(network?:UserIptvNetwork.userMediaClient(url)).newBuilder().callTimeout(8,TimeUnit.SECONDS).build()
        val value=suspendCancellableCoroutine<Inspection?> { result ->
            val call=http.newCall(request)
            result.invokeOnCancellation{call.cancel()}
            call.enqueue(object:Callback {
                override fun onFailure(call:Call,e:IOException){if(result.isActive)result.resumeWithException(e)}
                override fun onResponse(call:Call,response:Response){
                    try {
                        val found=response.use {
                            if(!it.isSuccessful)throw DataFailure(FailureKind.HTTP,"IPTV media HTTP",httpCode=it.code)
                            val input=it.body.byteStream()
                            val bytes=ByteArray(IptvMediaSignature.PREFIX_BYTES)
                            var count=0
                            while(count<bytes.size&&result.isActive){val n=input.read(bytes,count,bytes.size-count);if(n<0)break;count+=n}
                            val format=IptvMediaSignature.detect(bytes.copyOf(count))
                            if(format==IptvMediaFormat.HTML)throw DataFailure(FailureKind.UNSUPPORTED,"IPTV link returned a web page; a compatible resolver is required","iptv")
                            if(format==IptvMediaFormat.UNKNOWN)null else Inspection(it.request.url.toString(),format)
                        }
                        if(result.isActive)result.resume(found)
                    }catch(e:Exception){if(result.isActive)result.resumeWithException(e)}
                }
            })
        }
        if(network==null)synchronized(cache){cache[key]=Cached(System.nanoTime(),value)}
        return value
    }
    suspend fun probe(channel:LiveChannel):ResolvedSource? {
        val found=inspect(channel)?:return null
        val type=when(found.format){IptvMediaFormat.HLS->StreamType.HLS;IptvMediaFormat.DASH->StreamType.DASH
            IptvMediaFormat.MP4->StreamType.MP4;IptvMediaFormat.WEBM->StreamType.WEBM;else->return null}
        return ResolvedSource(channel.id,channel.name,found.url,type,headers=IptvRequestHeaders.build(channel))
    }
}
