package app.filmmerkezi.tv.updates

import android.content.Context
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Signed plug-ins resolve embed pages; the APK keeps only the generic IPC/media bridge. */
internal object IptvEmbeddedSources {
    suspend fun resolve(context:Context,url:String):ResolvedSource?=withContext(Dispatchers.IO) {
        val address=UserIptvNetwork.publicAddress(url)?:return@withContext null
        val manager=DistributionManager.get(context.applicationContext)
        val state=manager.store.snapshot()
        val owner=PluginInventory.modules(state.getJSONObject("packages")).values
            .filter{it.enabled&&it.module.standalone&&it.module.minApp<=manager.installedCode&&
                state.getJSONObject("repositories").optJSONObject(it.repo)?.optBoolean("enabled",true)==true}
            .sortedBy{it.module.id}.firstOrNull{module->
                val hosts=module.module.site?.optJSONArray("iptvResolveHosts")
                hosts!=null&&(0 until hosts.length()).any{index->
                    val host=hosts.optString(index).lowercase()
                    host.matches(Regex("[a-z0-9-]+(?:\\.[a-z0-9-]+)+"))&&
                        (address.host==host||address.host.endsWith(".$host"))
                }
            }?:return@withContext null
        val site=requireNotNull(owner.module.site)
        if(PluginGateway.remote==null)ModuleRuntime.prepare(context.applicationContext)
        val call=PluginGateway.remote?:throw DataFailure(FailureKind.UNSUPPORTED,"IPTV kaynak eklentisi başlatılamadı","iptv")
        val source=PluginWire.source(call(site.getString("id"),"site","iptvResolve",
            JSONObject().put("site",site).put("url",address.toString())))
        require(UserIptvNetwork.publicAddress(source.url)!=null){"Invalid IPTV resolved media URL"}
        source
    }
}
