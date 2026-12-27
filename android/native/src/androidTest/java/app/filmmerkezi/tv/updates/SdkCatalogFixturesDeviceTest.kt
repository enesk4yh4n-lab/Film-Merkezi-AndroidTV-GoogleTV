package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SdkCatalogFixturesDeviceTest {
    @Test fun recordedProviderPagesCrossTheSignedStandaloneBoundary()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".qa"))
        val external=checkNotNull(context.getExternalFilesDir(null))
        val fixtures=File(external,"services-catalog-fixtures")
        val cases=JSONObject(File(fixtures,"cases.json").readText())
        val rows=JSONArray();var failures=0
        PilotWorkerTest().withSet(folder=File(external,"services-publication-current-scope-v2-candidate")){client->
            val modules=PluginInventory.modules(DistributionManager.get(context).store.packageSnapshot()).values.associateBy{it.module.id}
            val entries=cases.getJSONArray("cases")
            for(i in 0 until entries.length()) {
                val entry=entries.getJSONObject(i);val code=entry.getString("code")
                val row=JSONObject().put("code",code).put("sourceSha256",entry.getString("sha256"))
                    .put("liveSiteTested",false).put("videoTested",false)
                try {
                    val module=checkNotNull(modules[code]).module
                    val site=Sites.get(checkNotNull(module.site).getString("id"))
                    assertEquals(entry.getString("siteId"),site.id)
                    val bytes=File(fixtures,entry.getString("file")).readBytes()
                    assertEquals(entry.getString("sha256"),UpdateProtocol.sha(bytes))
                    val page=PluginWire.page(client.call(site.id,"site","parseList",JSONObject().put("site",PluginWire.site(site))
                        .put("body",bytes.toString(Charsets.UTF_8)).put("url",entry.getString("url"))))
                    assertTrue("$code returned ${page.cards.size} cards",page.cards.size>=entry.getInt("minimumCards"))
                    assertTrue(page.cards.all{it.ref.siteId==site.id&&it.title.isNotBlank()&&(it.year==null||it.year!!>=1888)})
                    assertEquals(page.cards.size,page.cards.distinctBy{it.ref.id}.size)
                    assertTrue(page.next==null||page.next!!.siteId==site.id)
                    row.put("passed",true).put("cards",page.cards.size).put("kinds",JSONArray(page.cards.map{it.ref.kind.name}.distinct()))
                } catch(error:Exception) {
                    failures++;row.put("passed",false).put("error",error.toString())
                } catch(error:AssertionError) {
                    failures++;row.put("passed",false).put("error",error.toString())
                }
                rows.put(row)
            }
        }
        val report=JSONObject().put("api",android.os.Build.VERSION.SDK_INT).put("rows",rows)
            .put("missingFixtures",cases.getJSONArray("missingFixtures")).put("failures",failures)
        File(external,"sdk-catalog-fixtures-api${android.os.Build.VERSION.SDK_INT}.json").writeText(report.toString(2))
        assertEquals(report.toString(),0,failures)
    }
}
