package app.filmmerkezi.tv.tv

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.*
import app.filmmerkezi.tv.R

/** Detail loading/error belongs to the page, never to the poster grid. */
internal class DetailStatusView(context:Context,title:String,failed:Boolean,message:String,
    retry:()->Unit,back:()->Unit):LinearLayout(context) {
    val primary:View
    init{
        fun u(v:Float)=ClassicUi.u(context,v)
        orientation=VERTICAL;tag="detail:status";setPadding(u(24f),u(22f),u(24f),u(22f))
        background=ClassicUi.shape(context,0xFF142234.toInt(),7f,0xFF344258.toInt())
        val row=LinearLayout(context).apply{gravity=Gravity.CENTER_VERTICAL}
        row.addView(ImageView(context).apply{setImageResource(R.drawable.classic_logo)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LayoutParams(u(58f),u(58f)).apply{marginEnd=u(20f)})
        val copy=LinearLayout(context).apply{orientation=VERTICAL}
        copy.addView(ClassicUi.text(context,title,21f,bold=true).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END})
        copy.addView(ClassicUi.text(context,context.getString(if(failed)R.string.detail_load_failed else R.string.detail_loading_title),13f,ClassicUi.gold)
            .apply{tag="detail:state-title"},LayoutParams(-1,-2).apply{topMargin=u(8f)})
        copy.addView(ClassicUi.text(context,message,11f,ClassicUi.muted).apply{maxLines=3},LayoutParams(-1,-2).apply{topMargin=u(5f)})
        row.addView(copy,LayoutParams(0,-2,1f));addView(row,LayoutParams(-1,-2))
        if(!failed)addView(ProgressBar(context,null,android.R.attr.progressBarStyleHorizontal).apply{
            isIndeterminate=true;tag="detail:loading";isFocusable=false
            indeterminateTintList=android.content.res.ColorStateList.valueOf(ClassicUi.gold)
        },LayoutParams(-1,u(3f)).apply{topMargin=u(20f)})
        val actions=LinearLayout(context).apply{gravity=Gravity.START;orientation=HORIZONTAL}
        if(failed)actions.addView(ClassicUi.button(context,context.getString(R.string.tv_retry),goldFill=true,action=retry)
            .apply{tag="detail:retry"},LayoutParams(-2,u(34f)).apply{marginEnd=u(10f)})
        val returnButton=ClassicUi.button(context,context.getString(R.string.tv_back),action=back).apply{tag="detail:back"}
        actions.addView(returnButton,LayoutParams(-2,u(34f)))
        ClassicDirections.horizontal(actions)
        addView(actions,LayoutParams(-1,-2).apply{topMargin=u(20f)})
        primary=if(failed)actions.getChildAt(0)else returnButton
    }
}
