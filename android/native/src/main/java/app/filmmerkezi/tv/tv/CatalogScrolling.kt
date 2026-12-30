package app.filmmerkezi.tv.tv

import android.annotation.SuppressLint
import android.view.ViewTreeObserver
import androidx.leanback.widget.BaseGridView

private class CatalogFocusRequest { var generation=0; var pending:Int?=null }
private val catalogFocusRequests=java.util.WeakHashMap<BaseGridView,CatalogFocusRequest>()
private fun BaseGridView.focusRequest()=catalogFocusRequests.getOrPut(this){CatalogFocusRequest()}

/** Finger scrolling must not realign an old selection; DPAD must materialise its target. */
@SuppressLint("RestrictedApi")
internal fun BaseGridView.keepManualScroll() {
    setFocusScrollStrategy(BaseGridView.FOCUS_SCROLL_ITEM)
}

@SuppressLint("RestrictedApi")
internal fun BaseGridView.alignRemoteScroll() {
    setFocusScrollStrategy(BaseGridView.FOCUS_SCROLL_ALIGNED)
}

internal fun BaseGridView.configureCatalogScroll() {
    alignRemoteScroll()
    setOnTouchInterceptListener { event ->
        if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN){
            focusRequest().apply{generation++;pending=null}
            keepManualScroll()
        }
        false
    }
}

internal fun BaseGridView.focusedCatalogPosition():Int = focusRequest().pending ?: findFocus()?.let {
    findContainingViewHolder(it)?.bindingAdapterPosition?.takeIf{position->position>=0}
} ?: selectedPosition.coerceAtLeast(0)

internal fun BaseGridView.focusCatalogPosition(position:Int) {
    alignRemoteScroll()
    val request=focusRequest()
    val generation=++request.generation
    request.pending=position
    setSelectedPosition(position,object:androidx.leanback.widget.ViewHolderTask {
        override fun run(holder:androidx.recyclerview.widget.RecyclerView.ViewHolder) {
            // Keep key bursts in order while an off-screen holder is being materialised.
            if(request.generation==generation&&holder.bindingAdapterPosition==position){
                if(holder.itemView.requestFocus())request.pending=null
            }
        }
    })
}

internal data class CatalogRowAnchor(val id:Long,val top:Int)

internal fun BaseGridView.rowAnchor(ids:List<Long>):CatalogRowAnchor? {
    val child=(0 until childCount).map{getChildAt(it)}
        .filter{it.bottom>paddingTop&&it.top<height-paddingBottom}
        .minByOrNull{getChildAdapterPosition(it)}?:return null
    return ids.getOrNull(getChildAdapterPosition(child))?.let{CatalogRowAnchor(it,child.top)}
}

/** Restore a structurally moved shelf before drawing, including a partially visible row. */
@SuppressLint("RestrictedApi")
internal fun BaseGridView.restoreRowAnchor(anchor:CatalogRowAnchor,ids:List<Long>,done:()->Unit={}):AutoCloseable {
    val index=ids.indexOf(anchor.id)
    if(index<0){done();return AutoCloseable{}}
    var attempts=0
    var active=true
    lateinit var listener:ViewTreeObserver.OnPreDrawListener
    fun clear(){
        if(!active)return
        active=false
        if(viewTreeObserver.isAlive)viewTreeObserver.removeOnPreDrawListener(listener)
        keepManualScroll();done()
    }
    listener=object:ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw():Boolean {
            if(hasFocus()&&!isInTouchMode){clear();return true}
            val child=findViewHolderForAdapterPosition(index)?.itemView
            if(child==null&&++attempts<4){setSelectedPosition(index);requestLayout();return false}
            clear()
            if(child!=null)scrollBy(0,child.top-anchor.top)
            return false
        }
    }
    viewTreeObserver.addOnPreDrawListener(listener)
    // Temporarily materialise the moved anchor; ITEM alone need not create an off-screen row.
    setFocusScrollStrategy(BaseGridView.FOCUS_SCROLL_ALIGNED)
    setSelectedPosition(index)
    return AutoCloseable{clear()}
}
