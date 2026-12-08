package app.filmmerkezi.tv.tv

import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import app.filmmerkezi.tv.BuildConfig

/** Local QA timing only. Production builds never attach this listener or write logs. */
internal class QaCatalogFrame {
    companion object {
        fun phase(name:String){
            if(BuildConfig.APPLICATION_ID=="app.filmmerkezi.tv.qa")
                android.util.Log.i("FilmCatalogFrame","phase=$name atMs=${SystemClock.elapsedRealtime()} pid=${android.os.Process.myPid()}")
        }
    }
    private var scheduled=false
    fun observe(view:View,hasCards:Boolean){
        if(BuildConfig.APPLICATION_ID!="app.filmmerkezi.tv.qa"||scheduled||!hasCards)return
        scheduled=true
        view.post{
            var emitted=false
            val observer=view.viewTreeObserver
            val listener=object:ViewTreeObserver.OnDrawListener{
                override fun onDraw(){
                    if(emitted||!view.isShown)return
                    emitted=true
                    android.util.Log.i("FilmCatalogFrame","firstCatalogAtMs=${SystemClock.elapsedRealtime()} pid=${android.os.Process.myPid()}")
                    view.post{if(observer.isAlive)observer.removeOnDrawListener(this)}
                }
            }
            if(observer.isAlive){observer.addOnDrawListener(listener);view.invalidate()}
        }
    }
}
