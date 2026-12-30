package app.filmmerkezi.tv.updates

import org.json.JSONArray
import org.json.JSONObject

/** Persisted policy: no site/network error is evidence of a damaged installed package. */
internal object PluginAutoRepair {
    const val FIELD="autoRepair"
    const val SCAN_INTERVAL=300000L
    data class Scan(val selection:JSONArray,val broken:Set<String>) {
        val needed get()=selection.length()>0
        fun token(state:JSONObject):String {
            val repos=state.getJSONObject("repositories")
            val facts=(0 until selection.length()).map { i ->
                val item=selection.getJSONObject(i)
                item.toString()+":"+(repos.optJSONObject(item.getString("repo"))?.optString("indexHash")?:"")
            }.sorted()+broken.sorted()
            return UpdateProtocol.sha(facts.joinToString("\n").toByteArray(Charsets.UTF_8))
        }
    }
    fun scan(state:JSONObject,artifactValid:(String,UpdateProtocol.Module)->Boolean):Scan {
        val packages=state.getJSONObject("packages")
        val modules=packages.keys().asSequence().mapNotNull { key ->
            runCatching { key to UpdateProtocol.module(packages.getJSONObject(key).getString("manifest").toByteArray(Charsets.UTF_8)) }.getOrNull()
        }.toMap()
        val broken=packages.keys().asSequence().filter { key ->
            val module=modules[key]
            module==null || !runCatching{artifactValid(key,module)}.getOrDefault(false) || module.dependencies.any { d ->
                modules[d.publisher+"/"+d.id]?.let{!d.accepts(it.version)}?:true
            }
        }.toMutableSet()
        do {
            val more=modules.filter { (key,m)->key !in broken&&m.dependencies.any{it.publisher+"/"+it.id in broken} }.keys
            broken.addAll(more)
        } while(more.isNotEmpty())
        val selection=PluginRepairState.selection(state)
        val selected=JSONArray()
        for(i in 0 until selection.length()) {
            val item=selection.getJSONObject(i)
            val key=item.getString("publisher")+"/"+item.getString("id")
            val repo=state.getJSONObject("repositories").optJSONObject(item.getString("repo"))?:continue
            if(!repo.optBoolean("enabled",true))continue
            if(PackageAvailability.decisions(repo)[item.getString("id")]?.let{it.withdrawn&&it.beforeVersion==null}==true)continue
            if(key in broken||!packages.has(key)) {
                val remembered=state.optJSONObject(FIELD)?.optJSONObject("enabled")
                selected.put(JSONObject(item.toString()).apply{if(remembered?.has(key)==true)put("enabled",remembered.getBoolean(key))})
            }
        }
        return Scan(selected,broken)
    }
    fun eligible(journal:JSONObject?,token:String,now:Long):Boolean = journal==null ||
        journal.optString("token")!=token || journal.optString("phase")!="failed"&&
            journal.optInt("attempts")<3&&now>=journal.optLong("nextAttempt")
    fun failed(journal:JSONObject,problem:UpdateProblem,now:Long):JSONObject {
        val attempts=journal.optInt("attempts")+1
        val retry=problem in setOf(UpdateProblem.NETWORK,UpdateProblem.TIMEOUT,UpdateProblem.OTHER)
        return JSONObject(journal.toString()).put("attempts",attempts)
            .put("phase",if(retry&&attempts<3)"retry" else "failed")
            .put("problem",problem.name).put("nextAttempt",now+listOf(60000L,300000L,1800000L)[(attempts-1).coerceIn(0,2)])
    }
    fun quietNotices(state:JSONObject)=state.optJSONObject(FIELD)?.optString("phase") in setOf("planning","downloading","prepared","verifying")
    fun failureMessage(state:JSONObject):String?=state.optJSONObject(FIELD)?.takeIf{it.optString("phase")=="failed"}?.let{
        "Otomatik eklenti onarımı tamamlanamadı. Güncelleme Merkezi → Gelişmiş → Sorun Giderme’den yeniden deneyebilirsiniz."
    }
    fun quietRestart(state:JSONObject)=state.optJSONObject(FIELD)?.optString("phase") in setOf("prepared","verifying")
    fun applyEnabled(state:JSONObject,set:JSONObject) {
        val enabled=state.optJSONObject(FIELD)?.optJSONObject("enabled")?:return
        enabled.keys().forEach{key->set.optJSONObject(key)?.put("enabled",enabled.getBoolean(key))}
    }
}
