package app.filmmerkezi.tv.tv

import android.os.Debug
import android.view.View
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.Sites
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File
import java.lang.ref.WeakReference

/** Separates retained views from allocator/code growth; no acceptance threshold is relaxed. */
class NavigationMemoryProbe {
    @Test fun repeatedNavigationSamplesManagedNativeAndPssMemory()=runBlocking {
        val f=Settings110Fixture();val original=Sites.all;val rows=JSONArray()
        val bodies=mutableListOf<WeakReference<View>>()
        val body=TvActivity::class.java.getDeclaredField("body").apply{isAccessible=true}
        try{
            Sites.installed(Sites.defaults.filter{it.id=="filmcibaba"})
            f.start(customData=RemoteAuditData().apply{includeRecords=false})
            f.waitFor{f.tag("work:remote-movie-1")!=null}
            for(i in 0..310){
                if(i in setOf(0,10,110,210,310)){
                    System.gc();System.runFinalization();delay(350)
                    val info=Debug.MemoryInfo();Debug.getMemoryInfo(info)
                    val runtime=Runtime.getRuntime()
                    rows.put(JSONObject().put("moves",i).put("pssKiB",info.totalPss)
                        .put("javaUsedBytes",runtime.totalMemory()-runtime.freeMemory())
                        .put("nativeAllocatedBytes",Debug.getNativeHeapAllocatedSize())
                        .put("memoryStats",JSONObject(info.memoryStats))
                        .put("oldBodyCount",bodies.size).put("retainedOldBodies",bodies.count{it.get()!=null}))
                }
                if(i==310)break
                f.main{
                    val current=body.get(f.activity)as View
                    bodies.add(WeakReference(current))
                    f.activity.findViewById<View>(if(i%2==0)R.id.tv_nav_movies else R.id.tv_nav_home).performClick()
                }
                f.ins.waitForIdleSync()
            }
            val label=androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("memoryLabel","before")
            require(label in setOf("before","after"))
            File(f.context.getExternalFilesDir(null),"navigation-memory-$label.json").writeText(rows.toString(2))
        }finally{f.close();Sites.installed(original)}
    }
}
