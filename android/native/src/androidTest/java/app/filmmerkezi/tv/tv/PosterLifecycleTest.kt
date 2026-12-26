package app.filmmerkezi.tv.tv

import android.widget.ImageView
import app.filmmerkezi.tv.core.*
import com.bumptech.glide.Glide
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PosterLifecycleTest {
    @Test fun returningGridReusesUnboundHoldersAndClicksCurrentContent()=runBlocking {
        val f=Settings110Fixture();val previous=Sites.all
        try{
            Sites.installed(Sites.defaults.filter{it.id=="filmcibaba"})
            f.start(customData=RemoteAuditData().apply{includeRecords=false})
            fun movies()=f.main{f.activity.findViewById<android.view.View>(app.filmmerkezi.tv.R.id.tv_nav_movies).performClick()}
            movies();f.waitFor{f.tag("work:remote-movie-1")!=null}
            val old=mutableSetOf<android.view.View>()
            f.main{for(i in 1..3)f.tag("work:remote-movie-$i")?.let(old::add)}
            f.main{f.activity.findViewById<android.view.View>(app.filmmerkezi.tv.R.id.tv_nav_home).performClick()}
            movies();f.waitFor{f.tag("work:remote-movie-1")!=null}
            f.main{
                assertTrue((1..3).mapNotNull{f.tag("work:remote-movie-$it")}.any{it in old})
                f.tag("work:remote-movie-1")!!.performClick()
            }
            f.waitFor{f.activity.findViewById<android.view.View>(app.filmmerkezi.tv.R.id.tv_play_action)!=null}
            f.main{assertEquals("DETAIL",f.activity.snapshotForUiTest().getString("screen"))}
        }finally{f.close();Sites.installed(previous)}
    }
    @Test fun emptyArtReusesLogoAndClearsPreviousImageRequest()=runBlocking {
        val f=Settings110Fixture()
        try{
            f.start(customData=RemoteAuditData().apply{includeRecords=false})
            f.main{
                val image=ImageView(f.activity)
                val card=Card(ContentRef("filmcibaba","https://filmizle.ink/poster-test/",ContentKind.MOVIE),"Logo")
                Posters.load(image,card,123,152)
                val logo=image.drawable
                assertNotNull(logo)
                assertNull(image.getTag(com.bumptech.glide.R.id.glide_custom_view_target_tag))
                repeat(30){Posters.load(image,card,123,152)}
                assertSame(logo,image.drawable)
                Posters.load(image,card,246,304)
                assertNotSame(logo,image.drawable)
                Glide.with(f.activity).load(app.filmmerkezi.tv.R.drawable.classic_logo).into(image)
                assertNotNull(image.getTag(com.bumptech.glide.R.id.glide_custom_view_target_tag))
                Posters.load(image,card,123,152)
                assertNull(image.getTag(com.bumptech.glide.R.id.glide_custom_view_target_tag))
                assertNotNull(image.drawable)
            }
        }finally{f.close()}
    }
}
