package app.filmmerkezi.tv.updates

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
    val xtreamCacheKey: String = ""
) {
    val publicOnly get() = xtream != null || UserIptvNetwork.address(address)?.host == "raw.githubusercontent.com"
}
internal data class IptvState(
    val lists: List<IptvList> = emptyList(), val favourites: Set<String> = emptySet(), val hidden: Set<String> = emptySet()
)

internal object UserIptvNetwork {
    const val liveManifestLimit = 1024 * 1024
    // This client has no eklenti cookies, credentials, interceptors or shared CDN policy.
    val client = OkHttpClient.Builder().followRedirects(true).followSslRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(14, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            if (address(chain.request().url.toString()) == null) throw IOException("IPTV address refused")
            chain.proceed(chain.request())
        }.build()

    val publicClient: OkHttpClient by lazy {
        restrictedClient { url -> publicAddress(url.toString()) != null }
    }

    fun xtreamClient(origin: HttpUrl, media: Boolean): OkHttpClient = restrictedClient(redirects = media) { url ->
        xtreamAddress(url.toString()) != null && if (media) {
            url.isHttps || !origin.isHttps
        } else sameOrigin(url, origin)
    }

    private fun restrictedClient(redirects: Boolean = true, allowed: (HttpUrl) -> Boolean): OkHttpClient =
        OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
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
                    val next = response.use { it.header("Location")?.let(request.url::resolve) }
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
        return (if (base == null) raw.toHttpUrlOrNull() else base.resolve(raw))?.takeIf {
            it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
        }
    }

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
    const val playlistLimit = 3 * 1024 * 1024
    const val guideLimit = 2 * 1024 * 1024
    private val attrs = Regex("""([\w-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val media = Regex("""\.(m3u8|mpd|mp4|ts|webm|m4v)$""", RegexOption.IGNORE_CASE)
    private val nonMedia = Regex("""\.(html?|php)/?$""", RegexOption.IGNORE_CASE)
    private val temporaryQuery = setOf("t", "token", "sig", "signature", "auth", "expires", "exp", "session", "hdnea", "hdnts")
    private fun streamLocation(url: HttpUrl): String {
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
        xtreamServer: HttpUrl? = null, check: () -> Unit = {}): Parsed {
        require(text.toByteArray().size <= playlistLimit)
        val lines = text.removePrefix("\uFEFF").lineSequence().map(String::trim).iterator()
        require(lines.hasNext())
        val header = lines.next()
        require(header == "#EXTM3U" || header.startsWith("#EXTM3U "))
        val head = attributes(header)
        val guide = UserIptvNetwork.address(head["x-tvg-url"] ?: head["url-tvg"] ?: head["tvg-url"].orEmpty(), base)
        val normalized = StringBuilder("#EXTM3U").apply { if (guide != null) append(" x-tvg-url=\"$guide\""); append('\n') }
        val channels = mutableListOf<LiveChannel>()
        val streamIdentity = mutableSetOf<Pair<String, String>>()
        var pending: String? = null
        var unsupported = false
        while (lines.hasNext()) {
            check()
            val line = lines.next()
            when {
                line.startsWith("#EXT-X-", true) -> throw IllegalArgumentException("Expected IPTV channel list")
                line.startsWith("#EXTINF:", true) -> { pending = line; unsupported = false }
                line.startsWith("#EXTVLCOPT:", true) || line.startsWith("#KODIPROP:", true) ||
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
                    } else UserIptvNetwork.address(line, base)
                    if (url == null) continue
                    if (name.isEmpty() || nonMedia.containsMatchIn(url.encodedPath)) continue
                    val tvg = clean(a["tvg-id"].orEmpty(), 160).takeUnless { it == "-" }.orEmpty()
                    val group = clean(a["group-title"].orEmpty(), 80)
                    val logo = UserIptvNetwork.address(a["tvg-logo"].orEmpty(), base)?.toString().orEmpty()
                    val event = a["live-kind"].equals("event", true) || a["live-kind"].equals("match", true)
                    val identity = listOf(listId, tvg, name.lowercase(Locale.ROOT), group.lowercase(Locale.ROOT))
                    val id = UpdateProtocol.sha(identity.joinToString("\u0000").toByteArray())
                    val location = streamLocation(url)
                    if (!streamIdentity.add(id to location)) continue
                    channels += LiveChannel(id, name, group, url.toString(), false, tvgId = tvg,
                        logo = logo, event = event, listId = listId, source = source)
                    fun String.field() = replace("\"", "").replace('\r', ' ').replace('\n', ' ')
                    normalized.append("#EXTINF:-1 tvg-id=\"${tvg.field()}\" group-title=\"${group.field()}\" tvg-logo=\"${logo.field()}\"")
                    if (event) normalized.append(" live-kind=\"event\"")
                    normalized.append(",").append(name).append('\n').append(url).append('\n')
                    require(channels.size <= 3000)
                }
            }
        }
        val normalizedBody = normalized.toString()
        require(channels.isNotEmpty() && normalizedBody.toByteArray().size <= playlistLimit)
        val counts = channels.groupingBy { it.id }.eachCount()
        val distinct = channels.map {
            if (counts.getValue(it.id) == 1) it else {
                val location = streamLocation(requireNotNull(it.url.toHttpUrlOrNull()))
                it.copy(id = it.id + "-" + UpdateProtocol.sha(location.toByteArray()))
            }
        }
        return Parsed(guide?.toString().orEmpty(), distinct, normalizedBody)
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
    private val now: () -> Long = System::currentTimeMillis
) {
    private val access = Mutex()
    private val running = mutableSetOf<String>()
    private val retryNotBefore = mutableMapOf<String, Long>()
    private val file = AtomicFile(storage)
    private val channelCache by lazy { XtreamChannelCache(context, storage.nameWithoutExtension + "-channels.db") }
    private val catalogueScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val categoryRequest = Mutex()
    private val syncJobs = mutableMapOf<String, Job>()
    private val catalogueChanges = MutableStateFlow(0L)
    val catalogueRevision: StateFlow<Long> = catalogueChanges
    private var initialized = false
    private val mutable = MutableStateFlow(IptvState())
    val state: StateFlow<IptvState> = mutable
    private val prefs = context.getSharedPreferences("live_tv", 0)
    private val period = 3L * 60 * 60 * 1000

    suspend fun load() = withContext(Dispatchers.IO) {
        access.withLock {
            if (!initialized) {
                val previous = if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) {
                    val o = file.openRead().use { JSONObject(UserIptvNetwork.read(it, storeLimit).toString(Charsets.UTF_8)) }
                    val a = o.getJSONArray("lists")
                    IptvState((0 until a.length()).map { decode(a.getJSONObject(it)) }, strings(o, "favourites"), strings(o, "hidden"))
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
                    updated = now(), xtreamCacheKey = key)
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
            catalogueChanges.value++
            if (old == null || !sameAccount || now() - old.updated >= period) {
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

    suspend fun indexedGroups(): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val accounts = state.value.lists.filter { it.enabled && it.xtreamCacheKey.isNotEmpty() }
            .associateBy(IptvList::xtreamCacheKey)
        channelCache.groups(accounts.keys.toList()).map { it.name to accounts.getValue(it.owner).name }.distinct()
    }

    suspend fun indexedChannels(group: String?, source: String?, terms: List<String>, allowed: Set<String>?,
        hidden: Set<String>, limit: Int, alphabetical: Boolean): List<LiveChannel> = withContext(Dispatchers.IO) {
        val accounts = state.value.lists.filter { it.enabled && it.xtreamCacheKey.isNotEmpty() &&
            (source == null || source == it.name) }
        channelCache.channels(accounts, group, terms, allowed, hidden, limit, alphabetical)
    }

    suspend fun loadXtreamGroup(group: String, source: String?, force: Boolean): Boolean = withContext(Dispatchers.IO) {
        val accounts = state.value.lists.filter { it.enabled && it.xtreamCacheKey.isNotEmpty() &&
            (source == null || source == it.name) }.associateBy(IptvList::xtreamCacheKey)
        var success = true
        for (entry in channelCache.groups(accounts.keys.toList()).filter { it.name == group }) {
            try { syncCategory(accounts.getValue(entry.owner), entry, force) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { success = false }
        }
        success
    }

    suspend fun startXtreamSync(id: String) = withContext(Dispatchers.IO) {
        load()
        access.withLock {
            val account = state.value.lists.firstOrNull { it.id == id && it.enabled } ?: return@withLock
            val key = account.xtreamCacheKey
            if (key.isEmpty() || syncJobs[key]?.isActive == true) return@withLock
            syncJobs[key] = catalogueScope.launch {
                val job = currentCoroutineContext()[Job]
                try {
                    val groups = channelCache.groups(listOf(key)).filter { it.updated == 0L || now() - it.updated >= period }
                    var failures = 0
                    for (entry in groups) {
                        if (state.value.lists.none { it.xtreamCacheKey == key && it.enabled }) break
                        try {
                            syncCategory(account, entry, false)
                            failures = 0
                        }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) {
                            if (++failures >= 3) break
                        }
                        delay(200)
                    }
                } finally {
                    withContext(NonCancellable) { access.withLock { if (syncJobs[key] === job) syncJobs.remove(key) } }
                }
            }
        }
    }

    private suspend fun syncCategory(list: IptvList, group: XtreamChannelCache.Group, force: Boolean) =
        categoryRequest.withLock {
            val current = channelCache.groups(listOf(group.owner)).firstOrNull { it.id == group.id } ?: return@withLock
            if (!force && current.updated > 0 && now() - current.updated < period) return@withLock
            val base = requireNotNull(XtreamIptv.server(list.address))
            val rows = XtreamIptv.readCategory(base, requireNotNull(list.xtream), group.id)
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

    private suspend fun saveList(input: IptvList, importedBody: String?) = withContext(Dispatchers.IO) {
        load()
        val old = mutable.value.lists.firstOrNull { it.id == input.id }
        val edited = input.copy(name = input.name.trim(), address = input.address.trim(), guideAddress = input.guideAddress.trim())
        require(edited.name.isNotEmpty() && edited.name.length <= 100 && edited.offsetMinutes in -840..840)
        if (edited.xtream != null) require(edited.document.isEmpty() && XtreamIptv.server(edited.address) != null)
        else if (edited.document.isEmpty()) require(UserIptvNetwork.address(edited.address) != null)
        if (edited.guideAddress.isNotEmpty()) require(UserIptvNetwork.address(edited.guideAddress) != null)
        val bodyChanged = importedBody != null || old == null || old.address != edited.address ||
            old.document != edited.document || old.xtream != edited.xtream
        val guideChanged = bodyChanged || old.guideAddress != edited.guideAddress
        transact(old, edited, bodyChanged, guideChanged, importedBody)
    }

    suspend fun refresh(force: Boolean, listIds: Set<String>? = null): Boolean = coroutineScope {
        if (listIds?.isEmpty() == true) return@coroutineScope true
        load()
        val clock = now()
        val delays = access.withLock { retryNotBefore.toMap() }
        state.value.lists.filter { (listIds == null || it.id in listIds) && it.enabled &&
            it.xtreamCacheKey.isEmpty() && (force || it.document.isEmpty() &&
            clock - it.updated >= period && clock >= (delays[it.id] ?: 0)) }
            .let { lists ->
                // Limit playlist downloads, XML parsing and heap use even when many lists are configured.
                var success = true
                for (list in lists) {
                    try {
                        transact(list, list, true, true)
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
        if (entry.xtreamCacheKey.isNotEmpty()) {
            val origin = requireNotNull(XtreamIptv.server(entry.address))
            val login = XtreamIptv.login(origin, requireNotNull(entry.xtream))
            saveIndexed(entry, login.categories)
            startXtreamSync(id)
            return
        }
        transact(entry, entry, true, true)
    }

    private suspend fun transact(old: IptvList?, input: IptvList, refreshPlaylist: Boolean, refreshGuide: Boolean,
        importedBody: String? = null): Unit =
        withContext(Dispatchers.IO) {
            val obtained = access.withLock { running.add(input.id) }
            if (!obtained) {
                if (!refreshPlaylist || old != input) throw IOException("IPTV operation in progress")
                return@withContext
            }
            try {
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
                else if (!refreshPlaylist || input.document == importedFile) input.playlist to null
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
                val parsed = if (refreshPlaylist || refreshGuide)
                    UserIptvParser.playlist(body, input.id, input.name, base, xtreamServer) { job.ensureActive() } else null
                val guideAddress = input.guideAddress.ifBlank {
                    if (xtreamServer != null) requireNotNull(input.xtream).endpoint(xtreamServer, "xmltv.php").toString()
                    else parsed?.guide.orEmpty()
                }
                val staleGuide = old?.takeIf { it.guideAddress == input.guideAddress && it.address == input.address &&
                    it.xtream == input.xtream }?.guideXml.orEmpty()
                val xml = if (!refreshGuide) input.guideXml else if (guideAddress.isBlank()) "" else try {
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
                    val current = mutable.value
                    require(current.lists.firstOrNull { it.id == input.id } == old) { "IPTV list changed" }
                    val next = input.copy(playlist = parsed?.normalized ?: body, guideXml = xml,
                        updated = if (refreshPlaylist) now() else input.updated)
                    val list = if (old == null) current.lists + next else current.lists.map { if (it.id == input.id) next else it }
                    require(list.size <= 16)
                    job.ensureActive()
                    persist(current.copy(lists = list))
                }
            } finally { withContext(NonCancellable) { access.withLock { running.remove(input.id) } } }
        }

    suspend fun toggle(id: String, hidden: Boolean) = change {
        val keys = if (hidden) it.hidden else it.favourites
        val next = if (id in keys) keys - id else keys + id
        if (hidden) it.copy(hidden = next) else it.copy(favourites = next)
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
            val keys = if (owner.isNotEmpty()) channelCache.identities(owner) else {
                val origin = removed.xtream?.let { XtreamIptv.server(removed.address) }
                UserIptvParser.playlist(removed.playlist, removed.id, removed.name, xtreamServer = origin)
                    .channels.mapTo(HashSet()) { it.id }
            }
            persist(s.copy(lists = s.lists.filterNot { it.id == id }, favourites = s.favourites - keys, hidden = s.hidden - keys))
            retryNotBefore.remove(id)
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
            .put("favourites", JSONArray(s.favourites)).put("hidden", JSONArray(s.hidden)).toString().toByteArray()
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
    private fun decode(record: JSONObject): IptvList {
        val id = record.getString("id")
        val o = if (record.has("sealedXtream")) JSONObject(XtreamRecordCipher.open(id, record.getString("sealedXtream")))
            else record
        return IptvList(id, o.getString("name"), o.getString("address"), o.getString("document"), o.getString("guide"),
            o.getInt("offset"), o.getBoolean("enabled"), o.getLong("updated"), o.getString("playlist"), o.getString("xml"),
            o.optJSONObject("xtream")?.let { XtreamAccount(it.getString("username"), it.getString("password"),
                it.optString("category"), it.optBoolean("transportStream"), it.optString("categoryId")) },
            o.optString("xtreamCacheKey"))
    }
    private fun encode(s: IptvList): JSONObject {
        val value = JSONObject().put("id", s.id).put("name", s.name).put("address", s.address)
            .put("document", s.document).put("guide", s.guideAddress).put("offset", s.offsetMinutes).put("enabled", s.enabled)
            .put("updated", s.updated).put("playlist", s.playlist).put("xml", s.guideXml)
            .put("xtreamCacheKey", s.xtreamCacheKey)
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
            instance ?: UserIptv(context.applicationContext).also { instance = it }
        }
    }
}
