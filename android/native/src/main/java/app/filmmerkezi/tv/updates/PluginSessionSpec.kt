package app.filmmerkezi.tv.updates

import org.json.JSONObject

/** Provider-owned session method names, without a site-specific native protocol. */
internal data class PluginSessionSpec(val siteId:String,val id:String,val statusOperation:String,
    val closeOperation:String,val renewOperation:String?,val pollMs:Long,val renewMs:Long) {
    val operations:Set<String> get()=setOfNotNull(statusOperation,closeOperation,renewOperation)
    companion object {
        private val operation=Regex("[a-z][A-Za-z0-9_.-]{0,79}")
        fun parse(value:JSONObject?):PluginSessionSpec? {
            if(value==null)return null
            val site=value.getString("siteId");val id=value.getString("id")
            require(site.matches(Regex("[a-z0-9-]{1,80}"))&&id.isNotBlank()&&id.length<=512&&!id.any{it<' '})
            fun method(name:String,default:String?):String? {
                if(!value.has(name))return default
                return value.getString(name).also{require(operation.matches(it))}
            }
            fun period(name:String,default:Long,range:LongRange):Long {
                if(!value.has(name))return default
                val number=value.get(name)
                require(number is Number&&number.toDouble()==number.toLong().toDouble()&&number.toLong() in range)
                return number.toLong()
            }
            return PluginSessionSpec(site,id,method("statusOperation","sessionStatus")!!,
                method("closeOperation","sessionClose")!!,method("renewOperation",null),
                period("pollIntervalMs",10000,1000L..60000L),period("renewIntervalMs",60000,1000L..3600000L))
        }
    }
}
