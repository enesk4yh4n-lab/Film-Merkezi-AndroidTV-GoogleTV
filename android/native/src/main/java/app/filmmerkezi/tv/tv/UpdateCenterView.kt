package app.filmmerkezi.tv.tv

import android.app.Activity
import android.view.*
import android.widget.*
import androidx.recyclerview.widget.*
import app.filmmerkezi.tv.R

internal data class UpdateCard(val description:String,val action:ClassicAction,val percent:Int?=null)

/** Recycled update pages embedded in the Classic options screen, without another window. */
internal class UpdateCenterView(private val activity:Activity,private val left:()->Unit,private val up:()->Unit=left):LinearLayout(activity) {
    private val title=ClassicUi.text(activity,"",21f,bold=true)
    private val status=ClassicUi.text(activity,"",12f,ClassicUi.muted).apply{maxLines=4;tag="updates:status"}
    private val progress=ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply{isIndeterminate=true;visibility=GONE;tag="updates:loading"}
    private val back=ClassicUi.button(activity,activity.getString(R.string.tv_back)){onBack?.invoke()}.apply{tag="updates:back"}
    private var home=false
    private var preferRepository=false
    private var homeActions=emptyList<ClassicAction>()
    private val advanced=homeButton("technical")
    private val applicationCard=HomeCard(R.string.updates_application,"application")
    private val repositoryCard=HomeCard(R.string.hub_my_repositories,"repositories")
    private val policyCard=HomeCard(R.string.hub_network_policy,"policy")
    private val homeCards=LinearLayout(activity).apply{
        addView(applicationCard.root,LayoutParams(0,-2,3f).apply{marginEnd=u(7f)})
        addView(repositoryCard.root,LayoutParams(0,-2,2f))
    }
    private val pluginsHeading=ClassicUi.text(activity,activity.getString(R.string.hub_plugins),17f,bold=true)
    private val list=RecyclerView(activity).apply{
        layoutManager=LinearLayoutManager(activity);itemAnimator=null;setItemViewCacheSize(3)
        overScrollMode=View.OVER_SCROLL_NEVER;preserveFocusAfterLayout=false
    }
    private val actionBar=LinearLayout(activity).apply{descendantFocusability=FOCUS_AFTER_DESCENDANTS}
    private var actionsOnTop=false
    private var rows=emptyList<ClassicRow>()
    private var choose:(String)->Unit={}
    private var actions=emptyList<ClassicAction>()
    private var preferred:String?=null
    private data class Position(val scroll:android.os.Parcelable?,val focus:String?)
    private val positions=object:LinkedHashMap<String,Position>(24,0.75f,true){override fun removeEldestEntry(e:MutableMap.MutableEntry<String,Position>?)=size>24}
    private var pageId=""
    private var resumeFocus:String?=null
    private var restoreScroll:android.os.Parcelable?=null
    private var restoreFocus:String?=null
    private var rendering=0
    private var focusRevision=0
    private var pendingFocus=false
    var onBack:(()->Unit)?=null
    private fun u(v:Float)=ClassicUi.u(activity,v)
    override fun dispatchKeyEvent(event:KeyEvent):Boolean {
        if(event.action==KeyEvent.ACTION_DOWN&&event.keyCode in setOf(KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT,KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_DOWN)){
            // A queued diff/scroll restoration must not undo a newer remote move.
            focusRevision++;preferred=null;pendingFocus=false;restoreFocus=null
        }
        return super.dispatchKeyEvent(event)
    }
    private fun homeButton(key:String)=ClassicUi.button(activity,""){homeActions.firstOrNull{it.key==key&&it.enabled}?.run?.invoke()}.apply{
        tag="updates:$key"
        setOnFocusChangeListener{v,focused->if(focused)resumeFocus=v.tag as? String}
    }
    private inner class HomeCard(titleId:Int,key:String){
        val action=homeButton(key)
        val description=ClassicUi.text(activity,"",11f,ClassicUi.muted).apply{maxLines=2;tag="updates:$key-status"}
        val bar=ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply{
            max=100;visibility=GONE;progressTintList=android.content.res.ColorStateList.valueOf(ClassicUi.gold)
        }
        val root=LinearLayout(activity).apply{
            gravity=Gravity.CENTER_VERTICAL;setPadding(u(11f),u(10f),u(11f),u(9f))
            background=ClassicUi.shape(activity,0xff182434.toInt(),7f,0xff344359.toInt())
            val details=LinearLayout(activity).apply{
                orientation=VERTICAL
                addView(ClassicUi.text(activity,activity.getString(titleId),14f,bold=true))
                addView(description,LayoutParams(-1,u(28f)).apply{topMargin=u(4f)})
                addView(bar,LayoutParams(-1,u(5f)))
            }
            addView(details,LayoutParams(0,-2,1f))
            addView(action,LayoutParams(-2,u(32f)).apply{marginStart=u(5f)})
        }
        fun bind(card:UpdateCard){
            description.text=card.description
            action.text=card.action.title
            // Disabling the view can clear D-pad focus on Android 9. Only toggle activation.
            action.isClickable=card.action.enabled
            action.setTextColor(if(card.action.enabled)ClassicUi.foreground else ClassicUi.muted)
            bar.visibility=if(card.percent==null)GONE else VISIBLE
            bar.progress=card.percent?:0
        }
    }
    private fun afterLayout(action:()->Unit){
        val observer=list.viewTreeObserver
        observer.addOnPreDrawListener(object:ViewTreeObserver.OnPreDrawListener{
            override fun onPreDraw():Boolean{
                if(observer.isAlive)observer.removeOnPreDrawListener(this)
                list.post{action()}
                return true
            }
        })
        list.invalidate()
    }
    private val adapter=object:RecyclerView.Adapter<Holder>() {
        init{setHasStableIds(true)}
        override fun getItemCount()=rows.size
        override fun getItemId(position:Int)=app.filmmerkezi.tv.core.TextKey.hash(rows[position].key).take(15).toLong(16)
        override fun onCreateViewHolder(parent:ViewGroup,type:Int):Holder {
            val box=LinearLayout(activity).apply{setPadding(u(14f),u(8f),u(14f),u(8f));background=ClassicUi.focus(activity);gravity=Gravity.CENTER_VERTICAL;layoutParams=RecyclerView.LayoutParams(-1,-2).apply{bottomMargin=u(5f)}}
            val details=LinearLayout(activity).apply{orientation=VERTICAL}
            val heading=ClassicUi.text(activity,"",14f,bold=true);val info=ClassicUi.text(activity,"",11.5f,ClassicUi.muted).apply{maxLines=3;ellipsize=android.text.TextUtils.TruncateAt.END}
            val action=ClassicUi.text(activity,"",11.5f).apply{setPadding(u(9f),u(5f),u(9f),u(5f));background=ClassicUi.shape(activity,0xff182434.toInt(),5f,0xff344359.toInt())}
            details.addView(heading);details.addView(info,LayoutParams(-1,-2).apply{topMargin=u(2f)})
            box.addView(details,LayoutParams(0,-2,1f));box.addView(action,LayoutParams(-2,-2).apply{marginStart=u(8f)})
            box.setOnFocusChangeListener{v,focused->if(focused)resumeFocus=v.tag as? String}
            box.setOnKeyListener{v,code,event->when{
                event.action!=KeyEvent.ACTION_DOWN->false
                code==KeyEvent.KEYCODE_DPAD_LEFT->{left();true}
                code==KeyEvent.KEYCODE_DPAD_RIGHT->true
                code==KeyEvent.KEYCODE_DPAD_UP||code==KeyEvent.KEYCODE_DPAD_DOWN->{
                    val available=rows.filter{it.enabled&&!it.header};val index=available.indexOfFirst{"updates:"+it.key==v.tag}
                    val next=index+if(code==KeyEvent.KEYCODE_DPAD_UP)-1 else 1
                    if(next<0){if(!actionsOnTop||!focusFirstAction())focusAboveRows()}
                    else if(next>=available.size){if(!actionsOnTop)focusFirstAction()}
                    else focusKey("updates:"+available[next].key);true
                }
                else->false
            }}
            return Holder(box,heading,info,action)
        }
        override fun onBindViewHolder(holder:Holder,position:Int) {
            val row=rows[position];holder.box.tag="updates:"+row.key;holder.box.isEnabled=row.enabled&&!row.header;holder.box.isFocusable=holder.box.isEnabled;holder.box.isFocusableInTouchMode=holder.box.isFocusable;holder.box.isSelected=row.selected
            holder.heading.text=(if(row.selected)"✓ "else "")+row.title;holder.heading.setTextColor(if(row.selected)ClassicUi.gold else if(row.enabled)ClassicUi.foreground else ClassicUi.muted)
            holder.info.text=row.description;holder.info.visibility=if(row.description.isBlank())GONE else VISIBLE
            holder.action.text=row.actionLabel;holder.action.visibility=if(row.actionLabel.isBlank())GONE else VISIBLE
            holder.box.contentDescription=listOf(row.title,row.description,row.actionLabel).filter{it.isNotBlank()}.joinToString(" · ")
            holder.box.setOnClickListener{val key=row.key;if(rows.any{it.key==key&&it.enabled&&!it.header})choose(key)}
        }
    }
    private class Holder(val box:LinearLayout,val heading:TextView,val info:TextView,val action:TextView):RecyclerView.ViewHolder(box)
    init {
        orientation=VERTICAL;tag="update-center";setPadding(u(5f),u(9f),0,0)
        val heading=LinearLayout(activity).apply{gravity=Gravity.CENTER_VERTICAL;addView(title,LayoutParams(0,-2,1f));addView(advanced,LayoutParams(-2,u(32f)).apply{marginEnd=u(6f)});addView(back,LayoutParams(u(64f),u(32f)))}
        addView(heading);addView(homeCards,LayoutParams(-1,-2).apply{topMargin=u(7f)})
        addView(policyCard.root,LayoutParams(-1,-2).apply{topMargin=u(6f)})
        addView(progress,LayoutParams(-1,u(3f)).apply{topMargin=u(6f)})
        addView(pluginsHeading,LayoutParams(-1,-2).apply{topMargin=u(8f)})
        addView(status,LayoutParams(-1,-2).apply{topMargin=u(5f);bottomMargin=u(7f)})
        list.adapter=adapter;addView(list,LayoutParams(-1,0,1f));addView(actionBar,LayoutParams(-1,-2))
        applicationCard.description.accessibilityLiveRegion=ACCESSIBILITY_LIVE_REGION_POLITE
        back.setOnKeyListener{_,code,event->if(event.action!=KeyEvent.ACTION_DOWN)false else when(code){
            KeyEvent.KEYCODE_DPAD_LEFT->{if(home)advanced.requestFocus()else left();true}
            KeyEvent.KEYCODE_DPAD_DOWN->{
                if(!home||!focusKey("updates:repositories"))focusFirst()
                true
            }
            KeyEvent.KEYCODE_DPAD_UP->{up();true}
            KeyEvent.KEYCODE_DPAD_RIGHT->true
            else->false
        }}
        back.setOnFocusChangeListener{v,focused->if(focused)resumeFocus=v.tag as? String}
        advanced.setOnKeyListener{_,code,event->event.action==KeyEvent.ACTION_DOWN&&when(code){
            KeyEvent.KEYCODE_DPAD_RIGHT->back.requestFocus()
            KeyEvent.KEYCODE_DPAD_LEFT->{left();true}
            KeyEvent.KEYCODE_DPAD_UP->{up();true}
            KeyEvent.KEYCODE_DPAD_DOWN->focusKey("updates:application")||focusCard()
            else->false
        }}
        applicationCard.action.setOnKeyListener{_,code,event->cardDirection(code,event,false)}
        repositoryCard.action.setOnKeyListener{_,code,event->cardDirection(code,event,true)}
        policyCard.action.setOnKeyListener{_,code,event->event.action==KeyEvent.ACTION_DOWN&&when(code){
            KeyEvent.KEYCODE_DPAD_UP->focusCard()
            KeyEvent.KEYCODE_DPAD_DOWN->focusFirstAction()||focusRow()
            KeyEvent.KEYCODE_DPAD_LEFT->{left();true}
            KeyEvent.KEYCODE_DPAD_RIGHT->true
            else->false
        }}
    }
    private fun cardDirection(code:Int,event:KeyEvent,repository:Boolean):Boolean {
        if(event.action!=KeyEvent.ACTION_DOWN)return false
        return when(code){
            KeyEvent.KEYCODE_DPAD_UP->if(repository)back.requestFocus()else advanced.requestFocus()
            KeyEvent.KEYCODE_DPAD_DOWN->if(policyCard.root.isShown)policyCard.action.requestFocus()else focusFirstAction()||focusRow()
            KeyEvent.KEYCODE_DPAD_LEFT->{if(!repository||!applicationCard.action.requestFocus())left();true}
            KeyEvent.KEYCODE_DPAD_RIGHT->{if(!repository)repositoryCard.action.requestFocus();true}
            else->false
        }
    }
    fun page(value:String,nested:Boolean,actionsOnTop:Boolean=false,home:Boolean=false){
        if(pageId.isNotEmpty())positions[pageId]=Position(list.layoutManager?.onSaveInstanceState(),resumeFocus)
        val hadFocus=hasFocus()
        back.visibility=if(nested||home)VISIBLE else GONE
        if(hadFocus&&back.isShown)back.requestFocus()
        rendering++;pageId=value;val saved=positions[value];restoreScroll=saved?.scroll;restoreFocus=saved?.focus;resumeFocus=saved?.focus
        this.home=home;homeActions=emptyList()
        homeCards.visibility=if(home)VISIBLE else GONE;policyCard.root.visibility=homeCards.visibility;advanced.visibility=homeCards.visibility;pluginsHeading.visibility=homeCards.visibility
        title.text=value;preferred=null;loading(false)
        progress.contentDescription=null;progress.progressTintList=null;progress.layoutParams=progress.layoutParams.apply{height=u(3f)}
        val count=rows.size;rows=emptyList();choose={};if(count>0)adapter.notifyItemRangeRemoved(0,count)
        actions=emptyList();actionBar.removeAllViews();status.text="";status.visibility=GONE
        if(this.actionsOnTop!=actionsOnTop){
            this.actionsOnTop=actionsOnTop
            removeView(actionBar)
            addView(actionBar,if(actionsOnTop)indexOfChild(list)else childCount)
        }
    }
    fun homeCards(application:UpdateCard,repositories:UpdateCard,more:ClassicAction,repositoryFirst:Boolean,policy:UpdateCard?=null){
        preferRepository=repositoryFirst
        homeActions=listOf(application.action,repositories.action,more)+listOfNotNull(policy?.action)
        applicationCard.bind(application);repositoryCard.bind(repositories);advanced.text=more.title
        policyCard.root.visibility=if(policy==null)GONE else VISIBLE
        policy?.let(policyCard::bind)
    }
    fun loading(value:Boolean){progress.isIndeterminate=true;progress.visibility=if(value)VISIBLE else GONE}
    fun message(value:String){status.text=value;status.visibility=if(value.isBlank())GONE else VISIBLE}
    fun progress(completed:Long,total:Long){progress.isIndeterminate=total<=0;progress.max=1000;progress.progress=if(total>0)(completed.coerceIn(0,total)*1000/total).toInt()else 0;progress.visibility=VISIBLE}
    fun installProgress(percent:Int,description:String){
        progress.isIndeterminate=false;progress.max=100;progress.progress=percent;progress.visibility=VISIBLE
        progress.contentDescription=description
        progress.progressTintList=android.content.res.ColorStateList.valueOf(ClassicUi.gold)
        if(progress.layoutParams.height!=u(6f))progress.layoutParams=progress.layoutParams.apply{height=u(6f)}
    }
    fun update(values:List<ClassicRow>,actions:List<ClassicAction> = emptyList(),message:String="",click:(String)->Unit={}) {
        val serial=++rendering;val navigation=focusRevision;val focused=findFocus()?.tag as? String;val inside=hasFocus();val previous=rows
        val saved=list.layoutManager?.onSaveInstanceState()
        val focusedRow=previous.firstOrNull{"updates:"+it.key==focused}
        val nextIndex=values.indexOfFirst{"updates:"+it.key==focused&&it.enabled&&!it.header}
        val rowOffset=list.findFocus()?.top
        if(focusedRow!=null&&nextIndex<0&&back.isShown)back.requestFocus()
        choose=click;rows=values;message(message)
        val diff=DiffUtil.calculateDiff(object:DiffUtil.Callback(){override fun getOldListSize()=previous.size;override fun getNewListSize()=values.size
            override fun areItemsTheSame(a:Int,b:Int)=previous[a].key==values[b].key
            override fun areContentsTheSame(a:Int,b:Int)=previous[a]==values[b]})
        diff.dispatchUpdatesTo(adapter)
        val restoring=restoreScroll!=null&&values.isNotEmpty()
        if(restoring)list.layoutManager?.onRestoreInstanceState(restoreScroll)
        else if(focusedRow!=null&&rowOffset!=null&&nextIndex>=0&&previous!=values)
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(nextIndex,rowOffset)
        else if(nextIndex<0)list.layoutManager?.onRestoreInstanceState(saved)
        if(restoring)restoreScroll=null
        val changed=this.actions.map{Triple(it.key,it.title,it.enabled)}!=actions.map{Triple(it.key,it.title,it.enabled)};this.actions=actions
        // Keep focus inside the page while replacing the loading actions with the search actions.
        if(changed&&actionBar.hasFocus()&&back.isShown)back.requestFocus()
        if(changed){actionBar.removeAllViews();actions.forEach{a->actionBar.addView(ClassicUi.button(activity,a.title){this.actions.firstOrNull{it.key==a.key&&it.enabled}?.run?.invoke()}.apply{
            tag="updates:"+a.key;isEnabled=a.enabled;isFocusable=a.enabled
            setOnFocusChangeListener{v,focused->if(focused)resumeFocus=v.tag as? String}
            setOnKeyListener{_,code,event->when{
                event.action!=KeyEvent.ACTION_DOWN->false
                code==KeyEvent.KEYCODE_DPAD_LEFT&&actionBar.indexOfChild(this)==0->{left();true}
                code==KeyEvent.KEYCODE_DPAD_LEFT||code==KeyEvent.KEYCODE_DPAD_RIGHT->{val enabled=this@UpdateCenterView.actions.filter{it.enabled};val at=enabled.indexOfFirst{"updates:"+it.key==tag};val target=(at+if(code==KeyEvent.KEYCODE_DPAD_LEFT)-1 else 1).coerceIn(0,(enabled.size-1).coerceAtLeast(0));enabled.getOrNull(target)?.let{focusKey("updates:"+it.key)};true}
                code==KeyEvent.KEYCODE_DPAD_DOWN->{if(actionsOnTop)focusRow();true}
                code==KeyEvent.KEYCODE_DPAD_UP->{if(actionsOnTop||!focusRow(last=true))focusAboveRows();true}
                else->false
            }}
        },LayoutParams(0,u(38f),1f).apply{marginEnd=u(6f);if(actionsOnTop)bottomMargin=u(9f)else topMargin=u(9f)})}}
        // Background status refreshes must never steal focus from the category rail.
        val target=preferred?:restoreFocus?:focused
        val explicit=preferred!=null||pendingFocus
        if(explicit||inside){
            fun restore(){val outside=activity.currentFocus?.tag?.toString()?.startsWith("settings-category:")==true
                if(serial==rendering&&navigation==focusRevision&&(explicit||!outside)){
                    if(values.isNotEmpty()||actions.isNotEmpty())restoreFocus=null
                    if(target==null||!focusKey(target))focusFirst()
                }}
            if(previous!=values)afterLayout{restore()}else post{restore()}
        }
    }
    private fun focusAcquired(key:String){
        pendingFocus=false
        if(preferred==key)preferred=null
    }
    fun requestKey(key:String){val revision=++focusRevision;preferred="updates:$key";val current=pageId;post{
        if(current==pageId&&revision==focusRevision)focusKey("updates:$key")
    }}
    private fun focusKey(key:String):Boolean {
        val index=rows.indexOfFirst{"updates:"+it.key==key&&it.enabled&&!it.header}
        if(index<0){val done=findViewWithTag<View>(key)?.takeIf{it.isShown&&it.isFocusable}?.requestFocus()==true;if(done)focusAcquired(key);return done}
        val item=list.findViewHolderForAdapterPosition(index)?.itemView
        if(item!=null&&item.top>=0&&item.bottom<=list.height&&item.requestFocus()){focusAcquired(key);return true}
        if(list.hasFocus()&&back.isShown)back.requestFocus()
        val serial=rendering
        val navigation=focusRevision
        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index,0)
        afterLayout {
            if(serial==rendering&&navigation==focusRevision&&
                list.findViewHolderForAdapterPosition(index)?.itemView?.requestFocus()==true)focusAcquired(key)
        }
        return true
    }
    private fun focusBack(){if(back.isShown)back.requestFocus()else up()}
    private fun focusCard()=home&&((preferRepository&&focusKey("updates:repositories"))||focusKey("updates:application")||focusKey("updates:repositories"))
    private fun focusAboveRows(){if(policyCard.root.isShown&&policyCard.action.requestFocus())return;if(!focusCard())focusBack()}
    private fun focusFirstAction()=actions.firstOrNull{it.enabled}?.let{focusKey("updates:"+it.key)}==true
    private fun focusRow(last:Boolean=false):Boolean {
        val row=if(last)rows.lastOrNull{it.enabled&&!it.header}else rows.firstOrNull{it.enabled&&!it.header}
        return row?.let{focusKey("updates:"+it.key)}==true
    }
    fun focusContent(){pendingFocus=true;if(resumeFocus?.let(::focusKey)!=true)focusFirst()}
    fun cancelFocusRequest(){focusRevision++;pendingFocus=false;preferred=null}
    fun focusFirst(){
        val focused=focusCard()||(if(actionsOnTop)focusFirstAction()||focusRow()else focusRow()||focusFirstAction())
        if(!focused&&back.isShown)focusKey("updates:back")
    }
    internal fun keys()=rows.map{it.key}
    internal fun titles()=rows.map{it.title}
    internal fun row(key:String)=rows.single{it.key==key}
    internal fun actionKeys()=(homeActions+actions).map{it.key}
    internal fun select(key:String){if(rows.any{it.key==key&&it.enabled&&!it.header})choose(key)else (homeActions+actions).firstOrNull{it.key==key&&it.enabled}?.run?.invoke()}
}
