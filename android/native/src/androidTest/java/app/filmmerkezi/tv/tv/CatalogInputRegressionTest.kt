package app.filmmerkezi.tv.tv

import android.os.SystemClock
import android.view.*
import android.widget.FrameLayout
import app.filmmerkezi.tv.core.*
import androidx.leanback.widget.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CatalogInputRegressionTest {
    @Test fun horizontalSwipeCannotPanOrClickTheVerticalCatalogue()=runBlocking {
        val f=Settings110Fixture()
        try {
            f.start();f.waitFor{f.activity.hasWindowFocus()}
            val id=container(f);lateinit var grid:VerticalGridView
            var clicks=0
            f.main {
                val fragment=TvGridFragment().apply{click={clicks++}}
                f.activity.supportFragmentManager.beginTransaction().replace(id,fragment).commitNow()
                fragment.show(tiles(120))
            }
            f.waitFor{descendants(f.activity.window.decorView).filterIsInstance<VerticalGridView>().firstOrNull()?.childCount?.let{it>6}==true}
            val before=mutableMapOf<Int,Pair<Int,Int>>()
            val location=IntArray(2)
            f.main {
                grid=descendants(f.activity.window.decorView).filterIsInstance<VerticalGridView>().first()
                grid.getLocationOnScreen(location)
                for(i in 0 until grid.childCount){val cell=grid.getChildAt(i);before[grid.getChildAdapterPosition(cell)]=cell.left to cell.top}
            }
            val time=SystemClock.uptimeMillis()
            for(i in 0..15){
                val action=when(i){0->MotionEvent.ACTION_DOWN;15->MotionEvent.ACTION_UP;else->MotionEvent.ACTION_MOVE}
                val event=MotionEvent.obtain(time,time+i*25,action,location[0]+grid.width*(0.8f-i/15f*0.6f),location[1]+grid.height*0.5f,0)
                event.source=InputDevice.SOURCE_TOUCHSCREEN
                try{f.ins.sendPointerSync(event)}finally{event.recycle()}
            }
            f.ins.waitForIdleSync();delay(150)
            f.main {
                assertEquals("A horizontal swipe must not open a poster",0,clicks)
                for(i in 0 until grid.childCount){val cell=grid.getChildAt(i);assertEquals(before[grid.getChildAdapterPosition(cell)],cell.left to cell.top)}
            }
        } finally {f.close()}
    }
    private fun tiles(count:Int)=List(count){index->
        val card=Card(ContentRef("fixture","https://fixture.example.test/item/$index",ContentKind.MOVIE),"Afis $index",workId="axis:$index")
        TvTile("axis:$index",card.title,UnifiedItem(card.workId,card,listOf(card)))
    }
    private fun descendants(v:View):Sequence<View> = sequence{yield(v);if(v is ViewGroup)for(i in 0 until v.childCount)yieldAll(descendants(v.getChildAt(i)))}
    private fun container(f:Settings110Fixture):Int {
        var id=0
        f.main{f.activity.cancelWork();id=View.generateViewId();f.activity.setContentView(FrameLayout(f.activity).apply{this.id=id;setBackgroundColor(ClassicUi.background)})}
        return id
    }
    @Test fun remoteCanTraverseTheWholeShelfAndReverseWithoutLeavingTheRow()=runBlocking {
        val f=Settings110Fixture()
        try {
            f.start();f.waitFor{f.activity.hasWindowFocus()};val id=container(f);lateinit var rows:TvRowsFragment
            f.main{rows=TvRowsFragment();f.activity.rows=rows;f.activity.supportFragmentManager.beginTransaction().replace(id,rows).commitNow();rows.show(listOf(TvSection(1,"Raf",tiles(32))));rows.focusContent()}
            f.waitFor{f.activity.currentFocus?.tag=="axis:0"}
            suspend fun expect(index:Int) {
                f.waitFor(3000){f.activity.currentFocus?.tag=="axis:$index"&&descendants(f.activity.window.decorView).filterIsInstance<HorizontalGridView>().first().scrollState==androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE}
                f.main {
                    val focus=f.activity.currentFocus!!
                    val grid=descendants(f.activity.window.decorView).filterIsInstance<HorizontalGridView>().first()
                    val cell=grid.findContainingViewHolder(focus)!!.itemView
                    assertTrue("Focused poster is clipped at $index: ${cell.left}..${cell.right}/${grid.width}",cell.left>=grid.paddingLeft&&cell.right<=grid.width-grid.paddingRight)
                }
            }
            for(index in 1..31){f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);expect(index);delay(110)}
            f.screenshot("axis-shelf-last.png")
            for(index in 30 downTo 0){f.ins.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);expect(index);delay(110)}
        } finally {f.close()}
    }
    @Test fun diagonalTouchScrollCannotMoveThePosterColumnsSideways()=runBlocking {
        val f=Settings110Fixture()
        try {
            f.start();f.waitFor{f.activity.hasWindowFocus()};val id=container(f);lateinit var fragment:TvGridFragment;lateinit var grid:VerticalGridView
            f.main{fragment=TvGridFragment();f.activity.supportFragmentManager.beginTransaction().replace(id,fragment).commitNow();fragment.show(tiles(120))}
            f.waitFor{descendants(f.activity.window.decorView).filterIsInstance<VerticalGridView>().firstOrNull()?.childCount?.let{it>6}==true}
            var left=0;var stride=0
            f.main{grid=descendants(f.activity.window.decorView).filterIsInstance<VerticalGridView>().first();assertTrue("Expected axis-locked grid, got ${grid.javaClass.name}",grid is AxisLockedVerticalGridView);left=grid.findViewHolderForAdapterPosition(0)!!.itemView.left;stride=grid.findViewHolderForAdapterPosition(1)!!.itemView.left-left}
            val location=IntArray(2);f.main{grid.getLocationOnScreen(location)}
            val time=SystemClock.uptimeMillis()
            for(i in 0..18) {
                val action=when(i){0->MotionEvent.ACTION_DOWN;18->MotionEvent.ACTION_UP;else->MotionEvent.ACTION_MOVE}
                val event=MotionEvent.obtain(time,time+i*25,action,location[0]+grid.width*(0.82f-i/18f*0.64f),location[1]+grid.height*(0.85f-i/18f*0.7f),0)
                event.source=InputDevice.SOURCE_TOUCHSCREEN
                try{f.ins.sendPointerSync(event)}finally{event.recycle()}
            }
            f.ins.waitForIdleSync();f.main{grid.stopScroll()};delay(200)
            f.main {
                var movedDown=false
                for(i in 0 until grid.childCount) {
                    val cell=grid.getChildAt(i);val position=grid.getChildAdapterPosition(cell)
                    if(cell.bottom>0&&cell.top<grid.height&&position>=6)movedDown=true
                    assertEquals("Poster columns drifted horizontally at $position",left+position%6*stride,cell.left)
                }
                assertTrue("Diagonal gesture must still scroll vertically",movedDown)
            }
        } finally {f.close()}
    }
}
