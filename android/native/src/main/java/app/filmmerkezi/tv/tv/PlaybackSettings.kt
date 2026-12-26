package app.filmmerkezi.tv.tv

import android.widget.Toast
import androidx.media3.common.C
import app.filmmerkezi.tv.PlaybackSession
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.launch

/** Player preferences, sleep timer and source refresh behaviour. */
@androidx.annotation.OptIn(markerClass=[androidx.media3.common.util.UnstableApi::class])
internal class PlaybackSettings(private val a: TvActivity) {

    fun applyPlayerSettings() {
        val v = a.settings.value
        val overrides = if (v.rememberTracks) a.playbackOverrides else a.playbackOverrides.copy(audio = null, audioRole = null, text = null, textRole = null, subtitles = null)
        val display = overrides.apply(v.player)
        a.subtitleAppearance?.apply(display); a.playerControls?.applySettings(); a.playback.configure(display); a.playback.diagnosticsEnabled = v.diagnostics
        a.playback.automaticSources = v.automaticSources; a.playback.crossSiteSources = v.crossSiteSources
        a.playback.candidateAllowed = { candidate -> !a.adultBlocked && a.sourceOptions[candidate.optString("lazyOptionId")]?.let { v.sourceAllowed(it.content.siteId) } != false }
        a.playerView?.resizeMode = when (a.playbackOverrides.apply(v.player).sizing) {
            app.filmmerkezi.tv.VideoSizing.FIT -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
            app.filmmerkezi.tv.VideoSizing.ZOOM -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
        }
    }

    fun resetContentPreferences() {
        val card = a.playingCard ?: return
        val wasPlaying = a.playback.player?.playWhenReady == true; a.playback.setPlaying(false)
        a.dialog = ClassicDialog.Builder(a).setTitle(R.string.settings_reset_this).setMessage(R.string.settings_clear_overrides_help)
            .setPositiveButton(R.string.settings_apply) { _, _ -> a.scope.launch {
                try {
                    a.playbackOverrides = a.data.updatePlaybackPreferences(card) { app.filmmerkezi.tv.settings.PlaybackOverrides() }
                    a.preferenceRevision++
                    a.playback.clearSessionTracks(); applyPlayerSettings(); a.playback.setPlaying(wasPlaying)
                } catch (_: Exception) {
                    Toast.makeText(a, R.string.settings_operation_error, Toast.LENGTH_LONG).show()
                }
            } }
            .setNegativeButton(R.string.tv_cancel) { _, _ -> a.playback.setPlaying(wasPlaying) }
            .create().also { it.setOnCancelListener { a.playback.setPlaying(wasPlaying) }; it.show() }
    }

    fun rememberTrack(type: Int, choice: PlaybackSession.TrackChoice?) {
        if (type != C.TRACK_TYPE_VIDEO && !a.settings.value.rememberTracks) return
        val card = a.playingCard ?: return; val revision = a.sourceRevision
        val lang = choice?.format?.language?.takeIf { it != "und" && it.matches(Regex("[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,8})*")) }
        if (type != C.TRACK_TYPE_VIDEO && choice != null && lang == null) return
        if (type == C.TRACK_TYPE_VIDEO && choice != null && choice.format.height <= 0) return
        val change: (app.filmmerkezi.tv.settings.PlaybackOverrides) -> app.filmmerkezi.tv.settings.PlaybackOverrides = { old -> when (type) {
            C.TRACK_TYPE_VIDEO -> old.copy(height = choice?.format?.height ?: 0)
            C.TRACK_TYPE_AUDIO -> old.copy(audio = lang, audioRole = choice?.format?.roleFlags)
            else -> old.copy(subtitles = if (choice == null) app.filmmerkezi.tv.SubtitlePolicy.OFF else app.filmmerkezi.tv.SubtitlePolicy.ON, text = lang, textRole = choice?.format?.roleFlags)
        } }
        a.playbackOverrides = change(a.playbackOverrides); val preferenceTicket = ++a.preferenceRevision
        a.scope.launch {
            try {
                val saved = a.data.updatePlaybackPreferences(card, change)
                if (a.playingCard?.ref?.id == card.ref.id && revision == a.sourceRevision && preferenceTicket == a.preferenceRevision) {
                    a.playbackOverrides = saved; applyPlayerSettings()
                }
            } catch (_: Exception) {
                Toast.makeText(a, R.string.settings_saved_error, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun setSleep(minutes: Int) {
        a.sleepMinutes = minutes
        a.sleepDeadline = if (minutes > 0 && a.playback.active) android.os.SystemClock.elapsedRealtime() + minutes * 60000L else 0
    }

    fun sleepExpired(): Boolean = a.sleepDeadline > 0 && android.os.SystemClock.elapsedRealtime() >= a.sleepDeadline

    fun finishForSleep() {
        a.nextCountdown?.cancel(); a.nextEpisodeJob?.cancel(); a.playback.setPlaying(false); a.finishPlayback(PlaybackFinish.SAVE)
    }

    fun sleepForTest(milliseconds: Long) {
        a.sleepMinutes = 1; a.sleepDeadline = android.os.SystemClock.elapsedRealtime() + milliseconds
    }

    fun endForTest() {
        a.playback.player?.let { it.seekTo(it.duration.coerceAtLeast(0)) }
    }
}