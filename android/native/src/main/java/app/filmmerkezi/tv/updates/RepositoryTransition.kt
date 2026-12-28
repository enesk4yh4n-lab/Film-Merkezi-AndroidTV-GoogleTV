package app.filmmerkezi.tv.updates

import org.json.JSONObject

/** Signed package formats have independent version and revision histories. */
internal object RepositoryTransition {
    fun versions(previous:UpdateProtocol.Index?, next:UpdateProtocol.Index, saved:JSONObject?):JSONObject {
        val versions=JSONObject()
        saved?.keys()?.forEach { key ->
            val scoped=if('/' in key)key else "${previous?.schema?:next.schema}/$key"
            versions.put(scoped,saved.getString(key))
        }
        previous?.packages?.forEach { entry -> versions.put("${previous.schema}/${entry.id}@${entry.version}",entry.hash) }
        next.packages.forEach { entry ->
            val key="${next.schema}/${entry.id}@${entry.version}"
            require(!versions.has(key)||versions.getString(key)==entry.hash){"Aynı paket sürümünün içeriği değiştirilemez"}
            versions.put(key,entry.hash)
        }
        return versions
    }

    fun requireRevision(previous:UpdateProtocol.Index?, next:UpdateProtocol.Index, previousHash:String, nextHash:String) {
        require(previous==null||next.schema>=previous.schema){"Eski depo paket biçimi reddedildi"}
        if(previous==null||next.schema>previous.schema)return
        require(next.revision>=previous.revision){"Eski depo revizyonu reddedildi"}
        if(next.revision==previous.revision)require(previousHash==nextHash){"Depo revizyonu çelişiyor"}
    }
}
