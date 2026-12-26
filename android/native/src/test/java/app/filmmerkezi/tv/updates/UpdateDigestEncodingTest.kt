package app.filmmerkezi.tv.updates

import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.MessageDigest

class UpdateDigestEncodingTest {
    @Test fun hexEncodingPreservesExistingPackageAndChannelIdentities() {
        for (data in listOf(byteArrayOf(), "abc".toByteArray(), ByteArray(256) { it.toByte() })) {
            val previous = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals(previous, UpdateProtocol.sha(data))
            assertEquals(64, UpdateProtocol.sha(data).length)
        }
    }
}
