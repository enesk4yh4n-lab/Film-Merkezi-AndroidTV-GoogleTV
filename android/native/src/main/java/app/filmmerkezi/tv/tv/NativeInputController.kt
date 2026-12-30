package app.filmmerkezi.tv.tv

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.view.*
import android.webkit.WebView
import android.widget.EditText
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.settings.InputMode
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal object InputModes {
    val values=listOf(InputMode.REMOTE,InputMode.TOUCH,InputMode.AUTO)
    fun label(context:Context,mode:InputMode)=context.getString(when(mode){
        InputMode.REMOTE->R.string.input_remote
        InputMode.TOUCH->R.string.input_touch
        InputMode.AUTO->R.string.input_auto
    })
    fun install(activity:Activity,window:Window?) {
        if(window!=null)(activity as? TvActivity)?.inputController?.install(window)
    }
    fun origin(activity:Activity):View?=(activity as? TvActivity)?.inputController?.origin(activity.window)?:activity.currentFocus
    fun anchor(activity:Activity,window:Window?,view:View) {
        if(window!=null)(activity as? TvActivity)?.inputController?.anchor(window,view)
    }
}

/** Same native views and click handlers. No generated clicks or replacement phone layout. */
internal class NativeInputController(private val mode:()->InputMode):AutoCloseable {
    private val bindings=mutableListOf<WeakReference<Binding>>()
    private var selectedMode=mode()
    private var lastTouch=selectedMode==InputMode.TOUCH
    internal val touchPreferred get()=mode()!=InputMode.REMOTE&&lastTouch

    fun install(window:Window) {
        if(window.callback is Binding)return
        bindings.removeAll{it.get()==null}
        val binding=Binding(window,window.callback)
        window.callback=binding
        bindings.add(WeakReference(binding))
    }

    fun refresh() {
        val selected=mode()
        if(selected!=selectedMode) {
            if(selected==InputMode.TOUCH)lastTouch=true
            if(selected==InputMode.REMOTE)lastTouch=false
            selectedMode=selected
        }
        bindings.mapNotNull{it.get()}.forEach{it.apply(touchPreferred)}
    }
    fun origin(window:Window):View?=bindings.mapNotNull{it.get()}.firstOrNull{it.window===window}?.origin()
    fun anchor(window:Window,view:View) {bindings.mapNotNull{it.get()}.firstOrNull{it.window===window}?.anchor(view)}

    private inner class Binding(val window:Window,val original:Window.Callback):Window.Callback by original {
        private val changed=WeakHashMap<View,Boolean>()
        private var lastFocus=WeakReference<View>(null)
        private var touching=false
        fun anchor(view:View){lastFocus=WeakReference(view)}
        fun origin():View?=if(touchPreferred)lastFocus.get()?.takeIf{it.isAttachedToWindow&&it.isShown} else window.decorView.findFocus()
        private val touchModeListener=ViewTreeObserver.OnTouchModeChangeListener { inTouchMode ->
            // Android may consume the very first DPAD DOWN while leaving touch mode,
            // before Window.Callback sees it. Restore focus at that platform transition.
            if(!inTouchMode&&touching) {
                lastTouch=false
                apply(false)
                if(window.decorView.hasWindowFocus())restoreFocus()
            }
        }
        init {window.decorView.viewTreeObserver.addOnTouchModeChangeListener(touchModeListener)}

        private fun restoreFocus() {
            if(window.decorView.findFocus() !is EditText)
                lastFocus.get()?.takeIf{it.isAttachedToWindow&&it.isShown&&it.isEnabled&&it.isFocusable}?.requestFocus()
        }

        fun apply(touch:Boolean) {
            val root=window.decorView
            if(touch) {
                if(!touching)lastFocus=WeakReference(root.findFocus())
                fun visit(view:View) {
                    // Text fields keep their keyboard/cursor semantics; web content owns its input.
                    if(view is EditText||view is WebView)return
                    if(view.isClickable&&view.isFocusableInTouchMode) {
                        changed[view]=true
                        view.isFocusableInTouchMode=false
                    }
                    if(view is ViewGroup)for(i in 0 until view.childCount)visit(view.getChildAt(i))
                }
                visit(root)
                root.findFocus()?.takeIf{it !is EditText&&changed.containsKey(it)}?.clearFocus()
            } else {
                changed.keys.toList().forEach{if(it.isFocusable)it.isFocusableInTouchMode=true}
                changed.clear()
            }
            touching=touch
        }

        override fun dispatchTouchEvent(event:MotionEvent):Boolean {
            if(event.actionMasked==MotionEvent.ACTION_DOWN) {
                lastTouch=true
                // Runs before DOWN is delivered, so the first tap activates the actual hit view.
                apply(touchPreferred)
                if(touchPreferred) {
                    val bounds=Rect()
                    fun hit(view:View):View? {
                        if(!view.isShown||!view.getGlobalVisibleRect(bounds)||!bounds.contains(event.rawX.toInt(),event.rawY.toInt()))return null
                        if(view is ViewGroup&&view !is WebView)for(i in view.childCount-1 downTo 0)hit(view.getChildAt(i))?.let{return it}
                        return view.takeIf{it.isClickable&&it.isEnabled&&it.isFocusable}
                    }
                    hit(window.decorView)?.let{lastFocus=WeakReference(it)}
                }
            }
            return original.dispatchTouchEvent(event)
        }

        override fun dispatchKeyEvent(event:KeyEvent):Boolean {
            if(event.action==KeyEvent.ACTION_DOWN&&event.keyCode in navigationKeys) {
                lastTouch=false
                // Physical keys remain usable even with an explicitly selected touch preference.
                val returnFocus=touching
                apply(false)
                if(returnFocus)restoreFocus()
            }
            return original.dispatchKeyEvent(event)
        }

        override fun onWindowFocusChanged(hasFocus:Boolean) {
            original.onWindowFocusChanged(hasFocus)
            if(hasFocus&&touchPreferred)apply(true)
        }

        fun close() {
            apply(false)
            window.decorView.viewTreeObserver.takeIf{it.isAlive}?.removeOnTouchModeChangeListener(touchModeListener)
            if(window.callback===this)window.callback=original
        }
    }

    override fun close() {bindings.mapNotNull{it.get()}.forEach{it.close()};bindings.clear()}

    private companion object {
        val navigationKeys=setOf(KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT,KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER,KeyEvent.KEYCODE_TAB,KeyEvent.KEYCODE_BACK)
    }
}
