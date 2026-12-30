package app.filmmerkezi.tv.updates

import org.json.JSONArray
import org.json.JSONObject

/** Remove repository ownership without parsing obsolete/unsupported package manifests. */
internal object RepositoryRemoval {
    private val sets=listOf("packages","pending","previous","installJob","quarantinedPackages")

    fun apply(state:JSONObject,repository:String) {
        val removed=linkedSetOf<String>()
        val next=JSONObject(state.toString())
        for(name in sets) {
            val set=next.optJSONObject(name)?:continue
            val owned=set.keys().asSequence().filter{set.optJSONObject(it)?.optString("repo")==repository}.toList()
            removed.addAll(owned)
            owned.forEach(set::remove)
            // An old resolver may still be used by another repository. Never silently remove its users.
            val dependent=set.keys().asSequence().firstOrNull { key ->
                val manifest=runCatching{JSONObject(set.getJSONObject(key).optString("manifest"))}.getOrNull()
                val dependencies=manifest?.optJSONArray("dependencies")?:return@firstOrNull false
                (0 until dependencies.length()).any { i ->
                    val d=dependencies.optJSONObject(i)
                    d!=null&&d.optString("publisher")+"/"+d.optString("id") in owned
                }
            }
            if(dependent!=null) {
                if(name in setOf("previous","quarantinedPackages"))next.remove(name)
                else error("Bu deponun çözümleyicisini başka bir depodaki ${dependent.substringAfter('/').uppercase()} kullanıyor. Önce bu eklentiyi kaldırın.")
            }
            if(set.length()==0&&name!="packages"&&name!="pending")next.remove(name)
        }
        next.optJSONObject("pluginRepair")?.let { repair ->
            val selection=repair.optJSONArray("selection")?:JSONArray()
            val kept=JSONArray()
            for(i in 0 until selection.length()) {
                val item=selection.getJSONObject(i)
                if(item.optString("repo")==repository)removed.add(item.optString("publisher")+"/"+item.optString("id"))
                else kept.put(item)
            }
            if(kept.length()==0)next.remove("pluginRepair")else repair.put("selection",kept)
        }
        for(field in listOf("pluginRepair",PluginAutoRepair.FIELD)) {
            next.optJSONObject(field)?.optJSONObject("enabled")?.let{enabled->removed.forEach(enabled::remove)}
        }
        // A completed/failed repair journal must not request these packages again on a later boot.
        if(next.optJSONObject(PluginAutoRepair.FIELD)?.optJSONObject("enabled")?.length()==0)
            next.remove(PluginAutoRepair.FIELD)
        if(next.optJSONObject("pending")?.length()==0&&next.getJSONObject("packages").length()==0)next.remove("pending")
        if(next.getJSONObject("packages").length()==0) {
            for(field in listOf("needsBoot","bootPending","runtimeError","recovered"))next.remove(field)
        }
        next.getJSONObject("repositories").remove(repository)
        // Commit only after every check succeeds; callers persist this together as one atomic write.
        state.keys().asSequence().toList().forEach(state::remove)
        next.keys().forEach{state.put(it,next.get(it))}
    }
}
