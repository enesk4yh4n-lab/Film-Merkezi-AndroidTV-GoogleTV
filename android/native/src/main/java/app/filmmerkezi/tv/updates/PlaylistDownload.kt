package app.filmmerkezi.tv.updates

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import java.io.File
import java.io.IOException
import java.io.PushbackInputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.coroutines.resumeWithException

internal object PlaylistDownload {
    data class Downloaded(val file:File,val base:HttpUrl)
    suspend fun fetch(url:HttpUrl,directory:File,client:OkHttpClient,progress:(Long)->Unit={}):Downloaded =
        suspendCancellableCoroutine { result ->
            val target=File.createTempFile("iptv-download-",".m3u",directory)
            val call=client.newBuilder().callTimeout(120,TimeUnit.SECONDS).build().newCall(Request.Builder().url(url).build())
            result.invokeOnCancellation{call.cancel();target.delete()}
            call.enqueue(object:Callback {
                override fun onFailure(call:Call,e:IOException){target.delete();if(result.isActive)result.resumeWithException(e)}
                override fun onResponse(call:Call,response:Response){
                    try {
                        val finalUrl=response.use {
                            if(!it.isSuccessful)throw IOException("IPTV playlist HTTP ${it.code}")
                            val raw=PushbackInputStream(it.body.byteStream(),2)
                            val a=raw.read();val b=raw.read();if(b>=0)raw.unread(b);if(a>=0)raw.unread(a)
                            val input=if(a==31&&b==139)GZIPInputStream(raw)else raw
                            input.use { source -> target.outputStream().buffered().use { output ->
                                val bytes=ByteArray(32*1024);var total=0L;var lastProgress=0L;var lastAt=System.nanoTime()
                                while(result.isActive){val n=source.read(bytes);if(n<0)break
                                    total+=n;if(total>PlaylistStream.fileLimit)throw PlaylistImportLimit(PlaylistImportLimit.Kind.BYTES)
                                    if(!result.isActive)throw kotlinx.coroutines.CancellationException()
                                    output.write(bytes,0,n)
                                    val clock=System.nanoTime()
                                    if(total-lastProgress>=256*1024&&clock-lastAt>=100_000_000L){progress(total);lastProgress=total;lastAt=clock}
                                }
                                if(result.isActive)progress(total)
                            } }
                            it.request.url
                        }
                        if(result.isActive)result.resume(Downloaded(target,finalUrl)){_,value,_->value.file.delete()}
                        else target.delete()
                    }catch(e:Exception){target.delete();if(result.isActive)result.resumeWithException(e)}
                }
            })
        }
}
