package app.filmmerkezi.tv.tv

import android.widget.TextView
import app.filmmerkezi.tv.updates.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** Deterministic offline result: no public GitHub request or application install. */
class UpdateCheckFocusTest {
    @Suppress("UNCHECKED_CAST")
    @Test fun failedApplicationCheckKeepsFocusAndShowsItsResult(): Unit = runBlocking {
        val f=Settings110Fixture()
        val singleton=DistributionManager::class.java.getDeclaredField("singleton").apply{isAccessible=true}
        val previous=DistributionManager.get(f.context)
        val original=previous.store.snapshot().getJSONObject("packages").toString()
        val requests=java.util.concurrent.atomic.AtomicInteger()
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            check(chain.request().url.toString().startsWith(DistributionManager.APP_ROOT))
            requests.incrementAndGet()
            throw IOException("Local offline update fixture")
        }.build()
        val manager=DistributionManager(f.context,UpdateTransport(f.context,http))
        val state=DistributionManager::class.java.getDeclaredField("state").apply{isAccessible=true}
            .get(manager) as MutableStateFlow<DistributionStatus>
        state.value=DistributionStatus()
        singleton.set(null,manager)
        try {
            f.start(customData=UpdateTestData.empty())
            f.main { f.activity.settingsForTest(); f.tag("settings-category:updates").requestFocus() }
            f.waitFor { f.activity.updateCenterForTest()?.actionKeys()?.contains("application")==true }
            f.main { checkNotNull(f.tag("updates:application")).apply { requestFocus(); performClick() } }
            f.waitFor { state.value.appCheck==CheckState.FAILED }
            f.waitFor { f.tag("updates:application")?.hasFocus()==true }
            f.main {
                assertTrue((f.tag("updates:application-status") as TextView).text.isNotBlank())
                assertTrue(state.value.appError.isNotBlank())
                assertFalse(state.value.busy)
            }
            assertEquals(1,requests.get())
            assertEquals(original,manager.store.snapshot().getJSONObject("packages").toString())
            f.screenshot("update-check-offline.png")
        } finally {
            f.close()
            singleton.set(null,previous)
            http.dispatcher.executorService.shutdown()
        }
    }
}
