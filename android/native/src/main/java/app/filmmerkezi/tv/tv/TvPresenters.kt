package app.filmmerkezi.tv.tv

import android.graphics.Color
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.leanback.app.RowsSupportFragment
import androidx.leanback.app.VerticalGridSupportFragment
import androidx.leanback.widget.*
import app.filmmerkezi.tv.R

internal fun View.dp(value:Int)=(value*resources.displayMetrics.density+0.5f).toInt()

private fun View.cp(value:Int)=ClassicUi.u(context,value.toFloat())

class PosterPresenter:Presenter() {
    class Holder(val box:LinearLayout,val image:ImageView,val title:TextView,val meta:TextView,val progress:ProgressBar,
        val badges:LinearLayout,val dubbed:ImageView,val subbed:ImageView,val sites:TextView):ViewHolder(box){
        var poster:app.filmmerkezi.tv.core.UnifiedItem?=null
    }
    override fun onCreateViewHolder(parent:ViewGroup):ViewHolder {
        val c=parent.context
        fun cp(v:Int)=ClassicUi.u(c,v.toFloat())
        val box=LinearLayout(c).apply{orientation=LinearLayout.VERTICAL;isFocusable=true;isFocusableInTouchMode=true
            background=ClassicUi.focus(c,true);setPadding(cp(3),cp(3),cp(3),cp(2));layoutParams=ViewGroup.LayoutParams(cp(130),cp(208))}
        val art=FrameLayout(c).apply{background=ClassicUi.shape(c,0xFF1D2B3D.toInt());clipToOutline=true}
        val image=ImageView(c).apply{scaleType=ImageView.ScaleType.CENTER_CROP;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        art.addView(image,FrameLayout.LayoutParams(-1,-1))
        val badges=LinearLayout(c).apply{setPadding(cp(3),cp(3),cp(3),cp(3));background=ClassicUi.shape(c,0xDD07101C.toInt(),2f)}
        val dubbed=ImageView(c).apply{setImageResource(R.drawable.classic_badge_tr)}
        val subbed=ImageView(c).apply{setImageResource(R.drawable.classic_badge_cc)}
        badges.addView(dubbed,LinearLayout.LayoutParams(cp(18),cp(13)))
        badges.addView(subbed,LinearLayout.LayoutParams(cp(18),cp(13)).apply{marginStart=cp(3)})
        art.addView(badges,FrameLayout.LayoutParams(-2,-2,Gravity.LEFT or Gravity.TOP).apply{leftMargin=cp(5);topMargin=cp(5)})
        val sites=ClassicUi.text(c,"",9.5f,0xFFE5D3A9.toInt(),true).apply{background=ClassicUi.shape(c,0xEE0C1624.toInt(),2f,0xFF70819A.toInt());setPadding(cp(5),cp(3),cp(5),cp(3))}
        art.addView(sites,FrameLayout.LayoutParams(-2,-2,Gravity.RIGHT or Gravity.TOP).apply{rightMargin=cp(5);topMargin=cp(5)})
        val progress=ProgressBar(c,null,android.R.attr.progressBarStyleHorizontal).apply{max=100;isFocusable=false
            progressTintList=android.content.res.ColorStateList.valueOf(ClassicUi.gold);progressBackgroundTintList=android.content.res.ColorStateList.valueOf(0xFF3C4655.toInt())}
        art.addView(progress,FrameLayout.LayoutParams(-1,cp(3),Gravity.BOTTOM))
        box.addView(art,LinearLayout.LayoutParams(-1,cp(152)))
        val title=ClassicUi.text(c,"",12.5f).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END;setPadding(cp(1),cp(8),0,0)}
        val meta=ClassicUi.text(c,"",10f,ClassicUi.muted).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END;setPadding(cp(1),0,0,0)}
        box.addView(title,LinearLayout.LayoutParams(-1,cp(38)));box.addView(meta,LinearLayout.LayoutParams(-1,cp(14)))
        return Holder(box,image,title,meta,progress,badges,dubbed,subbed,sites)
    }
    override fun onBindViewHolder(viewHolder:ViewHolder,item:Any?) {
        val h=viewHolder as Holder;val tile=item as TvTile;val c=tile.item?.card
        h.box.tag=tile.key;h.title.text=tile.label
        h.meta.text=c?.let{listOfNotNull(it.year?.toString(),h.box.context.getString(when(it.ref.kind){app.filmmerkezi.tv.core.ContentKind.MOVIE->R.string.classic_movie_meta;app.filmmerkezi.tv.core.ContentKind.COLLECTION->R.string.fm_collection;else->R.string.classic_series_meta}),it.imdb?.let{v->"IMDb "+v}).joinToString(" · ")}.orEmpty()
        val ids=tile.item?.alternatives.orEmpty().map{it.ref.siteId}.distinct()
        h.sites.text=h.box.context.getString(R.string.tv_site_count,ids.size);h.sites.visibility=if(c==null)View.GONE else View.VISIBLE
        val language=app.filmmerkezi.tv.core.TextKey.fold(tile.item?.alternatives.orEmpty().joinToString(" "){it.language})
        h.dubbed.visibility=if(language.contains("dublaj")||language.contains("dubbed"))View.VISIBLE else View.GONE
        h.subbed.visibility=if(language.contains("altyazi")||language.contains("subtitled"))View.VISIBLE else View.GONE
        h.badges.visibility=if(h.dubbed.visibility==View.VISIBLE||h.subbed.visibility==View.VISIBLE)View.VISIBLE else View.GONE
        h.box.contentDescription=tile.label+" · "+ids.joinToString{catalogPluginCode(it)}
        h.progress.visibility=if(tile.positionMs>0&&tile.durationMs>0)View.VISIBLE else View.INVISIBLE
        h.progress.progress=if(tile.durationMs>0)(tile.positionMs*100/tile.durationMs).coerceIn(0,100).toInt()else 0
        h.poster=tile.item
        if(h.box.isAttachedToWindow)loadPoster(h)
    }
    private fun loadPoster(h:Holder)=Posters.load(h.image,h.poster?.card,h.box.cp(123),h.box.cp(152),h.poster?.alternatives.orEmpty())
    override fun onViewAttachedToWindow(holder:ViewHolder){super.onViewAttachedToWindow(holder);loadPoster(holder as Holder)}
    override fun onViewDetachedFromWindow(holder:ViewHolder){Posters.clear((holder as Holder).image);super.onViewDetachedFromWindow(holder)}
    override fun onUnbindViewHolder(viewHolder:ViewHolder){val h=viewHolder as Holder;h.poster=null;Posters.clear(h.image);h.box.tag=null;h.box.contentDescription=null;h.title.text="";h.meta.text=""}
}

private class ActionRowHeader(id:Long,name:String,val actions:List<TvTile>):HeaderItem(id,name)
private class ClassicRowHeader(private val click:(TvTile)->Unit):RowHeaderPresenter(){
    override fun onCreateViewHolder(parent:ViewGroup):Presenter.ViewHolder =
        RowHeaderPresenter.ViewHolder(LinearLayout(parent.context).apply{
            layoutParams=ViewGroup.LayoutParams(cp(886),cp(30));gravity=Gravity.CENTER_VERTICAL
        })
    override fun onBindViewHolder(holder:Presenter.ViewHolder,item:Any?){
        val header=(item as ListRow).headerItem
        val box=holder.view as LinearLayout
        box.removeAllViews()
        box.addView(ClassicUi.text(box.context,header?.name.orEmpty(),15.5f,bold=true),LinearLayout.LayoutParams(-2,-1))
        (header as? ActionRowHeader)?.actions.orEmpty().forEach { action ->
            box.addView(ClassicUi.button(box.context,action.label){click(action)}.apply{
                tag=action.action;setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,cp(11).toFloat())
            },LinearLayout.LayoutParams(box.cp(100),-1).apply{marginStart=box.cp(12)})
        }
    }
    override fun onUnbindViewHolder(holder:Presenter.ViewHolder){(holder.view as LinearLayout).removeAllViews()}
    override fun onSelectLevelChanged(holder:RowHeaderPresenter.ViewHolder){holder.view.alpha=1f}
}

private class CatalogRowAction:Presenter(){
    override fun onCreateViewHolder(parent:ViewGroup)=ViewHolder(
        ClassicUi.text(parent.context,"",12f,ClassicUi.muted).apply{
            layoutParams=ViewGroup.LayoutParams(cp(165),cp(39))
            gravity=Gravity.CENTER
        })
    override fun onBindViewHolder(holder:ViewHolder,item:Any?){
        val tile=item as TvTile
        val actionable=tile.action!="feed:wait"&&tile.action!="feed:empty"
        (holder.view as TextView).apply{
            text=tile.label
            tag=tile.key
            isFocusable=actionable
            isFocusableInTouchMode=actionable
            background=if(actionable)ClassicUi.focus(context) else null
        }
    }
    override fun onUnbindViewHolder(holder:ViewHolder){holder.view.tag=null}
}

internal class ShelfPresenters:PresenterSelector(){
    private val card=PosterPresenter()
    private val action=CatalogRowAction()
    override fun getPresenter(item:Any?)=if((item as? TvTile)?.item==null)action else card
    override fun getPresenters()=arrayOf<Presenter>(card,action)
}

/** Episode names remain visible below the detail header even on a 720p TV. */
class EpisodePresenter:Presenter() {
    override fun onCreateViewHolder(parent:ViewGroup)=ViewHolder(TextView(parent.context).apply{
        isFocusable=true;isFocusableInTouchMode=true
        setTextColor(Color.WHITE);textSize=17f;gravity=Gravity.CENTER;maxLines=2
        background=context.getDrawable(R.drawable.tv_focus);setPadding(dp(8),dp(6),dp(8),dp(6))
        layoutParams=ViewGroup.LayoutParams(dp(150),dp(70))
    })
    override fun onBindViewHolder(viewHolder:ViewHolder,item:Any?){
        val tile=item as TvTile
        (viewHolder.view as TextView).apply{text=tile.label;tag=tile.key;contentDescription=tile.label}
    }
    override fun onUnbindViewHolder(viewHolder:ViewHolder){(viewHolder.view as TextView).apply{text="";tag=null;contentDescription=null}}
}

private val tileDiff=object:DiffCallback<TvTile>() {
    override fun areItemsTheSame(oldItem:TvTile,newItem:TvTile)=oldItem.key==newItem.key
    override fun areContentsTheSame(oldItem:TvTile,newItem:TvTile)=oldItem==newItem
}
private fun sameVisibleContent(a:TvTile,b:TvTile):Boolean = a.key==b.key||a.item?.alternatives.orEmpty().any{x->b.item?.alternatives.orEmpty().any{y->x.ref.siteId==y.ref.siteId&&x.ref.pageUrl==y.ref.pageUrl}}

class TvRowsFragment:RowsSupportFragment() {
    internal var reuse:CatalogShelfPool?=null
    private val rowHolders=mutableListOf<ListRowPresenter.ViewHolder>()
    var click:((TvTile)->Unit)?=null
    var selection:((Long,TvTile)->Unit)?=null
    private val columns=mutableMapOf<Long,Int>()
    private val rowPresenter=object:ListRowPresenter(FocusHighlight.ZOOM_FACTOR_NONE){
        override fun initializeRowViewHolder(holder:RowPresenter.ViewHolder){
            super.initializeRowViewHolder(holder)
            val row=holder as ListRowPresenter.ViewHolder
            rowHolders.add(row)
            row.gridView.configureCatalogScroll()
            reuse?.let{shared->row.bridgeAdapter.presenterMapper=shared.mapper;row.gridView.setRecycledViewPool(shared.pool)}
        }
        private fun classicPadding(holder:RowPresenter.ViewHolder){
            val row=holder as ListRowPresenter.ViewHolder
            row.gridView.apply{
                val left=ClassicUi.u(context,3f);val top=ClassicUi.u(context,1f)
                if(paddingLeft!=left||paddingTop!=top||paddingRight!=0||paddingBottom!=0)setPadding(left,top,0,0)
                val spacing=ClassicUi.u(context,10f)
                if(horizontalSpacing!=spacing)horizontalSpacing=spacing
                if(itemAnimator!=null)itemAnimator=null
            }
            row.headerViewHolder?.view?.let{v->(v.parent as? View)?.let{p->
                if(p.paddingLeft!=0||p.paddingTop!=0||p.paddingRight!=0||p.paddingBottom!=0)p.setPadding(0,0,0,0)
            };(v.layoutParams as? ViewGroup.MarginLayoutParams)?.let{p->
                if(p.marginStart!=0||p.leftMargin!=0){p.marginStart=0;p.leftMargin=0;p.rightMargin=0;v.layoutParams=p}
            }}
        }
        override fun onBindRowViewHolder(holder:RowPresenter.ViewHolder,item:Any){super.onBindRowViewHolder(holder,item)
            classicPadding(holder)
            val row=holder as ListRowPresenter.ViewHolder
            val header=(item as ListRow).headerItem as? ActionRowHeader
            row.gridView.setOnKeyListener { _,key,event ->
                if(key==KeyEvent.KEYCODE_DPAD_UP&&event.action==KeyEvent.ACTION_DOWN&&header?.actions?.isNotEmpty()==true){
                    row.headerViewHolder?.view?.findViewWithTag<View>(header.actions.first().action)?.requestFocus()==true
                }else false
            }
            header?.actions?.forEach{ action ->
                row.headerViewHolder?.view?.findViewWithTag<View>(action.action)?.setOnKeyListener{_,key,event->
                    if(key==KeyEvent.KEYCODE_DPAD_DOWN&&event.action==KeyEvent.ACTION_DOWN)focusRowCards(row)else false
                }
            }
        }
        override fun onRowViewSelected(holder:RowPresenter.ViewHolder,selected:Boolean){super.onRowViewSelected(holder,selected);classicPadding(holder)}
        override fun onRowViewExpanded(holder:RowPresenter.ViewHolder,expanded:Boolean){super.onRowViewExpanded(holder,expanded);classicPadding(holder)}
        override fun onSelectLevelChanged(holder:RowPresenter.ViewHolder){super.onSelectLevelChanged(holder);classicPadding(holder)}
    }.apply{setShadowEnabled(false);setSelectEffectEnabled(false);headerPresenter=ClassicRowHeader{click?.invoke(it)}}
    private val rows=ArrayObjectAdapter(rowPresenter)
    private val items=linkedMapOf<Long,ArrayObjectAdapter>()
    private var deferredSections:List<TvSection>?=null
    private var sectionRevision=0L
    private var pendingRowAnchor:CatalogRowAnchor?=null
    private var viewportRestore:AutoCloseable?=null
    private val rowDiff=object:DiffCallback<ListRow>() {
        override fun areItemsTheSame(a:ListRow,b:ListRow)=a.headerItem.id==b.headerItem.id
        // Each surviving row id owns one adapter; its cards publish their own item diffs.
        override fun areContentsTheSame(a:ListRow,b:ListRow):Boolean {
            if(a.headerItem.name!=b.headerItem.name)return false
            val left=(a.headerItem as? ActionRowHeader)?.actions.orEmpty()
            val right=(b.headerItem as? ActionRowHeader)?.actions.orEmpty()
            return left.size==right.size&&left.indices.all{left[it]==right[it]}
        }
    }
    override fun onCreate(state:Bundle?){super.onCreate(state);adapter=rows
        onItemViewClickedListener=OnItemViewClickedListener{_,item,_,row->(item as? TvTile)?.let{tile->
            if(row is ListRow){columns[row.headerItem.id]=(0 until row.adapter.size()).firstOrNull{row.adapter[it]==tile}?:0;selection?.invoke(row.headerItem.id,tile)}
            click?.invoke(tile)
        }}
        onItemViewSelectedListener=OnItemViewSelectedListener{_,item,_,row->if(item is TvTile&&row is ListRow){columns[row.headerItem.id]=(0 until row.adapter.size()).firstOrNull{row.adapter[it]==item}?:0;if(verticalGridView?.hasFocus()==true&&verticalGridView?.isInTouchMode!=true)selection?.invoke(row.headerItem.id,item)}}
    }
    override fun onViewCreated(view:View,state:Bundle?){super.onViewCreated(view,state);verticalGridView?.apply{
        configureCatalogScroll();itemAnimator=null;setPadding(0,0,0,0);verticalSpacing=view.cp(16)
        addOnScrollListener(object:androidx.recyclerview.widget.RecyclerView.OnScrollListener(){
            override fun onScrollStateChanged(grid:androidx.recyclerview.widget.RecyclerView,state:Int){
                if(state==androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING){viewportRestore?.close();viewportRestore=null;pendingRowAnchor=null}
                if(state!=androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE)return
                val next=deferredSections?:return;val revision=sectionRevision;deferredSections=null
                grid.post{if(revision==sectionRevision&&grid===verticalGridView&&this@TvRowsFragment.view!=null)show(next)}
            }
        })
    };enableRowScaling(false);setAlignment(view.cp(36))}
    fun show(sections:List<TvSection>) {
        sectionRevision++
        if(verticalGridView?.isInTouchMode==true&&verticalGridView?.scrollState!=androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE){
            deferredSections=sections;return
        }
        val selectedRow=items.keys.elementAtOrNull(selectedPosition)
        val selectedTile=selectedRow?.let{id->items[id]?.let{a->(if((columns[id]?:0) in 0 until a.size())a[columns[id]?:0]else null)as? TvTile}}
        val oldRowIndex=selectedPosition
        val remoteFocus=verticalGridView?.hasFocus()==true&&verticalGridView?.isInTouchMode!=true
        val rowIds=items.keys.toList()
        val structureChanged=rowIds!=sections.map{it.id}
        val anchor=if(!remoteFocus)pendingRowAnchor?:if(structureChanged)verticalGridView?.rowAnchor(rowIds)else null else null
        viewportRestore?.close();viewportRestore=null;pendingRowAnchor=null
        val previousRows=(0 until rows.size()).map{rows[it]as ListRow}.associateBy{it.headerItem.id}
        val nextRows=sections.map{s->
            val a=items.getOrPut(s.id){if(arguments?.getBoolean("compact")==true)ArrayObjectAdapter(EpisodePresenter())else ArrayObjectAdapter(reuse?.selector?:ShelfPresenters())}
            val old=previousRows[s.id];val header=old?.headerItem as? ActionRowHeader
            if(old!=null&&header!=null&&header.name==s.title&&header.actions==s.actions&&old.adapter===a)old
            else ListRow(ActionRowHeader(s.id,s.title,s.actions),a)
        }
        if(rows.size()!=nextRows.size||nextRows.indices.any{rows[it]!==nextRows[it]})rows.setItems(nextRows,rowDiff)
        val ordered=sections.associate{s->s.id to items.getValue(s.id)}
        items.clear();items.putAll(ordered)
        sections.forEach{s->
            val adapter=items.getValue(s.id)
            if(adapter.size()!=s.tiles.size||s.tiles.indices.any{adapter[it]!=s.tiles[it]})adapter.setItems(s.tiles,tileDiff)
        }
        if(anchor!=null){pendingRowAnchor=anchor;viewportRestore=verticalGridView?.restoreRowAnchor(anchor,sections.map{it.id}){pendingRowAnchor=null;viewportRestore=null}}
        if(selectedRow!=null&&selectedTile!=null){val section=sections.firstOrNull{it.id==selectedRow};val column=section?.tiles?.indexOfFirst{sameVisibleContent(selectedTile,it)}?:-1
            val newRowIndex=sections.indexOf(section)
            if(remoteFocus&&column>=0&&(newRowIndex!=oldRowIndex||column!=(columns[selectedRow]?:0)))
                setSelectedPosition(newRowIndex,false,ListRowPresenter.SelectItemViewHolderTask(column))}
    }
    fun focusContent(){
        verticalGridView?.alignRemoteScroll()
        verticalGridView?.requestFocus()
        verticalGridView?.post{
            if(verticalGridView?.hasFocus()==true){
                val id=items.keys.elementAtOrNull(selectedPosition)
                rowHolders.firstOrNull{(it.row as? ListRow)?.headerItem?.id==id&&it.gridView.isShown}?.let(::focusRowCards)
            }
        }
    }
    override fun onDestroyView(){
        deferredSections=null
        sectionRevision++;viewportRestore?.close();viewportRestore=null;pendingRowAnchor=null
        if(reuse!=null)rowHolders.forEach{row->
            row.gridView.swapAdapter(null,true)
            row.gridView.setRecycledViewPool(androidx.recyclerview.widget.RecyclerView.RecycledViewPool())
        }
        rowHolders.clear();super.onDestroyView()
    }
    fun restore(rowId:Long,key:String){
        val index=items.keys.indexOf(rowId);if(index<0)return
        val a=items.getValue(rowId);val column=(0 until a.size()).firstOrNull{(a[it]as TvTile).key==key}?:0
        setSelectedPosition(index,false,ListRowPresenter.SelectItemViewHolderTask(column))
    }
    fun atTop()=selectedPosition<=0
    private fun focusRowCards(row:ListRowPresenter.ViewHolder):Boolean {
        val grid=row.gridView
        grid.focusCatalogPosition(grid.focusedCatalogPosition())
        return true
    }
    fun move(key:Int):Boolean {
        val focus=activity?.currentFocus?:return false
        if(verticalGridView?.hasFocus()!=true)return false
        if(key==KeyEvent.KEYCODE_DPAD_DOWN){
            rowHolders.firstOrNull{it.headerViewHolder?.view?.findFocus()===focus}?.let{return focusRowCards(it)}
        }
        var parent:ViewParent?=focus.parent
        while(parent!=null&&parent !is HorizontalGridView)parent=parent.parent
        val grid=parent as? HorizontalGridView?:return false
        if(key==KeyEvent.KEYCODE_DPAD_UP){
            val row=rowHolders.firstOrNull{it.gridView===grid}
            val action=(row?.row as? ListRow)?.headerItem as? ActionRowHeader
            action?.actions?.firstOrNull()?.let{tile->
                return row.headerViewHolder?.view?.findViewWithTag<View>(tile.action)?.requestFocus()==true
            }
        }
        verticalGridView?.alignRemoteScroll()
        grid.alignRemoteScroll()
        if(key!=KeyEvent.KEYCODE_DPAD_LEFT&&key!=KeyEvent.KEYCODE_DPAD_RIGHT)return false
        val at=grid.focusedCatalogPosition();val last=(grid.adapter?.itemCount?:0)-1
        if(last<0)return true
        grid.focusCatalogPosition((at+if(key==KeyEvent.KEYCODE_DPAD_LEFT)-1 else 1).coerceIn(0,last));return true
    }
}

/** Articles have ordered names/years, not poster URLs: keep every member readable. */
private class CollectionMemberPresenter:Presenter(){
    override fun onCreateViewHolder(parent:ViewGroup)=ViewHolder(ClassicUi.text(parent.context,"",12.5f).apply{
        isFocusable=true;isFocusableInTouchMode=true;gravity=Gravity.CENTER_VERTICAL;maxLines=2
        setPadding(cp(10),cp(6),cp(10),cp(6));background=ClassicUi.focus(context)
        layoutParams=ViewGroup.LayoutParams(cp(438),cp(50))
    })
    override fun onBindViewHolder(holder:ViewHolder,item:Any?){val tile=item as TvTile;(holder.view as TextView).apply{tag=tile.key;text=tile.label;contentDescription=tile.label}}
    override fun onUnbindViewHolder(holder:ViewHolder){(holder.view as TextView).apply{tag=null;text="";contentDescription=null}}
}

/** Bounded, Activity-owned reuse; never retains an old fragment or its click listener. */
internal class CatalogViewPool {
    val presenter=PosterPresenter()
    val mapper=arrayListOf<Presenter>(presenter)
    val pool=androidx.recyclerview.widget.RecyclerView.RecycledViewPool().apply{setMaxRecycledViews(0,18)}
}
internal class CatalogShelfPool {
    val selector=ShelfPresenters()
    val mapper=ArrayList(selector.presenters.toList())
    val pool=androidx.recyclerview.widget.RecyclerView.RecycledViewPool().apply{
        setMaxRecycledViews(0,12);setMaxRecycledViews(1,4)
    }
}

class TvGridFragment:VerticalGridSupportFragment() {
    internal var reuse:CatalogViewPool?=null
    var click:((TvTile)->Unit)?=null
    var selection:((TvTile)->Unit)?=null
    private val columns get()=if(arguments?.getBoolean("collection")==true)2 else 6
    private val cards by lazy{ArrayObjectAdapter(if(columns==2)CollectionMemberPresenter()else reuse?.presenter?:PosterPresenter())}
    private var selected=0
    private var preferredColumn:Int?=null
    private var values=emptyList<TvTile>()
    private var vertical:VerticalGridView?=null
    private var updating=false
    private var resetNext=false
    private var restoreKey:String?=null
    private var focusRequested=false
    private var focusOrigin:View?=null
    private val diff=object:DiffCallback<TvTile>(){
        override fun areItemsTheSame(a:TvTile,b:TvTile)=sameVisibleContent(a,b)
        override fun areContentsTheSame(a:TvTile,b:TvTile)=a==b
    }
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        setGridPresenter(AxisLockedGridPresenter().apply{setNumberOfColumns(columns);setShadowEnabled(false)})
        adapter=cards
        onItemViewClickedListener=OnItemViewClickedListener{_,item,_,_->(item as? TvTile)?.let{click?.invoke(it)}}
        setOnItemViewSelectedListener(OnItemViewSelectedListener{_,item,_,_->if(!updating)(item as? TvTile)?.let{tile->
            values.indexOfFirst{it.key==tile.key}.takeIf{it>=0}?.let{
                if(it!=selected)preferredColumn=null
                selected=it
            }
            if(hasContentFocus())selection?.invoke(tile)
        }})
    }
    fun resetSelection(){resetNext=true;selected=0;preferredColumn=null}
    fun show(next:List<TvTile>){
        if(values==next&&!resetNext){applyRestoredFocus();return}
        val focused=hasContentFocus()&&vertical?.isInTouchMode!=true;val old=if(resetNext)null else values.getOrNull(selected)
        val previous=selected
        if(resetNext){restoreKey=null;focusRequested=false;focusOrigin=null}
        val index=restoreKey?.let{k->next.indexOfFirst{it.key==k}}?.takeIf{it>=0}?:old?.let{tile->next.indexOfFirst{sameVisibleContent(tile,it)}}?.takeIf{it>=0}
            ?:if(resetNext)0 else selected.coerceAtMost((next.size-1).coerceAtLeast(0))
        if(index!=previous||old!=null&&next.getOrNull(index)?.let{sameVisibleContent(old,it)}!=true)preferredColumn=null
        updating=true;values=next;cards.setItems(next,diff);updating=false;selected=index
        // DiffUtil already retains a focused holder. Re-select only if its position moved.
        // BaseGridView's immediate selection avoids queued smooth-scroll jumps on each site reply.
        if(focused&&(resetNext||index!=previous||old!=null&&next.none{sameVisibleContent(old,it)}))vertical?.setSelectedPosition(index)
        resetNext=false
        applyRestoredFocus()
    }
    override fun onViewCreated(view:View,state:Bundle?){
        super.onViewCreated(view,state)
        vertical=view.findViewById<VerticalGridView>(androidx.leanback.R.id.browse_grid)?.apply{
            configureCatalogScroll()
            if(columns!=2)reuse?.let{shared->
                (adapter as? ItemBridgeAdapter)?.presenterMapper=shared.mapper
                setRecycledViewPool(shared.pool)
            }
            itemAnimator=null
            setPadding(0,cp(5),0,cp(5));setColumnWidth(cp(if(columns==2)438 else 140));if(columns==2)horizontalSpacing=cp(8);verticalSpacing=cp(10)
            windowAlignment=BaseGridView.WINDOW_ALIGN_BOTH_EDGE
            windowAlignmentOffset=0;windowAlignmentOffsetPercent=0f
            itemAlignmentOffset=0;itemAlignmentOffsetPercent=0f
        }
    }
    override fun onDestroyView(){
        if(columns!=2&&reuse!=null)vertical?.let{v->
            // Compatible swap recycles/unbinds current holders without discarding the
            // shared pool. The framework can then tear down its own adapter safely.
            v.swapAdapter(null,true)
            v.setRecycledViewPool(androidx.recyclerview.widget.RecyclerView.RecycledViewPool())
        }
        vertical=null;focusRequested=false;focusOrigin=null;super.onDestroyView()
    }
    private fun applyRestoredFocus(){
        val v=vertical?:return
        if(values.isEmpty())return
        val restored=restoreKey?.let{key->values.indexOfFirst{it.key==key}.takeIf{it>=0}}
        if(restored!=null)selected=restored
        if(!focusRequested){if(restored!=null){v.setSelectedPosition(selected);restoreKey=null};return}
        v.alignRemoteScroll()
        v.setSelectedPosition(selected,object:ViewHolderTask{
            override fun run(holder:androidx.recyclerview.widget.RecyclerView.ViewHolder){
                if(v!==vertical||!focusRequested)return
                val now=activity?.currentFocus
                if(now==null||now===focusOrigin||v.hasFocus())holder.itemView.requestFocus()
                focusRequested=false;focusOrigin=null;restoreKey=null
            }
        })
    }
    fun focusContent():Boolean{
        if(values.isEmpty())return false
        focusRequested=true;focusOrigin=activity?.currentFocus;applyRestoredFocus()
        return true
    }
    fun restore(key:String){restoreKey=key;preferredColumn=null;values.indexOfFirst{it.key==key}.takeIf{it>=0}?.let{selected=it};applyRestoredFocus()}
    fun atTop()=selected<columns
    fun atBottom()=values.isNotEmpty()&&selected/columns==values.lastIndex/columns
    fun hasContentFocus()=vertical?.hasFocus()==true
    fun move(key:Int):Boolean {
        if(!hasContentFocus()||values.isEmpty())return false
        selected=vertical?.focusedCatalogPosition()?.coerceIn(0,values.lastIndex)?:selected
        val row=selected/columns
        val column=selected%columns
        val target=when(key){
            KeyEvent.KEYCODE_DPAD_LEFT->if(column==0)selected else selected-1
            KeyEvent.KEYCODE_DPAD_RIGHT->if(column==columns-1)selected else minOf(selected+1,values.lastIndex)
            KeyEvent.KEYCODE_DPAD_DOWN->{
                if(row==values.lastIndex/columns)return true
                minOf((row+1)*columns+(preferredColumn?:column),values.lastIndex)
            }
            KeyEvent.KEYCODE_DPAD_UP->{
                if(row==0)return false
                (row-1)*columns+(preferredColumn?:column)
            }
            else->return false
        }
        if(target==selected)return true
        // A short last row may force focus left. Up should return to the previous column.
        preferredColumn=if(key==KeyEvent.KEYCODE_DPAD_DOWN&&target%columns!=(preferredColumn?:column))
            preferredColumn?:column else null
        selected=target;vertical?.focusCatalogPosition(target);return true
    }
    internal fun selectedKey()=values.getOrNull(selected)?.key
}
