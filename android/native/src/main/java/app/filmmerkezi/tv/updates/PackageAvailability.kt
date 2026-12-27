package app.filmmerkezi.tv.updates

import org.json.JSONArray
import org.json.JSONObject

internal data class PackageDecision(val id:String,val withdrawn:Boolean,val reason:String,val beforeVersion:String?) {
    fun blocks(version:String)=withdrawn&&(beforeVersion==null||UpdateProtocol.compare(version,beforeVersion)<0)
}

/** Explicit publisher decisions only. A failed fetch or an absent package is not a withdrawal. */
internal object PackageAvailability {
    private val cache=java.util.concurrent.ConcurrentHashMap<String,Map<String,PackageDecision>>()
    fun parse(array:JSONArray?):Map<String,PackageDecision> {
        if(array==null)return emptyMap()
        require(array.length()<=512)
        val values=List(array.length()) { i->
            val item=array.getJSONObject(i);val id=UpdateProtocol.id(item.getString("id"))
            val state=item.getString("state");require(state in setOf("available","withdrawn"))
            val reason=item.optString("reason")
            require(reason.length<=240&&!reason.any{it<' '})
            val before=if(item.has("beforeVersion"))UpdateProtocol.version(item.getString("beforeVersion"))else null
            require(state=="withdrawn"||before==null)
            PackageDecision(id,state=="withdrawn",reason,before)
        }
        require(values.map{it.id}.distinct().size==values.size)
        return values.associateBy{it.id}
    }
    fun requireContinuity(previous:Map<String,PackageDecision>,next:Map<String,PackageDecision>) {
        require(previous.values.filter{it.withdrawn}.all{it.id in next}) { "Yayından kaldırma kararı açıkça geri alınmalı" }
    }
    fun decisions(repo:JSONObject):Map<String,PackageDecision> {
        if(!repo.has("index"))return emptyMap()
        val raw=repo.getString("index").toByteArray(Charsets.UTF_8)
        val key=repo.getString("publicKey")
        val signature=repo.getString("signature")
        val fingerprint=UpdateProtocol.fingerprint(key)
        require(fingerprint==repo.getString("fingerprint"))
        val cacheKey=fingerprint+":"+UpdateProtocol.sha(raw)+":"+signature
        return cache[cacheKey]?:run {
            UpdateProtocol.verify(raw,signature,key)
            val index=UpdateProtocol.index(raw)
            require(index.publicKey==key)
            index.packageStates.also{if(cache.size>=32)cache.clear();cache[cacheKey]=it}
        }
    }
    fun decision(state:JSONObject,identity:String,module:UpdateProtocol.Module):PackageDecision? {
        val record=state.getJSONObject("packages").optJSONObject(identity)?:return null
        val repo=state.getJSONObject("repositories").getJSONObject(record.getString("repo"))
        return decisions(repo)[module.id]
    }
    fun blocked(state:JSONObject,identity:String,module:UpdateProtocol.Module)=decision(state,identity,module)?.blocks(module.version)==true
}
