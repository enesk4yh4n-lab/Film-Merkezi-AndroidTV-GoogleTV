package app.filmmerkezi.tv.updates

import org.junit.Assert.*
import org.junit.Test

class IptvMediaSignatureTest {
    @Test fun containersRequireActualEvidence() {
        assertEquals(IptvMediaFormat.HLS,IptvMediaSignature.detect("\uFEFF#EXTM3U\n".toByteArray()))
        assertEquals(IptvMediaFormat.MP4,IptvMediaSignature.detect(byteArrayOf(0,0,0,24)+"ftypisom".toByteArray()))
        assertEquals(IptvMediaFormat.MATROSKA,IptvMediaSignature.detect(byteArrayOf(0x1a,0x45,0xdf.toByte(),0xa3.toByte(),0)))
        assertEquals(IptvMediaFormat.WEBM,IptvMediaSignature.detect(byteArrayOf(0x1a,0x45,0xdf.toByte(),0xa3.toByte())+"webm".toByteArray()))
        assertEquals(IptvMediaFormat.HTML,IptvMediaSignature.detect("<html>403 Forbidden</html>".toByteArray()))
        assertEquals(IptvMediaFormat.UNKNOWN,IptvMediaSignature.detect("not a movie".toByteArray()))
        val ts=ByteArray(564);listOf(0,188,376).forEach{ts[it]=0x47}
        assertEquals(IptvMediaFormat.MPEG_TS,IptvMediaSignature.detect(ts))
        ts[188]=0
        assertEquals(IptvMediaFormat.UNKNOWN,IptvMediaSignature.detect(ts))
    }
}
