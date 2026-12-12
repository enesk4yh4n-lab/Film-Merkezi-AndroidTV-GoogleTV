package app.filmmerkezi.tv.tv

import android.app.Activity
import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import app.filmmerkezi.tv.R

internal object SupportQr {
    private const val address = "buymeacoffee.com/enesk4yh4n"

    fun dialog(activity: Activity) = ClassicDialog.Builder(activity)
        .header(content(activity, standalone = true))
        .setPositiveButton(R.string.tv_back, null)
        .show()

    fun content(context: Context, standalone: Boolean = false): LinearLayout {
        fun size(value: Float) = ClassicUi.u(context, value)
        val side = size(if (standalone) 144f else 120f)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            isFocusable = false
            val title = ClassicUi.text(context, context.getString(R.string.support_coffee), 19f, ClassicUi.gold, true)
            addView(title, LinearLayout.LayoutParams(-2, -2))
            addView(ImageView(context).apply {
                tag = "support:qr"
                setImageResource(R.drawable.support_qr)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = context.getString(R.string.support_qr_description)
            }, LinearLayout.LayoutParams(side, side).apply { topMargin = size(8f) })
            val hint = if (standalone) address else context.getString(R.string.support_scan)
            addView(ClassicUi.text(context, hint, 11f, ClassicUi.muted),
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = size(6f) })
        }
    }
}
