package app.filmmerkezi.tv

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** Changes control metadata, never transports video through the plugin Binder. */
internal object PlaybackRequestSessions {
    internal data class Update(val hosts:Set<String>,val path:String,val headers:Map<String,String>,
        val query:Map<String,String>,val prefixes:List<Pair<String,String>>) {
        fun apply(request:Request):Request {
            if(request.url.host !in hosts||!request.url.encodedPath.startsWith(path))return request
            var address=request.url
            prefixes.firstOrNull{address.toString().startsWith(it.first)}?.let { (from,to)->
                address=(to+address.toString().removePrefix(from)).toHttpUrl()
            }
            val builder=address.newBuilder();query.forEach{(key,value)->builder.setQueryParameter(key,value)}
            return request.newBuilder().url(builder.build()).apply{headers.forEach{(key,value)->header(key,value)}}.build()
        }
        companion object {
            fun parse(value:JSONObject):Update {
                val match=value.getJSONObject("match");val array=match.getJSONArray("hosts")
                require(array.length() in 1..32)
                val hosts=List(array.length()) { array.getString(it).also{host->
                    val u=("https://$host/").toHttpUrl();require(u.host==host&&u.port==443&&u.username.isEmpty()&&u.password.isEmpty()&&u.encodedPath=="/"&&u.query==null)
                } }.toSet()
                val path=match.optString("pathPrefix","/")
                require(path.length in 1..256&&Regex("/[A-Za-z0-9_./-]*").matches(path)&&!path.contains("//")&&path.split('/').none{it=="."||it==".."})
                fun strings(name:String):Map<String,String> {
                    val objectValue=value.optJSONObject(name)?:return emptyMap()
                    require(objectValue.length()<=32)
                    return objectValue.keys().asSequence().associateWith { key->
                        val item=objectValue.get(key)
                        require(key.matches(Regex("[A-Za-z0-9_.-]{1,80}"))&&item is String&&item.length<=4096&&!item.any{it<' '})
                        if(name=="headers")require(key.lowercase() !in setOf("cookie","host","content-length","connection","proxy-authorization","proxy-connection"))
                        item
                    }
                }
                val pairs=value.optJSONArray("urlPrefixes")
                require(pairs==null||pairs.length()<=16)
                val prefixes=if(pairs==null)emptyList()else List(pairs.length()){i->
                    val pair=pairs.getJSONObject(i);val from=pair.getString("from");val to=pair.getString("to")
                    for(address in listOf(from,to)) {
                        val u=address.toHttpUrl();require(u.scheme=="https"&&u.port==443&&u.username.isEmpty()&&u.password.isEmpty()&&u.query==null&&u.fragment==null&&u.encodedPath.endsWith('/'))
                    }
                    require(from.toHttpUrl().host in hosts)
                    from to to
                }
                return Update(hosts,path,strings("headers"),strings("query"),prefixes)
            }
        }
    }
    private class State(source:JSONObject) {
        val cookies=SessionCookies(source)
        val update=AtomicReference<Update?>()
    }
    private val states=ConcurrentHashMap<String,State>()
    fun key(source:JSONObject):String? {
        val nav=source.optJSONObject("navigation")?:return null
        nav.optJSONObject("pluginGeneration")?.optString("token")?.takeIf{it.matches(Regex("[a-f0-9]{32}"))}?.let{return it}
        val session=nav.optJSONObject("pluginSession")?:return null
        val site=session.optString("siteId");val id=session.optString("id")
        return if(site.matches(Regex("[a-z0-9-]{1,80}"))&&id.isNotBlank()&&id.length<=512)"session:$site:$id"else null
    }
    fun attach(source:JSONObject):String?=key(source)?.also{key->states.putIfAbsent(key,State(source))}
    fun client(source:JSONObject,base:OkHttpClient):OkHttpClient {
        val key=attach(source)?:return base
        val state=checkNotNull(states[key])
        return base.newBuilder().cookieJar(state.cookies).addInterceptor { chain->
            chain.proceed(state.update.get()?.apply(chain.request())?:chain.request())
        }.build()
    }
    fun update(key:String,value:JSONObject) {
        val state=states[key]?:return
        val parsed=Update.parse(value)
        value.optJSONArray("sessionCookies")?.let{state.cookies.merge(JSONObject().put("sessionCookies",it))}
        state.update.set(parsed)
    }
    fun remove(key:String){states.remove(key)}
}
