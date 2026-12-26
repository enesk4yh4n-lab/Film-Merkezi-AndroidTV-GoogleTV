package app.filmmerkezi.tv.updates

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Same HTTPS relay protocol as Tizen 2.4.0. The TV, never polling, authorizes import. */
internal class PhoneIptvPairing(
    client: OkHttpClient = OkHttpClient(),
    endpoint: String = ENDPOINT,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }
) : AutoCloseable {
    companion object {
        const val ENDPOINT = "https://film-merkezi-iptv-pairing.kaynakkod.workers.dev"
        const val MAX_BYTES = 10 * 1024 * 1024
    }
    enum class Problem { NETWORK, FORMAT, EXPIRED, RATE, CANCELLED }
    class Failure(val problem: Problem, cause:Throwable?=null) : IOException("Phone transfer: ${problem.name}",cause)
    data class Session(val code: String, val phoneUrl: String, internal val token: String, internal val until: Long)
    data class Offer(val name: String, val kind: String, val size: Long)
    sealed interface Payload {
        data class File(val name: String, val text: String) : Payload
        data class Url(val name: String, val address: String) : Payload
    }
    private val base = endpoint.toHttpUrl().also {
        require(it.isHttps && it.port == 443 && it.encodedPath == "/" && it.query == null &&
            it.fragment == null && it.username.isEmpty() && it.password.isEmpty())
    }.toString().removeSuffix("/")
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(12, TimeUnit.SECONDS).build()
    private val calls = Collections.newSetFromMap(ConcurrentHashMap<Call, Boolean>())
    @Volatile private var closed = false
    @Volatile private var session: Session? = null

    fun remainingSeconds(): Int = session?.let { ((it.until - now()).coerceAtLeast(0) + 999).div(1000).toInt() } ?: 0
    suspend fun start(): Session {
        if (closed) throw Failure(Problem.CANCELLED)
        check(session == null)
        val value = json(exchange("/api/sessions", JSONObject(), 131072))
        val code = value.optString("code")
        val token = value.optString("token")
        if (value.optInt("protocol") != 1 || !code.matches(Regex("[0-9]{6}")) ||
            !token.matches(Regex("[a-f0-9]{64}"))) throw Failure(Problem.FORMAT)
        return Session(code, "$base/#$code", token, now() + value.optLong("expiresIn", 300).coerceIn(1, 300) * 1000)
            .also { session = it }
    }
    suspend fun status(): Offer? {
        val value = json(action("status", 131072))
        return when (value.optString("state")) {
            "waiting" -> null
            "offered" -> {
                val offer = value.optJSONObject("offer") ?: throw Failure(Problem.FORMAT)
                val name = offer.optString("name")
                val kind = offer.optString("kind")
                val size = offer.optLong("size")
                if (name.isBlank() || name.length > 100 || name.any(Char::isISOControl) ||
                    kind !in setOf("file", "url") || size !in 1..MAX_BYTES.toLong()) throw Failure(Problem.FORMAT)
                Offer(name, kind, size)
            }
            else -> throw Failure(Problem.EXPIRED)
        }
    }
    /** Only call from the explicit TV confirmation action. This does not modify the library. */
    suspend fun payload(offer: Offer): Payload {
        val text = action("payload", MAX_BYTES).toString(Charsets.UTF_8)
        return if (offer.kind == "file") Payload.File(offer.name, text) else {
            val address = json(text.toByteArray()).optString("url")
            if (address.length > 2048 || UserIptvNetwork.address(address) == null) throw Failure(Problem.FORMAT)
            Payload.Url(offer.name, address)
        }
    }
    suspend fun complete() {
        action("complete", 131072)
        session = null
        close()
    }
    private suspend fun action(action: String, limit: Int): ByteArray {
        val current = session ?: throw Failure(Problem.EXPIRED)
        if (remainingSeconds() == 0) throw Failure(Problem.EXPIRED)
        return exchange("/api/sessions/${current.code}/$action", JSONObject().put("token", current.token), limit)
    }
    private fun request(path: String, body: JSONObject): Request = Request.Builder().url(base + path)
        .post(body.toString().toRequestBody("application/json".toMediaType())).build()
    private fun json(bytes: ByteArray): JSONObject = try { JSONObject(bytes.toString(Charsets.UTF_8)) }
        catch (_: Exception) { throw Failure(Problem.FORMAT) }

    private suspend fun exchange(path: String, body: JSONObject, limit: Int): ByteArray = suspendCancellableCoroutine { result ->
        if (closed) { result.resumeWithException(Failure(Problem.CANCELLED)); return@suspendCancellableCoroutine }
        val call = http.newCall(request(path, body))
        calls.add(call)
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                calls.remove(call)
                if (result.isActive) result.resumeWithException(Failure(if (closed) Problem.CANCELLED else Problem.NETWORK,e))
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use {
                        if (it.code == 410) throw Failure(Problem.EXPIRED)
                        if (it.code == 429) throw Failure(Problem.RATE)
                        if (!it.isSuccessful) throw Failure(Problem.NETWORK)
                        UserIptvNetwork.read(it.body.byteStream(), limit)
                    }
                    if (closed) throw Failure(Problem.CANCELLED)
                    if (result.isActive) result.resume(bytes)
                } catch (e: Exception) {
                    if (result.isActive) result.resumeWithException(if (closed) Failure(Problem.CANCELLED) else e as? Failure ?: Failure(Problem.FORMAT))
                } finally { calls.remove(call) }
            }
        })
    }
    override fun close() {
        if (closed) return
        closed = true
        calls.forEach(Call::cancel)
        val current = session
        session = null
        if (current != null) {
            val call = http.newBuilder().callTimeout(3, TimeUnit.SECONDS).build()
                .newCall(request("/api/sessions/${current.code}/cancel", JSONObject().put("token", current.token)))
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {}
                override fun onResponse(call: Call, response: Response) { response.close() }
            })
        }
    }
}
