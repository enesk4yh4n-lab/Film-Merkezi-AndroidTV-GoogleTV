package app.filmmerkezi.tv.settings

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class InputModeStoreDeviceTest {
    @Test fun allModesSurviveReopeningAndResetDefaultsToAutomatic()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="input-mode-test-"+UUID.randomUUID()
        try {
            val repository=SettingsRepository(context,name)
            assertEquals(InputMode.AUTO,repository.value.inputMode)
            for(mode in InputMode.entries) {
                repository.update{it.copy(inputMode=mode,largeText=true)}
                assertEquals(mode,SettingsRepository(context,name).value.inputMode)
                assertTrue(SettingsRepository(context,name).value.largeText)
            }
            repository.update{AppSettings()}
            assertEquals(InputMode.AUTO,SettingsRepository(context,name).value.inputMode)
        } finally {context.getSharedPreferences(name,0).edit().clear().commit()}
    }
    @Test fun failedWriteKeepsThePreviousModeInMemoryAndOnReopen()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="input-mode-failure-"+UUID.randomUUID()
        try {
            val repository=SettingsRepository(context,name,persist={false})
            try {repository.update{it.copy(inputMode=InputMode.TOUCH)};fail("Write failure must propagate")}
            catch(_:app.filmmerkezi.tv.core.DataFailure){}
            assertEquals(InputMode.AUTO,repository.value.inputMode)
            assertEquals(InputMode.AUTO,SettingsRepository(context,name).value.inputMode)
        } finally {context.getSharedPreferences(name,0).edit().clear().commit()}
    }
}
