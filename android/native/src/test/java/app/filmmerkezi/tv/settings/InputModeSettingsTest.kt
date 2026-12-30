package app.filmmerkezi.tv.settings

import org.junit.Assert.*
import org.junit.Test

class InputModeSettingsTest {
    @Test fun newAndExistingSettingsDefaultToAutomatic() {
        assertEquals(InputMode.AUTO,AppSettings().inputMode)
        assertEquals(InputMode.AUTO,SettingsCodec.read(emptyMap()).inputMode)
        assertEquals(InputMode.AUTO,SettingsCodec.read(mapOf("schema" to 3,"largeText" to true)).inputMode)
    }
    @Test fun invalidValuesFallBackWithoutLosingOtherSettings() {
        for(value in listOf(null,true,42,"unknown","touch")) {
            val decoded=SettingsCodec.read(mapOf("inputMode" to value,"largeText" to true,"audio" to "de","seekSeconds" to 15))
            assertEquals(InputMode.AUTO,decoded.inputMode)
            assertTrue(decoded.largeText)
            assertEquals("de",decoded.player.audio)
            assertEquals(15,decoded.player.seekSeconds)
        }
    }
    @Test fun allModesRoundTripAlongsideExistingPreferences() {
        for(mode in InputMode.entries) {
            val settings=AppSettings(inputMode=mode,largeText=true,entry="RESUME",rememberTracks=false)
            assertEquals(settings,SettingsCodec.read(SettingsCodec.fields(settings)))
        }
    }
}
