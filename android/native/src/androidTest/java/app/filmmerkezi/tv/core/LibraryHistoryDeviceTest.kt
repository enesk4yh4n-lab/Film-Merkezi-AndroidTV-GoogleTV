package app.filmmerkezi.tv.core

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class LibraryHistoryDeviceTest {
    @Test fun groupingAndRemovalPreserveEpisodeProgressAndSavedItems()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val prefix="history-group-test-"+UUID.randomUUID()
        val database="$prefix.db"
        val hiddenDatabase="$prefix-hidden.db"
        val store=LibraryStore(context,database)
        val visibility=LibraryVisibilityStore(context,hiddenDatabase)
        try {
            for(number in 1..70) {
                val card=Card(ContentRef("fixture","https://fixture.example/show/$number",ContentKind.EPISODE),"Show",
                    seriesIdentity="verified-show",episodeNumber=EpisodeNumber(1,number),
                    seriesRef=ContentRef("fixture","https://fixture.example/show",ContentKind.SERIES))
                store.update(card,listed=number==1,positionMs=number*1000L,durationMs=100000)
            }
            val film=Card(ContentRef("fixture","https://fixture.example/film"),"Film")
            store.update(film,positionMs=12000,durationMs=100000)
            val before=store.records(limit=2000,historyOnly=true)
            assertEquals(71,before.size)
            val groups=LibraryHistory.groups(before)
            assertEquals(2,groups.size)
            val series=groups.single{it.members.size==70}
            val removal=visibility.hide(LibraryView.HISTORY,series.members.map{it.card},series.recent.playbackUpdatedAt)
            val hidden=visibility.snapshot()
            assertEquals(1,LibraryHistory.latest(before.filter{hidden.visible(it,LibraryView.HISTORY)}).size)
            assertEquals(before,store.records(limit=2000,historyOnly=true))
            assertEquals(1,store.records(listedOnly=true).size)
            visibility.undo(removal)
            val restored=visibility.snapshot()
            assertEquals(2,LibraryHistory.latest(before.filter{restored.visible(it,LibraryView.HISTORY)}).size)
        } finally {
            store.close();visibility.close()
            context.deleteDatabase(database);context.deleteDatabase(hiddenDatabase)
        }
    }
}
