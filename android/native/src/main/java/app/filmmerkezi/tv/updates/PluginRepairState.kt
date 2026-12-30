package app.filmmerkezi.tv.updates

import org.json.JSONArray
import org.json.JSONObject

/** Only distribution state is changed. Library, IPTV and preference storage are separate. */
internal object PluginRepairState {
    fun selection(state:JSONObject):JSONArray {
        state.optJSONObject("pluginRepair")?.optJSONArray("selection")?.let { return JSONArray(it.toString()) }
        val selected=linkedMapOf<String,JSONObject>()
        val active=state.optJSONObject("pending")?:state.getJSONObject("packages")
        for(set in listOfNotNull(active,state.optJSONObject("installJob"))) {
            set.keys().forEach { key ->
                val record=set.getJSONObject(key)
                val manifest=runCatching{JSONObject(record.optString("manifest"))}.getOrElse{JSONObject()}
                val id=key.substringAfter('/')
                val type=when {
                    id.matches(Regex("[pc][0-9]{3}"))->"site"
                    id.matches(Regex("iptv[0-9]{3}"))->"iptv"
                    else->manifest.optString("type")
                }
                if(UpdateProtocol.isInstallable(type)) {
                    selected[key]=JSONObject().put("repo",record.getString("repo"))
                        .put("publisher",key.substringBefore('/')).put("id",id)
                        .put("site",manifest.optJSONObject("site")?.optString("id").orEmpty())
                        .put("enabled",record.optBoolean("enabled",true))
                }
            }
        }
        return JSONArray(selected.values.toList())
    }

    fun reset(state:JSONObject, selection:JSONArray, enabled:JSONObject) {
        require(selection.length()>0){"Yeniden kurulacak eklenti bulunamadı"}
        // Persist the intent in the same atomic commit as the reset. A killed app can retry it.
        state.put("pluginRepair",JSONObject().put("selection",JSONArray(selection.toString()))
            .put("enabled",JSONObject(enabled.toString())))
        state.put("packages",JSONObject())
        for(field in listOf("pending","previous","installJob","needsBoot","bootPending","runtimeError","recovered"))state.remove(field)
        state.remove("quarantinedPackages")
        state.remove(PluginAutoRepair.FIELD)
    }

    fun applyEnabled(state:JSONObject, set:JSONObject) {
        val enabled=state.optJSONObject("pluginRepair")?.optJSONObject("enabled")?:return
        enabled.keys().forEach { key -> set.optJSONObject(key)?.put("enabled",enabled.getBoolean(key)) }
    }

    fun completed(state:JSONObject):Boolean {
        val selection=state.optJSONObject("pluginRepair")?.optJSONArray("selection")?:return true
        val packages=state.getJSONObject("packages")
        return (0 until selection.length()).all { index ->
            val item=selection.getJSONObject(index)
            val key=item.getString("publisher")+"/"+item.getString("id")
            packages.has(key)||state.getJSONObject("repositories").optJSONObject(item.getString("repo"))?.let { repo ->
                PackageAvailability.decisions(repo)[item.getString("id")]?.let{it.withdrawn&&it.beforeVersion==null}
            }==true||packages.keys().asSequence().any { identity ->
                val record=packages.getJSONObject(identity)
                val manifest=JSONObject(record.getString("manifest"))
                record.getString("repo")==item.getString("repo")&&item.optString("site").isNotBlank()&&
                    manifest.optJSONObject("site")?.optString("id")==item.getString("site")
            }
        }
    }
}
