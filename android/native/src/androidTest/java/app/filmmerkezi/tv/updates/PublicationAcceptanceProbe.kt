package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import java.io.File

/** Release-only local probe: same-signer upgrade and signed package boot, no live site matrix. */
object PublicationAcceptanceProbe {
 fun run(seed:Boolean)=runBlocking {
  val ins=InstrumentationRegistry.getInstrumentation();val context=ins.targetContext
  check(context.packageName=="app.filmmerkezi.tv")
  val input=File(context.getExternalFilesDir(null),"publication-inputs").canonicalFile
  Sites.updateMetadata(PluginWire.site(JSONObject(File(input,"p007-site.json").readText())))
  val raw=JSONObject().put("schemaVersion",2).put("ref",JSONObject().put("siteId","diziboxum")
   .put("pageUrl","https://diziboxum.com/publication-upgrade-e36a/").put("kind","series"))
   .put("title","Publication upgrade e36a").put("year",2020).put("imdb",JSONObject.NULL)
   .put("workId","publication-upgrade-e36a")
  val card=Contracts.readCard(raw);val library=LibraryStore(context);val tracking=SeriesTrackingStore(context)
  try {
   if(seed) {
    library.update(card,true,123000,3600000)
    library.rememberSearch("publication-upgrade-e36a")
    tracking.mark(card,listOf(EpisodeNumber(1,1)),true,true)
    check(context.getSharedPreferences("publication-acceptance",0).edit().putString("sentinel","e36a").commit())
   }else {
    check(context.packageManager.getPackageInfo(context.packageName,0).versionName=="1.0.1")
    val record=library.records().single{it.card.title==card.title}
    check(record.listed&&record.positionMs==123000L&&record.durationMs==3600000L)
    check("publication-upgrade-e36a" in library.searches())
    check(tracking.playbackMark(card,EpisodeNumber(1,1)).getJSONObject("row").getInt("manual")==1)
    check(context.getSharedPreferences("publication-acceptance",0).getString("sentinel",null)=="e36a")
    val repoFiles=File(input,"v3").canonicalFile
    val http=OkHttpClient.Builder().addInterceptor{chain->
     check(chain.request().url.host=="publication.invalid")
     val file=File(repoFiles,chain.request().url.encodedPath.removePrefix("/")).canonicalFile
     check(file.path.startsWith(repoFiles.path+File.separator)&&file.isFile)
     Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Local release verification")
       .body(file.readBytes().toResponseBody()).build()
    }.build()
    val manager=DistributionManager(context,UpdateTransport(context,http))
    val probe=manager.probe("https://publication.invalid/"+UpdateProtocol.INDEX)
    check(probe.fingerprint=="d31d23cccc49043e3846a9b799e1cea9464f8cd29e04daa55dd5d05c1a96fc1f")
    check(probe.index.revision==110)
    check(probe.index.packages.none{it.id in setOf("p016","p017","p018","p022")})
    manager.trust(probe)
    val installer=PackageInstaller(manager)
    val repo=probe.fingerprint+"/"+probe.index.id
    val roots=probe.index.packages.filter{it.type=="site"};check(roots.size==20)
    val plan=mutableListOf<PackageInstaller.Candidate>()
    for(root in roots)plan+=installer.plan(repo,root.id)
    installer.install(plan.distinctBy{it.identity});installer.activate()
    manager.store.commit{it.remove("needsBoot");it.put("bootPending",true)}
    val worker=PluginWorkerClient(context,manager)
    try{worker.verifyBoot();ModuleRuntime.register(manager.store.snapshot())}finally{worker.stop()}
    check(!manager.store.snapshot().optBoolean("bootPending"))
    manager.store.commit{state->
     state.getJSONObject("repositories").getJSONObject(repo).put("url","https://raw.githubusercontent.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV-Eklentiler/main/v3/"+UpdateProtocol.INDEX)
    }
    File(context.getExternalFilesDir(null),"publication-acceptance.json").writeText(JSONObject()
     .put("upgrade","1.0.0 -> 1.0.1").put("listedAndProgressPreserved",true).put("searchPreserved",true)
     .put("manualEpisodeMarkPreserved",true).put("preferencesPreserved",true)
     .put("installedSites",roots.size).put("signedIndex",110).put("bootVerified",true).toString(2))
   }
  }finally{tracking.close();library.close()}
 }
}
