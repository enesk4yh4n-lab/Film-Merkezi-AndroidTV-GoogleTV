package app.filmmerkezi.tv.updates
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.*
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.io.IOException
import java.util.concurrent.TimeUnit

class P023NetworkProbe {
 @Test fun inspectConnectionStages(){
  val rows=JSONArray()
  for(url in listOf("https://example.com/","https://dizi89.life/dizi/game-of-thrones/sezon/1/bolum/1","https://dcdlc9f2bddfff97.xyz/player/wzx5XyPILUnFSPfVXevYousY")){
   val events=JSONArray();val row=JSONObject().put("url",url).put("events",events);rows.put(row)
   val client=OkHttpClient.Builder().callTimeout(15,TimeUnit.SECONDS).eventListener(object:EventListener(){
    override fun dnsStart(call:Call,domainName:String){events.put("dns-start:$domainName")}
    override fun dnsEnd(call:Call,domainName:String,inetAddressList:List<InetAddress>){events.put("dns-end:"+inetAddressList.joinToString{it.hostAddress.orEmpty()})}
    override fun connectStart(call:Call,inetSocketAddress:InetSocketAddress,proxy:Proxy){events.put("connect:$inetSocketAddress")}
    override fun secureConnectStart(call:Call){events.put("tls-start")}
    override fun secureConnectEnd(call:Call,handshake:Handshake?){events.put("tls-end")}
    override fun connectFailed(call:Call,inetSocketAddress:InetSocketAddress,proxy:Proxy,protocol:Protocol?,ioe:IOException){events.put("connect-failed:$ioe")}
    override fun responseHeadersStart(call:Call){events.put("response-start")}
   }).build()
   try{client.newCall(Request.Builder().url(url).build()).execute().use{row.put("status",it.code);val bytes=it.body.bytes();row.put("bytes",bytes.size);File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),"p023-probe-${rows.length()}.html").writeBytes(bytes)}}catch(e:Exception){row.put("error",e.toString())}
  }
  val result=rows.toString(2);println(result)
  val context=InstrumentationRegistry.getInstrumentation().targetContext
  File(context.getExternalFilesDir(null),"p023-network-probe.json").writeText(result)
 }
}
