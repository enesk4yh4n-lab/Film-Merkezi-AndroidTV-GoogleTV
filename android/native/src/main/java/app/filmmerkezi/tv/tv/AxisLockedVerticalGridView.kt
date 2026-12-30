package app.filmmerkezi.tv.tv

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.leanback.widget.FocusHighlight
import androidx.leanback.widget.VerticalGridPresenter
import androidx.leanback.widget.VerticalGridView
import app.filmmerkezi.tv.R
import kotlin.math.abs

/** Catalogue columns stay fixed, including during diagonal flings. */
class AxisLockedVerticalGridView @JvmOverloads constructor(context:Context,attrs:AttributeSet?=null):VerticalGridView(context,attrs) {
    private var downX=0f
    private var downY=0f
    private var cancelled=false
    private var vertical=false
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    override fun scrollBy(x:Int,y:Int) { super.scrollBy(0,y) }
    override fun smoothScrollBy(dx:Int,dy:Int) { super.smoothScrollBy(0,dy) }
    override fun fling(velocityX:Int,velocityY:Int)=super.fling(0,velocityY)
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        if(event.actionMasked==MotionEvent.ACTION_DOWN){downX=event.x;downY=event.y;cancelled=false;vertical=false}
        if(cancelled)return true
        val copy=MotionEvent.obtainNoHistory(event)
        try {
            if(abs(event.y-downY)>slop)vertical=true
            if(event.actionMasked==MotionEvent.ACTION_POINTER_DOWN||!vertical&&abs(event.x-downX)>slop){
                copy.action=MotionEvent.ACTION_CANCEL;cancelled=true
            }
            copy.setLocation(downX,event.y)

            return super.dispatchTouchEvent(copy)||cancelled
        } finally {copy.recycle()}
    }
}

internal class AxisLockedGridPresenter:VerticalGridPresenter(FocusHighlight.ZOOM_FACTOR_NONE,false) {
    override fun createGridViewHolder(parent:ViewGroup):ViewHolder {
        val grid=LayoutInflater.from(parent.context).inflate(R.layout.catalog_vertical_grid,parent,false) as VerticalGridView
        return ViewHolder(grid)
    }
}
