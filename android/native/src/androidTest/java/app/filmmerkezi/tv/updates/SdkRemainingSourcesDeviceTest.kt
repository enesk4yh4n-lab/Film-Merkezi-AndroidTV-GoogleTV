package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Resolve only; never downloads or plays remote video/audio segments. */
class SdkRemainingSourcesDeviceTest {
    @Test fun remainingProviderSourcesUseTheSignedWorkerAndManagedComponent()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".qa"))
        val external=checkNotNull(context.getExternalFilesDir(null))
        val inputs=JSONObject(File(external,"remaining-sdk-source-inputs.json").readText()).getJSONArray("cases")
        val report=JSONArray();var unresolved=0
        PilotWorkerTest().withSet(folder=File(external,"services-publication-current-scope-v2-candidate")){client->
            val modules=PluginInventory.modules(DistributionManager.get(context).store.packageSnapshot()).values.associateBy{it.module.id}
            for(i in 0 until inputs.length()) {
                val input=inputs.getJSONObject(i);val code=input.getString("code")
                require(code in setOf("p006","p008"))
                val site=Sites.get(checkNotNull(modules[code]?.module?.site).getString("id"))
                val row=JSONObject().put("code",code).put("videoTested",false).put("sources",JSONArray())
                report.put(row)
                try {
                    val seed=Contracts.readCard(input.getJSONObject("card"))
                    fun payload()=JSONObject().put("site",PluginWire.site(site))
                    val detail=PluginWire.detail(client.call(site.id,"site","detail",payload().put("card",Contracts.card(seed))))
                    row.put("detailLoaded",true).put("sourceCount",detail.options.size)
                    assertTrue("No source options for $code",detail.options.isNotEmpty())
                    for(option in detail.options) {
                        val source=JSONObject().put("id",option.id).put("label",option.label).put("state",option.state.name)
                        row.getJSONArray("sources").put(source)
                        if(option.state!=OptionState.AVAILABLE) {
                            source.put("resolved",false).put("reason",option.reason);unresolved++;continue
                        }
                        try {
                            val response=client.call(site.id,"resolver","resolve",payload().put("option",Contracts.option(option)))
                            val result=PluginWire.source(response)
                            assertTrue(result.url.startsWith("https://"))
                            source.put("resolved",true).put("type",result.type.name)
                                .put("mediaHost",android.net.Uri.parse(result.url).host).put("managedComponentDeclared",modules[code]!!.module.dependencies.isNotEmpty())
                        } catch(error:Exception) {
                            val expected=input.optString("expectedFailureKind").takeIf{it.isNotBlank()}
                            val observed=(error as? DataFailure)?.kind?.name
                            val expectedFailure=expected!=null&&observed==expected&&
                                error.message.orEmpty().contains(input.optString("expectedFailureContains"))
                            if(!expectedFailure)unresolved++
                            source.put("resolved",false).put("error",error.toString()).put("failureKind",observed?:JSONObject.NULL)
                                .put("expectedUnavailable",expectedFailure)
                        }
                    }
                } catch(error:Exception) {unresolved++;row.put("detailLoaded",false).put("error",error.toString())}
                  catch(error:AssertionError) {unresolved++;row.put("error",error.toString())}
            }
        }
        File(external,"remaining-sdk-sources-api${android.os.Build.VERSION.SDK_INT}.json").writeText(
            JSONObject().put("api",android.os.Build.VERSION.SDK_INT).put("rows",report).put("unresolved",unresolved)
                .put("scope","Current provider metadata/source resolution; no remote media playback").toString(2))
        assertEquals(report.toString(),0,unresolved)
    }
}
