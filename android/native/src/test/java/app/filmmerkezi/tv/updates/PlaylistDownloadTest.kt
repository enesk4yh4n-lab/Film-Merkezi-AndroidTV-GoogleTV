package app.filmmerkezi.tv.updates

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import okio.*

class PlaylistDownloadTest {
    @Test fun trailingHashDoesNotInvalidateAnHttpsDownloadAddress() {
        val target = "https://media.example.org/list?download=1&token=a%23b"
        assertEquals(target, UserIptvNetwork.address("$target#")?.toString())
        assertEquals(target, UserIptvNetwork.publicAddress("$target#")?.toString())
        assertEquals(target, UserIptvNetwork.address("/list?download=1&token=a%23b#", "https://media.example.org/redirect".toHttpUrl())?.toString())
        assertNull(UserIptvNetwork.address("$target#section"))
        assertNull(UserIptvNetwork.address("http://media.example.org/list#"))
        assertNull(UserIptvNetwork.address("https://user:pass@media.example.org/list#"))
    }

    @Test fun networkDownloadStreams64MiBAndRemovesOverflowFile():Unit=runBlocking {
        val directory=java.nio.file.Files.createTempDirectory("playlist-network-test").toFile()
        var length=PlaylistStream.fileLimit.toLong()
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val source=object:Source {
                var left=length
                override fun timeout()=Timeout.NONE
                override fun close(){}
                override fun read(sink:Buffer,byteCount:Long):Long {
                    if(left==0L)return -1
                    val n=minOf(left,byteCount,8192).toInt();sink.write(ByteArray(n){35});left-=n;return n.toLong()
                }
            }.buffer()
            val body=object:ResponseBody(){override fun contentLength()=length;override fun contentType():MediaType?=null;override fun source()=source}
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("Fixture").code(200).body(body).build()
        }.build()
        try {
            val downloaded=PlaylistDownload.fetch("https://fixture.example.org/list.m3u".toHttpUrl(),directory,client)
            assertEquals(length,downloaded.file.length());downloaded.file.delete()
            length++
            val error=runCatching{PlaylistDownload.fetch("https://fixture.example.org/list.m3u".toHttpUrl(),directory,client)}.exceptionOrNull()
            assertTrue(error is PlaylistImportLimit);assertEquals(0,directory.listFiles()!!.size)
        }finally{directory.listFiles()?.forEach{it.delete()};directory.delete()}
    }
}
