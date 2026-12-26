package app.filmmerkezi.tv.updates

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PlaylistHeadersMigrationTest {
 @Test fun versionTwoKeepsExistingChannelsAndAddsEmptyHeaders() {
  val context=InstrumentationRegistry.getInstrumentation().targetContext
  val name="playlist-migration-${UUID.randomUUID()}.db"
  val path=context.getDatabasePath(name);path.parentFile!!.mkdirs()
  try {
   SQLiteDatabase.openOrCreateDatabase(path,null).use{db->
    db.execSQL("""CREATE TABLE entry(owner TEXT NOT NULL,position INTEGER NOT NULL,stable TEXT NOT NULL,
      name TEXT NOT NULL,searchable TEXT NOT NULL,category TEXT NOT NULL,guide TEXT NOT NULL,
      logo TEXT NOT NULL,url TEXT NOT NULL,event INTEGER NOT NULL,channel_key TEXT NOT NULL,
      kind TEXT NOT NULL DEFAULT 'LIVE',PRIMARY KEY(owner,position))""")
    db.execSQL("INSERT INTO entry VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",arrayOf<Any>("owner",0,"stable-id","TRT 1","trt 1","Ulusal","trt1","","https://media.example.org/live.m3u8",0,"trt1","LIVE"))
    db.version=2
   }
   val cache=PlaylistChannelCache(context,context.cacheDir,name)
   try {
    val db=cache.readableDatabase;assertEquals(3,db.version)
    db.rawQuery("SELECT stable,name,kind,request_headers FROM entry",null).use{row->
     assertEquals(1,row.count);assertTrue(row.moveToFirst())
     assertEquals("stable-id",row.getString(0));assertEquals("TRT 1",row.getString(1))
     assertEquals("LIVE",row.getString(2));assertEquals("{}",row.getString(3))
    }
   }finally {cache.close()}
  } finally {context.deleteDatabase(name)}
 }
}
