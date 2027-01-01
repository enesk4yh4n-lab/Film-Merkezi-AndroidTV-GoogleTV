package app.filmmerkezi.tv.updates

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer

class PhoneIptvPairingTest {
    @Test fun closeRejectsAResponseAlreadyBeingRead():Unit=runBlocking {
        val reading=CountDownLatch(1);val release=CountDownLatch(1)
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            val content=if(request.url.encodedPath.endsWith("/status"))object:ResponseBody() {
                override fun contentType():MediaType?=null
                override fun contentLength()=-1L
                private var sent=false
                private val input=object:Source {
                    override fun timeout()=Timeout.NONE
                    override fun close(){}
                    override fun read(sink:Buffer,byteCount:Long):Long {
                        if(sent)return -1
                        reading.countDown();check(release.await(3,TimeUnit.SECONDS));sent=true
                        return sink.writeUtf8("""{"state":"waiting"}""").size
                    }
                }.buffer()
                override fun source()=input
            } else (if(request.url.encodedPath.endsWith("/sessions"))JSONObject().put("protocol",1).put("code","123456").put("token",token).toString()else"{}").toResponseBody()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Local").body(content).build()
        }.build()
        val client=PhoneIptvPairing(http,"https://pair.example")
        try {
            client.start()
            val result=async(start=CoroutineStart.UNDISPATCHED){runCatching { client.status() }}
            assertTrue(reading.await(3,TimeUnit.SECONDS));client.close();release.countDown()
            assertEquals(PhoneIptvPairing.Problem.CANCELLED,(result.await().exceptionOrNull() as? PhoneIptvPairing.Failure)?.problem)
        } finally {release.countDown();client.close()}
    }
    private val token="a".repeat(64)
    private fun transport(reply:(Request)->Pair<Int,String>)=OkHttpClient.Builder().addInterceptor { chain ->
        val (code,text)=reply(chain.request())
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("Fixture")
            .code(code).body(text.toResponseBody()).build()
    }.build()
    @Test fun statusDoesNotFetchPayloadAndTheTokenDoesNotEnterThePhoneAddress():Unit=runBlocking {
        val paths=CopyOnWriteArrayList<String>()
        val http=transport { request ->
            paths.add(request.url.encodedPath)
            200 to when(request.url.encodedPath.substringAfterLast('/')) {
                "sessions"->JSONObject().put("protocol",1).put("code","123456").put("token",token).put("expiresIn",300).toString()
                "status"->"""{"state":"offered","offer":{"name":"Local list","kind":"url","size":100}}"""
                "payload"->"""{"url":"https://media.example.org/list.m3u"}"""
                else->"{}"
            }
        }
        val client=PhoneIptvPairing(http,"https://pair.example")
        try {
            val session=client.start()
            assertEquals("https://pair.example/#123456",session.phoneUrl)
            assertFalse(session.phoneUrl.contains(token))
            val offer=client.status()!!
            assertFalse(paths.any{it.endsWith("/payload")})
            val payload=client.payload(offer) as PhoneIptvPairing.Payload.Url
            assertEquals("https://media.example.org/list.m3u",payload.address)
            assertEquals(1,paths.count{it.endsWith("/payload")})
            client.complete()
            assertTrue(paths.any{it.endsWith("/complete")})
        } finally {client.close();http.dispatcher.executorService.shutdown()}
    }
    @Test fun expiryIsMonotonicAndDoesNotSendAnotherStatusRequest():Unit=runBlocking {
        var now=100L;var calls=0
        val http=transport {
            calls++
            200 to JSONObject().put("protocol",1).put("code","123456").put("token",token).put("expiresIn",1).toString()
        }
        val client=PhoneIptvPairing(http,"https://pair.example"){now}
        try {
            client.start();assertEquals(1,client.remainingSeconds());now+=1000
            try{client.status();fail("Expired session accepted")}catch(e:PhoneIptvPairing.Failure){assertEquals(PhoneIptvPairing.Problem.EXPIRED,e.problem)}
            assertEquals(1,calls)
        } finally {client.close()}
    }
    @Test fun malformedAndOversizedOffersAreRejected():Unit=runBlocking {
        for(offer in listOf("""{"name":"x","kind":"file","size":10485761}""","""{"name":"x","kind":"script","size":1}""")) {
            val http=transport { request -> 200 to if(request.url.encodedPath.endsWith("/sessions"))
                JSONObject().put("protocol",1).put("code","123456").put("token",token).toString()
                else """{"state":"offered","offer":$offer}""" }
            val client=PhoneIptvPairing(http,"https://pair.example")
            try {
                client.start()
                try{client.status();fail("Bad offer accepted")}catch(e:PhoneIptvPairing.Failure){assertEquals(PhoneIptvPairing.Problem.FORMAT,e.problem)}
            } finally {client.close()}
        }
    }
    @Test fun relayExpiryAndRateLimitHaveDistinctResults():Unit=runBlocking {
        for((status,problem) in listOf(410 to PhoneIptvPairing.Problem.EXPIRED,429 to PhoneIptvPairing.Problem.RATE)) {
            val client=PhoneIptvPairing(transport{status to "{}"},"https://pair.example")
            try{client.start();fail("HTTP error accepted")}catch(e:PhoneIptvPairing.Failure){assertEquals(problem,e.problem)}finally{client.close()}
        }
    }
    @Test fun transferTwoSpoolsUtf8AcrossChunksAndRetriesTheSameOffset():Unit=runBlocking {
        val part=65536
        val data=("x".repeat(part-1)+"İstanbul\n").toByteArray()
        val offsets=mutableListOf<Long>();var failed=false
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            val buffer=okio.Buffer();request.body!!.writeTo(buffer);val body=JSONObject(buffer.readUtf8())
            val bytes=when(request.url.encodedPath.substringAfterLast('/')) {
                "sessions"->{assertEquals(2,body.getInt("transfer"));JSONObject().put("protocol",1).put("code","123456").put("token",token)
                    .put("maxFile",PhoneIptvPairing.MAX_BYTES).put("chunkBytes",part).toString().toByteArray()}
                "payload"->{val offset=body.getLong("offset");offsets.add(offset)
                    if(offset==part.toLong()&&!failed){failed=true;throw java.io.IOException("transient")}
                    data.copyOfRange(offset.toInt(),offset.toInt()+body.getInt("length"))}
                else->"{}".toByteArray()
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Fixture").code(200).body(bytes.toResponseBody()).build()
        }.build()
        val folder=java.nio.file.Files.createTempDirectory("phone-chunk-test").toFile()
        val client=PhoneIptvPairing(http,"https://pair.example")
        try {
            client.start()
            val payload=client.payloadToFile(PhoneIptvPairing.Offer("list","file",data.size.toLong()),folder) as PhoneIptvPairing.Payload.DiskFile
            assertArrayEquals(data,payload.file.readBytes())
            assertEquals(listOf(0L,part.toLong(),part.toLong()),offsets)
            assertTrue(payload.file.readText().endsWith("İstanbul\n"))
            payload.file.delete()
        } finally {client.close();folder.delete()}
    }

}
