package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Actual signed independent DEX, worker Binder, component and Android WebView. */
class IndependentServicesDeviceTest {
    @Test fun independentServicesRunInTheInstalledHost()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".qa")) { "Yalnız yalıtılmış QA uygulamasında çalışır" }
        val arguments=InstrumentationRegistry.getArguments()
        val folderName=arguments.getString("repository")?:"services-qa-repo"
        require(folderName.matches(Regex("services-qa-[a-z0-9-]+")))
        val folder=File(context.getExternalFilesDir(null),folderName)
        check(File(folder,UpdateProtocol.INDEX).isFile) { "İmzalı services QA deposu eksik" }
        PilotWorkerTest().withSet(folder=folder) { client->
            val payload=JSONObject().put("site",JSONObject().put("id","services-fixture").put("name","QA P002").put("base","https://example.com"))
            val component=client.call("services-fixture","site","component.check",payload)
            assertEquals("Component fixture",component.getJSONArray("cards").getJSONObject(0).getString("title"))
            assertEquals("preserved",client.call("services-fixture","site","storage.check",payload).getString("value"))
            val asset=client.call("services-fixture","site","asset.check",payload)
            assertEquals("tr",JSONObject(asset.getString("body")).getString("language"))
            val record=DistributionManager.get(context).store.snapshot().getJSONObject("packages")
            val identity=record.keys().asSequence().single{it.endsWith("/p002")}
            val module=UpdateProtocol.module(record.getJSONObject(identity).getString("manifest").toByteArray())
            val preferences=PluginPreferences(context,identity,module.serviceContract.settings)
            preferences.set("preferTurkish",false)
            assertFalse(client.call("services-fixture","site","preferences.check",payload).getJSONObject("values").getBoolean("preferTurkish"))
            preferences.set("preferTurkish",true)
            assertTrue(client.call("services-fixture","site","preferences.check",payload).getJSONObject("values").getBoolean("preferTurkish"))
            val browser=client.call("services-fixture","site","browser.check",payload)
            val value=browser.get("result")
            val result=if(value is JSONObject)value else JSONObject(value.toString())
            assertEquals("Independent browser",result.getString("title"))
            assertEquals("Plugin fixture",result.getString("name"))
            assertEquals(1,result.getInt("count"))
            File(context.getExternalFilesDir(null),"independent-services-result.json").writeText(JSONObject()
                .put("component",component).put("browser",result).put("storage",true).put("assets",true).put("preferences",true)
                .put("api",android.os.Build.VERSION.SDK_INT).put("worker",true).toString(2))
        }
    }
}
