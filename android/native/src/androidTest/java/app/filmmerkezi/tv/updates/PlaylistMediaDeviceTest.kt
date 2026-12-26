package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class PlaylistMediaDeviceTest {
    @Test fun cachedMoviesSeriesAndLiveStaySeparateAfterReopening():Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val file=File(context.cacheDir,"media-qa-${UUID.randomUUID()}.json")
        val db=file.nameWithoutExtension+"-playlists.db"
        try {
            val store=UserIptv(context,file)
            val body=buildString{
                append("#EXTM3U\n")
                repeat(1001){append("#EXTINF:-1 group-title=\"Live\",Channel $it\nhttps://media.example.org/$it.m3u8\n")}
                append("#EXTINF:4000 group-title=\"Movies\",Channel 0\nhttps://media.example.org/feature.m3u8\n")
                append("#EXTINF:-1 media-type=\"series\" group-title=\"Series\",Episode\nhttps://media.example.org/episode.m3u8\n")
            }
            store.importFile(store.newList("Mixed QA"),body)
            val reopened=UserIptv(context,file)
            reopened.load()
            for((kind,expected)in listOf(IptvMediaKind.LIVE to 201,IptvMediaKind.VOD to 1,IptvMediaKind.SERIES to 1)){
                val rows=reopened.indexedChannels(null,null,emptyList(),null,emptySet(),201,false,mediaKind=kind)
                assertEquals(expected,rows.size)
                assertTrue(rows.all{it.mediaKind==kind})
                assertEquals(1,reopened.indexedGroups(kind).size)
            }
            val movie=reopened.indexedChannels(null,null,emptyList(),null,emptySet(),1,false,mediaKind=IptvMediaKind.VOD).single()
            reopened.channelPreference(movie,hidden=false,value=true)
            assertTrue(reopened.state.value.favourites.contains(movie.id))
            assertFalse(reopened.state.value.channelFavourites.containsKey(LiveChannels.channelNameKey(movie.name)))
            assertTrue(reopened.indexedChannels(null,null,emptyList(),setOf(movie.id),emptySet(),10,false).isEmpty())
            reopened.remove(reopened.state.value.lists.single().id)
        }finally{
            file.delete();context.deleteDatabase(db)
            val bodies=File(file.parentFile,"$db-bodies");bodies.listFiles()?.forEach{it.delete()};bodies.delete()
        }
    }
}
