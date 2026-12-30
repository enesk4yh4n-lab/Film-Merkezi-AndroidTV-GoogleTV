package app.filmmerkezi.tv.tv

import android.os.SystemClock
import android.graphics.Rect
import android.view.*
import android.widget.FrameLayout
import androidx.leanback.widget.*
import androidx.recyclerview.widget.RecyclerView
import app.filmmerkezi.tv.settings.AppSettings
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Real Leanback catalogue widgets and injected swipes; no provider/network traffic. */
class CatalogTouchScrollTest {
    private fun tiles(count:Int)=List(count){TvTile("scroll:$it","İçerik $it")}
    private fun visible(grid:RecyclerView):View?=(0 until grid.childCount).map{grid.getChildAt(it)}
        .filter{it.bottom>grid.paddingTop&&it.top<grid.height-grid.paddingBottom&&it.right>grid.paddingLeft&&it.left<grid.width-grid.paddingRight}
        .minByOrNull{grid.getChildAdapterPosition(it)}
    private fun position(grid:RecyclerView)=visible(grid)?.let{grid.getChildAdapterPosition(it)}?:-1
    private fun descendants(view:View):Sequence<View> = sequence{yield(view);if(view is ViewGroup)for(i in 0 until view.childCount)yieldAll(descendants(view.getChildAt(i)))}
    private fun swipe(f:Settings110Fixture,grid:RecyclerView,horizontal:Boolean=false) {
        val location=IntArray(2);var width=0;var height=0
        f.main{grid.getLocationOnScreen(location);width=grid.width;height=grid.height}
        val start=SystemClock.uptimeMillis()
        for(i in 0..15) {
            val fraction=i/15f
            val x=location[0]+width*(if(horizontal)0.85f-fraction*0.7f else 0.5f)
            val y=location[1]+height*(if(horizontal)0.5f else 0.85f-fraction*0.7f)
            val action=when(i){0->MotionEvent.ACTION_DOWN;15->MotionEvent.ACTION_UP;else->MotionEvent.ACTION_MOVE}
            val event=MotionEvent.obtain(start,start+i*25,action,x,y,0)
            event.source=InputDevice.SOURCE_TOUCHSCREEN
            try{f.ins.sendPointerSync(event)}finally{event.recycle()}
        }
        f.ins.waitForIdleSync()
        f.main{grid.stopScroll()}
    }
    private fun container(f:Settings110Fixture):Int {
        var id=0
        f.main{id=View.generateViewId();f.activity.setContentView(FrameLayout(f.activity).apply{this.id=id;setBackgroundColor(ClassicUi.background)})}
        return id
    }

    @Test fun gridKeepsVisibleCardsAcrossLayoutAndLateResults()=runBlocking {
        val f=Settings110Fixture()
        try {
            f.start(AppSettings())
            val id=container(f);lateinit var fragment:TvGridFragment;val values=tiles(120)
            f.main{fragment=TvGridFragment();f.activity.supportFragmentManager.beginTransaction().replace(id,fragment).commitNow();fragment.show(values)}
            lateinit var grid:VerticalGridView
            f.waitFor{descendants(f.activity.window.decorView).filterIsInstance<VerticalGridView>().firstOrNull()?.childCount?.let{it>0}==true}
            f.main{grid=descendants(f.activity.window.decorView).filterIsInstance<VerticalGridView>().first()}
            swipe(f,grid)
            var first=-1;var top=0
            f.main{first=position(grid);top=visible(grid)!!.top;assertTrue("Swipe did not leave the first row: $first",first>=6)}
            repeat(3) { revision ->
                f.main{fragment.show((values+TvTile("extra:$revision","Yeni içerik $revision")).map{it.copy(label=it.label+" $revision")});grid.requestLayout()}
                f.ins.waitForIdleSync();delay(150)
                f.main{assertEquals("Late reply reset the visible grid",first,position(grid));assertEquals("Late reply moved the scroll offset",top,visible(grid)!!.top)}
            }
            f.screenshot("catalog-grid-scroll.png")
        } finally {f.close()}
    }

    @Test fun homeShelvesKeepTheirViewportWhenANewShelfArrives()=runBlocking {
        val f=Settings110Fixture()
        try {
            f.start(AppSettings())
            val id=container(f);val fragment=TvRowsFragment()
            val sections=List(8){TvSection(it.toLong(),"Kategori $it",tiles(18).map{t->t.copy(key="$it:${t.key}")})}
            f.main{f.activity.supportFragmentManager.beginTransaction().replace(id,fragment).commitNow();fragment.show(sections)}
            f.waitFor{fragment.verticalGridView?.childCount?.let{it>0}==true}
            val grid=fragment.verticalGridView!!
            swipe(f,grid)
            var first=-1;var top=0
            f.main{first=position(grid);top=visible(grid)!!.top;assertTrue("Shelves did not scroll",first>0)}
            f.main{fragment.show(listOf(TvSection(99,"Sonradan gelen kategori",tiles(18)))+sections);grid.requestLayout()}
            f.ins.waitForIdleSync();delay(200)
            f.main{assertEquals("Inserting a shelf reset the viewport",first+1,position(grid));assertEquals(top,visible(grid)!!.top)}
            var selectedRow=-1L;var expectedRow=-1L;val hit=Rect()
            f.main{
                val row=(0 until grid.childCount).map{grid.getChildAt(it)}.first{it.top>=0&&it.bottom<=grid.height}
                expectedRow=(listOf(TvSection(99,"",emptyList()))+sections)[grid.getChildAdapterPosition(row)].id
                val shelf=descendants(row).filterIsInstance<HorizontalGridView>().first()
                visible(shelf)!!.getGlobalVisibleRect(hit)
                fragment.selection={id,_->selectedRow=id}
            }
            val time=SystemClock.uptimeMillis()
            for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                val event=MotionEvent.obtain(time,SystemClock.uptimeMillis(),action,hit.centerX().toFloat(),hit.centerY().toFloat(),0)
                event.source=InputDevice.SOURCE_TOUCHSCREEN
                try{f.ins.sendPointerSync(event)}finally{event.recycle()}
            }
            f.ins.waitForIdleSync()
            f.main{assertEquals("A touched poster must remember its actual shelf",expectedRow,selectedRow)}
            f.screenshot("catalog-shelves-scroll.png")
        } finally {f.close()}
    }

    @Test fun horizontalShelfDoesNotReturnToItsFirstPoster()=runBlocking {
        val f=Settings110Fixture()
        try {
            f.start(AppSettings())
            val id=container(f);val fragment=TvRowsFragment()
            f.main{f.activity.supportFragmentManager.beginTransaction().replace(id,fragment).commitNow();fragment.show(listOf(TvSection(1,"İçerikler",tiles(30))))}
            f.waitFor{descendants(f.activity.window.decorView).filterIsInstance<HorizontalGridView>().firstOrNull()?.childCount?.let{it>0}==true}
            lateinit var grid:HorizontalGridView
            f.main{grid=descendants(f.activity.window.decorView).filterIsInstance<HorizontalGridView>().first()}
            swipe(f,grid,true)
            var first=-1;var left=0
            f.main{first=position(grid);left=visible(grid)!!.left;assertTrue("Shelf did not scroll",first>0)}
            f.main{fragment.show(listOf(TvSection(1,"İçerikler",tiles(31))));grid.requestLayout()}
            f.ins.waitForIdleSync();delay(200)
            f.main{assertEquals("Shelf returned to the first poster",first,position(grid));assertEquals(left,visible(grid)!!.left)}
        } finally {f.close()}
    }

    @Test fun episodeListKeepsItsPositionWhenRowsAreUpdated()=runBlocking {
        val f=Settings110Fixture()
        try {
            f.start(AppSettings())
            val id=container(f);lateinit var fragment:ClassicEpisodeGridFragment
            f.main{fragment=ClassicEpisodeGridFragment();f.activity.supportFragmentManager.beginTransaction().replace(id,fragment).commitNow();fragment.show(tiles(80))}
            f.waitFor{descendants(f.activity.window.decorView).filterIsInstance<VerticalGridView>().firstOrNull()?.childCount?.let{it>0}==true}
            lateinit var grid:VerticalGridView
            f.main{grid=descendants(f.activity.window.decorView).filterIsInstance<VerticalGridView>().first()}
            swipe(f,grid)
            var first=-1;var top=0
            f.main{first=position(grid);top=visible(grid)!!.top;assertTrue(first>0)}
            f.main{fragment.show(tiles(81).map{it.copy(label=it.label+" güncel")});grid.requestLayout()}
            f.ins.waitForIdleSync();delay(200)
            f.main{assertEquals(first,position(grid));assertEquals(top,visible(grid)!!.top)}
        } finally {f.close()}
    }

    @Test fun rapidShelfRepliesKeepTheLatestDataAndOneViewportAnchor()=runBlocking {
        val f=Settings110Fixture()
        try {
            f.start(AppSettings())
            val id=container(f);val fragment=TvRowsFragment()
            val sections=List(8){TvSection(it.toLong(),"Kategori $it",tiles(18))}
            f.main{f.activity.supportFragmentManager.beginTransaction().replace(id,fragment).commitNow();fragment.show(sections)}
            f.waitFor{fragment.verticalGridView?.childCount?.let{it>0}==true}
            val grid=fragment.verticalGridView!!
            swipe(f,grid)
            var first=-1;var top=0
            f.main{first=position(grid);top=visible(grid)!!.top;assertTrue(first>0)
                val added=List(3){TvSection(90L+it,"Yeni raf $it",tiles(18))}
                repeat(3){revision->fragment.show(added.take(revision+1)+sections)}
            }
            f.ins.waitForIdleSync();delay(200)
            f.main{assertEquals(first+3,position(grid));assertEquals(top,visible(grid)!!.top);assertEquals(11,grid.adapter!!.itemCount)}
        } finally {f.close()}
    }

    @Test fun shelfReplyDuringFingerDragIsAppliedAfterTheGesture()=runBlocking {
        val f=Settings110Fixture()
        try {
            f.start(AppSettings())
            val id=container(f);val fragment=TvRowsFragment()
            val sections=List(8){TvSection(it.toLong(),"Kategori $it",tiles(18))}
            f.main{f.activity.supportFragmentManager.beginTransaction().replace(id,fragment).commitNow();fragment.show(sections)}
            f.waitFor{fragment.verticalGridView?.childCount?.let{it>0}==true}
            val grid=fragment.verticalGridView!!;val location=IntArray(2)
            f.main{grid.getLocationOnScreen(location)}
            val start=SystemClock.uptimeMillis()
            for(i in 0..12) {
                val action=when(i){0->MotionEvent.ACTION_DOWN;12->MotionEvent.ACTION_UP;else->MotionEvent.ACTION_MOVE}
                val event=MotionEvent.obtain(start,start+i*30,action,location[0]+grid.width*0.5f,location[1]+grid.height*(0.85f-i*0.055f),0)
                event.source=InputDevice.SOURCE_TOUCHSCREEN
                try{f.ins.sendPointerSync(event)}finally{event.recycle()}
                if(i==8)f.main{
                    assertEquals(RecyclerView.SCROLL_STATE_DRAGGING,grid.scrollState)
                    fragment.show(listOf(TvSection(99,"Yeni raf",tiles(18)))+sections)
                    assertEquals("Do not rebuild shelves under the finger",8,grid.adapter!!.itemCount)
                }
            }
            f.ins.waitForIdleSync();f.main{grid.stopScroll()}
            f.waitFor{grid.adapter!!.itemCount==9}
            f.main{assertTrue("Gesture returned to the first shelf",position(grid)>0)}
        } finally {f.close()}
    }
}
