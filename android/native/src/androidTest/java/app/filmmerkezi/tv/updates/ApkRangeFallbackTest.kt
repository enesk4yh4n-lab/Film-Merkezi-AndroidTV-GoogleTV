package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ApkRangeFallbackTest {
    @Test fun ignoredOrInvalidRangeRestartsWithoutAppendingOldBytes()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        for(invalid in listOf(false,true)){
            val file=File.createTempFile("range-",".part",context.cacheDir)
            val bytes=ByteArray(4096){(it%251).toByte()};file.writeBytes(bytes.copyOf(512))
            var calls=0;var restarts=0;val progress=mutableListOf<Long>()
            val client=OkHttpClient.Builder().addInterceptor{chain->
                calls++
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("Fixture")
                    .code(if(invalid&&calls==1)206 else 200).apply{if(invalid&&calls==1)header("Content-Range","bytes 0-4095/4096")}
                    .body(bytes.toResponseBody()).build()
            }.build()
            try{
                UpdateTransport(context,client).downloadApkPart("https://fixture.example/app.apk",file,bytes.size,restarted={restarts++}){progress.add(it)}
                assertArrayEquals(bytes,file.readBytes());assertEquals(1,restarts)
                assertEquals(if(invalid)2 else 1,calls);assertEquals(0L,progress.first());assertEquals(4096L,progress.last())
            }finally{file.delete();client.dispatcher.executorService.shutdown()}
        }
    }
}
