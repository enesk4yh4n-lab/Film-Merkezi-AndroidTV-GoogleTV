package app.filmmerkezi.tv.tv

import android.net.Uri
import android.view.View
import android.widget.TextView
import android.widget.Toast
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Source discovery, selection and embedded-browser playback flow. */
@androidx.annotation.OptIn(markerClass=[androidx.media3.common.util.UnstableApi::class])
internal class SourceLink(private val a: TvActivity) {

    internal suspend fun backgroundGate() {
        while (a.playback.active && a.playback.player?.let { it.playbackState == androidx.media3.common.Player.STATE_BUFFERING } == true) kotlinx.coroutines.delay(250)
    }

    private fun candidate(o: SourceOption) = org.json.JSONObject()
        .put("id", o.id).put("label", o.label).put("lazyOptionId", o.id)

    internal fun startSourceUpdates(card: Card, initial: List<SourceOption>, revision: Int, force: Boolean = false) {
        a.sourcePoolJob?.cancel()
        if (a.playback.active && a.playbackHasFrame && !a.explicitSourceScan &&
            (a.settings.value.sourceScan != app.filmmerkezi.tv.settings.SourceScanProfile.BACKUP || a.preparedBackup)) return
        a.sourcePoolJob = a.scope.launch { try {
            val episode = a.sourceEpisode?.takeIf { it.card.ref.id == card.ref.id }
            val updates = if (force) a.data.refreshSourcePool(card, episode, initial, a.playerPreferences.crossSiteSources, ::backgroundGate)
                else if (episode != null) a.data.episodeSourcePool(episode, a.playerPreferences.crossSiteSources, ::backgroundGate)
                else a.data.sourcePool(card, initial, a.playerPreferences.crossSiteSources, ::backgroundGate)
            updates.collect { pool ->
                if (revision != a.sourceRevision) return@collect
                a.sourceState.value = pool.withResolutionFailures(a.sourceResolutionFailures)
                pool.options.forEach { a.sourceOptions[it.id] = it }
                if (a.playback.active) {
                    a.playback.appendCandidates(pool.options.filter { it.state == OptionState.AVAILABLE }.map(::candidate), pool.pending)
                    a.playerControls?.sourcesChanged(pool.pending)
                    planBackup()
                } else {
                    a.status.text = pool.progress.ifBlank { a.getString(R.string.pool_searching) }
                    a.playerNotice?.text = a.status.text
                    a.findViewById<TextView>(R.id.fm_detail_progress)?.text = a.status.text
                    a.initialSourceDetail?.let { drawInitialSources(it, a.initialSourceResume) }
                }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            if (revision == a.sourceRevision) {
                a.sourceState.value = a.sourceState.value.copy(pending = false, progress = e.message.orEmpty())
                if (a.playback.active) a.playback.appendCandidates(emptyList(), false)
            }
        }}
    }

    internal fun scanSources(force: Boolean) {
        val card = a.playingCard ?: return
        a.explicitSourceScan = true
        if (force) { a.primedSources.clear(); a.sourceResolutionFailures.clear() }
        startSourceUpdates(card, a.sourceOptions.values.toList(), a.sourceRevision, force)
    }

    internal fun planBackup() {
        if (!a.playback.active || !a.playbackHasFrame || a.explicitSourceScan) return
        val profile = a.settings.value.sourceScan
        if (profile != app.filmmerkezi.tv.settings.SourceScanProfile.BACKUP || !a.settings.value.automaticSources) {
            a.sourcePoolJob?.cancel(); a.sourceState.value = a.sourceState.value.copy(pending = false)
            a.playback.appendCandidates(emptyList(), false)
            return
        }
        if (a.preparedBackup) return
        val current = a.playback.sourceEntries().firstOrNull { it.selected }?.id ?: return
        val candidate = a.sourceOptions.values.firstOrNull { it.id != current && it.state == OptionState.AVAILABLE && !usesBrowser(it) &&
            (a.playerPreferences.crossSiteSources || it.content.siteId == current.substringBefore('|')) } ?: return
        a.preparedBackup = true
        a.sourcePoolJob?.cancel(); a.sourceState.value = a.sourceState.value.copy(pending = false)
        a.playback.appendCandidates(emptyList(), false)
        val revision = a.sourceRevision
        a.backupJob = a.scope.launch {
            try {
                backgroundGate()
                val resolved = withTimeoutOrNull(15_000) { a.data.resolve(candidate) }
                if (revision == a.sourceRevision && resolved != null && a.playback.sourceEntries().none { it.id == candidate.id && it.selected }) a.primedSources[candidate.id] = resolved
            } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        }
    }

    internal fun chooseSource(detail: Detail, resume: Long) {
        a.cancelSources()
        a.sourceOptions.clear(); a.primedSources.clear(); a.sourceResolutionFailures.clear()
        a.initialSourceResume = resume
        val revision = a.sourceRevision
        a.sourceState.value = SourcePool(detail.options.map { it.scoped() }, a.sourceEpisode != null || a.playerPreferences.crossSiteSources)
        a.sourceState.value.options.forEach { a.sourceOptions[it.id] = it }
        startSourceUpdates(detail.card, detail.options, revision)
        if (!a.playerPreferences.automaticSources) { showInitialSources(detail, resume); return }
        a.status.setText(R.string.pool_searching); a.playerNotice?.setText(R.string.pool_searching)
        a.sourceStartJob = a.scope.launch {
            try {
                val priority = sourceLanguagePriority(detail.card)
                val ready = FirstReadySource.await(a.sourceState,
                    onFailure = { option, error ->
                        if (revision == a.sourceRevision) {
                            a.sourceResolutionFailures[option.id] = sourceFailureText(a, error)
                            a.sourceState.value = a.sourceState.value.withResolutionFailures(a.sourceResolutionFailures)
                        }
                    }, priority = priority) { resolveSource(it) }
                if (revision != a.sourceRevision || !a.foreground) return@launch
                a.primedSources[ready.first.id] = ready.second
                val options = listOf(ready.first) + a.sourceState.value.options.filter { it.id != ready.first.id && it.state == OptionState.AVAILABLE }
                a.play(detail.card, options, resume)
                a.playback.appendCandidates(emptyList(), a.sourceState.value.pending)
            } catch (e: CancellationException) {
                if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                if (revision == a.sourceRevision) { sourceProblem(a.getString(R.string.fm_start_timeout)); showInitialSources(detail, resume) }
            } catch (e: Exception) {
                if (revision == a.sourceRevision) { sourceProblem(sourceFailureText(a, e)); showInitialSources(detail, resume) }
            }
        }
        a.sourceDeadlineJob = a.scope.launch {
            kotlinx.coroutines.delay(60_000)
            if (revision == a.sourceRevision && a.playback.active && !a.playback.snapshot().optBoolean("firstFrame")) {
                a.sourceStartJob?.cancel(); a.playerNotice?.text = a.getString(R.string.fm_start_timeout); a.playerControls?.openSources()
            }
        }
    }

    internal suspend fun sourceLanguagePriority(card: Card): (SourceOption) -> Int {
        val general = a.settings.value.player
        val effective = a.data.playbackPreferences(card).apply(general)
        val preferTurkish = !effective.sourceAudio && app.filmmerkezi.tv.PlaybackPreferencePolicy.matches(effective.audio, "tr")
        return { option -> if (preferTurkish) app.filmmerkezi.tv.PlaybackPreferencePolicy.turkishSourcePriority(option.label.substringAfter("  ·  ")) else 0 }
    }

    internal fun sourceProblem(message: String) {
        a.status.text = message
        a.findViewById<TextView>(R.id.fm_detail_progress)?.text = message
        Toast.makeText(a, message.take(160), Toast.LENGTH_LONG).show()
    }

    private fun showInitialSources(detail: Detail, resume: Long) {
        a.initialSourceDetail = detail
        a.initialSourceResume = resume
a.overlay(a.getString(R.string.ux_sources), true, back = a::cancelEntry)
        drawInitialSources(detail, resume)
    }

    internal fun sourceRows(pool: SourcePool): List<ClassicRow> = buildList {
        pool.options.groupBy { it.content.siteId }.forEach { (site, options) ->
            add(ClassicRow("header:$site", catalogPluginCode(site), header = true))
            options.forEach { o -> add(ClassicRow(o.id, o.label, o.reason.ifBlank { a.getString(if (o.state == OptionState.AVAILABLE) R.string.ux_untried else R.string.tv_no_source) }, enabled = o.state == OptionState.AVAILABLE)) }
        }
        pool.errors.forEachIndexed { i, e -> add(ClassicRow("error:$i:${e.siteId}", catalogPluginCode(e.siteId),
            sourceFailureText(a, e.kind, e.code), enabled = false)) }
    }

    private fun drawInitialSources(detail: Detail, resume: Long) {
        val pool = a.sourceState.value
        val browserOption = pool.options.firstOrNull { option ->
            option.extractor == "lider-playerjs" && option.content.kind == ContentKind.EPISODE &&
                Sites.embeddedPlayback(option.content.siteId)?.let { it.interactive && it.acceptsPlayer(option.content.pageUrl) } == true
        }
        val actions = buildList {
            if (browserOption != null) add(ClassicAction("browser", a.getString(R.string.tv_interactive_browser_open)) { startInteractiveEpisode(detail, browserOption, resume) })
            if (!pool.pending) add(ClassicAction("retry", a.getString(R.string.tv_retry)) { chooseSource(detail, resume) })
        }
        a.classicOverlay?.update(sourceRows(pool),
            actions = actions,
            message = pool.progress) { id ->
            val option = a.sourceState.value.options.firstOrNull { it.id == id && it.state == OptionState.AVAILABLE } ?: return@update
            a.initialSourceDetail = null; a.classicOverlay?.close(); a.sourceStartJob?.cancel()
            a.sourceStartJob = a.scope.launch { a.play(detail.card, listOf(option) + a.sourceState.value.options.filter { it.id != id && it.state == OptionState.AVAILABLE }, resume) }
        }
    }

    private fun startInteractiveEpisode(detail: Detail, option: SourceOption, resume: Long) {
        val site = option.content.siteId
        val policy = Sites.embeddedPlayback(site)?.takeIf { it.interactive } ?: return
        val revision = a.sourceRevision
        a.initialSourceDetail = null
        a.classicOverlay?.close()
        a.sourceStartJob?.cancel()
        a.sourceStartJob = a.scope.launch {
            try {
                a.data.checkSourceAllowed(option)
                val source = InteractiveEpisodePlayback.resolve(a, option.copy(url = option.content.pageUrl), policy)
                if (!a.foreground || revision != a.sourceRevision) return@launch
                if (source == null) { showInitialSources(detail, resume); return@launch }
                a.data.checkSourceAllowed(option)
                if (Sites.embeddedPlayback(site) != policy || !a.foreground || revision != a.sourceRevision) return@launch
                a.primedSources[option.id] = source
                a.play(detail.card, listOf(option) + a.sourceState.value.options.filter { it.id != option.id && it.state == OptionState.AVAILABLE }, resume)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (a.foreground && revision == a.sourceRevision) {
                    val message = when (error) {
                        is InteractiveEpisodePlayback.BrowserUpdateRequired -> a.getString(R.string.tv_interactive_browser_update)
                        is InteractiveEpisodePlayback.PlaylistNotReady -> a.getString(if (error.foundCandidate)
                            R.string.tv_interactive_playlist_unreachable else R.string.tv_interactive_playlist_missing)
                        else -> sourceFailureText(a, error)
                    }
                    sourceProblem(message)
                    showInitialSources(detail, resume)
                }
            }
        }
    }

    internal fun ensurePlayerView() {
        if (a.playerView != null) return
        val root = android.widget.FrameLayout(a).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        a.playerView = (a.layoutInflater.inflate(R.layout.tv_player, root, false) as androidx.media3.ui.PlayerView).apply {
            setBackgroundColor(android.graphics.Color.BLACK); setControllerAnimationEnabled(false)
            setShowBuffering(androidx.media3.ui.PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setControllerVisibilityListener(androidx.media3.ui.PlayerView.ControllerVisibilityListener { visible -> a.subtitleAppearance?.controls(visible == View.VISIBLE) })
        }
        a.subtitleAppearance = SubtitleAppearance(a.playerView!!).also { it.apply(a.playbackOverrides.apply(a.settings.value.player)); it.bind(a.playback.player) }
        root.addView(a.playerView, android.widget.FrameLayout.LayoutParams(-1, -1))
        a.playerControls = TvPlayerControls(a, a.playerView!!, a.playback, a.playerPreferences, a::sourceSettingsChanged, a::requestExit, a::changeEpisode,
            { a.sourceState.value }, a::rememberTrack, { a.sleepMinutes }, a::setSleep, { a.subtitleAppearance?.seeking(it) }, { a.showSettings() }, a::resetContentPreferences,
            onSourcesOpened = {
                if (a.settings.value.sourceScan != app.filmmerkezi.tv.settings.SourceScanProfile.SELECTED && !a.explicitSourceScan) scanSources(false)
            }, onRefreshSources = { scanSources(true) }, openEpisodes = a::openPlayerEpisodes,
            hasEpisodes = { a.playingCard?.ref?.kind == ContentKind.EPISODE },
            playbackIdentity = { a.playingCard?.let(ContentIdentity::key).orEmpty() }, subtitles = { a.subtitleAppearance })
        a.playerNotice = a.text("", 15f).apply { setBackgroundColor(0xA0090B10.toInt()); setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6)) }
        root.addView(a.playerNotice, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.TOP or android.view.Gravity.START))
        a.host.addView(root, 0, android.widget.FrameLayout.LayoutParams(-1, -1))
    }

    internal suspend fun browserSource(detail: Detail): SourceOption? {
        val ref = detail.card.ref
        val policy = Sites.embeddedPlayback(ref.siteId) ?: return null
        if (policy.recipe != null || policy.interactive) return null
        val origin = Sites.browserPlaybackOrigin(ref.siteId) ?: return null
        if (!a.settings.value.sourceAllowed(ref.siteId)) return null
        val options = if (detail.options.isNotEmpty()) detail.options else try {
            a.data.detail(detail.card).options
        } catch (e: CancellationException) { throw e } catch (_: DataFailure) { return null }
        if (!a.settings.value.sourceAllowed(ref.siteId) || Sites.browserPlaybackOrigin(ref.siteId) != origin) return null
        val own = options.filter { it.content == ref }
        if (own.any { it.state == OptionState.AVAILABLE }) return null
        return own.firstOrNull { it.state == OptionState.UNSUPPORTED && EmbeddedHlsPlayback.accepts(policy, Uri.parse(it.url)) }
    }

    private fun usesBrowser(option: SourceOption): Boolean = option.fields["preparation"] == "browser-v1"

    internal suspend fun resolveSource(option: SourceOption): ResolvedSource {
        if (!usesBrowser(option)) return a.data.resolve(option)
        a.data.checkSourceAllowed(option)
        return withContext(Dispatchers.Main.immediate) {
            val site = option.content.siteId
            val policy = Sites.embeddedPlayback(site)
            if (!a.foreground || policy?.recipe == null || !policy.acceptsPlayer(option.url)) {
                throw DataFailure(FailureKind.ACCESS, a.getString(R.string.tv_embedded_failed), "browser")
            }
            val source = EmbeddedHlsPlayback.resolve(a.host, option, policy)
                ?: throw DataFailure(FailureKind.UNSUPPORTED, a.getString(R.string.tv_embedded_failed), "browser")
            a.data.checkSourceAllowed(option)
            if (Sites.embeddedPlayback(site) != policy) {
                throw DataFailure(FailureKind.ACCESS, a.getString(R.string.tv_embedded_failed), "browser")
            }
            source
        }
    }

    internal fun openBrowser(address: Uri) {
        try {
            a.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, address).addCategory(android.content.Intent.CATEGORY_BROWSABLE))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(a, R.string.tv_browser_not_available, Toast.LENGTH_LONG).show()
        } catch (_: java.lang.SecurityException) {
            Toast.makeText(a, R.string.tv_browser_not_available, Toast.LENGTH_LONG).show()
        }
    }

    internal fun chooseEmbedded(card: Card, option: SourceOption, position: Long) {
        if (a.playerPreferences.automaticSources) { startEmbedded(card, option, position); return }
        val window = a.overlay(a.getString(R.string.ux_sources), true, back = a::cancelEntry)
        window.update(listOf(ClassicRow(option.id, option.scoped().label))) { id ->
            if (id == option.id) { window.close(); startEmbedded(card, option, position) }
        }
    }

    private fun startEmbedded(card: Card, option: SourceOption, position: Long) {
        if (!a.foreground || a.pendingCheckpoint == null) return
        a.cancelSources()
        val revision = a.sourceRevision
        a.sourceStartJob = a.scope.launch {
            try {
                val site = option.content.siteId
                val policy = Sites.embeddedPlayback(site)
                val resolved = if (policy != null && a.settings.value.sourceAllowed(site) && EmbeddedHlsPlayback.accepts(policy, Uri.parse(option.url)))
                    EmbeddedHlsPlayback.resolve(a.host, option.scoped(), policy) else null
                if (revision != a.sourceRevision || !a.foreground) return@launch
                if (resolved == null || !a.settings.value.sourceAllowed(site) || Sites.embeddedPlayback(site) != policy) {
                    embeddedFailure(card, option, position); return@launch
                }
                val ready = option.copy(state = OptionState.AVAILABLE, reason = "").scoped()
                a.sourceOptions.clear(); a.primedSources.clear(); a.sourceResolutionFailures.clear()
                a.primedSources[ready.id] = resolved
                a.sourceState.value = SourcePool(listOf(ready), false)
                a.play(card, listOf(ready), position)
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                if (revision == a.sourceRevision && a.foreground) embeddedFailure(card, option, position)
            }
        }
    }

    private fun embeddedFailure(card: Card, option: SourceOption, position: Long) {
        val allowed = a.settings.value.sourceAllowed(option.content.siteId)
        val window = a.overlay(a.getString(R.string.ux_sources), back = a::cancelEntry)
        window.update(emptyList(), listOf(
            ClassicAction("retry", a.getString(R.string.tv_retry), allowed) { window.close(); startEmbedded(card, option, position) },
            ClassicAction("browser", a.getString(R.string.tv_embedded_browser), allowed) { a.cancelEntry(); openBrowser(Uri.parse(option.url)) }
        ), a.getString(R.string.tv_embedded_failed))
    }
}