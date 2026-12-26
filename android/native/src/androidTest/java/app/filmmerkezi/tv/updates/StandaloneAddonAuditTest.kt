package app.filmmerkezi.tv.updates

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.NativeMainActivity
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.tv.EmbeddedHlsPlayback
import app.filmmerkezi.tv.tv.Settings110Fixture
import app.filmmerkezi.tv.tv.TvData
import app.filmmerkezi.tv.tv.TvServices
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Single-provider TV navigation through production data and the installed, signed worker. */
@androidx.media3.common.util.UnstableApi
class StandaloneAddonAuditTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val context = ins.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val samples = mapOf(
        "p002" to "Şahsiyet", "p003" to "Kızıl Goncalar", "p004" to "The Gorge",
        "p005" to "Yalı Çapkını", "p006" to "Uzak Şehir", "p007" to "Tulsa King",
        "p008" to "Sherlock", "p009" to "Backrooms", "p011" to "Arif V 216",
        "p012" to "Teşkilat", "p013" to "Siyah Giyen Adamlar", "p014" to "Matrix",
        "p015" to "Matrix", "p016" to "Film", "p017" to "Karagül", "p018" to "Film",
        "p019" to "Film", "p020" to "Tuzlu Kahve", "p021" to "Mevlana",
        "p022" to "Game of Thrones", "p023" to "Game of Thrones", "p024" to "Arafta",
    )

    @Test fun selectedSites() = runBlocking {
        check(context.packageName.endsWith(".qa"))
        ModuleRuntime.prepare(context)
        val installed = DistributionManager.get(context).inventory().providers.filter { it.current.module.standalone }
        val requested = checkNotNull(args.getString("codes")).split(',').map { it.lowercase() }
        val label = args.getString("label") ?: "baseline"
        require(label.matches(Regex("[a-z0-9-]{1,32}")))
        for (code in requested) {
            val addon = installed.single { it.current.module.id == code }.current.module
            val site = Sites.get(checkNotNull(addon.site).getString("id"))
            val report = JSONObject().put("code", code.uppercase()).put("version", addon.version)
                .put("site", site.base).put("api", android.os.Build.VERSION.SDK_INT)
            val file = File(context.getExternalFilesDir(null), "v3-audit-$label-$code.json")
            try {
                audit(site, code, report) { file.writeText(report.toString(2)) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                report.put("error", error(e))
            } finally {
                file.writeText(report.toString(2))
                println("${code.uppercase()} ${report.optString("status", "CHECK")}")
            }
        }
    }

    private suspend fun audit(site: SiteSpec, code: String, report: JSONObject, save: () -> Unit) {
        val fixture = Settings110Fixture()
        val services = TvServices.get(context)
        val data = Observe(services, site.id)
        val catalogs = JSONArray()
        val details = JSONArray()
        val checked = mutableSetOf<String>()
        report.put("catalogs", catalogs).put("details", details)
        val provider = CatalogRepository(services.network).provider(site.id)
        val resolver = SourceResolver(services.network)
        try {
            val settings = fixture.repo.value
            val previous = settings.selectedSite.takeIf { it.isNotEmpty() && it != site.id && Sites.isInstalled(it) }
                ?: Sites.all.first { it.id != site.id }.id
            fixture.start(settings.copy(selectedSite = previous, crossSiteSources = false,
                disabledCatalog = settings.disabledCatalog - site.id), data)
            fixture.main {
                fixture.activity.findViewById<View>(R.id.tv_site_picker).performClick()
                checkNotNull(fixture.activity.classicOverlayForTest()).select("site:${site.id}")
            }
            fixture.waitFor(6_000) { fixture.repo.value.selectedSite == site.id }
            report.put("selected", true)

            if (args.getString("sectionsOnly") == "true") {
                for ((section, navigation) in mapOf(
                    CatalogSection.ANIMATION to R.id.tv_nav_animation,
                    CatalogSection.DRAMA_SHORT to R.id.tv_nav_drama_short,
                )) {
                    val supported = section.routes(site.id).isNotEmpty()
                    val row = JSONObject().put("kind", section.name).put("supported", supported)
                    catalogs.put(row)
                    if (!supported) continue
                    attempt(row) {
                        fixture.main { fixture.activity.findViewById<View>(navigation).performClick() }
                        val page = terminal(fixture) { data.sections[section] }
                        result(row, page)
                        page.items.firstOrNull()?.let { item ->
                            openDetail(fixture, data, item, details, checked, provider, resolver, save)
                        }
                    }
                    save()
                }
                report.put("status", "MEASURED")
                return
            }
            if (args.getString("collectionsOnly") == "true") {
                val row = JSONObject().put("kind", ContentKind.COLLECTION.name).put("supported", true)
                catalogs.put(row)
                attempt(row) {
                    val cards = provider.collections()
                    row.put("cards", cards.size)
                    cards.firstOrNull()?.let { card ->
                        directSample(site, card.title, card.ref.pageUrl, card.ref.kind, "Koleksiyon",
                            details, checked, provider, resolver, save)
                    }
                }
                report.put("status", "MEASURED")
                return
            }

            val configured = args.getString("query") ?: samples.getValue(code)
            if (args.getString("targetFile") != null) {
                val name = checkNotNull(args.getString("targetFile"))
                require(name.matches(Regex("[a-z0-9-]+\\.json")))
                val targets = JSONArray(File(context.getExternalFilesDir(null), name).readText())
                for (index in 0 until targets.length()) {
                    val target = targets.getJSONObject(index)
                    if (target.getString("code") != code) continue
                    directSample(site, target.getString("title"), target.getString("url"),
                        ContentKind.valueOf(target.getString("kind")), target.optString("family"),
                        details, checked, provider, resolver, save)
                    save()
                }
                report.put("status", "MEASURED")
                return
            }
            if (args.getString("sampleOnly") == "true") {
                argumentSample(site, configured, details, checked, provider, resolver, save)
                report.put("status", "MEASURED")
                return
            }

            val initial = mutableListOf<Card>()
            for ((kind, nav) in listOf(ContentKind.MOVIE to R.id.tv_nav_movies, ContentKind.SERIES to R.id.tv_nav_series)) {
                val row = JSONObject().put("kind", kind.name).put("supported", site.supports(kind))
                catalogs.put(row)
                if (!site.supports(kind)) continue
                attempt(row) {
                    fixture.main { fixture.activity.findViewById<View>(nav).performClick() }
                    val page = terminal(fixture) { data.catalog[kind] }
                    result(row, page)
                    val item = page.items.firstOrNull { it.card.ref.kind == kind } ?: return@attempt
                    initial.add(item.card)
                    openDetail(fixture, data, item, details, checked, provider, resolver, save)
                }
                save()
            }

            val search = JSONObject()
            report.put("search", search)
            for (query in listOf(configured, initial.firstOrNull()?.title.orEmpty()).filter { it.isNotBlank() }.distinct()) {
                attempt(search) {
                    search.put("query", query)
                    fixture.main {
                        fixture.activity.findViewById<EditText>(R.id.tv_query).setText(query)
                        fixture.activity.findViewById<View>(R.id.tv_search_submit).performClick()
                    }
                    val page = terminal(fixture) { data.search[query] }
                    result(search, page)
                    val match = page.items.firstOrNull { item ->
                        val needle = TextKey.fold(query)
                        (listOf(item.card.title, item.card.originalTitle) + item.card.aliases).any { TextKey.fold(it).contains(needle) }
                    }
                    search.put("matched", match != null)
                    if (match != null) openDetail(fixture, data, match, details, checked, provider, resolver, save)
                }
                save()
                if (search.optBoolean("matched")) break
            }

            if (args.getString("sampleUrl") != null) argumentSample(site, configured, details, checked, provider, resolver, save)
            report.put("status", "MEASURED")
        } finally {
            fixture.close()
        }
    }

    private suspend fun argumentSample(site: SiteSpec, title: String, details: JSONArray, checked: MutableSet<String>,
        provider: NativeSiteProvider, resolver: SourceResolver, save: () -> Unit) {
        val url = checkNotNull(args.getString("sampleUrl"))
        val kind = ContentKind.valueOf(args.getString("sampleKind") ?: "MOVIE")
        directSample(site, title, url, kind, "", details, checked, provider, resolver, save)
    }

    private suspend fun directSample(site: SiteSpec, title: String, url: String, kind: ContentKind, family: String,
        details: JSONArray, checked: MutableSet<String>, provider: NativeSiteProvider, resolver: SourceResolver, save: () -> Unit) {
        val row = JSONObject().put("title", title).put("url", url).put("kind", kind.name).put("family", family)
        details.put(row)
        attempt(row) {
            val target = Card(ContentRef(site.id, checkNotNull(site.catalogUrl(url)), kind), title)
            row.put("url", target.ref.pageUrl)
            checkSources(provider.detail(target), row, checked, provider, resolver, save)
        }
    }

    private suspend fun openDetail(f: Settings110Fixture, data: Observe, item: UnifiedItem, rows: JSONArray,
        checked: MutableSet<String>, provider: NativeSiteProvider, resolver: SourceResolver, save: () -> Unit) {
        val card = item.card
        if (card.ref.id in checked) return
        val row = JSONObject().put("title", card.title).put("url", card.ref.pageUrl).put("kind", card.ref.kind.name)
        rows.put(row)
        attempt(row) {
            val key = item.displayKey.ifBlank { item.identity }
            f.waitFor(8_000) { f.tag(key)?.isShown == true }
            data.errors.remove(card.ref.id)
            data.details.remove(card.ref.id)
            f.main { f.tag(key).performClick() }
            f.waitFor(45_000) {
                val screen = f.activity.snapshotForUiTest()
                data.errors.containsKey(card.ref.id) || data.details.containsKey(card.ref.id) &&
                    screen.optString("screen") == "DETAIL" && !screen.isNull("detailKind")
            }
            data.errors[card.ref.id]?.let { throw it }
            row.put("detailShown", true)
            if (args.getString("checkEpisodeRows") == "true" && card.ref.kind == ContentKind.SERIES) {
                fun firstEpisode() = data.numbered[card.ref.id]?.episodes?.firstOrNull()?.card
                    ?: data.unnumbered[card.ref.id]?.cards?.firstOrNull()
                f.waitFor(20_000) { firstEpisode()?.let { f.tag(it.ref.id)?.isShown } == true }
                val episode = checkNotNull(firstEpisode())
                row.put("visibleEpisode", episode.title).put("visibleEpisodeNumbered", episode.episodeNumber != null)
            }
            checkSources(data.details.getValue(card.ref.id), row, checked, provider, resolver, save)
        }
        f.waitFor(8_000) { f.activity.hasWindowFocus() }
        if (f.snap().optString("screen") == "DETAIL") {
            f.ins.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            f.waitFor(8_000) { f.activity.snapshotForUiTest().optString("screen") != "DETAIL" }
        }
        save()
    }

    private suspend fun checkSources(detail: Detail, row: JSONObject, checked: MutableSet<String>,
        provider: NativeSiteProvider, resolver: SourceResolver, save: () -> Unit) {
        checked.add(detail.card.ref.id)
        val sources = JSONArray()
        row.put("title", detail.card.title).put("sources", sources)
        if (detail.card.ref.kind == ContentKind.COLLECTION) {
            row.put("collectionMembers", detail.collectionItems.size)
                .put("firstMembers", JSONArray(detail.collectionItems.take(3).map { it.title }))
            return
        }
        val target = if (detail.card.ref.kind != ContentKind.SERIES) detail else {
            val numbered = if (args.getString("latestEpisode") == "true") {
                val archive = provider.episodes(detail.card)
                (archive + detail.episodes).maxWithOrNull(compareBy<Episode>({ it.number.season }, { it.number.number }))?.card
            } else detail.episodes.firstOrNull()?.card ?: provider.episodes(detail.card).firstOrNull()?.card
            val episode = numbered
                ?: if (Sites.supportsUnnumberedArchives(detail.card.ref.siteId)) provider.episodeArchive(detail.card, null).cards.firstOrNull() else null
            if (episode == null) { row.put("sourceStatus", "NO_EPISODE"); return }
            row.put("episode", episode.title).put("episodeUrl", episode.ref.pageUrl)
            provider.detail(episode)
        }
        row.put("sourceCount", target.options.size)
        if (target.options.isEmpty()) row.put("sourceStatus", "NO_OPTIONS")
        for (option in target.options) {
            val candidate = JSONObject().put("label", option.label).put("state", option.state.name)
                .put("extractor", option.extractor).put("host", android.net.Uri.parse(option.url).host)
            sources.put(candidate)
            if (option.state != OptionState.AVAILABLE) candidate.put("reason", option.reason)
            else attempt(candidate) { play(option, resolver, candidate) }
            save()
        }
    }

    private suspend fun play(option: SourceOption, resolver: SourceResolver, row: JSONObject) {
        val activity = ins.startActivitySync(Intent(context, NativeMainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NativeMainActivity
        try {
            val browser = Sites.embeddedPlayback(option.content.siteId)?.takeIf { it.acceptsPlayer(option.url) }
            val source = if (browser == null) resolver.resolve(option) else withContext(Dispatchers.Main) {
                val parent = activity.window.decorView as ViewGroup
                val host = FrameLayout(context).also { parent.addView(it, ViewGroup.LayoutParams(-1, -1)) }
                try { checkNotNull(EmbeddedHlsPlayback.resolve(host, option, browser)) { "Tarayıcı medya döndürmedi" } }
                finally { parent.removeView(host) }
            }
            row.put("resolved", true).put("type", source.type.name).put("mediaHost", android.net.Uri.parse(source.url).host)
            if (source.variants.isNotEmpty()) row.put("variantHeights", JSONArray(source.variants.map { it.height }.distinct().sortedDescending()))
            val mediaHosts = ConcurrentHashMap.newKeySet<String>()
            val playlists = ConcurrentHashMap<String, JSONObject>()
            val clientBuilder = okhttp3.OkHttpClient.Builder().eventListener(object : okhttp3.EventListener() {
                override fun dnsStart(call: okhttp3.Call, domainName: String) { mediaHosts.add(domainName) }
            })
            if (args.getString("playlistProbe") == "true" && source.type == StreamType.HLS) {
                clientBuilder.addInterceptor { chain ->
                    val response = chain.proceed(chain.request())
                    if (response.isSuccessful && (response.request.url.encodedPath.endsWith(".m3u8", true) ||
                            response.header("Content-Type")?.contains("mpegurl", ignoreCase = true) == true)) {
                        runCatching {
                            val probe = summarizePlaylist(response.peekBody(96L * 1024).string())
                            if (probe != null && playlists.size < 16) {
                                val host = response.request.url.host
                                probe.put("host", host)
                                playlists.putIfAbsent(probe.toString(), probe)
                            }
                        }
                    }
                    response
                }
            }
            val client = clientBuilder.build()
            ins.runOnMainSync { activity.startSourcesWithClientForTest(listOf(Contracts.source(source)),
                NetworkPermissionGate.client(client, "playback")) }
            val targetMs = if (args.getString("play15s") == "true") 15_000L else 10_000L
            val deadline = SystemClock.elapsedRealtime() + if (targetMs == 15_000L) 65_000 else 38_000
            var state = JSONObject()
            do {
                ins.runOnMainSync { state = activity.playbackSnapshotForTest() }
                if (!state.isNull("error") || state.optBoolean("firstFrame") && state.optLong("positionMs") >= targetMs) break
                delay(125)
            } while (SystemClock.elapsedRealtime() < deadline)
            for (key in listOf("firstFrame", "firstFrameMs", "positionMs", "rebufferCount", "width", "height", "httpStatus", "lastFailure", "error", "sourceRestarts", "videoCodec", "videoDecoder", "videoCapabilityProbe")) {
                state.opt(key)?.let { row.put(key, it) }
            }
            row.put("played", state.optBoolean("firstFrame") && state.optLong("positionMs") >= targetMs && state.isNull("error"))
            if (mediaHosts.isNotEmpty()) row.put("requestedMediaHosts", JSONArray(mediaHosts.sorted()))
            if (playlists.isNotEmpty()) row.put("hlsPlaylists", JSONArray(playlists.values.sortedBy { it.toString() }))
            val codecProbeLabel = args.getString("platformCodecLabel")
            if (args.getString("platformCodecProbe") == "true" && !row.getBoolean("played") &&
                source.type == StreamType.HLS && (codecProbeLabel?.let {
                    option.label.substringBefore('·').trim().equals(it, ignoreCase = true)
                } ?: (option.extractor == "vidara"))) {
                row.put("platformCodecProbe", probePlatformCodec(activity, source, client))
            }
            if (args.getString("multipartProbe") == "true") {
                val partCount = source.followingParts.size + 1
                check(partCount >= 3 && row.getBoolean("played")) { "Missing parts or first playback failed ($partCount)" }
                fun snapshot():JSONObject {
                    var result = JSONObject()
                    ins.runOnMainSync { result = activity.playbackSnapshotForTest() }
                    return result
                }
                suspend fun await(part: Int, minPosition: Long):JSONObject {
                    val until = SystemClock.elapsedRealtime() + 55_000
                    while (SystemClock.elapsedRealtime() < until) {
                        val current = snapshot()
                        check(current.isNull("error")) { current.optString("error") }
                        if (current.optInt("partNumber") == part && current.optBoolean("firstFrame") &&
                            current.optLong("positionMs") >= minPosition && current.optBoolean("isPlaying")) return current
                        delay(125)
                    }
                    error("Part $part did not reach $minPosition ms: ${snapshot()}")
                }
                val session = activity.playbackSessionForTest()
                val offsets = mutableListOf<Long>()
                ins.runOnMainSync {
                    val timeline = checkNotNull(session.player).currentTimeline
                    check(timeline.windowCount == 1 && timeline.periodCount == partCount)
                    for (i in 0 until timeline.periodCount) {
                        offsets.add(timeline.getPeriod(i, androidx.media3.common.Timeline.Period()).positionInWindowMs)
                    }
                }
                check(offsets.zipWithNext().all { (a, b) -> b > a + 16_000 })
                val engine = state.getInt("engineIdentity")
                val transitions = JSONArray()
                row.put("partOffsetsMs", JSONArray(offsets)).put("multipartTransitions", transitions)
                for (i in 1 until partCount) {
                    ins.runOnMainSync { activity.seekPlaybackForTest(offsets[i] - 3_000) }
                    val previous = await(i, offsets[i] - 3_000)
                    val current = await(i + 1, offsets[i] + 15_000)
                    check(current.getInt("engineIdentity") == engine && current.getInt("sourceSwitches") == 0)
                    check(current.getInt("renderedBuffers") > previous.getInt("renderedBuffers"))
                    transitions.put(JSONObject().put("part", i + 1).put("positionMs", current.getLong("positionMs")))
                }
                val resume = offsets[1] + 5_000
                ins.runOnMainSync { session.start(listOf(Contracts.source(source)), NetworkPermissionGate.client(client,"playback"), resumePositionMs = resume) }
                val resumed = await(2, resume + 1_000)
                check(resumed.getLong("positionMs") < offsets[1] + 15_000)
                row.put("multipartResumeMs", resumed.getLong("positionMs"))
            }
            if (source.type == StreamType.HLS && state.optString("error").contains("device-supported video track")) {
                state.optJSONArray("tracks")?.let { row.put("reportedTracks", it) }
                recordHlsFormats(source, row)
            }
        } finally {
            ins.runOnMainSync { activity.finish() }
        }
    }

    private fun summarizePlaylist(body: String): JSONObject? {
        if (!body.trimStart().startsWith("#EXTM3U")) return null
        val variants = JSONArray()
        val tags = listOf("RESOLUTION", "FRAME-RATE", "CODECS")
        body.lineSequence().filter { it.startsWith("#EXT-X-STREAM-INF:") }.take(32).forEach { line ->
            val variant = JSONObject()
            tags.forEach { tag ->
                val attribute = Regex("""(?:^|[:,])$tag=("[^"]+"|[^,]+)""").find(line)?.groupValues?.get(1)
                if (attribute != null) variant.put(tag, attribute.trim('"'))
            }
            variants.put(variant)
        }
        return JSONObject().put("variants", variants)
            .put("kind", if (variants.length() > 0) "master" else "media")
    }

    private suspend fun probePlatformCodec(activity: NativeMainActivity, source: ResolvedSource,
        client: okhttp3.OkHttpClient): JSONObject = withContext(Dispatchers.Main) {
        activity.playbackSessionForTest().close()
        val parent = activity.window.decorView as ViewGroup
        val video = PlayerView(activity).apply { useController = false }
        val headers = buildMap {
            put("Accept", "*/*")
            if (source.referer.isNotBlank()) put("Referer", source.referer)
            if (source.userAgent.isNotBlank()) put("User-Agent", source.userAgent)
            if (source.cookie.isNotBlank()) put("Cookie", source.cookie)
            putAll(source.headers)
        }
        val transport = OkHttpDataSource.Factory(NetworkPermissionGate.client(client, "playback"))
            .setDefaultRequestProperties(headers)
        val player = ExoPlayer.Builder(activity, DefaultRenderersFactory(activity).setEnableDecoderFallback(true))
            .setMediaSourceFactory(DefaultMediaSourceFactory(transport)).build()
        val started = SystemClock.elapsedRealtime()
        var firstFrameMs: Long? = null
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (firstFrameMs == null) firstFrameMs = SystemClock.elapsedRealtime() - started
            }
        })
        try {
            parent.addView(video, ViewGroup.LayoutParams(-1, -1))
            video.player = player
            player.setMediaItem(MediaItem.Builder().setUri(source.url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
            player.prepare()
            player.play()
            val deadline = SystemClock.elapsedRealtime() + 35_000
            while (player.playerError == null && player.playbackState != Player.STATE_ENDED &&
                (firstFrameMs == null || player.currentPosition < 15_000) && SystemClock.elapsedRealtime() < deadline) delay(150)
            JSONObject().put("firstFrame", firstFrameMs != null).put("firstFrameMs", firstFrameMs ?: JSONObject.NULL)
                .put("positionMs", player.currentPosition)
                .put("renderedFrames", player.videoDecoderCounters?.renderedOutputBufferCount ?: 0)
                .put("droppedFrames", player.videoDecoderCounters?.droppedBufferCount ?: 0)
                .put("videoCodec", player.videoFormat?.codecs ?: JSONObject.NULL)
                .put("errorCode", player.playerError?.errorCodeName ?: JSONObject.NULL)
        } finally {
            video.player = null
            player.release()
            parent.removeView(video)
        }
    }

    private suspend fun recordHlsFormats(source: ResolvedSource, row: JSONObject) = withContext(Dispatchers.IO) {
        try {
            val request = okhttp3.Request.Builder().url(source.url).apply {
                source.headers.forEach { (name, value) -> header(name, value) }
                if (source.referer.isNotBlank()) header("Referer", source.referer)
                if (source.userAgent.isNotBlank()) header("User-Agent", source.userAgent)
            }.build()
            val client = NetworkPermissionGate.client(okhttp3.OkHttpClient.Builder()
                .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build(), "playback")
            client.newCall(request).execute().use { response ->
                val text = response.peekBody(128L * 1024).string()
                row.put("manifestHttp", response.code)
                val header = text.lineSequence().firstOrNull().orEmpty().trim()
                if (header != "#EXTM3U") return@use
                val variants = text.lineSequence().filter { it.startsWith("#EXT-X-STREAM-INF:") }.map { line ->
                    JSONObject()
                        .put("codecs", Regex("""CODECS="([a-zA-Z0-9., -]+)"""").find(line)?.groupValues?.get(1))
                        .put("resolution", Regex("""RESOLUTION=(\d+x\d+)""").find(line)?.groupValues?.get(1))
                }.take(20).toList()
                row.put("hlsFormats", JSONArray(variants))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            row.put("manifestFailure", error(e))
        }
    }

    private suspend fun terminal(f: Settings110Fixture, page: () -> UnifiedPage?): UnifiedPage {
        f.waitFor(45_000) { page()?.let { !it.cached && it.requestedSites == 1 && it.completedSites == 1 } == true }
        return checkNotNull(page())
    }

    private fun result(row: JSONObject, page: UnifiedPage) {
        row.put("cards", page.items.size).put("completed", page.completedSites).put("requested", page.requestedSites)
            .put("examples", JSONArray(page.items.take(3).map { it.card.title }))
            .put("failures", JSONArray(page.failures.map { JSONObject().put("kind", it.kind.name)
                .put("message", sanitized(it.message)).put("http", it.code ?: JSONObject.NULL) }))
    }

    private suspend fun attempt(row: JSONObject, action: suspend () -> Unit) {
        try { action() } catch (e: Exception) {
            if (e is CancellationException) throw e
            row.put("failure", error(e))
        }
    }

    private fun error(e: Exception): JSONObject = JSONObject().put("message", sanitized(e.message.orEmpty())).apply {
        if (e is DataFailure) put("kind", e.kind.name).put("stage", e.stage).put("http", e.httpCode ?: JSONObject.NULL)
    }

    private fun sanitized(value: String) = value.replace(Regex("https?://\\S+"), "[URL]").take(260)

    private class Observe(private val base: TvData, private val id: String) : TvData by base {
        val catalog = ConcurrentHashMap<ContentKind, UnifiedPage>()
        val sections = ConcurrentHashMap<CatalogSection, UnifiedPage>()
        val search = ConcurrentHashMap<String, UnifiedPage>()
        val details = ConcurrentHashMap<String, Detail>()
        val errors = ConcurrentHashMap<String, Exception>()
        val numbered = ConcurrentHashMap<String, SeriesEpisodes>()
        val unnumbered = ConcurrentHashMap<String, CatalogPage>()

        override suspend fun episodeCatalog(card: Card): SeriesEpisodes =
            base.episodeCatalog(card).also { numbered[card.ref.id] = it }

        override suspend fun unnumberedEpisodes(card: Card, next: PageCursor?): CatalogPage =
            base.unnumberedEpisodes(card, next).also { if (next == null) unnumbered[card.ref.id] = it }

        override fun filteredBrowse(siteId: String, query: CatalogQuery, cursors: Map<String, PageCursor>): Flow<UnifiedPage> =
            base.filteredBrowse(siteId, query, cursors).onEach { if (siteId == id && cursors.isEmpty()) catalog[query.kind] = it }

        override fun browseSite(siteId: String, kind: ContentKind, cursors: Map<String, PageCursor>): Flow<UnifiedPage> =
            base.browseSite(siteId, kind, cursors).onEach { if (siteId == id && cursors.isEmpty()) catalog[kind] = it }

        override fun section(siteId: String, section: CatalogSection, cursors: Map<String, PageCursor>): Flow<UnifiedPage> =
            base.section(siteId, section, cursors).onEach { if (siteId == id && cursors.isEmpty()) sections[section] = it }

        override fun searchSite(siteId: String, query: String, cursors: Map<String, PageCursor>): Flow<UnifiedPage> =
            base.searchSite(siteId, query, cursors).onEach { if (siteId == id && cursors.isEmpty()) search[query] = it }

        override suspend fun detail(card: Card): Detail = try {
            base.detail(card).also { details[card.ref.id] = it }
        } catch (e: Exception) { errors[card.ref.id] = e; throw e }
    }
}
