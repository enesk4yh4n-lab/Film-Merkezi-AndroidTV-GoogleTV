package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Real HTTPS protocol check; uploads only a synthetic QA playlist, never user data. */
class PhonePairingRelayDeviceTest {
    @Test fun liveRelayAcceptsSyntheticPhoneFileAndClosesAfterTvAcknowledges():Unit=runBlocking {
        val endpoint=PhoneIptvPairing.ENDPOINT
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val http=app.filmmerkezi.tv.LegacyTls.configure(context,OkHttpClient.Builder()).callTimeout(12,TimeUnit.SECONDS).build()
        val tv=PhoneIptvPairing(client=http)
        try {
            val session=tv.start()
            assertFalse(session.phoneUrl.contains(session.token))
            assertNull(tv.status())
            val playlist="#EXTM3U\n#EXTINF:-1,Film Merkezi QA\nhttps://media.example.org/qa.m3u8\n"
            val body=MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("name","Film Merkezi Android QA")
                .addFormDataPart("file","android-qa.m3u",playlist.toRequestBody("application/octet-stream".toMediaType())).build()
            http.newCall(Request.Builder().url("$endpoint/api/sessions/${session.code}/offer").post(body).build()).execute().use{
                assertEquals("Phone offer HTTP status",200,it.code)
            }
            val offer=requireNotNull(tv.status())
            assertEquals("file",offer.kind);assertEquals(playlist.toByteArray().size.toLong(),offer.size)
            // Simulated TV approval point: no payload request occurred before this line.
            assertEquals(playlist,(tv.payload(offer) as PhoneIptvPairing.Payload.File).text)
            tv.complete()
            assertEquals(0,tv.remainingSeconds())
            println("Real relay: create, waiting, phone offer, TV payload, complete successful; synthetic data only")
            // Raw-list and public media transports need the same verified roots on API 23.
            UserIptvNetwork.configure(context)
            for(client in listOf(UserIptvNetwork.client,UserIptvNetwork.publicClient)) {
                val response=UserIptvNetwork.fetchBytes("$endpoint/health".toHttpUrl(),1024,client).first
                assertEquals(1,org.json.JSONObject(response.toString(Charsets.UTF_8)).getInt("protocol"))
            }
        }finally{tv.close()}
    }
}
