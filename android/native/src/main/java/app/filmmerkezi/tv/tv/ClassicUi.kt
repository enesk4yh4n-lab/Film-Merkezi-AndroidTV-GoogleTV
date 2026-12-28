package app.filmmerkezi.tv.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.*
import android.widget.*
import app.filmmerkezi.tv.R

/** Native, resolution-scaled rendering of the 1920x1080 Film Merkezi catalog. No WebView. */
internal object ClassicUi {
    private fun fontScale(c:Context)=if(app.filmmerkezi.tv.settings.SettingsRepository.get(c).value.largeText)1.15f else 1f
    val background=Color.rgb(11,16,27);val header=Color.rgb(14,21,34)
    val gold=Color.rgb(237,195,101);val foreground=Color.rgb(238,241,245);val muted=Color.rgb(146,159,177)
    fun u(c:Context,value:Float)=(c.resources.displayMetrics.widthPixels/960f*value).toInt()
    fun text(c:Context,value:String,size:Float=12f,color:Int=foreground,bold:Boolean=false)=TextView(c).apply{
        text=value;setTextColor(color);setTextSize(TypedValue.COMPLEX_UNIT_PX,u(c,size*fontScale(c)).toFloat());includeFontPadding=false
        typeface=if(bold)Typeface.create("sans-serif",Typeface.BOLD)else Typeface.create("sans-serif",Typeface.NORMAL)
    }
    fun shape(c:Context,color:Int,radius:Float=4f,stroke:Int=Color.TRANSPARENT,width:Float=0.5f)=GradientDrawable().apply{
        setColor(color);cornerRadius=u(c,radius).toFloat();if(stroke!=Color.TRANSPARENT)setStroke(u(c,width).coerceAtLeast(1),stroke)
    }
    fun focus(c:Context,flat:Boolean=false,goldFill:Boolean=false)=StateListDrawable().apply{
        addState(intArrayOf(android.R.attr.state_focused),shape(c,if(goldFill)gold else 0xFF26374C.toInt(),3f,0xFFFFCA55.toInt(),1.5f))
        addState(intArrayOf(android.R.attr.state_selected),shape(c,if(flat)Color.TRANSPARENT else 0xFF302D26.toInt(),3f,if(flat)Color.TRANSPARENT else gold,0.5f))
        addState(intArrayOf(),shape(c,if(goldFill)gold else if(flat)Color.TRANSPARENT else 0xFF1A2636.toInt(),3f,if(flat)Color.TRANSPARENT else 0xFF344258.toInt()))
    }
    fun button(c:Context,value:String,id:Int=View.generateViewId(),goldFill:Boolean=false,flat:Boolean=false,action:()->Unit)=Button(c).apply{
        this.id=id;text=value;isAllCaps=false;setTextColor(if(goldFill)0xFF171D27.toInt()else ClassicUi.foreground)
        setTextSize(TypedValue.COMPLEX_UNIT_PX,u(c,12f*fontScale(c)).toFloat());includeFontPadding=false
        typeface=Typeface.create("sans-serif",if(goldFill)Typeface.BOLD else Typeface.NORMAL)
        background=focus(c,flat,goldFill);stateListAnimator=null;isFocusable=true;isFocusableInTouchMode=true
        minimumHeight=0;minHeight=0;minimumWidth=0;minWidth=0;maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
        setPadding(u(c,if(goldFill)6f else 11f),0,u(c,if(goldFill)6f else 11f),0)
        setOnClickListener{action()}
    }
    class Shell(val root:FrameLayout,val query:EditText,val navigation:Map<TvScreen,Button>,private val indicators:Map<TvScreen,View>) {
        fun select(screen:TvScreen,searchText:String){
            if(query.text.toString()!=searchText)query.setText(searchText)
            navigation.forEach{(tab,button)->
                val active=tab==screen
                button.isSelected=active
                button.setTextColor(if(active)gold else 0xFFADB7C7.toInt())
                indicators.getValue(tab).visibility=if(active)View.VISIBLE else View.INVISIBLE
            }
        }
    }
    fun shell(c:Context,siteName:String,allowed:(TvScreen)->Boolean,
        navigate:(TvScreen)->Unit,search:(String)->Unit,recent:()->Unit,sites:()->Unit,options:()->Unit,support:()->Unit,down:()->Unit):Shell {
        val root=FrameLayout(c).apply{setBackgroundColor(header)}
        fun put(v:View,x:Float,y:Float,w:Float,h:Float){root.addView(v,FrameLayout.LayoutParams(u(c,w),u(c,h)).apply{leftMargin=u(c,x);topMargin=u(c,y)})}
        put(ImageView(c).apply{setImageResource(R.drawable.classic_logo);scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription=c.getString(R.string.native_app_name)},36f,13f,34f,34f)
        put(text(c,c.getString(R.string.native_app_name),16f,bold=true),78f,15f,115f,22f)
        val version=c.packageManager.getPackageInfo(c.packageName,0).versionName.orEmpty()
        put(text(c,"v"+version,9f,gold),174f,22f,70f,12f)
        put(text(c,c.getString(R.string.classic_tagline),7.5f,muted).apply{letterSpacing=0.18f},78f,37f,160f,12f)
        val searchGroup=FrameLayout(c).apply{background=ClassicUi.shape(c,0xFF1A2435.toInt(),5f,0xFF4A5464.toInt())}
        put(searchGroup,280f,17f,400f,33f)
        val input=EditText(c).apply{id=R.id.tv_query;isSingleLine=true;hint=c.getString(R.string.classic_search_hint)
            setTextColor(ClassicUi.foreground);setHintTextColor(0xFF9DA8B9.toInt());includeFontPadding=false
            setTextSize(TypedValue.COMPLEX_UNIT_PX,u(c,13f).toFloat());setPadding(u(c,14f),0,u(c,8f),0)
            background=ClassicUi.shape(c,Color.TRANSPARENT,4f);imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener{_,action,event->if(action==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH||event?.keyCode==KeyEvent.KEYCODE_ENTER){search(text.toString());true}else false}
            setOnKeyListener{_,key,event->if(key==KeyEvent.KEYCODE_DPAD_DOWN&&event.action==KeyEvent.ACTION_DOWN){down();true}else false}
        }
        searchGroup.addView(input,FrameLayout.LayoutParams(u(c,296f),-1))
        searchGroup.addView(button(c,c.getString(R.string.tv_search),R.id.tv_search_submit){search(input.text.toString())}.apply{
            setPadding(0,0,0,0);background=ClassicUi.focus(c)
        },FrameLayout.LayoutParams(u(c,52f),-1,Gravity.RIGHT).apply{rightMargin=u(c,52f)})
        searchGroup.addView(button(c,"×",R.id.classic_search_clear){input.setText("");input.requestFocus()}.apply{
            setPadding(0,0,0,0);setTextSize(TypedValue.COMPLEX_UNIT_PX,u(c,14f).toFloat())
        },FrameLayout.LayoutParams(u(c,26f),-1,Gravity.RIGHT).apply{rightMargin=u(c,26f)})
        searchGroup.addView(button(c,"↺",R.id.classic_search_recent){recent()}.apply{
            setPadding(0,0,0,0);setTextSize(TypedValue.COMPLEX_UNIT_PX,u(c,14f).toFloat())
        },FrameLayout.LayoutParams(u(c,26f),-1,Gravity.RIGHT))
        put(button(c,c.getString(R.string.support_action),R.id.tv_support){support()}.apply{
            setTextSize(TypedValue.COMPLEX_UNIT_PX,u(c,10.5f).toFloat());setPadding(u(c,7f),0,u(c,7f),0)
        },776f,25f,62f,25f)
        put(button(c,c.getString(R.string.classic_options),R.id.tv_nav_about){options()}.apply{
            setTextSize(TypedValue.COMPLEX_UNIT_PX,u(c,11f).toFloat());setPadding(u(c,11f),0,u(c,11f),0)
        },844f,25f,80f,25f)
        val tabs=listOf(Triple(TvScreen.LIVE_TV,R.string.live_heading,R.id.tv_nav_live_tv),
            Triple(TvScreen.HOME,R.string.tv_home,R.id.tv_nav_home),Triple(TvScreen.MOVIES,R.string.tv_movies,R.id.tv_nav_movies),
            Triple(TvScreen.SERIES,R.string.tv_series,R.id.tv_nav_series),Triple(TvScreen.ANIMATION,R.string.catalog_animation,R.id.tv_nav_animation),
            Triple(TvScreen.DISCOVER,R.string.fm_collections,R.id.tv_nav_discover),
            Triple(TvScreen.LIBRARY,R.string.tv_my_list,R.id.tv_nav_library),Triple(TvScreen.HISTORY,R.string.tv_history,R.id.tv_nav_history))
        val navigation=linkedMapOf<TvScreen,Button>();val indicators=linkedMapOf<TvScreen,View>();var x=36f
        fun navButton(label:String,id:Int,flat:Boolean=true,action:()->Unit)=button(c,label,id,flat=flat,action=action).apply{
            setTextSize(TypedValue.COMPLEX_UNIT_PX,u(c,12.5f).toFloat())
            setPadding(u(c,8f),0,u(c,8f),0)
            setOnKeyListener{_,key,event->if(event.action==KeyEvent.ACTION_DOWN&&key==KeyEvent.KEYCODE_DPAD_DOWN){down();true}else false}
        }
        put(navButton(c.getString(R.string.catalog_site_button,siteName),R.id.tv_site_picker,flat=false){sites()}.apply{
            tag="site-picker"
            setTextSize(TypedValue.COMPLEX_UNIT_PX,u(c,10.5f*fontScale(c)).toFloat())
        },778f,57f,146f,24f)
        for((s,title,id)in tabs){if(!allowed(s))continue
            val label=c.getString(title)
            val b=navButton(label,id){navigate(s)}
            val width=when(s){
                TvScreen.LIVE_TV->56f;TvScreen.HOME->92f;TvScreen.MOVIES->76f;TvScreen.SERIES->72f
                TvScreen.ANIMATION->132f;TvScreen.DISCOVER->108f;TvScreen.LIBRARY->72f;TvScreen.HISTORY->78f;else->72f
            }
            put(b,x,54f,width,32f);navigation[s]=b
            val indicator=View(c).apply{setBackgroundColor(gold);visibility=View.INVISIBLE}
            put(indicator,x,83f,width,1.5f);indicators[s]=indicator
            x+=width+6f
        }
        put(View(c).apply{setBackgroundColor(0xFF263040.toInt())},0f,87f,960f,0.5f)
        return Shell(root,input,navigation,indicators)
    }
}
