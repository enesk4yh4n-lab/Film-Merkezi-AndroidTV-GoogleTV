package app.filmmerkezi.tv.updates

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/** Site-specific input belongs to the plugin; platform resources remain bounded. */
internal data class PluginBrowserRequest(
    val url: HttpUrl,
    val script: String,
    val timeoutMs: Long,
    val pollMs: Long,
    val pathPrefix: String,
    val playlistFile: String?,
    val document: String?,
    val matchHosts:Set<String> = emptySet(),
    val matchQuery:Map<String,String> = emptyMap(),
    val sameOriginPostSuffix:String? = null,
) {
    val postEndpoint:HttpUrl? get()=sameOriginPostSuffix?.let{url.newBuilder().encodedPath(url.encodedPath+it).query(null).build()}
    fun initialDocument():String? {
        val body=document?:return null
        if(sameOriginPostSuffix==null)return body
        val head=Regex("<head(?:\\s+[^<>]*)?>",RegexOption.IGNORE_CASE).find(body)
        val at=head?.range?.last?.plus(1)?:0
        return body.substring(0,at)+"<script>"+script+"</script>"+body.substring(at)
    }
    fun matches(url: HttpUrl) = (matchHosts.isEmpty()||url.host in matchHosts) && url.encodedPath.startsWith(pathPrefix) &&
        (playlistFile == null || url.encodedPath.substringAfterLast('/') == playlistFile) &&
        matchQuery.all{(name,value)->url.queryParameterValues(name)==listOf(value)}

    companion object {
        fun parse(method: String, value: JSONObject): PluginBrowserRequest {
            require(method in setOf("evaluate", "prepare")) { "Tarayıcı işlemi desteklenmiyor" }
            val url=value.getString("url").toHttpUrl()
            require(url.scheme=="https"&&url.port==443&&url.username.isEmpty()&&url.password.isEmpty()&&url.fragment==null)
            val script=value.getString("script")
            require(script.isNotBlank()&&script.toByteArray(Charsets.UTF_8).size<=16*1024)
            fun budget(name:String,default:Long,range:LongRange):Long {
                if(!value.has(name))return default
                val number=value.get(name)
                require(number is Number&&number.toDouble()==number.toLong().toDouble()&&number.toLong() in range)
                return number.toLong()
            }
            val timeout=budget("timeoutMs",25000,1000L..90000L)
            val poll=budget("pollMs",500,100L..2000L)
            val match=value.optJSONObject("match")?:JSONObject()
            val path=match.optString("pathPrefix","/")
            require(path.length in 1..256&&path.startsWith('/')&&!path.contains("//")&&
                path.split('/').none{it=="."||it==".."}&&Regex("/[A-Za-z0-9_./-]*").matches(path))
            val file=match.optString("playlistFile").ifEmpty{null}
            require(file==null||Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,119}").matches(file))
            val hosts=match.optJSONArray("hosts")?.let{a->
                require(a.length() in 1..32)
                List(a.length()){a.getString(it).also{host->
                    val parsed=("https://$host/").toHttpUrl()
                    require(parsed.host==host&&parsed.port==443&&parsed.username.isEmpty()&&parsed.password.isEmpty()&&parsed.encodedPath=="/"&&parsed.query==null&&parsed.fragment==null)
                }}.toSet().also{require(it.size==a.length())}
            }.orEmpty()
            val query=match.optJSONObject("query")?.let{values->
                require(values.length()<=16)
                values.keys().asSequence().associateWith{name->
                    val text=values.get(name)
                    require(name.matches(Regex("[A-Za-z0-9_-]{1,80}"))&&text is String&&text.length<=1024&&!text.any{it<' '})
                    text
                }
            }.orEmpty()
            val document=if(value.has("document"))value.getString("document") else null
            require(document==null||document.toByteArray(Charsets.UTF_8).size<=1024*1024) { "Tarayıcı belge boyutu sınırı aşıldı" }
            val post=if(value.has("sameOriginPostSuffix"))value.getString("sameOriginPostSuffix")else null
            require(post==null||Regex("/[A-Za-z0-9_-]{1,32}").matches(post)) { "Tarayıcı POST adres eki geçersiz" }
            require(post==null||!script.contains("</script",ignoreCase=true)) { "Erken tarayıcı betiği geçersiz" }
            return PluginBrowserRequest(url,script,timeout,poll,path,file,document,hosts,query,post)
        }
    }
}

/** Recent WebView versions expose loadDataWithBaseURL's internal data request.
 * Accept only the exact document supplied for this preparation, not arbitrary
 * data navigation or a network URL pretending to be a local document.
 */
internal fun matchesPluginBootstrapDocument(address:String,document:String,allowEmptyPlaceholder:Boolean=false):Boolean = runCatching {
    // Chromium's WebView loader can omit its internally held body from this URL.
    // The caller permits this placeholder only once for its own loadData call.
    if(allowEmptyPlaceholder&&address=="data:text/html;charset=utf-8;base64,")return@runCatching true
    require(address.length<=3*1024*1024&&address.startsWith("data:",ignoreCase=true))
    val comma=address.indexOf(',');require(comma in 5..200)
    val header=address.substring(5,comma).lowercase(java.util.Locale.ROOT).split(';')
    require(header.first()=="text/html"&&header.drop(1).all{it in setOf("base64","charset=utf-8","charset=utf8")})
    require(header.drop(1).distinct().size==header.size-1)
    val encoded=java.net.URLDecoder.decode(address.substring(comma+1).replace("+","%2B"),"UTF-8")
    val bytes=if("base64" in header)java.util.Base64.getDecoder().decode(encoded) else encoded.toByteArray(Charsets.UTF_8)
    bytes.contentEquals(document.toByteArray(Charsets.UTF_8))
}.getOrDefault(false)
