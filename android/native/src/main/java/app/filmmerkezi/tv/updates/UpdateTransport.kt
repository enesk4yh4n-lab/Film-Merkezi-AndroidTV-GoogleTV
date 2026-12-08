package app.filmmerkezi.tv.updates

import android.content.Context
import app.filmmerkezi.tv.LegacyTls
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** No browser/WebView, app credentials or site cookies are used for distribution. */
class UpdateTransport internal constructor(context:Context,clientOverride:OkHttpClient?) {
    constructor(context:Context):this(context,null)
    private val slots=Semaphore(2)
    private val apkWrites=Any()
    private class InvalidApkRange:IOException("APK bayt aralığı eşleşmiyor")
    private val client=clientOverride?:LegacyTls.configure(context,OkHttpClient.Builder()).followRedirects(false).followSslRedirects(false)
        .cache(Cache(File(context.cacheDir,"distribution-http"),2L*1024*1024))
        .connectTimeout(10,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS).callTimeout(120,TimeUnit.SECONDS)
        .dns(object:Dns{override fun lookup(hostname:String):List<InetAddress> = Dns.SYSTEM.lookup(hostname).also{values->
            require(values.isNotEmpty()&&values.none{it.isAnyLocalAddress||it.isLoopbackAddress||it.isLinkLocalAddress||it.isSiteLocalAddress||it.isMulticastAddress||it.address.firstOrNull()?.toInt()?.and(0xfe)==0xfc}){"Yerel ağ depo adresi kullanılamaz"}
        }}).build()
    companion object {
        fun https(value:String):String {
            val u=value.toHttpUrl();require(u.scheme=="https"&&u.username.isEmpty()&&u.password.isEmpty()&&u.port==443&&u.fragment==null){"Dağıtım adresi HTTPS olmalı"}
            require(u.host!="localhost"&&!u.host.endsWith(".local")&&u.host.contains('.')){"Yerel depo adresi kullanılamaz"};return u.toString()
        }
        fun repository(value:String):String {
            var u=https(value.trim()).toHttpUrl();require(u.query==null)
            if(u.host=="github.com"){
                val p=u.pathSegments.filter{it.isNotBlank()}
                u=when{p.size==2->"https://raw.githubusercontent.com/${p[0]}/${p[1]}/main/${UpdateProtocol.INDEX}".toHttpUrl()
                    p.size>=5&&p[2]=="blob"->("https://raw.githubusercontent.com/"+p.take(2).joinToString("/")+"/"+p.drop(3).joinToString("/")).toHttpUrl()
                    else->error("GitHub depo veya indeks adresi girin")}
            }
            require(u.encodedPath.endsWith("/"+UpdateProtocol.INDEX)){"Android eklenti indeksi seçilmeli"}
            return https(u.toString())
        }
    }
    suspend fun bytes(url:String,limit:Int=65536,timeoutMs:Long=30000):ByteArray = transfer(url,limit,null,null,timeoutMs){}
    suspend fun download(url:String,target:File,size:Int,hash:String,verifying:()->Unit={},progress:(Long)->Unit={}) {
        transfer(url,size,target,hash,120000,verifying,progress=progress);if(target.length()!=size.toLong()){target.delete();error("İndirilen dosyanın boyutu eşleşmiyor")}
    }
    internal suspend fun downloadApkPart(url:String,target:File,size:Int,restarted:()->Unit={},progress:(Long)->Unit) {
        val offset=synchronized(apkWrites){target.length().takeIf{it<=size}?:0}
        if(offset==size.toLong())return
        try{transfer(url,size,target,null,120000,apkOffset=offset,progress=progress,restarted=restarted)}
        catch(e:IOException){
            if(offset==0L||e !is InvalidApkRange&&(e as? UpdateHttpFailure)?.code!=416)throw e
            restarted()
            transfer(url,size,target,null,120000,apkOffset=0,progress=progress)
        }
        if(target.length()!=size.toLong())throw IOException("APK indirmesi yarım kaldı")
    }
    private suspend fun transfer(url:String,limit:Int,target:File?,hash:String?,timeoutMs:Long,verifying:()->Unit={},apkOffset:Long?=null,restarted:()->Unit={},progress:(Long)->Unit):ByteArray=slots.withPermit {
        require(timeoutMs in 1..120000)
        suspendCancellableCoroutine { cont ->
            var active:Call?=null;var closed:Response?=null
            cont.invokeOnCancellation{active?.cancel();closed?.close()}
            fun request(address:String,redirects:Int){
                if(!cont.isActive)return
                try{
                    val request=Request.Builder().url(https(address)).header("User-Agent","FilmMerkezi-Android-Distribution/1").header("Accept",if(address.startsWith("https://api.github.com/"))"application/vnd.github+json"else"*/*").header("Cache-Control","no-cache")
                    if(apkOffset!=null){
                        request.header("Accept-Encoding","identity")
                        if(apkOffset>0)request.header("Range","bytes=$apkOffset-")
                    }
                    val call=client.newCall(request.build());call.timeout().timeout(timeoutMs,TimeUnit.MILLISECONDS);active=call
                    if(!cont.isActive){call.cancel();return}
                    call.enqueue(object:Callback{
                        override fun onFailure(call:Call,e:IOException){if(cont.isActive)cont.resumeWithException(e)}
                        override fun onResponse(call:Call,response:Response){
                            closed=response
                            try{response.use{r->
                                if(r.code in 300..399){require(redirects<5){"Yönlendirme sınırı"};val next=r.header("Location")?.let{r.request.url.resolve(it)}?:error("Yönlendirme adresi yok");request(https(next.toString()),redirects+1);return}
                                if(!r.isSuccessful)throw UpdateHttpFailure.response(r.code,r.request.url.host,r.header("X-RateLimit-Remaining"),r.header("Retry-After"),r.header("X-RateLimit-Reset"))
                                if(apkOffset!=null){
                                    synchronized(apkWrites){
                                        if(cont.isActive){
                                            if(apkOffset>0&&r.code==200)restarted()
                                            writeApkPart(r,checkNotNull(target),apkOffset,limit,{cont.isActive},progress)
                                        }
                                    }
                                    if(cont.isActive)cont.resume(ByteArray(0))
                                    return
                                }
                                require(r.body.contentLength()<=limit){"Dosya boyut sınırını aştı"}
                                val digest=MessageDigest.getInstance("SHA-256");val memory=if(target==null)ByteArrayOutputStream()else null
                                target?.parentFile?.mkdirs();val output=target?.outputStream()?.also{if(target.extension=="jar")require(target.setReadOnly()){"Paket salt okunur yapılamadı"}}?:memory!!
                                var count=0L;var lastReport=0L
                                output.use{out->r.body.byteStream().use{input->val buffer=ByteArray(32768);while(true){
                                    if(!cont.isActive)throw IOException("İndirme iptal edildi")
                                    val n=input.read(buffer);if(n<0)break;count+=n;require(count<=limit){"Dosya boyut sınırını aştı"};digest.update(buffer,0,n);out.write(buffer,0,n)
                                    val now=android.os.SystemClock.elapsedRealtime()
                                    if(lastReport==0L||now-lastReport>=250){progress(count);lastReport=now}
                                }}}
                                progress(count);verifying()
                                if(hash!=null)require(digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}==hash){"Dosya özeti eşleşmiyor"}
                                if(cont.isActive)cont.resume(memory?.toByteArray()?:ByteArray(0))
                            }}catch(e:Exception){if(apkOffset==null)target?.delete();if(cont.isActive)cont.resumeWithException(e)}
                        }
                    })
                }catch(e:Exception){if(cont.isActive)cont.resumeWithException(e)}
            }
            request(url,0)
        }
    }
    private fun writeApkPart(response:Response,target:File,offset:Long,total:Int,active:()->Boolean,progress:(Long)->Unit){
        val encoding=response.header("Content-Encoding")
        require(encoding==null||encoding.equals("identity",true)){"APK aktarım biçimi eşleşmiyor"}
        val start=when(response.code){
            200->0L
            206->offset.also{
                if(it<=0||target.length()!=it||response.header("Content-Range")!="bytes $it-${total-1}/$total")throw InvalidApkRange()
            }
            else->error("Beklenmeyen APK yanıtı")
        }
        val remaining=total-start
        require(response.body.contentLength().let{it<0||it==remaining}){"APK aktarım boyutu eşleşmiyor"}
        var count=start
        var lastReport=0L
        if(active())progress(start)
        FileOutputStream(target,start>0).use{out->response.body.byteStream().use{input->
            val buffer=ByteArray(32768)
            while(active()){
                val bytes=input.read(buffer)
                if(bytes<0)break
                require(count+bytes<=total){"APK aktarım boyutu sınırı aşıldı"}
                out.write(buffer,0,bytes)
                count+=bytes
                val now=android.os.SystemClock.elapsedRealtime()
                if(lastReport==0L||now-lastReport>=250){progress(count);lastReport=now}
            }
        }}
        if(active())progress(count)
    }
}
