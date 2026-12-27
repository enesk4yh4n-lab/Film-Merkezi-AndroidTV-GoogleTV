package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.PluginWire
import app.filmmerkezi.tv.core.Sites
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Loads every active provider through the standalone SDK parent; no remote catalog requests. */
class ServicesMigrationDeviceTest {
    @Test fun allActiveProvidersLoadWithStableIdsAndServiceSectionDeclarations()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".qa"))
        val topic=InstrumentationRegistry.getArguments().getString("migrationRepo")?:"services-publication-current-scope-v2-candidate"
        require(topic.matches(Regex("services-(?:migration-[a-z0-9-]+|publication-[a-z0-9-]+-candidate)")))
        val folder=File(context.getExternalFilesDir(null),topic)
        val report=JSONArray()
        PilotWorkerTest().withSet(folder=folder) { client->
            val manager=DistributionManager.get(context)
            val inventory=manager.inventory()
            val installer=PackageInstaller(manager)
            PluginInventory.modules(manager.store.packageSnapshot()).values.distinctBy{it.module.hash}.forEach{installed->
                installer.validateJar(File(manager.store.directory,"objects/${installed.module.hash}.jar"),true)
            }
            assertEquals(16,inventory.providers.size)
            assertTrue(inventory.providers.none{it.current.module.id in setOf("p001","p004","p010","p016","p017","p018","p022","p023","p025","p026")})
            for(group in inventory.providers) {
                val module=group.current.module
                assertTrue(module.standalone)
                assertEquals(1,module.serviceContract.required["network"])
                assertEquals(1,module.serviceContract.required["media"])
                assertTrue(module.site?.getJSONObject("imageHeaders")?.getString("User-Agent")?.isNotBlank()==true)
                val siteId=checkNotNull(module.site).getString("id")
                val site=Sites.get(siteId)
                val response=client.call(siteId,"site","describe",JSONObject().put("site",PluginWire.site(site)))
                assertTrue(response.toString(),response.optInt("sdk")>=1)
                val sections=module.site.optJSONObject("catalogSections")?.keys()?.asSequence()?.toSet().orEmpty()
                assertEquals(sections,module.serviceContract.catalogSections)
                if(sections.isNotEmpty())assertTrue("catalog.section" in module.serviceContract.operations)
                report.put(JSONObject().put("id",module.id).put("siteId",siteId).put("describe",response)
                    .put("sections",JSONArray(sections.toList())).put("remoteCatalogTested",false).put("videoTested",false))
            }
            val component=inventory.unusedResolvers.firstOrNull()
                ?:inventory.providers.flatMap{it.resolvers}.firstOrNull()
            assertNotNull(component)
            client.probe(component!!.key,JSONObject().put("site",PluginWire.site(Sites.get("ddizi"))))
            File(context.getExternalFilesDir(null),"services-migration-device-result.json")
                .writeText(JSONObject().put("api",android.os.Build.VERSION.SDK_INT).put("providers",report).put("componentLoaded",true).toString(2))
        }
    }
}
