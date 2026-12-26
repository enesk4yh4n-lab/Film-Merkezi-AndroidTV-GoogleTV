package app.filmmerkezi.tv.tv

import android.net.Uri
import android.view.View
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import com.bumptech.glide.Glide
import kotlinx.coroutines.*

/** Playback entry flow: source selection, resume/restart and the start dialog. */
internal class PlaybackEntry(private val a: TvActivity) {

    fun requestStart(detail: Detail, episode: UnifiedItem? = null, restart: Boolean = false) {
        if (a.settings.value.hideAdult && AdultContent.blocked(detail.card)) { a.sourceLink.sourceProblem(a.getString(R.string.settings_filtered)); return }
        if (a.pendingCheckpoint != null || a.finishBusy || a.entryBusy) return
        a.cancelCatalogLoads(); a.entryBusy = true; a.prioritizePlayback(true); a.sourceEpisode = episode; val revision = ++a.entryRevision
        a.entryJob = a.scope.launch {
            var opened: PlaybackCheckpoint? = null; var handedOff = false
            try {
            val browserOption = a.sourceLink.browserSource(detail)
            if (revision != a.entryRevision || !a.foreground) return@launch
            val address = browserOption?.let { Uri.parse(it.url) }
            val embedded = browserOption?.takeIf { option ->
                address != null && Sites.embeddedPlayback(option.content.siteId)?.let { EmbeddedHlsPlayback.accepts(it, address) } == true
            }
            if (address != null && embedded == null) { a.sourceLink.openBrowser(address); return@launch }
            withContext(NonCancellable) { opened = a.data.beginPlayback(detail.card) }
            currentCoroutineContext().ensureActive()
            if (revision != a.entryRevision || !a.foreground) return@launch
            val cp = checkNotNull(opened); a.pendingCheckpoint = cp; handedOff = true
            if (!a.foreground) { a.cancelEntry(); return@launch }
            a.sourceLink.ensurePlayerView(); a.ui.visibility = View.GONE; a.playerControls?.title(ContentIdentity.displayTitle(detail.card)); a.playerControls?.episodes(false, false)
            Glide.with(a).pauseRequestsRecursive(); a.playerView?.requestFocus(); a.playerControls?.show()
            a.playerNotice?.text = if (episode != null) a.getString(R.string.ux_episode_loading) else a.getString(R.string.player_preparing, ContentIdentity.displayTitle(detail.card))
            val canResume = cp.positionMs >= 10000 && (cp.durationMs <= 0 || cp.positionMs < cp.durationMs * 95 / 100)
            val resume = (cp.positionMs - a.settings.value.resumeRewind * 1000L).coerceAtLeast(0)
            fun startAt(position: Long) {
                if (embedded == null) a.sourceLink.chooseSource(detail, position) else a.sourceLink.chooseEmbedded(detail.card, embedded, position)
            }
            if (restart || a.settings.value.entry == "RESTART") { startAt(0); return@launch }
            if (a.settings.value.entry == "RESUME") { startAt(if (canResume) resume else 0); return@launch }
            if (!canResume) { startAt(0); return@launch }
            val window = a.overlay(a.getString(R.string.ux_start_title), back = { a.cancelEntry() })
            window.update(emptyList(), listOf(
                ClassicAction("continue", if (canResume) a.getString(R.string.ux_continue_time, a.time(resume)) else a.getString(R.string.ux_continue), canResume) { window.close(); startAt(resume) },
                ClassicAction("restart", a.getString(R.string.ux_restart)) { window.close(); startAt(0) },
                ClassicAction("exit", a.getString(R.string.tv_exit)) { window.close(); a.cancelEntry() }
            ), if (canResume) a.getString(R.string.ux_last_position, a.time(cp.positionMs)) else a.getString(R.string.ux_no_position))
            window.focus(if (canResume) "continue" else "restart")
        } catch (e: CancellationException) { throw e } catch (e: Exception) { a.sourceLink.sourceProblem(a.getString(R.string.ux_storage_retry)) }
        finally {
            if (!handedOff) opened?.let { cp -> a.services.storageScope.launch { try { a.data.abandonPlayback(cp) } catch (_: Exception) { android.util.Log.e("FilmStorage", "Unused entry checkpoint") } } }
            if (revision == a.entryRevision) { a.entryBusy = false; if (!handedOff) { a.sourceEpisode = null; if (!a.playback.active) a.prioritizePlayback(false) } }
        }
    }
}
}