package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.PlaybackRequestSessions
import app.filmmerkezi.tv.core.PluginGateway
import app.filmmerkezi.tv.core.PluginWire
import app.filmmerkezi.tv.core.Sites
import kotlinx.coroutines.*
import org.json.JSONObject

/** A playing source owns its immutable package generation until its close hook finishes. */
internal class PluginPlaybackSession(private val scope:CoroutineScope,
    private val invoke:(suspend(String,String,String)->Unit)?=null,
    private val intervalMs:Long?=null,
    private val claim:suspend(String)->Unit={ModuleRuntime.claimGeneration(it)},
    private val release:suspend(String)->Unit={ModuleRuntime.releaseGeneration(it)},
    private val pinnedRequest:suspend(String,String,String)->JSONObject={token,op,id->ModuleRuntime.sessionRequest(token,op,id)},
    private val update:(String,JSONObject)->Unit={key,value->PlaybackRequestSessions.update(key,value)}) {
    private data class Session(val spec:PluginSessionSpec?,val generation:String?,val requestKey:String?)
    private var current:Session?=null
    private var polling:Job?=null
    companion object {private val cleanup=CoroutineScope(SupervisorJob()+Dispatchers.IO)}
    private suspend fun request(session:Session,operation:String):JSONObject {
        val spec=checkNotNull(session.spec)
        invoke?.let{it(spec.siteId,operation,spec.id);return JSONObject()}
        if(session.generation!=null)return pinnedRequest(session.generation,operation,spec.id)
        return if(Sites.isInstalled(spec.siteId))PluginGateway.remote?.invoke(spec.siteId,"site",operation,
            JSONObject().put("site",PluginWire.site(Sites.get(spec.siteId))).put("sessionId",spec.id))?:JSONObject() else JSONObject()
    }
    fun activate(source:JSONObject?) {
        val nav=source?.optJSONObject("navigation")
        val spec=runCatching{PluginSessionSpec.parse(nav?.optJSONObject("pluginSession"))}.getOrNull()
        val token=nav?.optJSONObject("pluginGeneration")?.optString("token")?.takeIf{it.matches(Regex("[a-f0-9]{32}"))}
        val next=if(spec==null&&token==null)null else Session(spec,token,source?.let(PlaybackRequestSessions::attach))
        if(next==current)return
        val previous=current;val previousJob=polling
        polling?.cancel();polling=null;current=next
        previous?.let{session->cleanup.launch {
            try {
                previousJob?.cancelAndJoin()
                session.spec?.let{withTimeout(5000){request(session,it.closeOperation)}}
            } catch(_:Exception) {} finally {
                session.generation?.let{runCatching{withTimeout(5000){release(it)}}}
                session.requestKey?.let(PlaybackRequestSessions::remove)
            }
        }}
        if(next!=null)polling=scope.launch {
            next.generation?.let{token->runCatching{withTimeout(5000){claim(token)}}.getOrElse{return@launch}}
            val definition=next.spec?:return@launch
            var renewAt=System.nanoTime()+definition.renewMs*1_000_000
            while(isActive) {
                delay(intervalMs?:definition.pollMs)
                val op=if(definition.renewOperation!=null&&System.nanoTime()>=renewAt)definition.renewOperation else definition.statusOperation
                try {
                    val response=withTimeout(8000){request(next,op)}
                    if(current==next)response.optJSONObject("requestUpdates")?.let{value->next.requestKey?.let{update(it,value)}}
                    if(op==definition.renewOperation)renewAt=System.nanoTime()+definition.renewMs*1_000_000
                } catch(e:CancellationException){if(!isActive)throw e}
                catch(_:Exception){/* A transient status/renewal failure does not pause valid media. */}
            }
        }
    }
}
