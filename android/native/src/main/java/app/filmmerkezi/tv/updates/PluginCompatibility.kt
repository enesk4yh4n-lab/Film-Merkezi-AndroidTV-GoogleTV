package app.filmmerkezi.tv.updates

import org.json.JSONObject

/** Unsupported installed metadata must not prevent access to the native repair/update UI. */
internal object PluginCompatibility {
    fun prepare(state:JSONObject):Boolean {
        val sets=listOf("packages","pending","previous","installJob")
        val unsupported=sets.any { name ->
            state.optJSONObject(name)?.let { set ->
                set.keys().asSequence().any { key ->
                    runCatching{UpdateProtocol.module(set.getJSONObject(key).getString("manifest").toByteArray(Charsets.UTF_8))}.isFailure
                }
            }?:false
        }
        if(!unsupported)return false
        val selection=PluginRepairState.selection(state)
        val enabled=JSONObject()
        for(i in 0 until selection.length()) {
            val item=selection.getJSONObject(i)
            enabled.put(item.getString("publisher")+"/"+item.getString("id"),item.optBoolean("enabled",true))
        }
        val packages=state.getJSONObject("packages")
        val modules=packages.keys().asSequence().mapNotNull { key ->
            runCatching { key to UpdateProtocol.module(packages.getJSONObject(key).getString("manifest").toByteArray(Charsets.UTF_8)) }.getOrNull()
        }.toMap()
        val usable=modules.keys.toMutableSet()
        do {
            val missing=usable.filter { key -> modules.getValue(key).dependencies.any { dependency ->
                val identity=dependency.publisher+"/"+dependency.id
                identity !in usable||!dependency.accepts(modules.getValue(identity).version)
            } }
            usable.removeAll(missing.toSet())
        } while(missing.isNotEmpty())
        val quarantined=state.optJSONObject("quarantinedPackages")?:JSONObject()
        for(name in sets)state.optJSONObject(name)?.let { set ->
            set.keys().forEach { key -> if(key !in usable)quarantined.put(key,set.getJSONObject(key)) }
        }
        val current=JSONObject()
        usable.forEach{key->current.put(key,packages.getJSONObject(key))}
        state.put("packages",current).put("quarantinedPackages",quarantined)
            .put("pluginRepair",JSONObject().put("selection",selection).put("enabled",enabled))
        for(name in listOf("pending","previous","installJob","needsBoot","bootPending","runtimeError"))state.remove(name)
        return true
    }
}
