package app.filmmerkezi.tv.tv

import androidx.media3.common.*
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.PlaybackSettings
import app.filmmerkezi.tv.SubtitlePolicy
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LivePlaybackPreferencesDeviceTest {
    private fun group(id:String,language:String,text:Boolean,selected:Boolean=false,forced:Boolean=false):Tracks.Group {
        val format=Format.Builder().setId(id).setLanguage(language).setSampleMimeType(if(text)MimeTypes.TEXT_VTT else MimeTypes.AUDIO_AAC)
            .setSelectionFlags(if(forced)C.SELECTION_FLAG_FORCED else 0).build()
        return Tracks.Group(TrackGroup(id,format),false,intArrayOf(C.FORMAT_HANDLED),booleanArrayOf(selected))
    }
    private fun parameters()=TrackSelectionParameters.Builder(InstrumentationRegistry.getInstrumentation().targetContext).build()
    @Test fun turkishAudioSuppressesNormalCaptionsButKeepsRealForcedTurkishTrack() {
        val audio=group("audio","tur",false,true)
        val normal=group("normal","tr",true)
        val noForced=LivePlaybackPreferences.automaticText(parameters(),Tracks(listOf(audio,normal)),PlaybackSettings())
        assertTrue(C.TRACK_TYPE_TEXT in noForced.disabledTrackTypes)
        val forced=group("forced","tr",true,forced=true)
        val withForced=LivePlaybackPreferences.automaticText(parameters(),Tracks(listOf(audio,normal,forced)),PlaybackSettings())
        assertFalse(C.TRACK_TYPE_TEXT in withForced.disabledTrackTypes)
        assertTrue(withForced.overrides.containsKey(forced.mediaTrackGroup))
    }
    @Test fun foreignAndUnknownAudioUseAvailablePreferredCaptionsAndHonourOff() {
        val preferred=group("preferred","tr",true)
        for(language in listOf("en","und")){
            val tracks=Tracks(listOf(group("audio",language,false,true),preferred))
            val selected=LivePlaybackPreferences.automaticText(parameters(),tracks,PlaybackSettings())
            assertFalse(C.TRACK_TYPE_TEXT in selected.disabledTrackTypes)
            assertTrue(C.TRACK_TYPE_TEXT in LivePlaybackPreferences.automaticText(parameters(),tracks,
                PlaybackSettings(subtitles=SubtitlePolicy.OFF)).disabledTrackTypes)
        }
        assertTrue(C.TRACK_TYPE_TEXT in LivePlaybackPreferences.automaticText(parameters(),
            Tracks(listOf(group("audio","en",false,true),group("wrong-language","de",true))),PlaybackSettings()).disabledTrackTypes)
    }
    @Test fun globalAudioAndAutomaticCapsDoNotCreateHiddenLimits() {
        val unlimited=LivePlaybackPreferences.defaults(parameters(),PlaybackSettings())
        assertEquals(listOf("tr","en"),unlimited.preferredAudioLanguages)
        assertEquals(Int.MAX_VALUE,unlimited.maxVideoHeight)
        assertEquals(Int.MAX_VALUE,unlimited.maxVideoFrameRate)
        val limited=LivePlaybackPreferences.defaults(parameters(),PlaybackSettings(autoMaxHeight=720,autoMaxFps=30))
        assertEquals(720,limited.maxVideoHeight);assertEquals(30,limited.maxVideoFrameRate)
        val preferred=LivePlaybackPreferences.defaults(parameters(),PlaybackSettings(preferredHeight=1080,autoMaxHeight=720,autoMaxFps=30))
        assertEquals(1080,preferred.maxVideoHeight);assertEquals(Int.MAX_VALUE,preferred.maxVideoFrameRate)
        assertTrue(LivePlaybackPreferences.defaults(parameters(),PlaybackSettings(sourceAudio=true)).preferredAudioLanguages.isEmpty())
    }
}
