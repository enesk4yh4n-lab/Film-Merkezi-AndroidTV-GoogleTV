package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class IptvKindSyncDeviceTest {
    @Test fun persistentOverridesReclassifyCachedRowsAndBackgroundWorkOutlivesAwaiter():Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val disk=File(context.cacheDir,"kind-sync-${UUID.randomUUID()}.json")
        val store=UserIptv(context,disk,fetch={_,_->error("No network expected")})
        val body="#EXTM3U\n#EXTINF:-1,Film\nhttps://example.org/v/1\n#EXTINF:-1,Bölüm\nhttps://example.org/v/2\n"
        try {
            val input=store.newList("QA film").copy(importKind=IptvMediaKind.VOD)
            val task=store.beginFileImport(input,body.toByteArray().size.toLong()){body.byteInputStream()}
            val ui=launch {task.await()};ui.cancelAndJoin()
            task.await()
            assertFalse(task.isCancelled)
            assertEquals(100,store.fileSyncProgress.value.getValue(input.id).percent)
            assertEquals(2,store.fileSyncProgress.value.getValue(input.id).records)
            suspend fun rows(kind:IptvMediaKind)=store.indexedChannels(null,null,emptyList(),null,emptySet(),10,false,mediaKind=kind)
            assertTrue(rows(IptvMediaKind.LIVE).isEmpty())
            val ids=rows(IptvMediaKind.VOD).map{it.id};assertEquals(2,ids.size)
            val saved=store.state.value.lists.single()
            store.toggle(ids.first(),false)
            store.beginListSync(saved.copy(importKind=IptvMediaKind.SERIES)).await()
            assertTrue(rows(IptvMediaKind.VOD).isEmpty());assertEquals(ids,rows(IptvMediaKind.SERIES).map{it.id})
            val reopened=UserIptv(context,disk);reopened.load()
            assertEquals(IptvMediaKind.SERIES,reopened.state.value.lists.single().importKind)
            assertTrue(ids.first() in reopened.state.value.favourites)
            store.save(store.state.value.lists.single().copy(importKind=null))
            assertTrue(rows(IptvMediaKind.SERIES).isEmpty());assertEquals(ids,rows(IptvMediaKind.LIVE).map{it.id})
        } finally {
            store.state.value.lists.forEach{store.remove(it.id)}
            disk.delete();context.deleteDatabase(disk.nameWithoutExtension+"-playlists.db")
        }
    }
}
