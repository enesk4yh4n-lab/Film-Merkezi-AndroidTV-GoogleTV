package app.filmmerkezi.tv.tv

import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import app.filmmerkezi.tv.PlaybackPreferencePolicy
import app.filmmerkezi.tv.PlaybackSettings
import app.filmmerkezi.tv.SubtitlePolicy

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object LivePlaybackPreferences {
    fun defaults(parameters:TrackSelectionParameters,settings:PlaybackSettings):TrackSelectionParameters {
        val languages=if(settings.sourceAudio)emptyList()else listOf(settings.audio,settings.secondAudio).filter(String::isNotBlank).distinct()
        return parameters.buildUpon().setPreferredAudioLanguages(*languages.toTypedArray())
            .setPreferredTextLanguages(settings.text).setSelectUndeterminedTextLanguage(false)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT,settings.subtitles==SubtitlePolicy.OFF)
            .setMaxVideoSize(Int.MAX_VALUE,(settings.preferredHeight.takeIf{it>0}?:settings.autoMaxHeight).takeIf{it>0}?:Int.MAX_VALUE)
            .setMaxVideoFrameRate(if(settings.preferredHeight>0)Int.MAX_VALUE else settings.autoMaxFps.takeIf{it>0}?:Int.MAX_VALUE).build()
    }
    fun automaticText(parameters:TrackSelectionParameters,tracks:Tracks,settings:PlaybackSettings):TrackSelectionParameters {
        val update=parameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
        val audio=tracks.groups.filter{it.type==C.TRACK_TYPE_AUDIO}.firstNotNullOfOrNull{group->
            (0 until group.length).firstOrNull(group::isTrackSelected)?.let{index->
                val format=group.getTrackFormat(index)
                PlaybackPreferencePolicy.trackLanguage(format.language,format.label)
            }
        }
        if(settings.subtitles==SubtitlePolicy.AUTO&&PlaybackPreferencePolicy.matches(audio,"tr")) {
            val forced=tracks.groups.filter{it.type==C.TRACK_TYPE_TEXT}.firstNotNullOfOrNull{group->
                (0 until group.length).firstOrNull{index->
                    val format=group.getTrackFormat(index)
                    group.isTrackSupported(index)&&format.selectionFlags and C.SELECTION_FLAG_FORCED!=0&&
                        PlaybackPreferencePolicy.matches(PlaybackPreferencePolicy.trackLanguage(format.language,format.label),"tr")
                }?.let{group.mediaTrackGroup to it}
            }
            update.setTrackTypeDisabled(C.TRACK_TYPE_TEXT,forced==null)
            forced?.let{update.addOverride(TrackSelectionOverride(it.first,it.second))}
        }else {
            val preferredAvailable=tracks.groups.filter{it.type==C.TRACK_TYPE_TEXT}.any{group->
                (0 until group.length).any{index->val format=group.getTrackFormat(index)
                    group.isTrackSupported(index)&&PlaybackPreferencePolicy.matches(
                        PlaybackPreferencePolicy.trackLanguage(format.language,format.label),settings.text)}
            }
            update.setTrackTypeDisabled(C.TRACK_TYPE_TEXT,settings.subtitles==SubtitlePolicy.OFF||
                settings.subtitles==SubtitlePolicy.AUTO&&!preferredAvailable)
        }
        return update.build()
    }
}
