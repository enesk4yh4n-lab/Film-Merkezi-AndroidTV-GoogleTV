package app.filmmerkezi.tv.updates

import org.json.JSONObject

internal data class WithdrawalNotice(val token:String,val id:String,val reason:String)

/** Acknowledged per installed version and explicit signed decision, never per failed fetch. */
internal object WithdrawalNotices {
    fun pending(state:JSONObject,ignored:Set<String>,modules:Map<String,UpdateProtocol.Module> =
        PluginInventory.modules(state.getJSONObject("packages")).mapValues{it.value.module}):List<WithdrawalNotice> {
        val records=state.getJSONObject("packages")
        return modules.mapNotNull { (identity,module)->
            if(!UpdateProtocol.isInstallable(module.type)||!records.getJSONObject(identity).optBoolean("enabled",true))return@mapNotNull null
            val causes=(listOf(identity to module)+module.dependencies.mapNotNull{d->
                val key=d.publisher+"/"+d.id;modules[key]?.let{key to it}
            }).mapNotNull { (key,target)->
                PackageAvailability.decision(state,key,target)?.takeIf{it.blocks(target.version)}?.let{decision->target.id to decision}
            }
            if(causes.isEmpty())return@mapNotNull null
            val signature=causes.sortedBy{it.first}.joinToString("|"){(id,d)->"$id:${d.beforeVersion.orEmpty()}:${d.reason}"}
            val token="withdrawn:$identity@${module.version}:"+UpdateProtocol.sha(signature.toByteArray(Charsets.UTF_8))
            if(token in ignored)return@mapNotNull null
            WithdrawalNotice(token,module.id,causes.map{it.second.reason}.filter{it.isNotBlank()}.distinct().joinToString(" · "))
        }.sortedBy{it.id}
    }
}
