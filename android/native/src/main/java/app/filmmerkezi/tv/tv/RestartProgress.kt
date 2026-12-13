package app.filmmerkezi.tv.tv

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import app.filmmerkezi.tv.R

internal object RestartProgress {
    fun content(activity: Activity): LinearLayout {
        fun size(value: Float) = ClassicUi.u(activity, value)
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(size(28f), size(24f), size(28f), size(24f))
            background = ClassicUi.shape(activity, 0xFF142233.toInt(), 8f, 0xFF344258.toInt())
            addView(ProgressBar(activity).apply {
                isIndeterminate = true
                indeterminateTintList = ColorStateList.valueOf(ClassicUi.gold)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(size(36f), size(36f)))
            addView(ClassicUi.text(activity, activity.getString(R.string.updates_restarting), 18f, bold = true).apply {
                gravity = Gravity.CENTER
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = size(14f) })
        }
    }

    fun show(activity: Activity): Dialog = Dialog(activity).apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(content(activity))
        setCancelable(false)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.62f)
            setGravity(Gravity.CENTER)
        }
        show()
        window?.setLayout(ClassicUi.u(activity, 310f), WindowManager.LayoutParams.WRAP_CONTENT)
    }
}
