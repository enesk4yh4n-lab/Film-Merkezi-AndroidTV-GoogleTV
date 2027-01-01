package app.filmmerkezi.tv.updates

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class UserIptvMediaTest {
    private fun row(headers:Map<String,String> = emptyMap())=LiveChannel("qa","QA","QA","https://media.example.org/play",false,listId="qa",source="QA",requestHeaders=headers)
    @Test fun rangeIgnoredCannotReadTheWholeMovie():Unit=runBlocking {
        var read=0L;var closed=false
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("bytes=0-4095",chain.request().header("Range"))
            assertEquals("Per-record",chain.request().header("User-Agent"))
            val prefix=byteArrayOf(0,0,0,24)+"ftypisom".toByteArray()
            val source=object:Source {
                override fun timeout()=Timeout.NONE
                override fun close(){closed=true}
                override fun read(sink:Buffer,byteCount:Long):Long {
                    val bytes=ByteArray(minOf(byteCount,8192).toInt())
                    if(read==0L)prefix.copyInto(bytes)
                    sink.write(bytes);read+=bytes.size;return bytes.size.toLong()
                }
            }.buffer()
            val body=object:ResponseBody(){override fun contentType():MediaType?=null;override fun contentLength()=10_000_000_000L;override fun source()=source}
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("Ignored Range").code(200).body(body).build()
        }.build()
        assertEquals(IptvMediaFormat.MP4,UserIptvMedia.inspect(row(mapOf("User-Agent" to "Per-record")),client)?.format)
        assertTrue(read<=8192);assertTrue(closed)
    }
    @Test fun htmlIsNotAcceptedAndFreshSourcesDoNotInheritHeaders():Unit=runBlocking {
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals(IptvRequestHeaders.DEFAULT_AGENT,chain.request().header("User-Agent"));assertNull(chain.request().header("Referer"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("HTML").code(200).body("<html>403</html>".toResponseBody()).build()
        }.build()
        val error=runCatching{UserIptvMedia.inspect(row(),client)}.exceptionOrNull()
        assertTrue(error is app.filmmerkezi.tv.core.DataFailure)
    }
    @Test fun cancellationCancelsTheHttpCall():Unit=runBlocking {
        val entered=CountDownLatch(1);val released=CountDownLatch(1);var call:Call?=null
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            call=chain.call();entered.countDown();released.await(3,TimeUnit.SECONDS)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("Fixture").code(200).body("#EXTM3U".toResponseBody()).build()
        }.build()
        val task=async(start=CoroutineStart.UNDISPATCHED){UserIptvMedia.inspect(row(),client)}
        assertTrue(entered.await(3,TimeUnit.SECONDS));task.cancel();assertTrue(call!!.isCanceled());released.countDown();task.join()
    }
}
