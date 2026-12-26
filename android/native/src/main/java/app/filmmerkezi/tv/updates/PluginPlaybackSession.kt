package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.core.PluginGateway
import app.filmmerkezi.tv.core.PluginWire
import app.filmmerkezi.tv.core.Sites
import kotlinx.coroutines.*
import org.json.JSONObject

/** Optional signed resolver session hooks. Addresses, cookies and site protocol stay in the DEX. */
internal class PluginPlaybackSession(private val scope:CoroutineScope,
    private val invoke:suspend(String,String,String)->Unit={site,operation,id->
        if(Sites.isInstalled(site))PluginGateway.remote?.invoke(site,"site",operation,
            JSONObject().put("site",PluginWire.site(Sites.get(site))).put("sessionId",id))
        Unit
    },private val intervalMs:Long=10_000) {
    private data class Session(val site:String,val id:String)
    private var current:Session?=null
    private var polling:Job?=null
    companion object {private val cleanup=CoroutineScope(SupervisorJob()+Dispatchers.IO)}
    fun activate(source:JSONObject?) {
        val data=source?.optJSONObject("navigation")?.optJSONObject("pluginSession")
        val next=data?.let {
            val site=it.optString("siteId");val id=it.optString("id")
            if(site.matches(Regex("[a-z0-9-]{1,80}"))&&id.matches(Regex("[a-f0-9]{16,128}")))Session(site,id)else null
        }
        if(next==current)return
        polling?.cancel();polling=null
        val previous=current;current=next
        previous?.let{session->cleanup.launch{try{withTimeout(5000){invoke(session.site,"sessionClose",session.id)}}catch(_:Exception){}}}
        if(next!=null)polling=scope.launch {
            while(isActive) {
                delay(intervalMs)
                try{withTimeout(8000){invoke(next.site,"sessionStatus",next.id)}}
                catch(e:CancellationException){if(!isActive)throw e}
                catch(_:Exception){/* Media requests may keep playing during a transient status failure. */}
            }
        }
    }
}
