package app.filmmerkezi.tv.updates

import org.json.JSONObject

data class InstalledModule(val key:String,val repo:String,val module:UpdateProtocol.Module,val enabled:Boolean)
enum class PluginState { ACTIVE, UPDATE_AVAILABLE, READY, REMOVAL_READY, DISABLED, WITHDRAWN, UNLISTED, NEWER_APP_REQUIRED }
data class PluginGroup(val key:String,val active:InstalledModule?,val prepared:InstalledModule?,val state:PluginState,
    val resolvers:List<InstalledModule>,val missingResolvers:List<String>,val available:UpdateProtocol.Entry?,val withdrawalReason:String="") {
    val current get()=prepared?:active!!
}

internal fun managedUpdates(owner:InstalledModule?,installed:Map<String,InstalledModule>,
    index:UpdateProtocol.Index?,appCode:Int):List<UpdateProtocol.Entry> {
    if(owner?.module?.standalone!=true||index==null)return emptyList()
    return owner.module.dependencies.mapNotNull{ dependency ->
        val version=installed[dependency.publisher+"/"+dependency.id]?.module?.version?:return@mapNotNull null
        index.packages.filter{it.id==dependency.id&&it.type=="resolver"&&it.minApp<=appCode&&
            index.packageStates[it.id]?.blocks(it.version)!=true&&dependency.accepts(it.version)&&UpdateProtocol.compare(it.version,version)>0}
            .maxWithOrNull{a,b->UpdateProtocol.compare(a.version,b.version)}
    }
}

/** Read-only projection of active, prepared and repository sets. Stable site id folds renamed packages. */
class PluginInventory(state:JSONObject,private val indices:Map<String,UpdateProtocol.Index>,private val appCode:Int) {
    companion object {
        fun modules(set:JSONObject)=set.keys().asSequence().associateWith{key->val r=set.getJSONObject(key)
            InstalledModule(key,r.getString("repo"),UpdateProtocol.module(r.getString("manifest").toByteArray(Charsets.UTF_8)),r.optBoolean("enabled",true))}
    }
    val active=modules(state.getJSONObject("packages"))
    val pending=state.optJSONObject("pending")?.let(::modules)
    val effective=pending?:active
    val providers:List<PluginGroup>
    val unusedResolvers:List<InstalledModule>
    init {
        fun logical(m:InstalledModule)=m.key.substringBefore('/')+"/"+(m.module.site?.getString("id")?:m.module.id)
        val old=active.values.filter{UpdateProtocol.isInstallable(it.module.type)}.associateBy(::logical)
        val next=effective.values.filter{UpdateProtocol.isInstallable(it.module.type)}.associateBy(::logical)
        providers=(old.keys+next.keys).map{id->
            val a=old[id];val p=if(pending!=null)next[id]else null;val current=p?:a!!;val m=current.module
            val latest=indices[current.repo]?.packages?.filter{it.id==m.id&&indices[current.repo]?.packageStates?.get(it.id)?.blocks(it.version)!=true}?.maxWithOrNull{l,r->UpdateProtocol.compare(l.version,r.version)}
            val dependencySet=if(pending!=null&&p==null)active else effective
            val deps=m.dependencies.mapNotNull{dependencySet[it.publisher+"/"+it.id]}
            val missing=m.dependencies.filter{dependencySet[it.publisher+"/"+it.id]?.enabled!=true}.map{it.id}
            val componentReady=m.standalone&&deps.any{active[it.key]?.module?.version!=it.module.version}
            val withdrawn=indices[current.repo]?.packageStates?.get(m.id)?.blocks(m.version)==true
            val withdrawnDependency=deps.any{indices[it.repo]?.packageStates?.get(it.module.id)?.blocks(it.module.version)==true}
            val status=when {
                pending!=null&&p==null->PluginState.REMOVAL_READY
                pending!=null&&(a==null||a.key!=p?.key||a.module.version!=p.module.version||a.module.hash!=p.module.hash||a.enabled!=p.enabled||componentReady)->PluginState.READY
                withdrawn->PluginState.WITHDRAWN
                !current.enabled||missing.isNotEmpty()||withdrawnDependency->PluginState.DISABLED
                latest==null->PluginState.UNLISTED
                latest.minApp>appCode->PluginState.NEWER_APP_REQUIRED
                a!=null&&(UpdateProtocol.compare(latest.version,a.module.version)>0||
                    (indices[current.repo]?.schema?:0)>a.module.repositorySchema)->PluginState.UPDATE_AVAILABLE
                managedUpdates(a,dependencySet,indices[current.repo],appCode).isNotEmpty()->PluginState.UPDATE_AVAILABLE
                else->PluginState.ACTIVE
            }
            PluginGroup(current.key,a,p,status,deps,missing,latest,
                if(withdrawn)indices[current.repo]?.packageStates?.get(m.id)?.reason.orEmpty()else "")
        }.sortedWith(compareBy<PluginGroup>{Regex("^[pc](\\d{3})$").matchEntire(it.current.module.id)?.groupValues?.get(1)?.toIntOrNull()?:Int.MAX_VALUE}.thenBy{it.current.module.id}.thenBy{it.current.module.name})
        val used=effective.values.flatMap{it.module.dependencies}.map{it.publisher+"/"+it.id}.toSet()
        unusedResolvers=effective.values.filter{it.module.type=="resolver"&&it.key !in used}.sortedBy{it.module.id}
    }
}
