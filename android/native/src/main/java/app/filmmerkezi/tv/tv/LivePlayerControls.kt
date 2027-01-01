package app.filmmerkezi.tv.tv

import android.app.Activity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.settings.SettingsRepository
import java.util.Locale
import androidx.media3.ui.R as MediaUi

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class LivePlayerControls(
    private val activity: Activity,
    private val view: PlayerView,
    private val reload: () -> Unit,
    private val back: () -> Unit,
    private val trackChoice: (Int,Boolean) -> Unit = {_,_->},
    private val automaticText:()->Boolean = {true},
    private val openSources: (View) -> Unit
) {
    private var full = false
    private var panel: ClassicOverlay? = null
    private val preferences = SettingsRepository.get(activity)
    private val title = view.findViewById<TextView>(R.id.fm_player_title)
    private val timeline = view.findViewById<DefaultTimeBar>(MediaUi.id.exo_progress)
    private val toggle = node(MediaUi.id.exo_play_pause)
    private val sources = node(R.id.fm_player_sources)
    private val rewind = node(R.id.fm_player_rewind)
    private val forward = node(R.id.fm_player_forward)
    private val position = node(MediaUi.id.exo_position)
    private val duration = node(MediaUi.id.exo_duration)
    private val separator = (position.parent as ViewGroup).getChildAt((position.parent as ViewGroup).indexOfChild(position) + 1)

    init {
        listOf(R.id.fm_player_previous, R.id.fm_player_next)
            .forEach { node(it).visibility = View.GONE }
        sources.visibility = View.GONE
        sources.setOnClickListener { openSources(it) }
        node(R.id.fm_player_settings).let {
            (it as ImageButton).setImageResource(android.R.drawable.ic_popup_sync)
            it.contentDescription = activity.getString(R.string.live_reload_stream)
            it.tag = "live:reload-stream"
            it.setOnClickListener { reload() }
        }
        node(R.id.fm_player_exit).apply {
            contentDescription = activity.getString(R.string.live_back)
            setOnClickListener { back() }
        }
        node(R.id.fm_player_audio).setOnClickListener { tracks(C.TRACK_TYPE_AUDIO, R.string.tv_player_audio, it) }
        node(R.id.fm_player_quality).setOnClickListener { tracks(C.TRACK_TYPE_VIDEO, R.string.tv_player_quality, it) }
        node(R.id.fm_player_subtitles).setOnClickListener { tracks(C.TRACK_TYPE_TEXT, R.string.tv_player_subtitles, it) }
        rewind.setOnClickListener { seek(-1) }
        forward.setOnClickListener { seek(1) }
        view.controllerAutoShow = false
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            if (full && visibility != View.VISIBLE && panel?.showing != true) view.requestFocus()
        })
    }

    private fun node(id: Int) = view.findViewById<View>(id)
    private fun seek(direction: Int) {
        val player = view.player?.takeIf { it.isCurrentMediaItemSeekable && it.duration > 0 } ?: return
        val step = preferences.value.player.seekSeconds * 1000L
        player.seekTo((player.currentPosition + direction * step).coerceIn(0, player.duration))
    }

    fun show(fullscreen: Boolean, channel: String, live:Boolean=true, sourceCount:Int=0) {
        full = fullscreen
        sources.visibility = if (full && sourceCount > 1) View.VISIBLE else View.GONE
        if (!full) {
            panel?.close()
            panel = null
            view.hideController()
            view.useController = false
            view.isFocusable = false
            view.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            return
        }
        title.text = if(live)activity.getString(R.string.live_player_title, channel)else channel
        listOf(R.id.fm_player_previous, R.id.fm_player_next)
            .forEach { node(it).visibility = View.GONE }
        view.isFocusable = true
        view.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        view.useController = true
        view.controllerShowTimeoutMs = preferences.value.player.controlsSeconds * 1000
        updateTimeline()
        view.showController()
        toggle.requestFocus()
    }

    fun updateTimeline() {
        val seekable = view.player?.let { it.isCurrentMediaItemSeekable && it.duration > 0 } == true
        val controls = listOf(timeline, rewind, forward, position, separator, duration)
        if (!seekable && full && controls.any(View::hasFocus)) toggle.requestFocus()
        controls.forEach { it.visibility = if (seekable) View.VISIBLE else View.GONE }
        timeline.setKeyTimeIncrement(preferences.value.player.seekSeconds * 1000L)
    }

    fun closePanel(): Boolean {
        val current = panel?.takeIf { it.showing } ?: return false
        current.close()
        return true
    }

    fun revealForRemote(event: KeyEvent): Boolean {
        if (!full || event.action != KeyEvent.ACTION_DOWN || view.isControllerFullyVisible) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                view.showController()
                toggle.requestFocus()
                true
            }
            else -> false
        }
    }

    private data class Track(val group: androidx.media3.common.Tracks.Group, val index: Int, val title: String)

    private fun tracks(type: Int, heading: Int, origin: View) {
        val player = view.player ?: return
        val choices = player.currentTracks.groups.filter { it.type == type }.flatMap { group ->
            (0 until group.length).filter(group::isTrackSupported).map { index ->
                val format = group.getTrackFormat(index)
                val title = if (type == C.TRACK_TYPE_VIDEO) {
                    val rate = format.bitrate.takeIf { it > 0 }?.let { "${it / 1000} kb/s" }.orEmpty()
                    listOfNotNull(format.height.takeIf { it > 0 }?.let { "${it}p" }, rate.takeIf(String::isNotEmpty))
                        .joinToString(" · ").ifBlank { format.label.orEmpty() }
                } else {
                    format.label ?: format.language?.let {
                        Locale.forLanguageTag(it).getDisplayLanguage(Locale.getDefault()).ifBlank { it }
                    }.orEmpty()
                }
                Track(group, index, title.ifBlank { activity.getString(R.string.live_track_number, index + 1) })
            }
        }
        panel?.close()
        val window = ClassicOverlay(activity, activity.getString(heading), side = true, origin = origin)
        panel = window
        val timeout = view.controllerShowTimeoutMs
        view.controllerShowTimeoutMs = 0
        window.onClosed = {
            panel = null
            view.controllerShowTimeoutMs = timeout
            if (full) view.showController()
        }
        val parameters = player.trackSelectionParameters
        val automatic = if(type==C.TRACK_TYPE_TEXT)automaticText()else parameters.overrides.values.none { it.type == type }
        val rows = listOf(ClassicRow("auto", activity.getString(R.string.tv_player_auto), selected = automatic)) +
            (if(type==C.TRACK_TYPE_TEXT)listOf(ClassicRow("off",activity.getString(R.string.tv_player_off),
                selected=!automatic&&type in parameters.disabledTrackTypes))else emptyList()) +
            choices.mapIndexed { i, track ->
                ClassicRow(i.toString(), track.title, selected = !automatic &&
                    parameters.overrides[track.group.mediaTrackGroup]?.trackIndices?.contains(track.index) == true)
            }
        window.update(rows, message = if (choices.isEmpty()) activity.getString(R.string.live_no_tracks) else "") { key ->
            if (view.player === player) {
                val pick = key.toIntOrNull()?.let(choices::getOrNull)
                val update = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
                if(type==C.TRACK_TYPE_TEXT)update.setTrackTypeDisabled(type,key=="off")
                if(type==C.TRACK_TYPE_VIDEO){
                    val defaults=preferences.value.player
                    update.setMaxVideoSize(Int.MAX_VALUE,if(key=="auto")defaults.autoMaxHeight.takeIf{it>0}?:Int.MAX_VALUE else Int.MAX_VALUE)
                    update.setMaxVideoFrameRate(if(key=="auto")defaults.autoMaxFps.takeIf{it>0}?:Int.MAX_VALUE else Int.MAX_VALUE)
                }
                val validPick = pick?.takeIf { track -> player.currentTracks.groups.any {
                    it.mediaTrackGroup == track.group.mediaTrackGroup && it.isTrackSupported(track.index)
                } }
                if (validPick != null) update.addOverride(TrackSelectionOverride(validPick.group.mediaTrackGroup, validPick.index))
                if (key == "auto" || key=="off" || validPick != null) {
                    trackChoice(type,key=="auto")
                    player.trackSelectionParameters = update.build()
                }
            }
            window.close()
        }
    }
}
