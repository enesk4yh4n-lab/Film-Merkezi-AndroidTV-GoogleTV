package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class SuppliedPlaylistImportTest {
    @Test fun suppliedListsParsePersistAndReopenWithHttpAndHeaders():Unit=runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation()
        val context=ins.targetContext
        val input=File(requireNotNull(InstrumentationRegistry.getArguments().getString("playlistInputDir")))
        assertTrue("Input directory unavailable: $input; app=${context.packageName}; own=${context.getExternalFilesDir(null)}",input.isDirectory)
        val report=JSONArray()
        for(source in input.listFiles().orEmpty().filter{it.extension.lowercase() in setOf("m3u","m3u8")}.sortedBy{it.name}) {
            val disk=File(context.cacheDir,"supplied-${UUID.randomUUID()}.json")
            val store=UserIptv(context,disk)
            val list=store.newList(source.nameWithoutExtension)
            try {
                val body=source.readText(Charsets.UTF_8)
                val parsed=UserIptvParser.playlist(body,list.id,list.name)
                store.importFile(list,body)
                val reopened=UserIptv(context,disk);reopened.load()
                val saved=reopened.state.value.lists.single()
                val counts=JSONObject()
                for(kind in IptvMediaKind.entries) {
                    val expected=parsed.channels.filter{it.mediaKind==kind}
                    val rows=if(saved.indexed)reopened.indexedChannels(null,null,emptyList(),null,emptySet(),30_001,false,mediaKind=kind)
                        else UserIptvParser.playlist(saved.playlist,list.id,list.name).channels.filter{it.mediaKind==kind}
                    assertEquals(source.name+" "+kind,expected.size,rows.size)
                    assertEquals(expected.map{it.id},rows.map{it.id})
                    expected.zip(rows).forEach{(before,after)->assertEquals(before.requestHeaders,after.requestHeaders)}
                    counts.put(kind.name,rows.size)
                }
                report.put(JSONObject().put("file",source.name).put("inputBytes",source.length()).put("parsed",parsed.channels.size)
                    .put("http",parsed.channels.count{it.url.startsWith("http://")}).put("withHeaders",parsed.channels.count{it.requestHeaders.isNotEmpty()})
                    .put("indexed",saved.indexed).put("mediaKinds",counts).put("persistedAndReopened",true))
                reopened.remove(list.id)
            }finally {disk.delete();context.deleteDatabase(disk.nameWithoutExtension+"-playlists.db");context.deleteDatabase(disk.nameWithoutExtension+"-channels.db")}
        }
        assertEquals("All five supplied files must be tested",5,report.length())
        File(context.getExternalFilesDir(null),"supplied-playlist-import.json").writeText(report.toString(2))
    }
}
