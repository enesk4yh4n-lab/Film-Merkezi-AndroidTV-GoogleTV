package app.filmmerkezi.tv.tv

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.core.SessionCookie
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit

/** Uses the same HTTP policy on every browser request and redirect. The cookie jar lives for one preparation. */
internal class RecipeBrowserNetwork(
    private val permitted: (Uri) -> Boolean,
    private val trace: ((String, String, Int) -> Unit)? = null,
    private val postEndpoint: Uri? = null,
    private val playerPage: Uri? = null,
    private val earlyScript: String? = null,
    initialCookies:List<Cookie> = emptyList(),
    baseClient:OkHttpClient? = null,
) : AutoCloseable {
    private val headTag = Regex("<head(?:\\s+[^<>]*)?>", RegexOption.IGNORE_CASE)
    private val cookies = initialCookies.take(128).toMutableList()
    private val jar = object : CookieJar {
        override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(cookies) {
            cookies.removeAll { it.expiresAt <= System.currentTimeMillis() }
            cookies.filter { it.matches(url) }
        }

        override fun saveFromResponse(url: HttpUrl, values: List<Cookie>) = synchronized(cookies) {
            for (cookie in values) {
                cookies.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
                if (cookie.expiresAt > System.currentTimeMillis() && cookies.size < 128) cookies.add(cookie)
            }
        }
    }
    private val client = NetworkPermissionGate.client((baseClient?.newBuilder()?:OkHttpClient.Builder())
        .callTimeout(12, TimeUnit.SECONDS)
        .cookieJar(jar)
        .followRedirects(false)
        .build(), "plugin")
    private val requestHeaders = setOf("accept", "accept-language", "origin", "referer", "user-agent", "range")

    fun load(request: WebResourceRequest, match: (Uri) -> Boolean, onPlaylist: (Uri) -> Unit): WebResourceResponse {
        if (request.method != "GET" || !permitted(request.url)) {
            val signature = if (request.method == "POST") request.url.path.orEmpty().split('/')
                .filter{it.isNotBlank()}.joinToString("/"){ segment ->
                    segment.takeIf { Regex("[a-z-]{1,12}").matches(it) } ?: "_"
                }.take(60) + (if (request.url.encodedQuery == null) "" else "?") else ""
            trace?.invoke(request.url.host.orEmpty(), listOf(request.method,signature).filter{it.isNotEmpty()}.joinToString(" "), 0)
            return blocked()
        }
        return try {
            val url = request.url.toString().toHttpUrlOrNull() ?: return blocked()
            val builder = Request.Builder().url(url)
            request.requestHeaders.forEach { (name, value) ->
                if (name.lowercase(java.util.Locale.ROOT) in requestHeaders) builder.header(name, value)
            }
            val payload = request.header("X-Fm-Prepare-Body")
            if (payload != null) {
                if (request.isForMainFrame || request.url != postEndpoint || payload.length > 48 * 1024) return blocked()
                val page = checkNotNull(playerPage)
                val type = request.header("Content-Type")?.toMediaTypeOrNull()
                    ?: "application/x-www-form-urlencoded; charset=UTF-8".toMediaTypeOrNull()
                if (type?.toString()?.substringBefore(';') !in setOf("application/x-www-form-urlencoded", "application/json", "text/plain")) return blocked()
                val body = java.net.URLDecoder.decode(payload, "UTF-8")
                if (body.toByteArray(Charsets.UTF_8).size > 16 * 1024) return blocked()
                builder.header("Referer", page.toString()).header("Origin", "https://" + page.encodedAuthority)
                    .post(body.toRequestBody(type))
            }
            execute(builder.build(), request.isForMainFrame)?.use { response ->
                trace?.invoke(response.request.url.host, response.request.method, response.code)
                if (response.code !in 200..299) return blocked(response.code.takeIf { it in 400..599 } ?: 403)
                val body = response.body
                val limit = 2 * 1024 * 1024L
                if (body.contentLength() > limit) return blocked()
                val source = body.source()
                source.request(limit + 1)
                if (source.buffer.size > limit) return blocked()
                val bytes = source.readByteArray()
                val address = Uri.parse(response.request.url.toString())
                if (!request.isForMainFrame && match(address) &&
                    String(bytes, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n').startsWith("#EXTM3U")) {
                    onPlaylist(address)
                }
                val type = body.contentType()
                val mime = type?.let { it.type + "/" + it.subtype } ?: "application/octet-stream"
                val headers = response.headers.toMap().filterKeys { name ->
                    name.lowercase(java.util.Locale.ROOT) !in setOf("set-cookie", "content-encoding", "transfer-encoding", "content-length")
                }
                val charset = type?.charset()
                val document = if (earlyScript != null && request.isForMainFrame && address == playerPage && mime == "text/html") {
                    val encoding = charset ?: Charsets.UTF_8
                    val html = String(bytes, encoding)
                    val head = headTag.find(html)
                    if (head == null) bytes else {
                        val index = head.range.last + 1
                        (html.substring(0, index) + "<script>" + earlyScript + "</script>" + html.substring(index)).toByteArray(encoding)
                    }
                } else bytes
                WebResourceResponse(mime, charset?.name(), 200, "OK", headers, ByteArrayInputStream(document))
            } ?: blocked()
        } catch (_: Exception) {
            trace?.invoke(request.url.host.orEmpty(), request.method, -1)
            blocked()
        }
    }

    private fun WebResourceRequest.header(name: String) = requestHeaders.entries.firstOrNull { it.key.equals(name, true) }?.value

    private fun execute(initial: Request, mainFrame: Boolean): okhttp3.Response? {
        var request = initial
        repeat(5) {
            if (!permitted(Uri.parse(request.url.toString()))) return null
            val response = client.newCall(request).execute()
            if (!response.isRedirect) return response
            val next = response.use { it.header("Location")?.let(request.url::resolve) } ?: return null
            if (mainFrame || request.method != "GET" || next.scheme != "https") return null
            val redirected = request.newBuilder().url(next)
            if (request.url.host != next.host) redirected.removeHeader("Origin").removeHeader("Referer")
            request = redirected.build()
        }
        return null
    }

    fun sessionCookies(media: Uri): List<SessionCookie> {
        val target = media.toString().toHttpUrlOrNull() ?: return emptyList()
        return jar.loadForRequest(target).map {
            SessionCookie(it.name, it.value, target.host, it.path, it.expiresAt, it.secure, it.httpOnly, true)
        }.take(32)
    }

    fun allCookies():List<Cookie> = synchronized(cookies){cookies.toList()}

    override fun close() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        synchronized(cookies) { cookies.clear() }
    }

    private fun blocked(status: Int = 403) =
        WebResourceResponse("text/plain", "UTF-8", status, "Unavailable", emptyMap(), ByteArrayInputStream(byteArrayOf()))
}
