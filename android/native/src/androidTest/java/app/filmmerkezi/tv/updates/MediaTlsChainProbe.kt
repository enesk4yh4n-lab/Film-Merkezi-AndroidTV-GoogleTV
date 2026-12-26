package app.filmmerkezi.tv.updates

import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import org.junit.Test

class MediaTlsChainProbe {
    @Test fun compareLiderMediaTransport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".qa"))
        val results = JSONArray()
        val platform = OkHttpClient.Builder().followRedirects(false).callTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build()
        val http1 = platform.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()
        for (host in listOf("o3zr.uk-traffic-076.com", "qp21.uk-traffic-076.com")) {
            val request = Request.Builder().url("https://$host/").build()
            repeat(2) { round ->
                for ((label, client) in listOf("platform" to platform, "http1" to http1)) {
                    client.connectionPool.evictAll()
                    val row = JSONObject().put("host", host).put("transport", label).put("round", round + 1)
                    runCatching {
                        client.newCall(request).execute().use {
                            row.put("status", it.code).put("protocol", it.protocol.toString())
                                .put("tlsVersion", it.handshake?.tlsVersion?.javaName)
                        }
                    }.onFailure { error ->
                        row.put("errorTypes", JSONArray(generateSequence(error) { it.cause }.take(8).map {
                            it.javaClass.simpleName
                        }.toList()))
                    }
                    results.put(row)
                }
            }
        }
        File(context.getExternalFilesDir(null), "p018-tls-transport.json").writeText(results.toString(2))
    }

    @Test fun recordLegacyMediaChain() {
        val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(null as KeyStore?)
        }.trustManagers.filterIsInstance<X509TrustManager>().single()
        val recording = object : X509TrustManager by system {
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                chain.forEach { certificate ->
                    val hash = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                        .joinToString("") { "%02x".format(it.toInt() and 255) }
                    println("Certificate ${certificate.subjectX500Principal.name} / ${certificate.issuerX500Principal.name} / $hash")
                }
                system.checkServerTrusted(chain, authType)
            }
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(recording), null) }
        val plain = OkHttpClient.Builder().followRedirects(false).callTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
        val client = plain.build()
        val probe = plain.sslSocketFactory(tls.socketFactory, recording).build()
        for (host in listOf("www.ddizi.tel", "media.duhnet.tv")) {
            val request = Request.Builder().url("https://$host/").build()
            for ((label, transport) in listOf("platform" to client, "certificate inspection" to probe)) {
                val result = runCatching { transport.newCall(request).execute().use { "HTTP ${it.code}" } }
                println("$host $label ${result.getOrElse { it.toString() }}")
            }
        }
    }
}
