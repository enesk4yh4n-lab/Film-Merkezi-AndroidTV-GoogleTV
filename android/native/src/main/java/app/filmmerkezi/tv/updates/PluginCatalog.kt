package app.filmmerkezi.tv.updates

import org.json.JSONObject

data class CatalogPlugin(val key:String,val repository:String,val repositoryName:String,val entry:UpdateProtocol.Entry,
    val enabled:Boolean,val installed:InstalledModule?,val prepared:InstalledModule?,val appCode:Int,
    val componentUpdates:List<UpdateProtocol.Entry> = emptyList(),val componentsPrepared:Boolean=false,
    val formatUpgrade:Boolean=false,val recovering:Boolean=false,val repositorySchema:Int=0){
    val compatible get()=enabled&&entry.minApp<=appCode
    val ready get()=prepared?.module?.version==entry.version&&
        (repositorySchema==0||prepared.module.repositorySchema==repositorySchema)&&
        (installed?.module?.version!=entry.version||componentUpdates.isEmpty()||componentsPrepared)
    val fresh get()=installed==null&&!recovering&&!ready&&compatible
    val update get()=!ready&&compatible&&(recovering||installed!=null&&
        (UpdateProtocol.compare(entry.version,installed.module.version)>0||componentUpdates.isNotEmpty()||formatUpgrade))
    val token get()=if(installed==null)"new:$key"else "plugin:$key@${entry.version}"+
        componentUpdates.joinToString(""){"+${it.id}@${it.version}"}
}

/** Only verified repository indexes; no provider/search requests are needed to count plugins. */
class PluginCatalog(state:JSONObject,repositories:List<JSONObject>,indices:Map<String,UpdateProtocol.Index>,val appCode:Int,val errors:Map<String,String> = emptyMap()){
    val restartRequired=state.optBoolean("needsBoot")||state.optBoolean("bootPending")
    val pending=state.has("pending")||restartRequired
    private val active=PluginInventory.modules(state.getJSONObject("packages"))
    private val prepared=state.optJSONObject("pending")?.let(PluginInventory::modules).orEmpty()
    private val repairSelection=state.optJSONObject("pluginRepair")?.optJSONArray("selection")
    private val recovering=repairSelection?.let{a->(0 until a.length()).map{a.getJSONObject(it)}
        .map{it.getString("publisher")+"/"+it.getString("id")}.toSet()}.orEmpty()
    val installedCount=active.values.count{UpdateProtocol.isInstallable(it.module.type)}
    val repositoryCount=repositories.size
    val enabledRepositories=repositories.filter{it.optBoolean("enabled",true)}.map{it.getString("key")}.toSet()
    val plugins=repositories.flatMap{repo->
        val repository=repo.getString("key");val fp=repo.getString("fingerprint")
        indices[repository]?.packages.orEmpty().filter{UpdateProtocol.isInstallable(it.type)&&indices[repository]?.packageStates?.get(it.id)?.blocks(it.version)!=true}.groupBy{it.id}.values.map{versions->
            val entry=versions.maxWithOrNull{a,b->UpdateProtocol.compare(a.version,b.version)}!!;val key="$fp/${entry.id}"
            val updates=managedUpdates(active[key],active,indices[repository],appCode)
            CatalogPlugin(key,repository,repo.getString("name"),entry,repo.optBoolean("enabled",true),active[key],prepared[key],appCode,
                updates,updates.all{prepared["$fp/${it.id}"]?.module?.version==it.version},
                active[key]?.module?.let{indices[repository]!!.schema>it.repositorySchema}?:false,
                key !in active&&key in recovering,indices[repository]!!.schema)
        }
    }.groupBy{it.key}.values.map{copies->copies.maxWithOrNull(compareBy<CatalogPlugin>{it.enabled}.thenComparator{a,b->UpdateProtocol.compare(a.entry.version,b.entry.version)})!!}
        .sortedWith(compareBy<CatalogPlugin>{Regex("^p(\\d{3})$").matchEntire(it.entry.id)?.groupValues?.get(1)?.toIntOrNull()?:Int.MAX_VALUE}.thenBy{it.entry.id}.thenBy{it.entry.name}.thenBy{it.repositoryName})
    val availableCount get()=plugins.count{it.compatible}
    val fresh get()=plugins.filter{it.fresh}
    val updates get()=plugins.filter{it.update}
}

enum class UpdatePage { HOME,CATALOG,INSTALLED,UPDATES,APPLICATION,REPOSITORIES,ADVANCED }
data class UpdateRoute(val page:UpdatePage=UpdatePage.HOME,val install:List<String> = emptyList(),val downloadApplication:Boolean=false,val applicationCode:Int=0)

/** Download verification stays atomic. Background/playing sessions defer activation to a visible page. */
object InstallCompletion {
    suspend fun finish(canApply:()->Boolean,activate:suspend()->Unit,restart:suspend()->Unit,defer:()->Unit){
        if(canApply()){activate();if(canApply())restart()else defer()}else defer()
    }
}
