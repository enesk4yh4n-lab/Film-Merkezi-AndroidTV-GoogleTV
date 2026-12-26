package app.filmmerkezi.tv.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import java.io.File

object P022LocalUpdateTest {
    fun apply(stageOnly:Boolean=false)=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName=="app.filmmerkezi.tv.qa")
        val folder=File(context.getExternalFilesDir(null),"p022-emulator-update").canonicalFile
        val http=OkHttpClient.Builder().addInterceptor{chain->
            check(chain.request().url.host=="unified-local.invalid")
            val file=File(folder,chain.request().url.encodedPath.removePrefix("/")).canonicalFile
            check(file.path.startsWith(folder.path+File.separator)&&file.isFile)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Local QA update").body(file.readBytes().toResponseBody()).build()
        }.build()
        val manager=DistributionManager(context,UpdateTransport(context,http))
        val before=manager.store.snapshot().getJSONObject("packages")
        val probe=manager.probe("https://unified-local.invalid/${UpdateProtocol.INDEX}")
        manager.trust(probe)
        val installer=PackageInstaller(manager)
        val ids=InstrumentationRegistry.getArguments().getString("restartPackages","p022").split(',')
        val plan=ids.flatMap{installer.plan("${probe.fingerprint}/${probe.index.id}",it)}.distinctBy{it.identity}
        check(plan.map{it.manifest.id}.toSet()==ids.toSet())
        if(stageOnly){
            installer.cancelJob()
            manager.javaClass.methods.single{it.name.startsWith("startPluginInstall")&&it.parameterTypes.size==1}.invoke(manager,plan)
            kotlinx.coroutines.withTimeout(20000){while(true){
                val entries=manager.store.snapshot().optJSONObject("installJob")
                if(entries!=null&&entries.length()==plan.size&&entries.keys().asSequence().all{entries.getJSONObject(it).optString("status")=="ready"})break
                kotlinx.coroutines.delay(100)
            }}
            return@runBlocking
        }
        installer.install(plan);installer.activate()
        val after=manager.store.snapshot().getJSONObject("packages")
        check(before.length()==after.length())
        for(key in before.keys())if(key!=plan.single().identity)check(before.getJSONObject(key).toString()==after.getJSONObject(key).toString())
        File(context.getExternalFilesDir(null),"p022-update-result.json").writeText(JSONObject().put("package","p022").put("version",plan.single().manifest.version).put("base",plan.single().manifest.site!!.getString("base")).put("otherPackagesPreserved",true).toString(2))
    }
    fun verify()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName=="app.filmmerkezi.tv.qa")
        if(InstrumentationRegistry.getArguments().getString("restartStrict")=="yes"){
            val initial=DistributionStore(context).snapshot()
            check(!initial.optBoolean("needsBoot")&&!initial.optBoolean("bootPending")&&!initial.has("installJob")){"Restart was not accepted by the real application"}
        }
        ModuleRuntime.prepare(context)
        val manager=DistributionManager.get(context)
        val worker=PluginWorkerClient(context,manager)
        try{worker.verifyBoot();val site=app.filmmerkezi.tv.core.Sites.get("dizipal")
            check(site.base=="https://dizipalorjinal27.com")
            check(!manager.store.restartRequired)
            val state=manager.store.snapshot()
            val modules=PackageSets.validate(state,state.getJSONObject("packages"),manager.installedCode,android.os.Build.VERSION.SDK_INT)
            val p022=modules.values.single{it.id=="p022"}
            File(context.getExternalFilesDir(null),"restart-verified.json").writeText(JSONObject().put("version",p022.version)
                .put("packages",modules.size).put("base",site.base).put("bootPending",state.optBoolean("bootPending"))
                .put("needsBoot",state.optBoolean("needsBoot")).put("installJob",state.has("installJob")).toString(2))
        }finally{worker.stop()}
    }
}
