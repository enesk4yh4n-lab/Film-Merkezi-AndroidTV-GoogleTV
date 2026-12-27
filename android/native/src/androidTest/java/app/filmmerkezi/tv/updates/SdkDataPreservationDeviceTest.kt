package app.filmmerkezi.tv.updates

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Actual default QA databases, not a pretend library field in distribution JSON. */
class SdkDataPreservationDeviceTest {
    @Test fun expandingTheInstalledSdkSetPreservesWorkLibraryAndManualMarks()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".qa"))
        val external=checkNotNull(context.getExternalFilesDir(null))
        val folder=File(external,"services-publication-current-scope-v2-candidate")
        val suffix=UUID.randomUUID().toString()
        val raw=Card(ContentRef("p002","https://puhutv.com/sdk-qa-preservation-$suffix",ContentKind.SERIES),"SDK QA korunacak kayıt $suffix")
        val card=WorkStore(context).use{it.item(raw).card}
        check(card.workId.isNotBlank())
        val key=ContentIdentity.key(card)
        val number=EpisodeNumber(1,2)
        val episode=Episode(raw.copy(ref=ContentRef("p002",raw.ref.pageUrl+"-episode",ContentKind.EPISODE)),card.ref,number)
        fun database(name:String)=SQLiteDatabase.openDatabase(context.getDatabasePath(name).path,null,SQLiteDatabase.OPEN_READWRITE)
        fun manualMark()=database("film-series.db").use{db->
            db.rawQuery("SELECT watched,manual,updated FROM marks WHERE work=? AND episode=?",arrayOf(key,"1:2")).use{r->
                check(r.moveToFirst());listOf(r.getLong(0),r.getLong(1),r.getLong(2))
            }
        }
        fun preference()=database("film-playback-preferences.db").use{db->
            db.rawQuery("SELECT payload,updated FROM overrides WHERE work=?",arrayOf(card.workId)).use{r->
                check(r.moveToFirst());r.getString(0) to r.getLong(1)
            }
        }
        try {
            LibraryStore(context).use{it.update(card,listed=true,positionMs=42000,durationMs=120000)}
            SeriesTrackingStore(context).use{it.follow(card,listOf(episode),true);it.mark(card,listOf(number),true,manual=true)}
            // Existing preference schema, avoiding private release-optimized UI classes.
            SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("film-playback-preferences.db"),null).use{db->
                db.execSQL("CREATE TABLE IF NOT EXISTS overrides(work TEXT PRIMARY KEY,payload TEXT NOT NULL,updated INTEGER NOT NULL)")
                db.execSQL("INSERT INTO overrides(work,payload,updated) VALUES(?,?,?)",arrayOf<Any>(card.workId,"{\"audio\":\"tr\",\"text\":\"tr\",\"height\":720}",System.currentTimeMillis()))
                if(db.version==0)db.version=1
            }
            val before=LibraryStore(context).use{it.records(limit=2000).single{r->r.card.workId==card.workId}}
            val beforeSeries=SeriesTrackingStore(context).use{it.state(card)}
            val beforeMark=manualMark();val beforePreference=preference()
            assertEquals(listOf(1L,1L),beforeMark.take(2))
            PilotWorkerTest().withSet(folder=folder){client->
                val manager=DistributionManager.get(context)
                val snapshot=manager.store.snapshot()
                val modules=PluginInventory.modules(snapshot.getJSONObject("packages"))
                val plan=modules.values.map{entry->
                    val stored=snapshot.getJSONObject("packages").getJSONObject(entry.key)
                    PackageInstaller.Candidate(snapshot.getJSONObject("repositories").getJSONObject(entry.repo),entry.module,
                        stored.getString("manifest").toByteArray(Charsets.UTF_8),stored.getString("signature"))
                }
                val first=modules.values.single{it.module.id=="p002"}
                manager.store.commit{it.put("packages",JSONObject().put(first.key,snapshot.getJSONObject("packages").get(first.key)));it.remove("pending");it.remove("previous")}
                ModuleRuntime.register(manager.store.snapshot())
                val installer=PackageInstaller(manager)
                installer.beginJob(plan)
                for(entry in plan){
                    val file=File(manager.store.directory,"objects/${entry.manifest.hash}.jar")
                    if(!file.exists())file.outputStream().use{out->check(file.setReadOnly());out.write(File(folder,entry.manifest.artifact).readBytes())}
                }
                installer.downloadJob{};installer.stageReady(requireAll=true);installer.activate()
                manager.store.commit{it.remove("needsBoot");it.put("bootPending",true)}
                ModuleRuntime.register(manager.store.snapshot());client.verifyBoot()
                assertEquals(16,manager.inventory().providers.size)
                assertEquals(before,LibraryStore(context).use{it.records(limit=2000).single{r->r.card.workId==card.workId}})
                assertEquals(card.workId,WorkStore(context).use{it.item(raw).card.workId})
                assertEquals(beforeSeries,SeriesTrackingStore(context).use{it.state(card)})
                assertEquals(beforeMark,manualMark());assertEquals(beforePreference,preference())
                File(external,"sdk-data-preservation-api${android.os.Build.VERSION.SDK_INT}.json").writeText(JSONObject()
                    .put("api",android.os.Build.VERSION.SDK_INT).put("workIdPreserved",true).put("listedPreserved",true)
                    .put("positionMs",before.positionMs).put("durationMs",before.durationMs).put("manualMarkPreserved",true)
                    .put("followingPreserved",true).put("playbackPreferencePreserved",true).put("providerCount",16)
                    .put("actualInstallerActivation",true).put("productionDataTouched",false).toString(2))
            }
        } finally {
            // Delete only the unique synthetic rows created above, retaining all pre-test QA rows.
            for(name in listOf("film-library.db","film-series.db","film-playback-preferences.db","film-works.db")) {
                if(!context.getDatabasePath(name).exists())continue
                database(name).use{db->db.beginTransaction();try{
                    when(name){
                        "film-library.db"->db.delete("library","identity=?",arrayOf(key))
                        "film-series.db"->{db.delete("marks","work=?",arrayOf(key));db.delete("series","work=?",arrayOf(key))}
                        "film-playback-preferences.db"->db.delete("overrides","work=?",arrayOf(card.workId))
                        else->{
                            db.execSQL("DELETE FROM tokens WHERE source IN (SELECT source FROM sources WHERE work=?)",arrayOf(card.workId))
                            db.delete("sources","work=?",arrayOf(card.workId));db.delete("works","id=?",arrayOf(card.workId))
                        }
                    };db.setTransactionSuccessful()
                }finally{db.endTransaction()}}
            }
        }
    }
}
