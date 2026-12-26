package app.filmmerkezi.tv.tv

import app.filmmerkezi.tv.core.Sites
import app.filmmerkezi.tv.settings.AppSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlaybackExitUiTest {
    @Test fun discardLeavesThePlayerAndReturnsToVisibleContent()=runBlocking {
        val f=Settings110Fixture();val original=Sites.all
        try{
            Sites.installed(Sites.defaults.filter{it.id==f.card.ref.siteId})
            f.start(AppSettings(entry="RESTART"));f.play()
            f.main{f.activity.onBackPressed()}
            f.waitFor{f.activity.classicOverlayForTest()?.showing==true}
            f.main{f.activity.classicOverlayForTest()!!.select("discard")}
            f.waitFor{f.activity.snapshotForUiTest().isNull("playingTitle")&&f.tag(f.card.workId)?.isShown==true}
            f.main{
                assertEquals("SERIES",f.activity.snapshotForUiTest().getString("screen"))
                assertTrue(f.tag(f.card.workId).isShown)
                assertFalse(f.activity.snapshotForUiTest().optBoolean("exit"))
            }
        }finally{f.close();Sites.installed(original)}
    }
}
