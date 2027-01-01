package app.filmmerkezi.tv.updates

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class IptvProgram(val start: Long, val end: Long, val title: String, val description: String)
internal data class IptvGuide(val programmes: List<IptvProgram> = emptyList(), val logo: String = "")
internal data class IptvList(
    val id: String, val name: String, val address: String, val document: String,
    val guideAddress: String, val offsetMinutes: Int, val enabled: Boolean = true,
    val updated: Long = 0, val playlist: String = "", val guideXml: String = "", val xtream: XtreamAccount? = null,
    val xtreamCacheKey: String = "", val playlistCacheKey: String = "", val importKind: IptvMediaKind? = null
) {
    val publicOnly get() = xtream != null || UserIptvNetwork.address(address)?.host == "raw.githubusercontent.com"
    val indexed get() = xtreamCacheKey.isNotEmpty() || playlistCacheKey.isNotEmpty()
}
internal data class IptvState(
    val lists: List<IptvList> = emptyList(), val favourites: Set<String> = emptySet(), val hidden: Set<String> = emptySet(),
    val channelFavourites: Map<String, Boolean> = emptyMap(), val channelHidden: Map<String, Boolean> = emptyMap()
) {
    // Explicit false overrides old source-level records, just as explicit true covers new sources.
    fun isFavourite(channel: LiveChannel): Boolean =
        channelFavourites.takeUnless { channel.event || channel.mediaKind != IptvMediaKind.LIVE }?.get(LiveChannels.channelNameKey(channel.name))
            ?: LiveChannels.channelMembers(channel).any { it.id in favourites }

    fun isHidden(channel: LiveChannel): Boolean =
        channelHidden.takeUnless { channel.event || channel.mediaKind != IptvMediaKind.LIVE }?.get(LiveChannels.channelNameKey(channel.name))
            ?: LiveChannels.channelMembers(channel).all { it.id in hidden }
}
internal data class XtreamSyncProgress(
    val listId: String,
    val completedCategories: Int,
    val totalCategories: Int,
    val failedCategories: Int = 0,
    val currentCategory: String = "",
    val running: Boolean = false,
    val paused: Boolean = false
)

internal object UserIptvNetwork {
    const val liveManifestLimit = 1024 * 1024
    @Volatile private var legacyContext:Context?=null
    @Volatile private var configuredClient:OkHttpClient?=null
    @Volatile private var configuredPublicClient:OkHttpClient?=null
    fun configure(context:Context){
        if(android.os.Build.VERSION.SDK_INT>=24)return
        synchronized(this){
            if(legacyContext==null){
                val appContext=context.applicationContext
                configuredClient=app.filmmerkezi.tv.LegacyTls.configure(appContext,defaultClient.newBuilder()).build()
                legacyContext=appContext
                configuredPublicClient=null
            }
        }
    }
    private fun builder()=legacyContext?.let{app.filmmerkezi.tv.LegacyTls.configure(it,OkHttpClient.Builder())}?:OkHttpClient.Builder()
    // This client has no eklenti cookies, credentials, interceptors or shared CDN policy.
    private val defaultClient by lazy { OkHttpClient.Builder().followRedirects(true).followSslRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(14, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val url = address(request.url.toString()) ?: throw IOException("IPTV address refused")
            chain.proceed(if (url == request.url) request else request.newBuilder().url(url).build())
        }.build() }
    val client:OkHttpClient get()=configuredClient?:defaultClient

    val publicClient: OkHttpClient get()=configuredPublicClient?:synchronized(this){
        configuredPublicClient?:restrictedClient { url -> publicAddress(url.toString()) != null }.also{configuredPublicClient=it}
    }

    fun xtreamClient(origin: HttpUrl, media: Boolean): OkHttpClient = restrictedClient(redirects = media) { url ->
        xtreamAddress(url.toString()) != null && if (media) {
            url.isHttps || !origin.isHttps
        } else sameOrigin(url, origin)
    }
    fun userMediaAddress(raw:String,base:HttpUrl?=null):HttpUrl? {
        val resolved=if(base==null)raw.toHttpUrlOrNull()else base.resolve(raw)
        return resolved?.let{xtreamAddress(it.newBuilder().fragment(null).build().toString())}
    }
    fun userMediaClient(origin:HttpUrl):OkHttpClient=restrictedClient { url ->
        userMediaAddress(url.toString())!=null&&(url.isHttps||!origin.isHttps)
    }

    private fun restrictedClient(redirects: Boolean = true, allowed: (HttpUrl) -> Boolean): OkHttpClient =
        builder().proxy(java.net.Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
            .connectTimeout(8, TimeUnit.SECONDS).readTimeout(14, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<java.net.InetAddress> =
                    Dns.SYSTEM.lookup(hostname).also { addresses ->
                        if (addresses.isEmpty() || addresses.any { !isPublic(it) })
                            throw java.net.UnknownHostException("Public live media address required")
                    }
            })
            .addInterceptor { chain ->
                var request = chain.request()
                for (hop in 0..5) {
                    if (!allowed(request.url)) throw IOException("Public media address refused")
                    val response = chain.proceed(request)
                    if (!redirects || response.code !in setOf(301, 302, 303, 307, 308)) return@addInterceptor response
                    val next = response.use {
                        it.header("Location")?.let(request.url::resolve)?.withoutEmptyFragment()
                    }
                    if (next == null || hop == 5 || request.url.isHttps && !next.isHttps)
                        throw IOException("Invalid live media redirect")
                    request = request.newBuilder().url(next).removeHeader("Cookie").removeHeader("Authorization").build()
                }
                throw IOException("Live media redirect limit")
            }.build()

    fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean = a.scheme == b.scheme && a.host == b.host && a.port == b.port

    fun xtreamAddress(raw: String): HttpUrl? = raw.takeIf { it.length in 1..4096 }?.toHttpUrlOrNull()?.takeIf {
        it.username.isEmpty() && it.password.isEmpty() && it.fragment == null &&
            ('.' in it.host || ':' in it.host) && !it.host.endsWith(".local") && !it.host.endsWith(".localhost") &&
            if (':' in it.host || it.host.all { char -> char.isDigit() || char == '.' }) {
                runCatching { isPublic(java.net.InetAddress.getByName(it.host)) }.getOrDefault(false)
            } else true
    }

    internal fun isPublic(address: java.net.InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isSiteLocalAddress ||
            address.isLinkLocalAddress || address.isMulticastAddress) return false
        val bytes = address.address.map { it.toInt() and 255 }
        if (bytes.size == 16) {
            return bytes[0] in 0x20..0x3f &&
                !(bytes[0] == 0x20 && (bytes[1] == 0x02 || bytes[1] == 0x01 && bytes[2] == 0x00 ||
                    bytes[1] == 0x01 && bytes[2] == 0x0d && bytes[3] == 0xb8))
        }
        val a = bytes[0]
        val b = bytes[1]
        val c = bytes[2]
        return a in 1..223 && a != 127 && !(a == 100 && b in 64..127) &&
            !(a == 192 && (b == 0 && c in setOf(0, 2) || b == 88 && c == 99)) &&
            !(a == 198 && (b in 18..19 || b == 51 && c == 100)) &&
            !(a == 203 && b == 0 && c == 113)
    }

    fun publicAddress(raw: String): HttpUrl? = address(raw)?.takeIf {
        it.port == 443 && '.' in it.host && ':' !in it.host && it.host.any(Char::isLetter) &&
            !it.host.endsWith(".local") && !it.host.endsWith(".localhost")
    }

    fun address(raw: String, base: HttpUrl? = null): HttpUrl? {
        if (raw.isBlank() || raw.length > 4096) return null
        return (if (base == null) raw.toHttpUrlOrNull() else base.resolve(raw))?.withoutEmptyFragment()?.takeIf {
            it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
        }
    }

    // A trailing hash in a redirect Location represents an empty browser fragment.
    private fun HttpUrl.withoutEmptyFragment(): HttpUrl =
        if (encodedFragment == "") newBuilder().fragment(null).build() else this

    fun read(input: InputStream, limit: Int, check: () -> Unit = {}): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            check()
            val count = input.read(buffer)
            if (count < 0) return output.toByteArray()
            if (output.size() + count > limit) throw IOException("IPTV content limit")
            output.write(buffer, 0, count)
        }
    }

    suspend fun fetch(url: HttpUrl, limit: Int): Pair<String, HttpUrl> {
        val (bytes, finalUrl) = fetchBytes(url, limit)
        return uncompress(bytes, limit) to finalUrl
    }

    fun uncompress(bytes: ByteArray, limit: Int): String {
        val content = if (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
            java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(bytes)).use { read(it, limit) }
        } else bytes
        return content.toString(Charsets.UTF_8)
    }

    suspend fun fetchBytes(url: HttpUrl, limit: Int, network: OkHttpClient = client, seconds: Long = 22,
        referer: String = ""):
        Pair<ByteArray, HttpUrl> = suspendCancellableCoroutine { continuation ->
        val call = network.newBuilder().callTimeout(seconds, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url(url).apply { if (referer.isNotEmpty()) header("Referer", referer) }.build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(IOException("IPTV request failed"))
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        if (!it.isSuccessful) throw IOException("IPTV request failed")
                        read(it.body.byteStream(), limit) to it.request.url
                    }
                    if (continuation.isActive) continuation.resume(result)
                } catch (_: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(IOException("IPTV response failed"))
                }
            }
        })
    }
}

internal object UserIptvParser {
    const val playlistLimit = 10 * 1024 * 1024
    const val normalizedLimit = 32 * 1024 * 1024
    const val channelLimit = 30_000
    const val guideLimit = 2 * 1024 * 1024
    private val attrs = Regex("""([\w-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val media = Regex("""\.(m3u8|mpd|mp4|ts|webm|m4v)$""", RegexOption.IGNORE_CASE)
    private val nonMedia = Regex("""\.html?/?$""", RegexOption.IGNORE_CASE)
    private val vodFile = Regex("\\.(mp4|m4v|mkv|webm|avi|mov)$", RegexOption.IGNORE_CASE)
    private val temporaryQuery = setOf("t", "token", "sig", "signature", "auth", "expires", "exp", "session", "hdnea", "hdnts")
    internal fun streamLocation(url: HttpUrl): String {
        val stable = url.newBuilder().query(null)
        url.queryParameterNames.sorted().filterNot {
            it.lowercase(Locale.ROOT) in temporaryQuery
        }.forEach { name ->
            url.queryParameterValues(name).forEach { value -> stable.addQueryParameter(name, value) }
        }
        return stable.build().toString()
    }
    private fun attributes(line: String) = attrs.findAll(line).associate {
        it.groupValues[1].lowercase(Locale.ROOT) to (it.groups[2]?.value ?: it.groupValues[3])
    }
    private fun clean(s: String, length: Int) = s.filterNot(Char::isISOControl).trim().take(length)
    private fun divider(s: String): Int {
        var quote = ' '
        return s.indexOfFirst {
            if (it == quote) quote = ' '
            else if (quote == ' ' && (it == '\'' || it == '"')) quote = it
            it == ',' && quote == ' '
        }
    }

    data class Parsed(val guide: String, val channels: List<LiveChannel>, val normalized: String)

    fun playlist(text: String, listId: String, source: String, base: HttpUrl? = null,
        xtreamServer: HttpUrl? = null, trustedNormalized:Boolean=false, forcedKind:IptvMediaKind?=null, check: () -> Unit = {}): Parsed {
        require(text.toByteArray().size <= if(trustedNormalized)normalizedLimit else playlistLimit)
        val normalized = StringBuilder()
        val channels = mutableListOf<LiveChannel>()
        val streamIdentity = mutableSetOf<Pair<String, String>>()
        val guide = scan(text.lineSequence(), listId, source, base, xtreamServer, check,
            forcedKind = forcedKind, header = { normalized.append(it) }) { row, location, entry ->
            if (streamIdentity.add(row.id to location)) {
                channels += row
                require(channels.size <= channelLimit)
                normalized.append(entry)
            }
        }
        val normalizedBody = normalized.toString()
        require(channels.isNotEmpty() && normalizedBody.toByteArray().size <= normalizedLimit)
        val counts = channels.groupingBy { it.id }.eachCount()
        val distinct = channels.map {
            if (counts.getValue(it.id) == 1) it else {
                val location = streamLocation(requireNotNull(it.url.toHttpUrlOrNull()))
                it.copy(id = it.id + "-" + UpdateProtocol.sha(location.toByteArray()))
            }
        }
        return Parsed(guide, distinct, normalizedBody)
    }

    /** Shared row semantics; the file importer sends rows straight to SQLite instead of a heap list. */
    internal fun scan(input: Sequence<String>, listId: String, source: String, base: HttpUrl? = null,
        xtreamServer: HttpUrl? = null, check: () -> Unit = {}, forcedKind:IptvMediaKind?=null, header: (String) -> Unit,
        entry: (LiveChannel, String, String) -> Unit): String {
        val lines = input.map(String::trim).iterator()
        require(lines.hasNext())
        val first = lines.next().removePrefix("\uFEFF")
        require(first == "#EXTM3U" || first.startsWith("#EXTM3U "))
        val head = attributes(first)
        val guide = UserIptvNetwork.address(head["x-tvg-url"] ?: head["url-tvg"] ?: head["tvg-url"].orEmpty(), base)
        header(buildString { append("#EXTM3U"); if (guide != null) append(" x-tvg-url=\"$guide\""); append('\n') })
        var pending: String? = null
        var unsupported = false
        val requestHeaders=linkedMapOf<String,String>()
        while (lines.hasNext()) {
            check()
            val line = lines.next()
            when {
                line.startsWith("#EXT-X-", true) -> throw IllegalArgumentException("Expected IPTV channel list")
                line.startsWith("#EXTINF:", true) -> { pending = line; unsupported = false;requestHeaders.clear() }
                line.startsWith("#EXTVLCOPT:",true) -> {
                    val key=line.substringAfter(':').substringBefore('=').lowercase(Locale.ROOT)
                    val value=line.substringAfter('=',"").trim()
                    val name=when(key){"http-user-agent"->"User-Agent";"http-referrer","http-referer"->"Referer";else->null}
                    if(name==null||value.isBlank()||value.length>4096||value.any(Char::isISOControl)||
                        name=="Referer"&&UserIptvNetwork.userMediaAddress(value)==null)unsupported=true
                    else requestHeaders[name]=value
                }
                line.startsWith("#KODIPROP:", true) ||
                    line.startsWith("#EXTHTTP:", true) -> { unsupported = true }
                line.isEmpty() || line.startsWith('#') -> Unit
                else -> {
                    val info = pending
                    pending = null
                    if (info == null || unsupported) continue
                    val split = divider(info)
                    if (split < 0) continue
                    val a = attributes(info.substring(0, split))
                    val name = clean(info.substring(split + 1).ifBlank { a["tvg-name"].orEmpty() }, 160)
                    val url = if (xtreamServer != null) UserIptvNetwork.xtreamAddress(line)?.takeIf {
                        UserIptvNetwork.sameOrigin(it, xtreamServer)
                    } else UserIptvNetwork.userMediaAddress(line, base)
                    if (url == null) continue
                    if (name.isEmpty() || nonMedia.containsMatchIn(url.encodedPath)) continue
                    val tvg = clean(a["tvg-id"].orEmpty(), 160).takeUnless { it == "-" }.orEmpty()
                    val group = clean(a["group-title"].orEmpty(), 80)
                    val logo = UserIptvNetwork.address(a["tvg-logo"].orEmpty(), base)?.toString().orEmpty()
                    val event = a["live-kind"].equals("event", true) || a["live-kind"].equals("match", true)
                    val duration = info.substringAfter(':').substringBefore(' ').substringBefore(',').toDoubleOrNull() ?: -1.0
                    val type = listOf("tvg-type", "media-type", "content-type", "stream-type", "type").firstNotNullOfOrNull { a[it] }.orEmpty()
                    val detectedKind = mediaKind(type, duration, url.encodedPath)
                    val kind = forcedKind ?: detectedKind
                    val identity = listOf(listId, tvg, name.lowercase(Locale.ROOT), group.lowercase(Locale.ROOT))
                    val id = UpdateProtocol.sha(identity.joinToString("\u0000").toByteArray())
                    val location = streamLocation(url)
                    val channel = LiveChannel(id, name, group, url.toString(), false, tvgId = tvg,
                        logo = logo, event = event && kind == IptvMediaKind.LIVE, listId = listId, source = source, mediaKind = kind,requestHeaders=requestHeaders.toMap())
                    fun String.field() = replace("\"", "").replace('\r', ' ').replace('\n', ' ')
                    val normalized = StringBuilder()
                    normalized.append("#EXTINF:-1 tvg-id=\"${tvg.field()}\" group-title=\"${group.field()}\" tvg-logo=\"${logo.field()}\"")
                    if (event) normalized.append(" live-kind=\"event\"")
                    // Keep source evidence so switching back to Automatic can undo a user override.
                    normalized.append(" media-type=\"${detectedKind.name.lowercase(Locale.ROOT)}\"")
                    normalized.append(",").append(name).append('\n')
                    requestHeaders.forEach{(key,value)->normalized.append("#EXTVLCOPT:")
                        .append(if(key=="User-Agent")"http-user-agent"else"http-referrer").append('=').append(value).append('\n')}
                    normalized.append(url).append('\n')
                    entry(channel, location, normalized.toString())
                }
            }
        }
        return guide?.toString().orEmpty()
    }

    fun mediaMime(url: HttpUrl): String? = when (media.find(url.encodedPath)?.groupValues?.get(1)?.lowercase(Locale.ROOT)) {
        "m3u8" -> androidx.media3.common.MimeTypes.APPLICATION_M3U8
        "mpd" -> androidx.media3.common.MimeTypes.APPLICATION_MPD
        else -> null
    }

    fun time(value: String): Long? {
        val match = Regex("""(\d{12}|\d{14})\s*([+-]\d{4}|Z)?""").matchEntire(value.trim()) ?: return null
        val digits = match.groupValues[1].padEnd(14, '0')
        val zone = match.groupValues[2].takeUnless { it.isEmpty() || it == "Z" } ?: "+0000"
        val format = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ROOT).apply { isLenient = false }
        return format.parse("$digits $zone", ParsePosition(0))?.time
    }
    private fun mediaKind(type: String, duration: Double, path: String): IptvMediaKind = when (type.trim().lowercase(Locale.ROOT)) {
        "live", "tv", "channel", "radio" -> IptvMediaKind.LIVE
        "series", "episode" -> IptvMediaKind.SERIES
        "video", "movie", "movies", "film", "vod" -> IptvMediaKind.VOD
        else -> when {
            duration.isFinite() && duration > 0 -> IptvMediaKind.VOD
            path.startsWith("/series/", true) -> IptvMediaKind.SERIES
            path.startsWith("/movie/", true) || vodFile.containsMatchIn(path) -> IptvMediaKind.VOD
            else -> IptvMediaKind.LIVE
        }
    }

    fun guide(xml: String, ids: Set<String>, now: Long, check: () -> Unit = {}): Map<String, IptvGuide> {
        if (xml.isBlank() || ids.isEmpty()) return emptyMap()
        require(xml.toByteArray().size <= guideLimit && !Regex("<!\\s*(?:DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(xml))
        val programmes = mutableMapOf<String, MutableList<IptvProgram>>()
        val icons = mutableMapOf<String, String>()
        var depth = 0
        var channel = ""
        var programme = ""
        var start: Long? = null
        var end: Long? = null
        var field = ""
        var collectionDepth = 0
        var title = ""
        var description = ""
        val buffer = StringBuilder()
        var count = 0
        val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = false }.newSAXParser()
        parser.parse(InputSource(xml.reader()), object : DefaultHandler() {
            override fun resolveEntity(publicId: String?, systemId: String?) = throw IOException("XML external entity")
            override fun startElement(uri: String?, localName: String?, name: String, a: Attributes) {
                check()
                depth++
                require(depth <= 32 && ++count <= 160_000)
                if (depth == 1) require(name == "tv")
                if (depth == 2 && name == "channel") channel = a.getValue("id").orEmpty().takeIf { it in ids }.orEmpty()
                if (depth == 2 && name == "programme") {
                    programme = a.getValue("channel").orEmpty().takeIf { it in ids }.orEmpty()
                    start = if (programme.isBlank()) null else time(a.getValue("start").orEmpty())
                    end = if (programme.isBlank()) null else time(a.getValue("stop").orEmpty())
                    title = ""
                    description = ""
                }
                if (depth == 3 && channel.isNotEmpty() && name == "icon")
                    UserIptvNetwork.address(a.getValue("src").orEmpty())?.let { icons.putIfAbsent(channel, it.toString()) }
                if (depth == 3 && programme.isNotEmpty() && (name == "title" && title.isBlank() || name == "desc" && description.isBlank())) {
                    field = name
                    collectionDepth = depth
                    buffer.clear()
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (field.isNotEmpty() && buffer.length < 600) buffer.append(ch, start, minOf(length, 600 - buffer.length))
            }
            override fun endElement(uri: String?, localName: String?, name: String) {
                if (depth == collectionDepth && field.isNotBlank()) {
                    if (field == "title") title = clean(buffer.toString(), 180) else description = clean(buffer.toString(), 600)
                    field = ""
                }
                if (depth == 2 && name == "programme" && programme.isNotBlank()) {
                    val from = start
                    val to = end
                    if (from != null && to != null && to > from && to >= now - 172_800_000 &&
                        from <= now + 259_200_000 && title.isNotEmpty()) {
                        val list = programmes.getOrPut(programme) { mutableListOf() }
                        if (list.size < 150) list.add(IptvProgram(from, to, title, description))
                    }
                    programme = ""
                }
                if (depth == 2 && name == "channel") channel = ""
                depth--
            }
        })
        return (icons.keys + programmes.keys).associateWith { id ->
            IptvGuide(programmes[id].orEmpty().sortedBy { it.start }, icons[id].orEmpty())
        }
    }
}

internal class UserIptv(
    private val context: Context,
    storage: File = File(context.filesDir, "user-iptv.json"),
    private val fetch: suspend (HttpUrl, Int) -> Pair<String, HttpUrl> = UserIptvNetwork::fetch,
    private val now: () -> Long = System::currentTimeMillis,
    private val streamNetworkLists:Boolean=false,
    private val readXtreamCategory: suspend (HttpUrl, XtreamAccount, String) -> List<XtreamChannelCache.Entry> =
        XtreamIptv::readCategory
) {
    init{UserIptvNetwork.configure(context)}
    private val access = Mutex()
    private val running = mutableSetOf<String>()
    private val retryNotBefore = mutableMapOf<String, Long>()
    private val file = AtomicFile(storage)
    private val channelCache by lazy { XtreamChannelCache(context, storage.nameWithoutExtension + "-channels.db") }
    private val playlistCache by lazy { PlaylistChannelCache(context, storage.parentFile!!, storage.nameWithoutExtension + "-playlists.db") }
    private val catalogueScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val categoryRequest = Mutex()
    private val syncJobs = mutableMapOf<String, Job>()
    private val mutableXtreamSync = MutableStateFlow<Map<String, XtreamSyncProgress>>(emptyMap())
    val xtreamSyncProgress: StateFlow<Map<String, XtreamSyncProgress>> = mutableXtreamSync
    private val mutableFileSync = MutableStateFlow<Map<String, IptvFileSync>>(emptyMap())
    val fileSyncProgress: StateFlow<Map<String, IptvFileSync>> = mutableFileSync
    private val fileImportJobs = mutableMapOf<String, Deferred<Unit>>()

    fun beginFileImport(input: IptvList, totalBytes: Long? = null, open: () -> InputStream): Deferred<Unit> =
        enqueueFileWork(input.id) { importFile(input, totalBytes = totalBytes, open = open) }
    fun beginListSync(input: IptvList): Deferred<Unit> = enqueueFileWork(input.id) { save(input) }
    private fun enqueueFileWork(id: String, work: suspend () -> Unit): Deferred<Unit> =
        synchronized(fileImportJobs) {
            check(fileImportJobs[id]?.isActive != true) { "IPTV import already running" }
            val task = catalogueScope.async(start = CoroutineStart.LAZY) { work() }
            fileImportJobs[id] = task
            task.invokeOnCompletion { synchronized(fileImportJobs) { if (fileImportJobs[id] === task) fileImportJobs.remove(id) } }
            task.start()
            task
        }
    fun cancelFileImport(id: String) { synchronized(fileImportJobs) { fileImportJobs[id]?.cancel() } }
    private fun publishSync(value: IptvFileSync) {
        mutableFileSync.update { old -> (old.filterKeys { it != value.listId } + (value.listId to value)).entries.toList().takeLast(16).associate { it.toPair() } }
    }
    private val catalogueChanges = MutableStateFlow(0L)
    val catalogueRevision: StateFlow<Long> = catalogueChanges
    private var initialized = false
    private val mutable = MutableStateFlow(IptvState())
    val state: StateFlow<IptvState> = mutable
    private val prefs = context.getSharedPreferences("live_tv", 0)
    private val listPeriod = 3L * 24 * 60 * 60 * 1000
    private val guidePeriod = 3L * 60 * 60 * 1000

    suspend fun load() = withContext(Dispatchers.IO) {
        access.withLock {
            if (!initialized) {
                val previous = if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) {
                    val o = file.openRead().use { JSONObject(UserIptvNetwork.read(it, storeLimit).toString(Charsets.UTF_8)) }
                    val a = o.getJSONArray("lists")
                    IptvState((0 until a.length()).map { decode(a.getJSONObject(it)) }, strings(o, "favourites"), strings(o, "hidden"),
                        channelFlags(o, "channelFavourites"), channelFlags(o, "channelHidden"))
                } else IptvState(favourites = prefs.getStringSet("favourites", emptySet()).orEmpty().toSet())
                mutable.value = previous
                initialized = true
            }
        }
    }

    fun newList(name: String, document: String = "") = IptvList(UUID.randomUUID().toString(), name, "", document, "", 0)

    suspend fun saveIndexed(input: IptvList, categories: List<XtreamIptv.Category>) = withContext(Dispatchers.IO) {
        require(categories.isNotEmpty() && input.name.isNotBlank())
        val account = requireNotNull(input.xtream)
        val origin = requireNotNull(XtreamIptv.server(input.address))
        load()
        access.withLock {
            val current = mutable.value
            val old = current.lists.firstOrNull { it.id == input.id }
            val previousAccount = old?.xtream
            val sameAccount = old?.address == input.address && previousAccount?.username == account.username &&
                previousAccount?.password == account.password
            val key = old?.xtreamCacheKey?.takeIf { sameAccount && it.isNotEmpty() } ?: UUID.randomUUID().toString()
            require(old != null || current.lists.size < 16)
            val migrated = if (sameAccount && old != null && old.playlist.isNotBlank())
                UserIptvParser.playlist(old.playlist, old.id, old.name, xtreamServer = origin).channels else emptyList()
            val replacements = HashMap<String, String>()
            try {
                channelCache.replaceCategories(key, categories)
                if (migrated.isNotEmpty()) {
                    val groups = channelCache.groups(listOf(key))
                    val entries = linkedMapOf<XtreamChannelCache.Group, MutableList<XtreamChannelCache.Entry>>()
                    for (channel in migrated) {
                        val id = UserIptvNetwork.xtreamAddress(channel.url)?.pathSegments?.lastOrNull()?.substringBeforeLast('.')
                        if (id == null || !id.matches(Regex("[0-9]{1,18}"))) continue
                        replacements[channel.id] = XtreamChannelCache.identity(input.id, id)
                        val group = groups.firstOrNull { it.id == old?.xtream?.categoryId && it.name == channel.group }
                            ?: groups.firstOrNull { it.name == channel.group } ?: continue
                        entries.getOrPut(group) { mutableListOf() }
                            .add(XtreamChannelCache.Entry(id, channel.name, channel.tvgId, channel.logo))
                    }
                    entries.forEach { (group, rows) ->
                        channelCache.replaceChannels(group, input.id, rows.distinctBy { it.id }, old?.updated ?: now())
                    }
                }
                val next = input.copy(playlist = "", guideXml = old?.guideXml?.takeIf { sameAccount }.orEmpty(),
                    updated = now(), xtreamCacheKey = key,playlistCacheKey="")
                val lists = if (old == null) current.lists + next else current.lists.map { if (it.id == input.id) next else it }
                fun migrate(ids: Set<String>): Set<String> = ids.mapTo(HashSet()) { replacements[it] ?: it }
                persist(current.copy(lists = lists, favourites = migrate(current.favourites), hidden = migrate(current.hidden)))
            } catch (e: Exception) {
                if (key != old?.xtreamCacheKey) runCatching { channelCache.remove(key) }
                throw e
            }
            old?.xtreamCacheKey?.takeIf { it.isNotEmpty() && it != key }?.let { obsolete ->
                syncJobs.remove(obsolete)?.cancel()
                runCatching { channelCache.remove(obsolete) }
            }
            old?.playlistCacheKey?.takeIf{it.isNotEmpty()}?.let{runCatching{playlistCache.remove(it)}}
            catalogueChanges.value++
            if (old == null || !sameAccount || now() - old.updated >= guidePeriod) {
                catalogueScope.launch { refreshIndexedGuide(input.id, key) }
            }
        }
    }

    private suspend fun refreshIndexedGuide(id: String, key: String) {
        val list = state.value.lists.firstOrNull { it.id == id && it.xtreamCacheKey == key && it.enabled } ?: return
        val base = requireNotNull(XtreamIptv.server(list.address))
        val account = requireNotNull(list.xtream)
        try {
            val custom = list.guideAddress.isNotBlank()
            val url = if (custom) requireNotNull(UserIptvNetwork.publicAddress(list.guideAddress))
                else account.endpoint(base, "xmltv.php")
            val client = if (custom) UserIptvNetwork.publicClient else UserIptvNetwork.xtreamClient(base, media = false)
            val bytes = UserIptvNetwork.fetchBytes(url, UserIptvParser.guideLimit, client, 12).first
            val xml = UserIptvNetwork.uncompress(bytes, UserIptvParser.guideLimit)
            val job = currentCoroutineContext()
            UserIptvParser.guide(xml, setOf("guide-validation"), now()) { job.ensureActive() }
            access.withLock {
                val current = mutable.value
                if (current.lists.none { it.id == id && it.xtreamCacheKey == key && it.guideAddress == list.guideAddress }) return@withLock
                persist(current.copy(lists = current.lists.map { if (it.id == id) it.copy(guideXml = xml) else it }))
                catalogueChanges.value++
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Preserve the last usable guide if this optional request fails. */ }
    }

    suspend fun indexedGroups(kind: IptvMediaKind = IptvMediaKind.LIVE): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val accounts = state.value.lists.filter { it.enabled && it.xtreamCacheKey.isNotEmpty() }
            .associateBy(IptvList::xtreamCacheKey)
        ((channelCache.groups(accounts.keys.toList()).filter{XtreamIptv.categoryKind(it.id)==kind}.map { it.name to accounts.getValue(it.owner).name }) +
            playlistCache.groups(state.value.lists.filter { it.enabled && it.playlistCacheKey.isNotEmpty() },kind)).distinct()
    }

    suspend fun indexedChannels(group: String?, source: String?, terms: List<String>, allowed: Set<String>?,
        hidden: Set<String>, limit: Int, alphabetical: Boolean,
        allowedChannels: Map<String, Boolean> = emptyMap(), hiddenChannels: Map<String, Boolean> = emptyMap(),
        eventsOnly: Boolean = false, mediaKind:IptvMediaKind=IptvMediaKind.LIVE,
        groupMovies:Boolean=false,favourites:Set<String> = emptySet()): List<LiveChannel> = withContext(Dispatchers.IO) {
        val accounts = state.value.lists.filter { it.enabled && it.xtreamCacheKey.isNotEmpty() &&
            (source == null || source == it.name) }
        val xtream = if (eventsOnly) emptyList() else channelCache.channels(accounts, group, terms, allowed, hidden,
            limit, alphabetical, if(mediaKind==IptvMediaKind.LIVE)allowedChannels else emptyMap(),
            if(mediaKind==IptvMediaKind.LIVE)hiddenChannels else emptyMap(),mediaKind)
        val lists=state.value.lists.filter { it.enabled && it.playlistCacheKey.isNotEmpty() && (source==null||source==it.name) }
        val job=currentCoroutineContext()
        val playlists = if(groupMovies&&mediaKind==IptvMediaKind.VOD&&!eventsOnly)
            playlistCache.movies(lists,group,terms,allowed,hidden,favourites,limit,alphabetical){job.ensureActive()}
        else playlistCache.channels(lists, group, terms, allowed, hidden, limit, alphabetical,
            allowedChannels, hiddenChannels, eventsOnly,mediaKind)
        val combined = xtream + playlists
        (if (alphabetical) combined.sortedBy { app.filmmerkezi.tv.core.TextKey.fold(it.name) } else combined).take(limit)
    }

    suspend fun movieSources(channel:LiveChannel,source:String?=null,includeHidden:Boolean=false):List<LiveChannel> = withContext(Dispatchers.IO) {
        load()
        val key=IptvMovieIdentity.key(channel)
        if(key.isEmpty())return@withContext LiveChannels.channelMembers(channel)
        val job=currentCoroutineContext()
        val state=state.value
        val lists=state.lists.filter{it.enabled&&(source==null||it.name==source)}
        val hidden=if(includeHidden)emptySet()else state.hidden
        val indexed=playlistCache.movieSources(lists.filter{it.playlistCacheKey.isNotEmpty()},key,hidden){job.ensureActive()}
        val inline=lists.filter{!it.indexed&&it.xtream==null&&it.playlist.isNotEmpty()}.flatMap { list ->
            UserIptvParser.playlist(list.playlist,list.id,list.name,trustedNormalized=true,forcedKind=list.importKind){job.ensureActive()}.channels
                .filter{it.id !in hidden&&IptvMovieIdentity.key(it)==key}.map{it.copy(movieKey=key)}
        }
        (indexed+inline).distinctBy(LiveChannels::sourceKey)
    }

    suspend fun loadXtreamGroup(group: String, source: String?, force: Boolean,kind:IptvMediaKind=IptvMediaKind.LIVE): Boolean = withContext(Dispatchers.IO) {
        val accounts = state.value.lists.filter { it.enabled && it.xtreamCacheKey.isNotEmpty() &&
            (source == null || source == it.name) }.associateBy(IptvList::xtreamCacheKey)
        var success = true
        for (entry in channelCache.groups(accounts.keys.toList()).filter { it.name == group && XtreamIptv.categoryKind(it.id)==kind }) {
            try { syncCategory(accounts.getValue(entry.owner), entry, force) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { success = false }
        }
        success
    }
    suspend fun xtreamEpisodes(series:LiveChannel):List<LiveChannel> = withContext(Dispatchers.IO) {
        val list=state.value.lists.firstOrNull{it.id==series.listId&&it.enabled}?:throw IOException("Missing IPTV account")
        val account=requireNotNull(list.xtream)
        val base=requireNotNull(XtreamIptv.server(list.address))
        XtreamIptv.seriesEpisodes(base,account,series.xtreamSeriesId).map{episode->
            val label=listOfNotNull(episode.season?.let{"S$it"},episode.number?.let{"B$it"},episode.title.takeIf{it.isNotBlank()}).joinToString(" · ").ifBlank{episode.id}
            LiveChannel(XtreamChannelCache.identity(list.id,"series-episode:${episode.id}"),label,series.name,
                XtreamIptv.media(base,account,episode.id,IptvMediaKind.SERIES,episode.extension).toString(),false,
                logo=series.logo,listId=list.id,source=list.name,publicOnly=true,xtreamOrigin=base.toString(),mediaKind=IptvMediaKind.SERIES)
        }
    }

    suspend fun startXtreamSync(id: String) = withContext(Dispatchers.IO) {
        load()
        access.withLock {
            val account = state.value.lists.firstOrNull { it.id == id && it.enabled } ?: return@withLock
            val key = account.xtreamCacheKey
            if (key.isEmpty() || syncJobs[key]?.isActive == true) return@withLock
            val groups = channelCache.groups(listOf(key)).filter { XtreamIptv.categoryKind(it.id)==IptvMediaKind.LIVE && (it.updated == 0L || now() - it.updated >= listPeriod) }
            val initial = XtreamSyncProgress(id, 0, groups.size, running = groups.isNotEmpty())
            mutableXtreamSync.value = mutableXtreamSync.value + (id to initial)
            if (groups.isEmpty()) return@withLock
            val worker = catalogueScope.launch(start = CoroutineStart.LAZY) {
                var completed = 0
                var failures = 0
                var consecutiveFailures = 0
                val workerJob = checkNotNull(currentCoroutineContext()[Job])
                try {
                    for (entry in groups) {
                        if (state.value.lists.none { it.xtreamCacheKey == key && it.enabled }) break
                        setXtreamProgress(id) { it.copy(currentCategory = entry.name) }
                        try {
                            syncCategory(account, entry, false)
                            consecutiveFailures = 0
                        }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) {
                            failures++
                            consecutiveFailures++
                        }
                        completed++
                        setXtreamProgress(id) {
                            it.copy(completedCategories = completed, failedCategories = failures, currentCategory = "")
                        }
                        if (consecutiveFailures >= 3) break
                        delay(200)
                    }
                    val remaining = channelCache.groups(listOf(key)).count { XtreamIptv.categoryKind(it.id)==IptvMediaKind.LIVE && (it.updated == 0L || now() - it.updated >= listPeriod) }
                    setXtreamProgress(id) {
                        it.copy(running = false, paused = remaining > 0, currentCategory = "")
                    }
                } catch (e: CancellationException) {
                    setXtreamProgress(id) { it.copy(running = false, paused = true, currentCategory = "") }
                    throw e
                } finally {
                    withContext(NonCancellable) {
                        access.withLock { if (syncJobs[key] === workerJob) syncJobs.remove(key) }
                    }
                }
            }
            syncJobs[key] = worker
            worker.start()
        }
    }

    private fun setXtreamProgress(id: String, change: (XtreamSyncProgress) -> XtreamSyncProgress) {
        mutableXtreamSync.update { current ->
            current[id]?.let { current + (id to change(it)) } ?: current
        }
    }

    suspend fun pauseXtreamSync(id: String) {
        load()
        val job = access.withLock {
            val key = state.value.lists.firstOrNull { it.id == id }?.xtreamCacheKey ?: return@withLock null
            syncJobs[key]
        }
        job?.cancelAndJoin()
    }

    private suspend fun syncCategory(list: IptvList, group: XtreamChannelCache.Group, force: Boolean) =
        categoryRequest.withLock {
            val current = channelCache.groups(listOf(group.owner)).firstOrNull { it.id == group.id } ?: return@withLock
            if (!force && current.updated > 0 && now() - current.updated < listPeriod) return@withLock
            val base = requireNotNull(XtreamIptv.server(list.address))
            val rows = readXtreamCategory(base, requireNotNull(list.xtream), group.id)
            currentCoroutineContext().ensureActive()
            access.withLock commit@{
                if (state.value.lists.none { it.xtreamCacheKey == group.owner && it.enabled }) return@commit
                channelCache.replaceChannels(current, list.id, rows, now())
                catalogueChanges.value++
            }
        }

    suspend fun save(input: IptvList) = saveList(input, null)

    suspend fun importFile(input: IptvList, body: String) =
        saveList(input.copy(address = "", document = importedFile), body)

    /** A reopenable provider stream avoids holding the file, normalized copy and rows together in RAM. */
    suspend fun importFile(input: IptvList, progress: (Int) -> Unit = {}, totalBytes: Long? = null, open: () -> InputStream) = withContext(Dispatchers.IO) {
        load()
        val old = state.value.lists.firstOrNull { it.id == input.id }
        val edited = input.copy(name = input.name.trim(), address = "", document = importedFile,
            guideAddress = input.guideAddress.trim())
        require(edited.xtream == null && edited.name.isNotEmpty() && edited.name.length <= 100 &&
            edited.offsetMinutes in -840..840)
        require(edited.guideAddress.isEmpty() || UserIptvNetwork.address(edited.guideAddress) != null)
        importStream(old, edited, false, progress, totalBytes, open=open)
    }

    private suspend fun importStream(old: IptvList?, input: IptvList, trusted: Boolean,
        progress: (Int) -> Unit = {}, totalBytes: Long? = null, base:HttpUrl?=null, open: () -> InputStream): Unit = withContext(Dispatchers.IO) {
        check(access.withLock { running.add(input.id) }) { "IPTV operation in progress" }
        val key = UUID.randomUUID().toString()
        var status = IptvFileSync(input.id, input.name, totalBytes = totalBytes ?: old?.playlistCacheKey?.takeIf { trusted && it.isNotEmpty() }?.let { playlistCache.size(it) })
        fun status(phase: IptvSyncPhase = status.phase, records: Int = status.records, bytes: Long = status.bytes) {
            status = status.copy(phase = phase, records = records, bytes = bytes, updatedAt = System.currentTimeMillis())
            publishSync(status)
        }
        try {
            status()
            val job = currentCoroutineContext()
            val result = open().use { playlistCache.writeStreaming(key, input, it, trusted,
                progress = { count -> status(records = count); progress(count) },
                bytesRead = { bytes -> if (bytes - status.bytes >= 256 * 1024 || bytes == status.totalBytes) status(bytes = bytes) }, base=base) { job.ensureActive() } }
            status(IptvSyncPhase.INDEXING, records = result.count)
            val address = input.guideAddress.ifBlank { result.guide }
            val previousGuide = old?.takeIf { it.guideAddress == input.guideAddress }?.guideXml.orEmpty()
            val xml = if (address.isEmpty()) "" else try {
                status(IptvSyncPhase.GUIDE)
                val downloaded = fetch(requireNotNull(UserIptvNetwork.address(address)), UserIptvParser.guideLimit).first
                UserIptvParser.guide(downloaded, playlistCache.guideIds(key), now()) { job.ensureActive() }
                downloaded
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { previousGuide }
            access.withLock {
                status(IptvSyncPhase.SAVING)
                val current = mutable.value
                require(current.lists.firstOrNull { it.id == input.id } == old) { "IPTV list changed" }
                require(old != null || current.lists.size < 16)
                job.ensureActive()
                val next = input.copy(playlist = "", playlistCacheKey = key, guideXml = xml, updated = now())
                val lists = if (old == null) current.lists + next else current.lists.map { if (it.id == input.id) next else it }
                persist(current.copy(lists = lists))
                old?.playlistCacheKey?.takeIf { it.isNotEmpty() }?.let { runCatching { playlistCache.remove(it) } }
                catalogueChanges.value++
            }
            status(IptvSyncPhase.COMPLETE)
        } catch (e: Exception) {
            runCatching { playlistCache.remove(key) }
            status(if (e is CancellationException) IptvSyncPhase.CANCELLED else IptvSyncPhase.FAILED)
            throw e
        } finally { withContext(NonCancellable) { access.withLock { running.remove(input.id) } } }
    }

    private suspend fun importAddress(old:IptvList?,input:IptvList) {
        val url=requireNotNull(UserIptvNetwork.address(input.address))
        val downloaded=try {
            PlaylistDownload.fetch(url,context.cacheDir,
                if(input.publicOnly)UserIptvNetwork.publicClient else UserIptvNetwork.client) { bytes ->
                publishSync(IptvFileSync(input.id,input.name,bytes=bytes))
            }
        }catch(e:Exception) {
            publishSync(IptvFileSync(input.id,input.name,phase=if(e is CancellationException)IptvSyncPhase.CANCELLED else IptvSyncPhase.FAILED))
            throw e
        }
        try { importStream(old,input,false,totalBytes=downloaded.file.length(),base=downloaded.base){downloaded.file.inputStream()} }
        finally {downloaded.file.delete()}
    }

    suspend fun indexedPlaylistCount(list: IptvList): Int = withContext(Dispatchers.IO) {
        playlistCache.count(list.playlistCacheKey)
    }

    private suspend fun saveList(input: IptvList, importedBody: String?) = withContext(Dispatchers.IO) {
        load()
        val old = mutable.value.lists.firstOrNull { it.id == input.id }
        val edited = input.copy(name = input.name.trim(), address = input.address.trim(), guideAddress = input.guideAddress.trim())
        require(edited.name.isNotEmpty() && edited.name.length <= 100 && edited.offsetMinutes in -840..840)
        if (edited.xtream != null) require(edited.document.isEmpty() && XtreamIptv.server(edited.address) != null)
        else if (edited.document.isEmpty()) require(UserIptvNetwork.address(edited.address) != null)
        if (edited.guideAddress.isNotEmpty()) require(UserIptvNetwork.address(edited.guideAddress) != null)
        val bodyChanged = importedBody != null || old == null || old.address != edited.address ||
            old.document != edited.document || old.xtream != edited.xtream || old.importKind != edited.importKind
        val guideChanged = bodyChanged || old.guideAddress != edited.guideAddress
        if (importedBody == null && edited.playlistCacheKey.isNotEmpty() && guideChanged &&
            (edited.document == importedFile || old?.let { it.address == edited.address && it.document == edited.document && it.xtream==null } == true)) {
            importStream(old, edited, true) { playlistCache.open(edited.playlistCacheKey) }
            return@withContext
        }
        if(streamNetworkLists&&importedBody==null&&edited.xtream==null&&edited.document.isEmpty()&&bodyChanged) {
            importAddress(old,edited);return@withContext
        }
        transact(old, edited, bodyChanged, guideChanged, importedBody)
    }

    suspend fun refresh(force: Boolean, listIds: Set<String>? = null): Boolean = coroutineScope {
        if (listIds?.isEmpty() == true) return@coroutineScope true
        load()
        val clock = now()
        val delays = access.withLock { retryNotBefore.toMap() }
        state.value.lists.filter { (listIds == null || it.id in listIds) && it.enabled &&
            it.xtreamCacheKey.isEmpty() && (force || it.document.isEmpty() &&
            clock - it.updated >= listPeriod && clock >= (delays[it.id] ?: 0)) }
            .let { lists ->
                // Limit playlist downloads, XML parsing and heap use even when many lists are configured.
                var success = true
                for (list in lists) {
                    try {
                        if (list.document == importedFile && list.playlistCacheKey.isNotEmpty())
                            importStream(list, list, true) { playlistCache.open(list.playlistCacheKey) }
                        else if(streamNetworkLists&&list.xtream==null&&list.document.isEmpty())importAddress(list,list)
                        else transact(list, list, true, true)
                        access.withLock { retryNotBefore.remove(list.id) }
                    }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        access.withLock { retryNotBefore[list.id] = now() + 15 * 60 * 1000 }
                        success = false
                    }
                }
                success
            }
    }

    suspend fun refreshList(id: String) {
        load()
        val entry = state.value.lists.firstOrNull { it.id == id } ?: throw IOException("Missing IPTV list")
        if (entry.document == importedFile && entry.playlistCacheKey.isNotEmpty()) {
            importStream(entry, entry, true) { playlistCache.open(entry.playlistCacheKey) }
            return
        }
        if (entry.xtreamCacheKey.isNotEmpty()) {
            val origin = requireNotNull(XtreamIptv.server(entry.address))
            val login = XtreamIptv.login(origin, requireNotNull(entry.xtream))
            saveIndexed(entry, login.categories)
            startXtreamSync(id)
            return
        }
        if(streamNetworkLists&&entry.xtream==null&&entry.document.isEmpty())importAddress(entry,entry)
        else transact(entry, entry, true, true)
    }

    private suspend fun transact(old: IptvList?, input: IptvList, refreshPlaylist: Boolean, refreshGuide: Boolean,
        importedBody: String? = null): Unit =
        withContext(Dispatchers.IO) {
            val obtained = access.withLock { running.add(input.id) }
            if (!obtained) {
                if (!refreshPlaylist || old != input) throw IOException("IPTV operation in progress")
                return@withContext
            }
            var transfer = IptvFileSync(input.id, input.name)
            fun transfer(phase: IptvSyncPhase, records: Int = transfer.records) {
                transfer = transfer.copy(phase = phase, records = records, updatedAt = System.currentTimeMillis())
                publishSync(transfer)
            }
            try {
                transfer(IptvSyncPhase.READING)
                val job = currentCoroutineContext()
                val xtreamServer = input.xtream?.let { requireNotNull(XtreamIptv.server(input.address)) }
                suspend fun download(url: HttpUrl, limit: Int): Pair<String, HttpUrl> {
                    if (!input.publicOnly) return fetch(url, limit)
                    val client = if (xtreamServer != null && UserIptvNetwork.sameOrigin(url, xtreamServer))
                        UserIptvNetwork.xtreamClient(xtreamServer, media = false) else UserIptvNetwork.publicClient
                    val (bytes, finalUrl) = UserIptvNetwork.fetchBytes(url, limit, client)
                    return UserIptvNetwork.uncompress(bytes, limit) to finalUrl
                }
                val (body, base) = if (importedBody != null) importedBody to null
                else if (!refreshPlaylist && !refreshGuide && input.playlistCacheKey.isNotEmpty()) "" to null
                else if (!refreshPlaylist || input.document == importedFile)
                    (if (input.playlistCacheKey.isNotEmpty()) playlistCache.read(input.playlistCacheKey) else input.playlist) to null
                else if (xtreamServer != null) {
                    XtreamIptv.playlist(xtreamServer, requireNotNull(input.xtream)) to xtreamServer
                } else if (input.document.isNotEmpty()) {
                    val uri = Uri.parse(input.document)
                    require(uri.scheme == "content")
                    val bytes = context.contentResolver.openInputStream(uri)?.use {
                        UserIptvNetwork.read(it, UserIptvParser.playlistLimit) { job.ensureActive() }
                    } ?: throw IOException("IPTV document unavailable")
                    bytes.toString(Charsets.UTF_8) to null
                } else download(requireNotNull(UserIptvNetwork.address(input.address)), UserIptvParser.playlistLimit)
                transfer(IptvSyncPhase.INDEXING)
                val parsed = if (refreshPlaylist || refreshGuide)
                    UserIptvParser.playlist(body, input.id, input.name, base, xtreamServer,
                        trustedNormalized=importedBody==null&&input.playlistCacheKey.isNotEmpty()&&(!refreshPlaylist||input.document==importedFile), forcedKind=input.importKind) { job.ensureActive() } else null
                transfer(IptvSyncPhase.INDEXING, parsed?.channels?.size ?: 0)
                val guideAddress = input.guideAddress.ifBlank {
                    if (xtreamServer != null) requireNotNull(input.xtream).endpoint(xtreamServer, "xmltv.php").toString()
                    else parsed?.guide.orEmpty()
                }
                val staleGuide = old?.takeIf { it.guideAddress == input.guideAddress && it.address == input.address &&
                    it.xtream == input.xtream }?.guideXml.orEmpty()
                val xml = if (!refreshGuide) input.guideXml else if (guideAddress.isBlank()) "" else try {
                    transfer(IptvSyncPhase.GUIDE)
                    val guideUrl = if (xtreamServer != null && input.guideAddress.isBlank())
                        UserIptvNetwork.xtreamAddress(guideAddress) else UserIptvNetwork.address(guideAddress)
                    val downloaded = download(requireNotNull(guideUrl), UserIptvParser.guideLimit).first
                    UserIptvParser.guide(downloaded, parsed!!.channels.mapNotNull { it.tvgId.takeIf(String::isNotEmpty) }.toSet(),
                        now()) { job.ensureActive() }
                    downloaded
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { staleGuide }
                job.ensureActive()
                access.withLock {
                    transfer(IptvSyncPhase.SAVING)
                    val current = mutable.value
                    require(current.lists.firstOrNull { it.id == input.id } == old) { "IPTV list changed" }
                    val normalized = parsed?.normalized ?: body
                    val useIndex = input.xtream == null && (if (parsed == null) input.playlistCacheKey.isNotEmpty()
                        else parsed.channels.size > 1000 || normalized.toByteArray().size > 512 * 1024)
                    val key = if (!useIndex) "" else if (parsed == null) input.playlistCacheKey else UUID.randomUUID().toString()
                    val next = input.copy(playlist = if (useIndex) "" else normalized, guideXml = xml,
                        playlistCacheKey = key, updated = if (refreshPlaylist) now() else input.updated)
                    val list = if (old == null) current.lists + next else current.lists.map { if (it.id == input.id) next else it }
                    require(list.size <= 16)
                    job.ensureActive()
                    try {
                        if (useIndex && parsed != null) playlistCache.write(key, parsed) { job.ensureActive() }
                        job.ensureActive()
                        persist(current.copy(lists = list))
                    } catch (e: Exception) {
                        if (key.isNotEmpty() && key != old?.playlistCacheKey) runCatching { playlistCache.remove(key) }
                        throw e
                    }
                    old?.playlistCacheKey?.takeIf { it.isNotEmpty() && it != key }?.let {
                        runCatching { playlistCache.remove(it) }
                    }
                    catalogueChanges.value++
                }
                transfer(IptvSyncPhase.COMPLETE)
            } catch(e: Exception) {
                transfer(if(e is CancellationException) IptvSyncPhase.CANCELLED else IptvSyncPhase.FAILED)
                throw e
            } finally { withContext(NonCancellable) { access.withLock { running.remove(input.id) } } }
        }

    fun preferredLiveSource(channel: String): String? =
        prefs.getStringSet("preferred_live_sources", emptySet()).orEmpty()
            .firstOrNull { it.startsWith("$channel:") }?.substringAfter(':')

    fun rememberLiveSource(channel: String, source: String) {
        val values = prefs.getStringSet("preferred_live_sources", emptySet()).orEmpty()
        val entry = "$channel:$source"
        if (entry in values) return
        val updated = values.asSequence().filterNot { it.startsWith("$channel:") }.take(127).toSet() + entry
        prefs.edit().putStringSet("preferred_live_sources", updated).apply()
    }

    suspend fun toggle(id: String, hidden: Boolean) = change {
        val keys = if (hidden) it.hidden else it.favourites
        val next = if (id in keys) keys - id else keys + id
        if (hidden) it.copy(hidden = next) else it.copy(favourites = next)
    }
    suspend fun channelPreference(channel: LiveChannel, hidden: Boolean, value: Boolean) =
        change { withChannelPreference(it, channel, hidden, value) }

    suspend fun toggleChannelPreference(channel: LiveChannel, hidden: Boolean, reveal: Boolean = false) = change { state ->
        val value = if (hidden) !reveal && !state.isHidden(channel) else !state.isFavourite(channel)
        withChannelPreference(state, channel, hidden, value)
    }

    private fun withChannelPreference(state: IptvState, channel: LiveChannel, hidden: Boolean, value: Boolean): IptvState {
        val key = LiveChannels.channelNameKey(channel.name)
        return if (channel.event || channel.mediaKind != IptvMediaKind.LIVE || key.isBlank()) {
            val ids = LiveChannels.channelMembers(channel).map { it.id }
            val values = if (hidden) state.hidden else state.favourites
            val next = if (value) values + ids else values - ids.toSet()
            if (hidden) state.copy(hidden = next) else state.copy(favourites = next)
        } else {
            if (hidden) state.copy(channelHidden = state.channelHidden + (key to value))
            else state.copy(channelFavourites = state.channelFavourites + (key to value))
        }
    }
    suspend fun enabled(id: String, enabled: Boolean) = change { s ->
        s.copy(lists = s.lists.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }
    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        load()
        access.withLock {
            val s = mutable.value
            val removed = s.lists.firstOrNull { it.id == id } ?: return@withLock
            val owner = removed.xtreamCacheKey
            val keys = if (owner.isNotEmpty()) channelCache.identities(owner)
            else if (removed.playlistCacheKey.isNotEmpty()) playlistCache.identities(removed.playlistCacheKey) else {
                val origin = removed.xtream?.let { XtreamIptv.server(removed.address) }
                UserIptvParser.playlist(removed.playlist, removed.id, removed.name, xtreamServer = origin)
                    .channels.mapTo(HashSet()) { it.id }
            }
            persist(s.copy(lists = s.lists.filterNot { it.id == id }, favourites = s.favourites - keys, hidden = s.hidden - keys))
            retryNotBefore.remove(id)
            if (removed.playlistCacheKey.isNotEmpty()) {
                runCatching { playlistCache.remove(removed.playlistCacheKey) }
                catalogueChanges.value++
            }
            if (owner.isNotEmpty()) {
                syncJobs.remove(owner)?.cancel()
                runCatching { channelCache.remove(owner) }
                catalogueChanges.value++
            }
        }
    }

    private suspend fun change(block: (IptvState) -> IptvState) = withContext(Dispatchers.IO) {
        load()
        access.withLock { persist(block(mutable.value)) }
    }

    private fun persist(s: IptvState) {
        val body = JSONObject().put("lists", JSONArray(s.lists.map(::encode)))
            .put("favourites", JSONArray(s.favourites)).put("hidden", JSONArray(s.hidden))
            .put("channelFavourites", JSONObject(s.channelFavourites)).put("channelHidden", JSONObject(s.channelHidden))
            .toString().toByteArray()
        require(body.size <= storeLimit)
        val output = file.startWrite()
        try {
            output.write(body)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
        mutable.value = s
    }

    private fun strings(o: JSONObject, key: String): Set<String> = o.getJSONArray(key).let { a ->
        (0 until a.length()).map { a.getString(it) }.toSet()
    }
    private fun channelFlags(o: JSONObject, key: String): Map<String, Boolean> =
        o.optJSONObject(key)?.let { values -> buildMap {
            values.keys().forEach { name -> (values.opt(name) as? Boolean)?.let { put(name, it) } }
        } }.orEmpty()
    private fun decode(record: JSONObject): IptvList {
        val id = record.getString("id")
        val o = if (record.has("sealedXtream")) JSONObject(XtreamRecordCipher.open(id, record.getString("sealedXtream")))
            else record
        return IptvList(id, o.getString("name"), o.getString("address"), o.getString("document"), o.getString("guide"),
            o.getInt("offset"), o.getBoolean("enabled"), o.getLong("updated"), o.getString("playlist"), o.getString("xml"),
            o.optJSONObject("xtream")?.let { XtreamAccount(it.getString("username"), it.getString("password"),
                it.optString("category"), it.optBoolean("transportStream"), it.optString("categoryId")) },
            o.optString("xtreamCacheKey"), o.optString("playlistCacheKey"),
            IptvMediaKind.entries.firstOrNull { it.name == o.optString("importKind") })
    }
    private fun encode(s: IptvList): JSONObject {
        val value = JSONObject().put("id", s.id).put("name", s.name).put("address", s.address)
            .put("document", s.document).put("guide", s.guideAddress).put("offset", s.offsetMinutes).put("enabled", s.enabled)
            .put("updated", s.updated).put("playlist", s.playlist).put("xml", s.guideXml)
            .put("xtreamCacheKey", s.xtreamCacheKey)
            .put("playlistCacheKey", s.playlistCacheKey)
            .put("importKind", s.importKind?.name.orEmpty())
        val account = s.xtream ?: return value
        value.put("xtream", JSONObject().put("username", account.username).put("password", account.password)
            .put("category", account.category).put("transportStream", account.transportStream).put("categoryId", account.categoryId))
        return JSONObject().put("id", s.id).put("sealedXtream", XtreamRecordCipher.seal(s.id, value.toString()))
    }

    companion object {
        private const val importedFile = "iptv:imported-file"
        private const val storeLimit = 10 * 1024 * 1024
        @Volatile private var instance: UserIptv? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: UserIptv(context.applicationContext,streamNetworkLists=true).also { instance = it }
        }
    }
}
