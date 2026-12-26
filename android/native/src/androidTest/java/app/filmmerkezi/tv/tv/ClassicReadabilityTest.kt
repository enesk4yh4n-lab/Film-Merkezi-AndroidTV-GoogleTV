package app.filmmerkezi.tv.tv

import android.view.View
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.settings.AppSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ClassicReadabilityTest {
    @Test fun normalAndLargeTextKeepHeaderAndSearchTypesReachable()=runBlocking {
        val sites=Sites.all
        try{
            Sites.installed(Sites.defaults.filter{it.id in setOf("filmcibaba","diziboxum")})
            for(large in listOf(false,true)){
                val f=Settings110Fixture()
                try{
                    f.start(AppSettings(largeText=large),RemoteAuditData())
                    f.main{
                        for(id in listOf(R.id.tv_nav_home,R.id.tv_nav_movies,R.id.tv_nav_series,R.id.tv_nav_animation,R.id.tv_nav_drama_short)){
                            val view=f.activity.findViewById<View>(id)
                            assertTrue(view.isShown);assertTrue(view.requestFocus());assertTrue(view.hasFocus())
                            assertTrue(view.width>0);assertTrue(view.height>0)
                        }
                        f.activity.findViewById<View>(R.id.tv_nav_home).performClick()
                    }
                    f.screenshot("classic-${if(large)"large"else"normal"}-${f.context.resources.displayMetrics.widthPixels}.png")
                }finally{f.close()}
            }
        }finally{Sites.installed(sites)}
    }
}
