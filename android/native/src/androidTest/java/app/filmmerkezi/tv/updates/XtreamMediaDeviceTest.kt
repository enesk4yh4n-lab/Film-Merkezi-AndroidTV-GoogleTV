package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class XtreamMediaDeviceTest {
    @Test fun oldLiveCacheUpgradesWithoutChangingIdentityOrPreferences() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        for(version in 1..2) {
            val name="xtream-upgrade-${UUID.randomUUID()}.db"
            val path=context.getDatabasePath(name)
            path.parentFile!!.mkdirs()
            val key=LiveChannels.channelNameKey("QA TRT")
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(path,null).use{db->
                db.execSQL("CREATE TABLE category(owner TEXT NOT NULL,id TEXT NOT NULL,title TEXT NOT NULL,updated INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(owner,id))")
                db.execSQL("CREATE TABLE channel(owner TEXT NOT NULL,category TEXT NOT NULL,stream TEXT NOT NULL,stable TEXT NOT NULL,name TEXT NOT NULL,searchable TEXT NOT NULL,guide TEXT NOT NULL,logo TEXT NOT NULL,position INTEGER NOT NULL"+
                    (if(version==2)",channel_key TEXT NOT NULL" else "")+",PRIMARY KEY(owner,category,stream),FOREIGN KEY(owner,category) REFERENCES category(owner,id) ON DELETE CASCADE)")
                if(version==2)db.execSQL("CREATE INDEX channel_group_identity ON channel(owner,channel_key)")
                db.execSQL("INSERT INTO category VALUES ('owner','1','QA category',123)")
                val values=android.content.ContentValues().apply {
                    put("owner","owner");put("category","1");put("stream","42");put("stable","legacy-identity")
                    put("name","QA TRT");put("searchable","qa trt");put("guide","guide-id");put("logo","");put("position",0)
                    if(version==2)put("channel_key",key)
                }
                db.insertOrThrow("channel",null,values);db.version=version
            }
            val cache=XtreamChannelCache(context,name)
            try {
                val list=IptvList("list","QA account","https://xtream.example.org/","","",0,
                    xtream=XtreamAccount("qa-user","qa-secret"),xtreamCacheKey="owner")
                val row=cache.channels(listOf(list),null,emptyList(),null,emptySet(),10).single()
                assertEquals("legacy-identity",row.id);assertEquals("QA TRT",row.name)
                assertEquals("guide-id",row.tvgId)
                assertEquals(3,cache.readableDatabase.version)
                assertEquals(listOf(row),cache.channels(listOf(list),null,emptyList(),setOf(row.id),emptySet(),10))
                assertTrue(cache.channels(listOf(list),null,emptyList(),null,setOf(row.id),10).isEmpty())
                assertTrue(cache.channels(listOf(list),null,emptyList(),null,emptySet(),10,mediaKind=IptvMediaKind.VOD).isEmpty())
            }finally{cache.close();context.deleteDatabase(name)}
        }
    }
    @Test fun matchingCategoryAndStreamIdsStaySeparateAcrossKindsAndReopen():Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val file=File(context.cacheDir,"xtream-media-${UUID.randomUUID()}.json")
        val calls=mutableListOf<String>()
        val store=UserIptv(context,file,readXtreamCategory={_,_,id->
            calls.add(id);listOf(XtreamChannelCache.Entry("42","Shared title","","","mkv"))
        })
        try {
            val list=store.newList("Mixed account").copy(address="https://xtream.example.org/",xtream=XtreamAccount("qa-user","qa-secret"))
            store.saveIndexed(list,listOf(XtreamIptv.Category("1","Shared category"),XtreamIptv.Category("vod:1","Shared category"),XtreamIptv.Category("series:1","Shared category")))
            for(kind in IptvMediaKind.entries)assertTrue(store.loadXtreamGroup("Shared category",list.name,false,kind))
            assertEquals(listOf("1","vod:1","series:1"),calls)
            val reopened=UserIptv(context,file);reopened.load()
            val identities=mutableSetOf<String>()
            for(kind in IptvMediaKind.entries){
                val row=reopened.indexedChannels(null,null,emptyList(),null,emptySet(),10,false,mediaKind=kind).single()
                assertEquals(kind,row.mediaKind);identities.add(row.id)
                assertEquals(1,reopened.indexedGroups(kind).size)
                when(kind){
                    IptvMediaKind.LIVE->assertTrue(row.url.contains("/live/qa-user/qa-secret/42.m3u8"))
                    IptvMediaKind.VOD->assertTrue(row.url.contains("/movie/qa-user/qa-secret/42.mkv"))
                    IptvMediaKind.SERIES->{assertEquals("42",row.xtreamSeriesId);assertTrue(row.url.isEmpty())}
                }
            }
            assertEquals(3,identities.size)
            assertFalse(file.readText().contains("qa-secret"))
            reopened.remove(list.id)
        }finally{context.deleteDatabase(file.nameWithoutExtension+"-channels.db");file.delete()}
    }
}
