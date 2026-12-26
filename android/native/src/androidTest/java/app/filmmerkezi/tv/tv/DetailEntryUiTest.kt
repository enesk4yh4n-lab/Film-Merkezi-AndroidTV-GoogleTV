package app.filmmerkezi.tv.tv

import android.view.View
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.settings.AppSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class DetailEntryUiTest {
    private fun capture(f:Settings110Fixture,name:String){
        val frames=java.util.concurrent.CountDownLatch(1)
        f.main{f.activity.window.decorView.postOnAnimation{
            f.activity.window.decorView.postOnAnimation{frames.countDown()}
        }}
        assertTrue(frames.await(2,java.util.concurrent.TimeUnit.SECONDS))
        android.os.SystemClock.sleep(60)
        f.ins.uiAutomation.takeScreenshot()?.let{bitmap->
            java.io.File(f.context.getExternalFilesDir(null),name).outputStream().use{
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
            };bitmap.recycle()
        }
    }
    private class Data(val saved:Long=0):TvData {
        val card=Card(ContentRef("filmcibaba","https://filmizle.ink/detail-ui-fixture/",ContentKind.MOVIE),"Detay ekranı deneyi",workId="work:detail-ui-fixture")
        val gate=CompletableDeferred<Unit>()
        val resolves=AtomicInteger();var fail=false
        override fun browse(kind:ContentKind,cursors:Map<String,PageCursor>)=flowOf(UnifiedPage(listOf(UnifiedItem(card.workId,card,listOf(card))),emptyMap(),emptyList()))
        override fun search(query:String,cursors:Map<String,PageCursor>)=browse(ContentKind.MOVIE,cursors)
        override suspend fun detail(card:Card):Detail {gate.await();if(fail)throw DataFailure(FailureKind.HTTP,"503","http",503)
            return Detail(card,options=listOf(SourceOption("fixture",card.ref,"Yerel kaynak",card.ref.pageUrl)))}
        override suspend fun episodes(card:Card)=emptyList<Episode>()
        override suspend fun resolve(option:SourceOption):ResolvedSource {resolves.incrementAndGet();awaitCancellation()}
        override suspend fun records()=if(saved==0L)emptyList()else listOf(LibraryRecord(card.workId,card,false,saved,600000,1))
        override suspend fun update(card:Card,listed:Boolean?,position:Long?,duration:Long?){}
        override suspend fun remember(query:String){}
        override suspend fun searches()=emptyList<String>()
    }
    private suspend fun open(f:Settings110Fixture,d:Data){
        f.start(AppSettings(entry="ASK"),d)
        f.main{f.activity.findViewById<View>(R.id.tv_nav_movies).performClick()}
        f.waitFor{f.tag(d.card.workId)!=null}
        f.main{f.tag(d.card.workId).performClick()}
    }
    @Test fun loadingAndFailureArePagePanelsAndRetryLoadsDetails()=runBlocking {
        val sites=Sites.all;val f=Settings110Fixture();val d=Data()
        try{
            Sites.installed(Sites.defaults.filter{it.id=="filmcibaba"});open(f,d)
            f.waitFor{f.tag("detail:loading")?.isShown==true}
            f.main{assertNull(f.activity.supportFragmentManager.findFragmentById(R.id.tv_content))}
            capture(f,"detail-loading-classic.png")
            d.fail=true;d.gate.complete(Unit)
            f.waitFor{f.tag("detail:retry")?.isShown==true}
            f.waitFor{f.tag("detail:retry")?.hasFocus()==true}
            capture(f,"detail-retry-classic.png")
            d.fail=false;f.main{f.tag("detail:retry").performClick()}
            f.waitFor{f.activity.findViewById<View>(R.id.tv_play_action)?.isShown==true}
            f.main{assertNull(f.tag("detail:status"))}
        }finally{f.close();Sites.installed(sites)}
    }
    @Test fun missingShortAndCompletedPositionsStartWithoutQuestion()=runBlocking {
        val sites=Sites.all
        try{
            Sites.installed(Sites.defaults.filter{it.id=="filmcibaba"})
            for(saved in listOf(0L,9000L,580000L)){
                val f=Settings110Fixture();val d=Data(saved).apply{gate.complete(Unit)}
                try{
                    open(f,d);f.waitFor{f.activity.findViewById<View>(R.id.tv_play_action)?.isShown==true}
                    f.main{f.activity.findViewById<View>(R.id.tv_play_action).performClick()}
                    f.waitFor{d.resolves.get()>0}
                    f.main{assertTrue(f.activity.classicOverlayForTest()?.navigationRootForTest()?.findViewWithTag<View>("continue")?.isShown!=true)}
                }finally{f.close()}
            }
        }finally{Sites.installed(sites)}
    }
    @Test fun realResumePositionStillAsksBeforeResolving()=runBlocking {
        val sites=Sites.all;val f=Settings110Fixture();val d=Data(25000).apply{gate.complete(Unit)}
        try{
            Sites.installed(Sites.defaults.filter{it.id=="filmcibaba"});open(f,d)
            f.waitFor{f.activity.findViewById<View>(R.id.tv_play_action)?.isShown==true}
            f.main{f.activity.findViewById<View>(R.id.tv_play_action).performClick()}
            f.waitFor{f.activity.classicOverlayForTest()?.navigationRootForTest()?.findViewWithTag<View>("continue")?.isShown==true}
            assertEquals(0,d.resolves.get())
            f.main{assertEquals("continue",f.activity.classicOverlayForTest()?.focusedKey())}
        }finally{f.close();Sites.installed(sites)}
    }
}
