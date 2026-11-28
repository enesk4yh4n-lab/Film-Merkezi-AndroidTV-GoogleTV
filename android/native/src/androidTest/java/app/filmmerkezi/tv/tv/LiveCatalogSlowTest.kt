package app.filmmerkezi.tv.tv

import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.DataFailure
import app.filmmerkezi.tv.core.PluginGateway
import app.filmmerkezi.tv.core.Sites
import app.filmmerkezi.tv.updates.ModuleRuntime
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in measurements with a preloaded, verified set of real site and resolver packages. */
class LiveCatalogSlowTest {
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val context=instrumentation.targetContext

    @Test fun measuresLiveStartupAfterProcessRestart()=runBlocking<Unit>{
        val phase=InstrumentationRegistry.getArguments().getString("liveCatalogPhase").orEmpty()
        assumeTrue(phase in setOf("cold","warm","offline","normal"))
        check(context.packageName.endsWith(".qa"))
        val report=JSONObject().put("phase",phase)
        val began=SystemClock.elapsedRealtime()
        fun elapsed()=SystemClock.elapsedRealtime()-began
        val calls=CopyOnWriteArrayList<JSONObject>()
        val samples=JSONArray()
        val timings=JSONArray()
        val repo=checkNotNull(context.getExternalFilesDir(null))
        val navigation=listOf(TvScreen.MOVIES to R.id.tv_nav_movies,TvScreen.SERIES to R.id.tv_nav_series,
            TvScreen.HOME to R.id.tv_nav_home)
        val catalogScreens=setOf(TvScreen.MOVIES,TvScreen.SERIES,TvScreen.ANIMATION,TvScreen.DRAMA_SHORT)
        ModuleRuntime.prepare(context)
        val remote=checkNotNull(PluginGateway.remote)
        val origins=Sites.all.associate{site->site.id to Sites.catalogPackageId(site.id)}
        report.put("sites",JSONArray(origins.values.toList()))
        assertEquals(17,origins.size)
        val wrapper:suspend(String,String,String,JSONObject)->JSONObject={site,type,op,payload->
            val start=elapsed()
            val event=JSONObject().put("site",origins[site]?:site).put("operation",op)
                .put("kind",payload.optString("kind")).put("atMs",start)
            try {
                val result=remote(site,type,op,payload)
                event.put("cards",result.optJSONArray("cards")?.length())
                result
            } catch(error:Exception){
                event.put("error",(error as? DataFailure)?.kind?.name?:error.javaClass.simpleName)
                    .put("message",error.message?.take(180))
                (error as? DataFailure)?.let{event.put("http",it.httpCode).put("stage",it.stage)}
                throw error
            } finally {
                calls.add(event.put("durationMs",elapsed()-start))
            }
        }
        PluginGateway.remote=wrapper
        var activity:TvActivity?=null
        var navigated=false
        try {
            context.getSharedPreferences("interface-preferences",0).edit().putBoolean("configured",true).putString("style","classic").commit()
            val screen=instrumentation.startActivitySync(Intent(context,TvActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as TvActivity
            activity=screen
            report.put("shellMs",elapsed())
            var firstCards:Long?=null
            var fingerprint=""
            val deadline=began+if(phase=="warm"||phase=="offline")40_000 else 180_000
            while(SystemClock.elapsedRealtime()<deadline){
                var cards=0
                var complete=false
                var state=JSONObject()
                instrumentation.runOnMainSync {
                    val (pages,finished)=screen.homeCatalogForTest()
                    complete=finished.containsAll(catalogScreens)
                    for((category,page) in pages){
                        cards+=page.items.size
                        state.put(category.name,JSONObject().put("cards",page.items.size).put("disk",page.cached)
                            .put("done",page.completedSites).put("total",page.requestedSites)
                            .put("success",JSONObject(page.siteCounts.mapKeys{origins[it.key]?:it.key}))
                            .put("failures",JSONArray(page.failures.map{failure->JSONObject()
                                .put("site",origins[failure.siteId]?:failure.siteId).put("kind",failure.kind.name).put("http",failure.code)
                                .put("message",failure.message.take(180))})))
                    }
                }
                if(cards>0&&firstCards==null){firstCards=elapsed();report.put("firstCardsMs",firstCards)}
                if(state.toString()!=fingerprint){fingerprint=state.toString();samples.put(JSONObject().put("ms",elapsed()).put("pages",state))}
                if(!navigated&&(cards>0||elapsed()>5000)){
                    repeat(3){navigation.forEach{(target,id)->
                        instrumentation.runOnMainSync{assertTrue(screen.findViewById<View>(id).requestFocus())}
                        val start=elapsed()
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                        val nextFrame=CountDownLatch(1)
                        instrumentation.runOnMainSync {
                            assertEquals(target.name,screen.snapshotForUiTest().getString("screen"))
                            assertTrue(screen.currentFocus?.isShown==true)
                            screen.window.decorView.postOnAnimation{nextFrame.countDown()}
                        }
                        assertTrue(nextFrame.await(3,TimeUnit.SECONDS))
                        timings.put(elapsed()-start)
                    }}
                    navigated=true
                }
                if(complete&&navigated){report.put("completedMs",elapsed());break}
                delay(250)
            }
            assertTrue("At least one catalog arrived for $phase",firstCards!=null)
            if(phase=="offline")assertTrue("An offline startup must not call site adapters",calls.isEmpty())
            report.put("result","PASS").put("fullySettled",report.has("completedMs"))
        } catch(error:Throwable) {
            report.put("result","FAIL").put("failure",error.message)
            throw error
        } finally {
            val sorted=(0 until timings.length()).map(timings::getLong).sorted()
            if(sorted.isNotEmpty())report.put("dpadP95Ms",sorted[ceil(sorted.size*.95).toInt()-1])
            report.put("dpadMs",timings).put("samples",samples).put("calls",JSONArray(calls))
            File(repo,"live-catalog-$phase.json").writeText(report.toString(2))
            activity?.let{screen->instrumentation.runOnMainSync{screen.finish()}}
            PluginGateway.remote=remote
        }
    }
}
