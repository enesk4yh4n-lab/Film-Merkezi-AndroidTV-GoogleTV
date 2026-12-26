package app.filmmerkezi.tv.tv

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import app.filmmerkezi.tv.PlaybackSession
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import com.bumptech.glide.Glide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Playback entry, neighbour loading and episode switching. */
internal class PlaybackNav(private val a: TvActivity) {

    internal suspend fun play(card: Card, options: List<SourceOption>, position: Long) {
        if (!a.foreground) return
        if (a.sleepExpired()) { a.finishForSleep(); return }
        val cp = a.pendingCheckpoint ?: a.data.beginPlayback(card)
        try {
            a.checkpoint?.takeIf { it.token != cp.token }?.let { previous ->
                a.data.finishPlayback(previous, PlaybackFinish.SAVE, a.playback.snapshot().optLong("positionMs"), a.playback.durationMs())
            }
        } catch (e: Exception) { a.sourceLink.sourceProblem(a.getString(R.string.ux_storage_retry)); return }
        a.checkpoint = cp; a.pendingCheckpoint = null; a.initialSourceDetail = null; a.classicOverlay?.close()
        a.nextCountdown?.cancel(); a.playerControls?.close(); a.cancelWork(); a.cancelCatalogLoads(); a.prioritizePlayback(true)
        a.playback.stopPlayback(); a.playingCard = card
        a.subtitleAppearance?.clearOffset(); a.playbackHasFrame = false; a.preparedBackup = false; a.explicitSourceScan = false
        a.sourceLink.ensurePlayerView()
        a.ui.visibility = View.GONE
        Glide.with(a).pauseRequestsRecursive()
        a.playerView!!.apply {
            isFocusable = true; useController = true; keepScreenOn = true
            descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        options.forEach { a.sourceOptions[it.id] = it }
        val lookup = PlaybackSession.SourceLookup { candidate, done ->
            val id = candidate.getString("lazyOptionId")
            val primed = a.primedSources.remove(id)
            val option = a.sourceOptions[id]
            val task = a.scope.launch {
                try {
                    val json = withContext(Dispatchers.Default) { Contracts.source(primed ?: a.sourceLink.resolveSource(checkNotNull(option))) }
                    done(json, null)
                } catch (e: CancellationException) { throw e } catch (e: Exception) { done(null, e) }
            }
            AutoCloseable { task.cancel() }
        }
        a.playbackOverrides = a.data.playbackPreferences(card); a.applyPlayerSettings()
        if (a.sleepMinutes > 0 && a.sleepDeadline == 0L) a.sleepDeadline = SystemClock.elapsedRealtime() + a.sleepMinutes * 60000L
        a.playback.start(
            options.map { JSONObject().put("id", it.id).put("label", it.label).put("lazyOptionId", it.id) },
            a.services.network.client,
            lookup = lookup,
            resumePositionMs = position,
        )
        a.playerControls?.title(ContentIdentity.displayTitle(card)); a.mediaButtons.title(ContentIdentity.displayTitle(card))
        a.playerControls?.show(); a.playback.appendCandidates(emptyList(), a.sourceState.value.pending)
        loadNeighbours(card)
        if (!a.foreground) a.playback.suspendPlayback()
    }

    internal fun loadNeighbours(card: Card) {
        a.neighbours = emptyList(); a.playerControls?.episodes(false, false); a.neighbourJob?.cancel()
        if (card.ref.kind != ContentKind.EPISODE) return
        if (a.detailValue?.card?.ref?.kind == ContentKind.SERIES && card.seriesIdentity == a.current.item?.identity &&
            a.episodeValues.any { it.number == card.episodeNumber }
        ) {
            a.neighbours = a.episodeValues.sortedWith(compareBy<Episode> { it.number.season }.thenBy { it.number.number })
            val index = episodeIndex(card); a.playerControls?.episodes(index > 0, index >= 0 && index < a.neighbours.lastIndex); return
        }
        val parent = card.seriesRef ?: return
        a.neighbourJob = a.scope.launch {
            try {
                val found = a.data.episodes(Card(parent, card.title, year = card.year)).sortedWith(
                    compareBy<Episode> { it.number.season }.thenBy { it.number.number },
                )
                if (a.playingCard?.ref?.id != card.ref.id) return@launch
                a.neighbours = found
                val index = episodeIndex(card)
                a.playerControls?.episodes(index > 0, index >= 0 && index < found.lastIndex)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { a.playerControls?.episodes(false, false) }
        }
    }

    internal fun episodeIndex(card: Card) = a.neighbours.indexOfFirst { it.card.ref.id == card.ref.id || card.episodeNumber == it.number }

    internal fun nextEpisode() {
        if (a.adultBlocked || a.exitOpen || a.finishBusy) return
        if (a.sleepExpired() || a.sleepMinutes == -1) { a.finishForSleep(); return }
        saveProgress()
        if (!a.playerPreferences.autoNext) return
        val card = a.playingCard ?: return
        a.nextCountdown?.cancel()
        a.nextCountdown = a.scope.launch {
            a.neighbourJob?.join()
            val index = episodeIndex(card)
            val target = a.neighbours.getOrNull(index + 1)?.takeIf { index >= 0 } ?: return@launch
            fun eligible() = a.foreground && !a.exitOpen && !a.finishBusy &&
                a.playingCard?.ref?.id == card.ref.id && a.playerPreferences.autoNext &&
                a.playback.player?.playbackState == androidx.media3.common.Player.STATE_ENDED
            if (!eligible()) return@launch
            val close = a.overlay(a.getString(R.string.player_next_title))
            fun advance() { close.close(); if (eligible()) changeToEpisode(target) }
            try {
                for (left in 10 downTo 1) {
                    if (!eligible() || !close.showing) return@launch
                    close.update(
                        emptyList(),
                        listOf(
                            ClassicAction("play", a.getString(R.string.player_next_now)) { advance() },
                            ClassicAction("cancel", a.getString(R.string.tv_cancel)) { close.close() },
                        ),
                        a.getString(R.string.player_next_countdown, a.episodeLabel(target.number, Sites.continuousArchive(target.card.ref.siteId)), left),
                    )
                    kotlinx.coroutines.delay(1000L)
                }
                if (close.showing) advance()
            } finally { close.close() }
        }
    }

    internal fun openPlayerEpisodes() {
        val playing = a.playingCard ?: return
        val panel = a.overlay(a.getString(R.string.classic_episodes), true, a.playerView?.findViewById(R.id.fm_player_settings))
        fun draw() {
            if (!panel.showing || a.playingCard?.ref?.id != playing.ref.id) return
            val items = a.neighbours.toList()
            val rows = items.groupBy { it.number.season }.flatMap { (season, episodes) ->
                listOf(ClassicRow("season:$season", if (season == 0) a.getString(R.string.catalog_specials) else a.getString(R.string.season_tab, season), header = true)) +
                    episodes.map { episode ->
                        ClassicRow(
                            episode.card.ref.id,
                            a.episodeLabel(episode.number, Sites.continuousArchive(episode.card.ref.siteId)),
                            selected = episode.number == playing.episodeNumber,
                        )
                    }
            }
            panel.update(rows, message = if (rows.isEmpty()) a.getString(R.string.series_no_episode_links) else "") { id ->
                val selected = items.firstOrNull { it.card.ref.id == id } ?: return@update
                panel.close()
                if (selected.number != playing.episodeNumber) changeToEpisode(selected)
            }
        }
        if (a.neighbourJob?.isActive == true) {
            panel.update(emptyList(), message = a.getString(R.string.tv_loading))
            a.scope.launch { a.neighbourJob?.join(); draw() }
        } else draw()
    }

    internal fun changeEpisode(direction: Int) {
        val index = a.playingCard?.let(::episodeIndex) ?: return
        if (index < 0) return
        a.neighbours.getOrNull(index + direction)?.let(::changeToEpisode)
    }

    internal fun changeToEpisode(target: Episode) {
        if (a.adultBlocked) return
        if (a.sleepExpired()) { a.finishForSleep(); return }
        val previous = a.playingCard ?: return
        if (a.exitOpen || a.finishBusy || a.nextEpisodeJob?.isActive == true || !a.foreground) return
        a.nextCountdown?.cancel()
        val wasPlaying = a.playback.player?.playWhenReady == true
        val previousSources = a.sourceEpisode
        val previousNotice = a.playerNotice?.text?.toString()
        a.playback.setPlaying(false); a.playerNotice?.setText(R.string.ux_episode_loading)
        a.nextEpisodeJob = a.scope.launch {
            var switched = false
            var discovery: Job? = null
            try {
                val card = target.card.copy(
                    seriesRef = target.card.seriesRef ?: previous.seriesRef,
                    episodeNumber = target.number,
                    seriesIdentity = previous.seriesIdentity,
                )
                val item = UnifiedItem(ContentIdentity.key(card), card, (listOf(card) + target.alternatives).distinctBy(SeriesIdentity::sourceKey))
                val state = MutableStateFlow(SourcePool(emptyList(), true))
                val failures = mutableMapOf<String, String>()
                discovery = a.scope.launch {
                    a.data.episodeSourcePool(item, a.playerPreferences.crossSiteSources, a.sourceLink::backgroundGate).collect { state.value = it.withResolutionFailures(failures) }
                }
                val ready = if (a.playerPreferences.automaticSources) {
                    FirstReadySource.await(
                        state,
                        onFailure = { option, error ->
                            failures[option.id] = sourceFailureText(a, error)
                            state.value = state.value.withResolutionFailures(failures)
                        },
                        priority = a.sourceLink.sourceLanguagePriority(card),
                    ) { a.sourceLink.resolveSource(it) }
                } else {
                    val selected = CompletableDeferred<SourceOption>()
                    val window = a.overlay(a.getString(R.string.ux_sources), true, back = { selected.cancel() })
                    val painter = a.scope.launch {
                        state.collect { pool ->
                            window.update(a.sourceLink.sourceRows(pool), message = pool.progress) { id ->
                                pool.options.firstOrNull { it.id == id && it.state == OptionState.AVAILABLE }?.let { selected.complete(it) }
                            }
                        }
                    }
                    try {
                        val option = selected.await(); option to a.sourceLink.resolveSource(option)
                    } finally { painter.cancel(); window.close() }
                }
                if (!a.foreground || a.playingCard?.ref?.id != previous.ref.id) return@launch
                a.pendingCheckpoint = a.data.beginPlayback(card)
                a.sourceEpisode = item
                a.cancelSources(); a.sourceOptions.clear(); a.primedSources.clear()
                a.sourceResolutionFailures.clear(); a.sourceResolutionFailures.putAll(failures)
                a.sourceState.value = state.value
                a.sourceState.value.options.forEach { a.sourceOptions[it.id] = it }; a.primedSources[ready.first.id] = ready.second
                a.finishBusy = true
                try {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        a.play(card, listOf(ready.first) + state.value.options.filter { it.state == OptionState.AVAILABLE && it.id != ready.first.id }, 0)
                    }
                } finally { a.finishBusy = false }
                switched = a.playingCard?.ref?.id == card.ref.id
                if (switched) {
                    if (a.current.item?.card?.ref?.kind == ContentKind.EPISODE) a.current = a.current.copy(item = UnifiedItem(ContentIdentity.key(card), card, listOf(card)))
                    a.sourceLink.startSourceUpdates(card, state.value.options, a.sourceRevision)
                }
            } catch (e: CancellationException) {
                if (a.playingCard?.ref?.id == previous.ref.id) a.playerNotice?.text = previousNotice
                throw e
            } catch (e: Exception) { a.playerNotice?.setText(R.string.tv_player_next_failed) }
            finally {
                discovery?.cancel()
                if (!switched) {
                    a.sourceEpisode = previousSources
                    a.pendingCheckpoint?.let { cp -> a.services.storageScope.launch { try { a.data.abandonPlayback(cp) } catch (_: Exception) {} } }
                    a.pendingCheckpoint = null
                    if (a.foreground && !a.exitOpen) a.playback.setPlaying(wasPlaying)
                }
            }
        }
    }

    internal fun saveProgress() {
        val cp = a.checkpoint ?: return; if (!a.playback.active || a.exitOpen || a.finishBusy) return
        val state = a.playback.snapshot(); val position = state.optLong("positionMs"); if (position <= 0 && !state.optBoolean("firstFrame")) return
        val duration = a.playback.durationMs()
        a.services.storageScope.launch {
            try { a.data.savePlayback(cp, position, duration) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                android.util.Log.w("FilmStorage", "Progress save: " + e.javaClass.simpleName)
                a.scope.launch { if (a.foreground) Toast.makeText(a, R.string.tv_storage_save_failed, Toast.LENGTH_SHORT).show() }
            }
        }
    }

    internal fun seekFromMediaButton(forward: Boolean) {
        val p = a.playback.player ?: return
        if (!p.isCurrentMediaItemSeekable) return
        val step = a.settings.value.player.seekSeconds * 1000L
        p.seekTo((p.currentPosition + if (forward) step else -step).coerceIn(0, if (p.duration > 0) p.duration else Long.MAX_VALUE))
    }
}