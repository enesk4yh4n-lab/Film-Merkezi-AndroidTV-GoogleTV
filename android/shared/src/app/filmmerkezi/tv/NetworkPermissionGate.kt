package app.filmmerkezi.tv

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Interceptor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

/** One shared permission decision, independent of per-site cookies and resolver state. */
object NetworkPermissionGate {
    @Volatile var checker: ((String, String) -> Boolean)? = null
    fun allows(url: String, use: String): Boolean = checker?.invoke(url, use) ?: true
    fun requireAllowed(url: String, use: String) {
        if (!allows(url, use)) throw IOException("Ortak ağ izni yok: ${url.toHttpUrlOrNull()?.host?:"geçersiz adres"} ($use)")
    }
    fun client(base: OkHttpClient, use: String): OkHttpClient = client(base,use,null)
    fun client(base: OkHttpClient, use: String, policy: ((String)->Boolean)?): OkHttpClient {
        val dns = base.dns
        val builder=base.newBuilder()
        builder.interceptors().removeAll{it is GateInterceptor}
        builder.networkInterceptors().removeAll{it is GateInterceptor}
        return builder
            .addInterceptor(GateInterceptor(use,false,policy))
            .addNetworkInterceptor(GateInterceptor(use,true,policy))
            .dns(object : Dns {
                override fun lookup(hostname: String) = dns.lookup(hostname).also { addresses ->
                    if ((policy != null || checker != null) && addresses.any { it.isAnyLocalAddress || it.isLoopbackAddress ||
                        it.isSiteLocalAddress || it.isLinkLocalAddress || it.isMulticastAddress ||
                        it.address.size == 16 && (it.address[0].toInt() and 0xfe) == 0xfc })
                        throw IOException("Ortak ağ politikası yerel ağ hedefini reddetti")
                }
            }).build()
    }
    private class GateInterceptor(private val use:String,private val network:Boolean,private val policy:((String)->Boolean)?):Interceptor {
        override fun intercept(chain:Interceptor.Chain):okhttp3.Response {
            var request=chain.request()
            // URL fragments are client-side metadata, never part of an HTTP request.
            // Dailymotion playlists append #cell=... to otherwise permitted media URLs.
            if(request.url.fragment!=null)request=request.newBuilder().url(request.url.newBuilder().fragment(null).build()).build()
            if(policy==null)requireAllowed(request.url.toString(),use)
            else if(!policy.invoke(request.url.toString()))throw IOException("Canlı TV ağ izni yok")
            val initial=chain.call().request()
            if(network&&(policy!=null||checker!=null)&&request.url.host!=initial.url.host){
                val next=request.newBuilder()
                for(name in listOf("Cookie","Authorization")) {
                    val value=initial.header(name)
                    if(value!=null&&request.header(name)==value)next.removeHeader(name)
                }
                request=next.build()
            }
            return chain.proceed(request)
        }
    }
}
