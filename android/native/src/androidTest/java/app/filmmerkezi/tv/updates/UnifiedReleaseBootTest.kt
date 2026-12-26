package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Checks the host ABI used by external DEX after R8; no live network or playback. */
class UnifiedReleaseBootTest {
    @Test fun installedDexStillBootsAfterShrinking()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("unifiedReleaseBoot")=="yes")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName=="app.filmmerkezi.tv.qa")
        val manager=DistributionManager(context)
        val state=manager.store.snapshot()
        val modules=PackageSets.validate(state,state.getJSONObject("packages"),46,android.os.Build.VERSION.SDK_INT)
        assertEquals(20,modules.size)
        assertTrue(modules.values.all{it.unified})
        val worker=PluginWorkerClient(context,manager)
        try{
            for((identity,module)in modules){
                val result=worker.probe(identity,JSONObject().put("site",module.site))
                assertEquals(module.id,1,result.getInt("sdk"))
            }
            val sample=modules.entries.first()
            coroutineScope {
                launch(Dispatchers.IO){repeat(10){n->manager.store.commit{it.put("qaTransientNetworkProbe",n)}}}
                launch(Dispatchers.IO){repeat(10){worker.probe(sample.key,JSONObject().put("site",sample.value.site))}}
            }
            manager.store.commit{it.remove("qaTransientNetworkProbe")}
            // QA-only setup, so the user can open the prepared Classic catalog.
            check(context.getSharedPreferences("interface-preferences",0).edit()
                .putString("style","classic").putBoolean("configured",true).remove("setup-step").commit())
        }finally{worker.stop()}
    }
}
