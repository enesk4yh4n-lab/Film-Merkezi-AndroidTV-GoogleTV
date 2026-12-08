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
    fun client(base: OkHttpClient, use: String): OkHttpClient {
        val dns = base.dns
        val builder=base.newBuilder()
        builder.interceptors().removeAll{it is GateInterceptor}
        builder.networkInterceptors().removeAll{it is GateInterceptor}
        return builder
            .addInterceptor(GateInterceptor(use,false))
            .addNetworkInterceptor(GateInterceptor(use,true))
            .dns(object : Dns {
                override fun lookup(hostname: String) = dns.lookup(hostname).also { addresses ->
                    if (checker != null && addresses.any { it.isAnyLocalAddress || it.isLoopbackAddress ||
                        it.isSiteLocalAddress || it.isLinkLocalAddress || it.isMulticastAddress ||
                        it.address.size == 16 && (it.address[0].toInt() and 0xfe) == 0xfc })
                        throw IOException("Ortak ağ politikası yerel ağ hedefini reddetti")
                }
            }).build()
    }
    private class GateInterceptor(private val use:String,private val network:Boolean):Interceptor {
        override fun intercept(chain:Interceptor.Chain):okhttp3.Response {
            var request=chain.request()
            requireAllowed(request.url.toString(),use)
            val initial=chain.call().request()
            if(network&&checker!=null&&request.url.host!=initial.url.host){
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
