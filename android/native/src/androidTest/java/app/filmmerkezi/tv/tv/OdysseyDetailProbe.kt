package app.filmmerkezi.tv.tv

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.Assume.assumeTrue
import java.io.File

class OdysseyDetailProbe {
    @Test fun recordedCardsUseTheInstalledPluginDetailPath()=runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation();val context=ins.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("odysseyProbe")=="yes")
        check(context.packageName=="app.filmmerkezi.tv.qa")
        app.filmmerkezi.tv.updates.ModuleRuntime.prepare(context)
        val input=JSONArray(File(context.getExternalFilesDir(null),"odyssey-cards.json").readText())
        val data=TvServices.get(context);val rows=JSONArray()
        for(i in 0 until input.length()){
            if(!input.getJSONObject(i).optString("title").contains("Odyssey",true))continue
            val card=Contracts.readCard(input.getJSONObject(i))
            if(!card.title.contains("Odyssey",true))continue
            val row=JSONObject().put("ref",input.getJSONObject(i).getJSONObject("ref"))
            val start=android.os.SystemClock.elapsedRealtime()
            try{val detail=withTimeout(45000){data.detail(card)}
                row.put("success",true).put("title",detail.card.title).put("options",detail.options.size)
                    .put("resolvedSite",detail.card.ref.siteId).put("resolvedPage",detail.card.ref.pageUrl)
            }catch(e:Exception){
                row.put("success",false).put("error",e.stackTraceToString())
                (e as? DataFailure)?.let{row.put("kind",it.kind.name).put("stage",it.stage).put("httpCode",it.httpCode)}
            }
            row.put("elapsedMs",android.os.SystemClock.elapsedRealtime()-start);rows.put(row)
            File(context.getExternalFilesDir(null),"odyssey-detail-probe.json").writeText(rows.toString(2))
        }
        val selected=(0 until rows.length()).map(rows::getJSONObject).single{it.getJSONObject("ref").getString("siteId")=="p008"}
        org.junit.Assert.assertTrue(selected.toString(),selected.optBoolean("success"))
    }
}
