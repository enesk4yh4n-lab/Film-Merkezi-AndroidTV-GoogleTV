package app.filmmerkezi.tv.tv

import android.view.View
import android.widget.Button
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HomeResponseProgressTest {
    @Test fun homeKeepsLoadingUntilChildCatalogsFinishAndShowsSiteScope():Unit=runBlocking {
        val f=Settings110Fixture()
        val release=CompletableDeferred<Unit>()
        val base=UpdateTestData.empty()
        fun page()=flow {
            emit(UnifiedPage(emptyList(),emptyMap(),emptyList(),requestedSites=2))
            release.await()
            emit(UnifiedPage(emptyList(),emptyMap(),emptyList(),completedSites=2,requestedSites=2))
        }
        val data=object:TvData by base {
            override fun browse(kind:ContentKind,cursors:Map<String,PageCursor>)=page()
            override fun browseSite(siteId:String,kind:ContentKind,cursors:Map<String,PageCursor>)=page()
            override fun filteredBrowse(siteId:String,query:CatalogQuery,cursors:Map<String,PageCursor>)=page()
            override fun section(siteId:String,section:CatalogSection,cursors:Map<String,PageCursor>)=page()
        }
        try {
            f.start(customData=data)
            f.waitFor{f.activity.feedBusy}
            f.main {
                val sites=f.activity.findViewById<Button>(R.id.tv_site_picker)
                assertEquals(f.activity.getString(R.string.catalog_site_button,f.activity.getString(R.string.tv_all_sites)),sites.text.toString())
            }
            // A frame after the parent's original launch must still report the outstanding children.
            kotlinx.coroutines.delay(350)
            f.main {
                assertTrue(f.activity.feedBusy)
                assertEquals(f.activity.responseSummary(f.activity.catalogResponses(TvScreen.HOME)),f.activity.status.text.toString())
                assertTrue(f.activity.status.text.toString().startsWith(f.activity.getString(R.string.catalog_response_loading,0,0,0).substringBefore('·').trim()))
            }
            f.screenshot("home-sites-loading.png")
            release.complete(Unit)
            f.waitFor{!f.activity.feedBusy}
            f.main {
                assertEquals(f.activity.getString(R.string.catalog_response_summary,
                    f.activity.catalogResponses(TvScreen.HOME).installed.size,
                    f.activity.catalogResponses(TvScreen.HOME).eligible.size),f.activity.status.text.toString())
            }
        } finally {release.complete(Unit);f.close()}
    }
}
