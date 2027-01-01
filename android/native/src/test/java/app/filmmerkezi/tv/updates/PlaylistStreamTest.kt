package app.filmmerkezi.tv.updates

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class PlaylistStreamTest {
    @Test fun boundedUtf8LinesPreserveBomCrLfAndNoFinalNewline() {
        val input="\uFEFF#EXTM3U\r\n#EXTINF:-1,İstanbul\rhttps://example.org/a.m3u8"
        assertEquals(listOf("\uFEFF#EXTM3U","#EXTINF:-1,İstanbul","https://example.org/a.m3u8"),
            PlaylistStream.lines(ByteArrayInputStream(input.toByteArray()), 1000).toList())
    }
    @Test fun byteLimitCountsEncodedBytesAndDoesNotSilentlyTruncate() {
        val input="a\nİ\n".toByteArray()
        assertEquals(listOf("a","İ"),PlaylistStream.lines(input.inputStream(),input.size).toList())
        val error=assertThrows(PlaylistImportLimit::class.java){PlaylistStream.lines(input.inputStream(),input.size-1).toList()}
        assertEquals(PlaylistImportLimit.Kind.BYTES,error.kind)
    }
    @Test fun oversizedLineAndCancellationStopBeforeFurtherRecords() {
        val error=assertThrows(PlaylistImportLimit::class.java){
            PlaylistStream.lines(("x".repeat(PlaylistStream.lineLimit+1)).byteInputStream(),PlaylistStream.fileLimit).toList()
        }
        assertEquals(PlaylistImportLimit.Kind.LINE,error.kind)
        assertThrows(java.util.concurrent.CancellationException::class.java){
            PlaylistStream.lines("#EXTM3U\n".byteInputStream(),100){throw java.util.concurrent.CancellationException()}.toList()
        }
    }
    @Test fun exact64MiBAndOneByteBeyondAreDistinguishedWithoutBuffering() {
        fun input(size:Long)=object:java.io.InputStream(){
            var left=size;var offset=0
            override fun read():Int {if(left--<=0)return -1;offset++;return if(offset%1024==0)10 else 35}
            override fun read(b:ByteArray,off:Int,len:Int):Int {if(left==0L)return -1
                val count=minOf(len.toLong(),left).toInt();for(i in 0 until count)b[off+i]=read().toByte();return count}
        }
        val size=PlaylistStream.fileLimit.toLong()
        assertEquals(65536,PlaylistStream.lines(input(size),PlaylistStream.fileLimit).count())
        assertEquals(PlaylistImportLimit.Kind.BYTES,assertThrows(PlaylistImportLimit::class.java){
            PlaylistStream.lines(input(size+1),PlaylistStream.fileLimit).count()
        }.kind)
    }
    @Test fun decoderCarriesUtf8AcrossSingleByteReads() {
        val bytes="İstanbul 🎬\nÇağrı".toByteArray()
        val input=object:java.io.FilterInputStream(bytes.inputStream()){
            override fun read(b:ByteArray,off:Int,len:Int)=`in`.read(b,off,minOf(len,1))
        }
        assertEquals(listOf("İstanbul 🎬","Çağrı"),PlaylistStream.lines(input,100).toList())
    }

}
