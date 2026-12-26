package app.filmmerkezi.tv.tv

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogNavigationCacheTest {
    @Test fun shortLastRowReturnsFocusToItsOriginalColumn()=runBlocking {
        val fixture=Settings110Fixture()
        val installed=Sites.all
        val base=RemoteAuditData().apply{includeRecords=false}
        Sites.installed(Sites.defaults.filter{it.id=="filmcibaba"})
        val cards=(1..8).map { index ->
            base.item(Card(ContentRef("filmcibaba","https://filmizle.ink/dpad-$index/",ContentKind.MOVIE),
                "Film $index",workId="dpad:$index"))
        }
        val data=object:TvData by base {
            override fun browseSite(siteId:String,kind:ContentKind,cursors:Map<String,PageCursor>)=
                flowOf(UnifiedPage(if(kind==ContentKind.MOVIE)cards else emptyList(),emptyMap(),emptyList()))
        }
        fun key(code:Int)=fixture.ins.sendKeyDownUpSync(code)
        suspend fun expect(index:Int)=fixture.waitFor(5000){fixture.tag("dpad:$index")?.hasFocus()==true}
        try{
            fixture.start(customData=data)
            fixture.waitFor{fixture.tag("dpad:1")!=null}
            fixture.main{
                fixture.activity.findViewById<View>(R.id.tv_nav_movies).apply{performClick();requestFocus()}
            }
            fixture.waitFor{fixture.tag("dpad:1")!=null}
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            fixture.waitFor{fixture.tag("catalog-filter:local")?.hasFocus()==true}
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            expect(1)
            repeat(4){key(KeyEvent.KEYCODE_DPAD_RIGHT)}
            expect(5)
            repeat(3){
                key(KeyEvent.KEYCODE_DPAD_DOWN)
                expect(8)
                key(KeyEvent.KEYCODE_DPAD_RIGHT)
                expect(8)
                key(KeyEvent.KEYCODE_DPAD_UP)
                expect(5)
            }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            expect(8)
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            expect(7)
            key(KeyEvent.KEYCODE_DPAD_UP)
            expect(1)
        }finally{fixture.close();Sites.installed(installed)}
    }

    @Test fun returningToCatalogReusesRunningAndCompletedPages()=runBlocking{
        val fixture=Settings110Fixture()
        val base=RemoteAuditData().apply{includeRecords=false}
        val initialAnimation=CompletableDeferred<Unit>()
        val installed=Sites.all
        Sites.installed(Sites.defaults.filter{it.id in setOf("filmcibaba","diziboxum")})
        var homeMovies=0;var homeSeries=0;var movieLoads=0;var animationLoads=0;var dramaLoads=0
        var detailLoads=0
        val animation=base.movies[0];val drama=base.series
        val data=object:TvData by base{
            override fun browseSite(siteId:String,kind:ContentKind,cursors:Map<String,PageCursor>):Flow<UnifiedPage> {
                if(kind==ContentKind.MOVIE)homeMovies++ else homeSeries++
                return base.browse(kind,cursors)
            }
            override fun filteredBrowse(siteId:String,query:CatalogQuery,cursors:Map<String,PageCursor>):Flow<UnifiedPage>{
                movieLoads++;return base.browse(query.kind,cursors)
            }
            override fun section(siteId:String,section:CatalogSection,cursors:Map<String,PageCursor>)=flow{
                val card=if(section==CatalogSection.ANIMATION){animationLoads++;initialAnimation.await();animation}else{dramaLoads++;drama}
                emit(UnifiedPage(listOf(base.item(card)),emptyMap(),emptyList(),completedSites=1,requestedSites=1))
            }
            override suspend fun detail(card:Card):Detail {detailLoads++;return base.detail(card)}
        }
        suspend fun click(id:Int) {
            fixture.waitFor { fixture.activity.findViewById<View>(id) != null }
            fixture.main { fixture.activity.findViewById<View>(id).performClick() }
        }
        try{
            fixture.start(customData=data)
            fixture.waitFor{homeMovies==1&&homeSeries==1&&fixture.tag(animation.workId)!=null}
            click(R.id.tv_nav_animation);fixture.waitFor{animationLoads==1}
            click(R.id.tv_nav_movies);fixture.waitFor{fixture.tag(animation.workId)!=null}
            click(R.id.tv_nav_animation)
            initialAnimation.complete(Unit)
            fixture.waitFor{fixture.tag(animation.workId)?.isShown==true}
            fixture.waitFor{fixture.tag(animation.workId)!=null}
            click(R.id.tv_nav_home);fixture.waitFor{fixture.tag(animation.workId)!=null}
            click(R.id.tv_nav_movies);fixture.waitFor{fixture.tag(animation.workId)!=null}
            click(R.id.tv_nav_series)
            fixture.waitFor{fixture.activity.snapshotForUiTest().optString("screen")=="SERIES"}
            fixture.main{assertEquals(listOf(1,1,0,1,1),listOf(homeMovies,homeSeries,movieLoads,animationLoads,dramaLoads))}
        }finally{
            initialAnimation.complete(Unit);fixture.close();Sites.installed(installed)
        }
    }

    @Test fun pendingHomeReadFeedsMovieGridWithoutMovingFocusAndMoreUsesLocalCards()=runBlocking{
        val fixture=Settings110Fixture()
        val installed=Sites.all
        Sites.installed(Sites.defaults.filter{it.id=="filmcibaba"})
        val base=RemoteAuditData().apply{includeRecords=false}
        val late=CompletableDeferred<Unit>()
        val cursor=PageCursor("filmcibaba","https://filmizle.ink/page/2/")
        val cards=(1..60).map{i->
            val card=Card(ContentRef("filmcibaba","https://filmizle.ink/performance-$i/",ContentKind.MOVIE),"Film $i",workId="performance:$i")
            base.item(card)
        }
        var first=0;var next=0
        val data=object:TvData by base{
            override fun browseSite(siteId:String,kind:ContentKind,cursors:Map<String,PageCursor>)=flow {
                if(kind!=ContentKind.MOVIE){emit(UnifiedPage(emptyList(),emptyMap(),emptyList()));return@flow}
                if(cursors.isEmpty()){
                    first++
                    emit(UnifiedPage(cards.take(7),emptyMap(),emptyList(),completedSites=1,requestedSites=2))
                    late.await()
                    emit(UnifiedPage(cards.take(54),mapOf(cursor.siteId to cursor),emptyList(),completedSites=2,requestedSites=2))
                }else{
                    next++
                    emit(UnifiedPage(cards.drop(54),emptyMap(),emptyList(),mapOf(cursor.siteId to 6),1,1))
                }
            }
        }
        fun count():Int {
            val grid=fixture.activity.supportFragmentManager.findFragmentById(R.id.tv_content) as TvGridFragment
            return checkNotNull(grid.adapter).size()
        }
        try{
            fixture.start(customData=data)
            fixture.waitFor{fixture.tag("performance:1")!=null}
            lateinit var header:View
            val arguments=androidx.test.platform.app.InstrumentationRegistry.getArguments()
            val softwareLayer=arguments.getString("catalogSoftwareLayer")=="true"
            val nativeHeapProfile=arguments.getString("catalogNativeHeap")=="true"
            fun dumpNativeHeap(stage:String){
                if(!nativeHeapProfile)return
                val pid=android.os.Process.myPid()
                val path="/data/local/tmp/fm-catalog-$pid-$stage.txt"
                val command=fixture.ins.uiAutomation.executeShellCommand("am dumpheap -n $pid $path")
                val result=android.os.ParcelFileDescriptor.AutoCloseInputStream(command)
                    .bufferedReader().use{it.readText()}
                android.util.Log.i("CatalogSpeed","Native heap ${stage}: $path $result")
            }
            fixture.main{
                if(softwareLayer)fixture.activity.findViewById<View>(android.R.id.content)
                    .setLayerType(View.LAYER_TYPE_SOFTWARE,null)
                header=fixture.activity.findViewById(R.id.tv_query)
                assertNull(fixture.tag("home-row:2:previous"))
            }
            var pssBefore=0L
            val memoryBefore=android.os.Debug.MemoryInfo()
            val memoryAfter=android.os.Debug.MemoryInfo()
            var nativeAllocatedBefore=0L
            var nativeHeapBefore=0L
            val samples=List(110){index->
                if(index==10){
                    System.gc();kotlinx.coroutines.delay(250)
                    pssBefore=android.os.Debug.getPss()
                    android.os.Debug.getMemoryInfo(memoryBefore)
                    nativeAllocatedBefore=android.os.Debug.getNativeHeapAllocatedSize()
                    nativeHeapBefore=android.os.Debug.getNativeHeapSize()
                    dumpNativeHeap("before")
                }
                val tab=if(index%2==0)R.id.tv_nav_movies else R.id.tv_nav_home
                fixture.main{fixture.activity.findViewById<View>(tab).requestFocus()}
                val started=SystemClock.elapsedRealtime()
                fixture.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                fixture.ins.waitForIdleSync()
                val drawn=CountDownLatch(1)
                fixture.main{
                    assertSame(header,fixture.activity.findViewById(R.id.tv_query))
                    assertEquals(if(index%2==0)"MOVIES"else"HOME",fixture.activity.snapshotForUiTest().getString("screen"))
                    assertEquals(tab,fixture.activity.currentFocus?.id)
                    header.postOnAnimation{drawn.countDown()}
                }
                assertTrue(drawn.await(2,TimeUnit.SECONDS))
                SystemClock.elapsedRealtime()-started
            }
            val sorted=samples.drop(10).sorted()
            System.gc();kotlinx.coroutines.delay(300)
            val pssAfter=android.os.Debug.getPss()
            android.os.Debug.getMemoryInfo(memoryAfter)
            val nativeAllocatedAfter=android.os.Debug.getNativeHeapAllocatedSize()
            val nativeHeapAfter=android.os.Debug.getNativeHeapSize()
            kotlinx.coroutines.delay(2000)
            val memorySettled=android.os.Debug.MemoryInfo().also(android.os.Debug::getMemoryInfo)
            val nativeAllocatedSettled=android.os.Debug.getNativeHeapAllocatedSize()
            dumpNativeHeap("after")
            java.io.File(fixture.context.getExternalFilesDir(null),"catalog-navigation.json").writeText(org.json.JSONObject()
                .put("samples",org.json.JSONArray(samples.drop(10))).put("p50Ms",sorted[49]).put("p95Ms",sorted[94])
                .put("beforeMemory",org.json.JSONObject(memoryBefore.memoryStats))
                .put("afterMemory",org.json.JSONObject(memoryAfter.memoryStats))
                .put("nativeAllocatedBeforeBytes",nativeAllocatedBefore)
                .put("nativeAllocatedAfterBytes",nativeAllocatedAfter)
                .put("nativeHeapBeforeBytes",nativeHeapBefore)
                .put("nativeHeapAfterBytes",nativeHeapAfter)
                .put("settledMemory",org.json.JSONObject(memorySettled.memoryStats))
                .put("nativeAllocatedSettledBytes",nativeAllocatedSettled)
                .put("softwareLayer",softwareLayer)
                .put("nativeHeapProfile",nativeHeapProfile)
                .put("mainPssBeforeKiB",pssBefore).put("mainPssAfterKiB",pssAfter).put("roundTrips",50).toString(2))
            android.util.Log.i("CatalogSpeed","Warm DPAD navigation during pending catalog: p50=${sorted[49]}ms p95=${sorted[94]}ms n=${sorted.size}")
            assertTrue("DPAD p95 ${sorted[94]}ms",sorted[94]<=150)
            fixture.main{fixture.activity.findViewById<View>(R.id.tv_nav_movies).performClick()}
            fixture.waitFor{count()==7}
            fixture.main{assertTrue(fixture.activity.findViewById<View>(R.id.tv_nav_movies).hasFocus())}
            late.complete(Unit)
            fixture.waitFor{count()==20&&fixture.tag("feed:action")?.isShown==true}
            fixture.main{assertEquals(1,first);assertTrue(fixture.activity.findViewById<View>(R.id.tv_nav_movies).hasFocus())}
            for(expected in listOf(40,54,60)){
                fixture.main{fixture.tag("feed:action").performClick()}
                fixture.waitFor{count()==expected}
                fixture.main{assertEquals(if(expected==60)1 else 0,next)}
            }
            fixture.screenshot("catalog-18-batch.png")
            assertTrue("PSS growth ${pssAfter-pssBefore} KiB",pssAfter-pssBefore<=10*1024)
        }finally{late.complete(Unit);fixture.close();Sites.installed(installed)}
    }

    @Test fun categoryExplainsUnsupportedFailedAndEmptyResults()=runBlocking{
        val fixture=Settings110Fixture()
        val installed=Sites.all
        val base=RemoteAuditData().apply{includeRecords=false}
        Sites.installed(Sites.defaults.filter{it.id in setOf("filmcibaba","diziboxum")})
        var result=UnifiedPage(emptyList(),emptyMap(),emptyList())
        val data=object:TvData by base{
            override fun section(siteId:String,section:CatalogSection,cursors:Map<String,PageCursor>)=flowOf(result)
        }
        fun contains(view:View,expected:String):Boolean = view is TextView&&view.text.toString()==expected||
            view is ViewGroup&&(0 until view.childCount).any{contains(view.getChildAt(it),expected)}
        suspend fun expect(message:Int)=fixture.waitFor{contains(fixture.activity.window.decorView,fixture.activity.getString(message))}
        fun refresh(){fixture.main{fixture.tag("catalog:responses").performClick();fixture.activity.classicOverlayForTest()!!.select("refresh")}}
        try{
            fixture.start(customData=data)
            fixture.main{fixture.activity.findViewById<View>(R.id.tv_nav_animation).performClick()}
            expect(R.string.catalog_section_unavailable)
            fixture.main{result=UnifiedPage(emptyList(),emptyMap(),listOf(SiteFailure("filmcibaba",FailureKind.ACCESS,"HTTP 403",403)),completedSites=1,requestedSites=1)}
            refresh();expect(R.string.catalog_section_failed)
            fixture.main{result=UnifiedPage(emptyList(),emptyMap(),emptyList(),mapOf("filmcibaba" to 0),1,1)}
            refresh();expect(R.string.catalog_section_empty)
        }finally{fixture.close();Sites.installed(installed)}
    }
}
