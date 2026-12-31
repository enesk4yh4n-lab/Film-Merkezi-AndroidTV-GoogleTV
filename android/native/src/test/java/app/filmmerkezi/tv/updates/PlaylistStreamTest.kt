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
}
