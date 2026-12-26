package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.toList
import org.json.JSONObject
import org.junit.Test
import java.io.File

/** Opt-in cache seed for process-cold measurements; all content is explicitly synthetic. */
class CachedStartupFixtureTest {
    @Test fun seed()=runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation();val context=ins.targetContext
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("seedStartup")=="yes")
        check(context.packageName=="app.filmmerkezi.tv.qa")
        P022LocalUpdateTest.apply(stageOnly=true)
        val manager=DistributionManager(context)
        val installer=PackageInstaller(manager);installer.stageReady(requireAll=true);installer.activate()
        ModuleRuntime.prepare(context);PluginWorkerClient(context,DistributionManager.get(context)).verifyBoot()
        val original=PluginGateway.remote
        val database=context.getDatabasePath("film-works.db")
        val backup=File(context.filesDir,"startup-original.db")
        if(database.exists())database.copyTo(backup,overwrite=true)
        val prefs=context.getSharedPreferences("interface-preferences",0)
        val saved=JSONObject().put("configured",prefs.getBoolean("configured",false)).put("style",prefs.getString("style",null)?:JSONObject.NULL)
        File(context.filesDir,"startup-fixture.json").writeText(saved.toString())
        prefs.edit().putBoolean("configured",true).putString("style","classic").commit()
        val works=WorkStore(context)
        try{
            PluginGateway.remote={id,_,operation,payload->
                check(operation in setOf("browse","parseList"))
                val kind=if(payload.optString("kind")=="MOVIE")ContentKind.MOVIE else ContentKind.SERIES
                PluginWire.page(CatalogPage((1..2).map{n->Card(ContentRef(id,Sites.get(id).base+"/qa-startup/$kind/$n/",kind),
                    "QA kayıtlı içerik ${Sites.displayCode(id)} $n",year=2020+n)}))
            }
            val net=object:WebTransport{override suspend fun request(request:WebRequest)=WebResponse(request.url,"<main></main>",200)}
            val repo=CatalogRepository(net,works,snapshots=CatalogSnapshots(File(context.filesDir,"catalog"),File(context.cacheDir,"catalog-pages-v1")))
            repo.observeBrowse(ContentKind.MOVIE).toList();repo.observeBrowse(ContentKind.SERIES).toList()
            CatalogSection.entries.forEach{repo.observeSection(it).toList()}
        }finally{PluginGateway.remote=original;works.close()}
    }
    @Test fun cleanup()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("cleanupStartup")=="yes")
        check(context.packageName=="app.filmmerkezi.tv.qa")
        CatalogSnapshots(File(context.filesDir,"catalog"),File(context.cacheDir,"catalog-pages-v1")).clear()
        context.deleteDatabase("film-works.db")
        val backup=File(context.filesDir,"startup-original.db")
        if(backup.exists()){backup.copyTo(context.getDatabasePath("film-works.db"),overwrite=true);backup.delete()}
        val saved=File(context.filesDir,"startup-fixture.json")
        if(saved.exists()){
            val data=JSONObject(saved.readText());val edit=context.getSharedPreferences("interface-preferences",0).edit().putBoolean("configured",data.getBoolean("configured"))
            if(data.isNull("style"))edit.remove("style")else edit.putString("style",data.getString("style"))
            edit.commit();saved.delete()
        }
    }
}
