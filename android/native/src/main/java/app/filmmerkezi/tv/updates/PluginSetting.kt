package app.filmmerkezi.tv.updates

import org.json.JSONArray
import org.json.JSONObject

internal data class PluginSetting(val key:String,val label:String,val type:String,val default:Any,
    val choices:List<Pair<String,String>> = emptyList(),val maxLength:Int=256,val secret:Boolean=false) {
    fun accepts(value:Any)=when(type) {
        "toggle" -> value is Boolean
        "choice" -> value is String&&choices.any{it.first==value}
        "text" -> value is String&&value.length<=maxLength&&!value.any{it<' '}
        else -> false
    }
    companion object {
        fun parse(value:JSONArray?):List<PluginSetting> {
            if(value==null)return emptyList()
            require(value.length()<=32) { "Eklenti ayar sayısı sınırı" }
            val result=List(value.length()) { i->
                val row=value.getJSONObject(i)
                val key=row.getString("key");val label=row.getString("label");val type=row.getString("type")
                require(key.matches(Regex("[a-z][A-Za-z0-9_.-]{0,63}"))&&label.isNotBlank()&&label.length<=100&&!label.any{it<' '})
                require(type in setOf("toggle","choice","text"))
                val choices=if(type=="choice") {
                    val entries=row.getJSONArray("choices");require(entries.length() in 1..30)
                    List(entries.length()) { at->val option=entries.getJSONObject(at)
                        val v=option.getString("value");val name=option.getString("label")
                        require(v.length in 1..256&&!v.any{it<' '}&&name.isNotBlank()&&name.length<=100&&!name.any{it<' '})
                        v to name
                    }.also { require(it.map{it.first}.distinct().size==it.size) }
                } else emptyList()
                val limit=if(row.has("maxLength"))row.getInt("maxLength")else 256
                require(limit in 1..2048)
                val default=if(row.has("default"))row.get("default")else when(type){"toggle"->false;"choice"->choices.first().first;else->""}
                PluginSetting(key,label,type,default,choices,limit,row.optBoolean("secret")).also{require(it.accepts(default)) { "Eklenti ayarı varsayılanı geçersiz: $key" }}
            }
            require(result.map{it.key}.distinct().size==result.size)
            return result
        }
    }
}
