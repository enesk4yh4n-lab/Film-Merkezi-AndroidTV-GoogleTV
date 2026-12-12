package app.filmmerkezi.tv.updates

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.zip.ZipFile
import org.json.JSONObject

internal data class LiveChannel(
    val id:String,val name:String,val group:String,val url:String,val web:Boolean,val repository:String="",
    val tvgId:String="",val logo:String="",val event:Boolean=false,val listId:String="",val source:String="",
    val sitePackage:Boolean=false,val playlistPage:String="",
    val guidePage:String="",val guideFormat:String="",val liveSiteId:String="",val publicOnly:Boolean=false,
    val xtreamOrigin:String=""
)

internal object LiveChannels {
    private const val maxBytes=512*1024
    private val attribute=Regex("([\\w-]+)=\"([^\"]*)\"")
    private val media=Regex("\\.(m3u8|mpd|mp4|ts)$",RegexOption.IGNORE_CASE)
    fun address(raw:String)=raw.takeIf{it.length<=4096}?.toHttpUrlOrNull()?.takeIf{
        it.scheme=="https"&&it.port==443&&it.username.isEmpty()&&it.password.isEmpty()&&it.fragment==null
    }

    fun parse(body:String,namespace:String):List<LiveChannel> {
        require(body.length<=maxBytes)
        val lines=body.removePrefix("\uFEFF").lineSequence().map(String::trim).iterator()
        require(lines.hasNext()&&lines.next().substringBefore(' ')=="#EXTM3U")
        val channels=linkedMapOf<String,LiveChannel>()
        var info=""
        var web=false
        while(lines.hasNext()){
            val line=lines.next()
            when {
                line.startsWith("#EXTINF:")->{info=line;web=false}
                line=="#EXTFM-WEB"->web=true
                line.isBlank()||line.startsWith('#')->Unit
                else->{
                    val current=info;info=""
                    val isWeb=web;web=false
                    if(current.isEmpty())continue
                    val addr=address(line)?:continue
                    if(!isWeb&&!media.containsMatchIn(addr.encodedPath))continue
                    var quoted=false
                    val separator=current.indexOfFirst{ch->if(ch=='"')quoted=!quoted;ch==','&&!quoted}
                    if(separator<0)continue
                    val name=current.substring(separator+1).trim().take(160)
                    if(name.isBlank()||name.any(Char::isISOControl))continue
                    val attrs=attribute.findAll(current.substring(0,separator)).associate{it.groupValues[1] to it.groupValues[2]}
                    val group=attrs["group-title"].orEmpty().trim().take(80).takeIf{it.none(Char::isISOControl)}.orEmpty()
                    val stable=attrs["tvg-id"]?.takeIf{it.isNotBlank()&&it!="-"}.orEmpty()
                    val key=UpdateProtocol.sha(listOf(namespace,stable,name,group).joinToString("\u0000").toByteArray())
                    val logo=address(attrs["tvg-logo"].orEmpty())?.toString().orEmpty()
                    val event=attrs["live-kind"] in setOf("event","match")
                    channels.putIfAbsent(key,LiveChannel(key,name,group,addr.toString(),isWeb,tvgId=stable,logo=logo,event=event))
                    require(channels.size<=1500)
                }
            }
        }
        return channels.values.toList()
    }

    fun readPackage(file:File,namespace:String):List<LiveChannel> = ZipFile(file).use{zip->
        require(zip.size()==1)
        val item=requireNotNull(zip.getEntry("channels.m3u"))
        require(!item.isDirectory&&item.size in 1L..maxBytes.toLong())
        val bytes=zip.getInputStream(item).use{input->
            val out=java.io.ByteArrayOutputStream()
            val buffer=ByteArray(8192)
            while(true){
                val n=input.read(buffer)
                if(n<0)break
                require(out.size()+n<=maxBytes)
                out.write(buffer,0,n)
            }
            out.toByteArray()
        }
        parse(bytes.toString(Charsets.UTF_8),namespace).also{require(it.isNotEmpty())}
    }

    suspend fun installed(manager:DistributionManager, includeDynamic: Boolean = true,
                          sources: Set<String>? = null):List<LiveChannel>{
        if (sources?.isEmpty() == true) return emptyList()
        val state=manager.store.snapshot()
        return PluginInventory.modules(state.getJSONObject("packages")).values
            .filter{sources==null||it.module.name in sources}
            .filter{it.enabled&&(it.module.type=="iptv"||it.module.site?.has("liveChannels")==true||
                it.module.standalone && it.module.site?.optBoolean("liveCatalog")==true)&&it.module.minApp<=manager.installedCode}
            .filter{state.getJSONObject("repositories").optJSONObject(it.repo)?.optBoolean("enabled",true)==true}
            .sortedBy{it.module.id}.flatMap{module->
                runCatching{
                    val site = module.module.site
                    if(site != null) {
                        val policy=CommonPolicyRuntime.siteLivePolicy(state,module.repo)
                        val static = siteChannels(site,module.key,module.module.name)
                            .filter{it.web||mediaAllowed(policy,it.url)}
                        val dynamic = if (includeDynamic && site.optBoolean("liveCatalog")) {
                            val id = site.getString("id")
                            val invoke = requireNotNull(app.filmmerkezi.tv.core.PluginGateway.remote)
                            val result = invoke(id, "site", "liveCatalog", JSONObject().put("site", site))
                            dynamicChannels(result, site, module.key, module.module.name).filter {
                                policy.allows(it.url, CommonNetworkPolicy.Use.SITE)
                            }
                        } else emptyList()
                        (static + dynamic).map{it.copy(repository=module.repo)}
                    } else {
                        val policy=CommonPolicyRuntime.iptvPolicy(state,module.repo)
                        verified(manager,module.module,module.key).filter{it.web||mediaAllowed(policy,it.url)}
                            .map{it.copy(repository=module.repo,source=module.module.name)}
                    }
                }.getOrElse {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    emptyList()
                }
            }
    }

    fun playable(channels: List<LiveChannel>): List<LiveChannel> = channels.filterNot(LiveChannel::web)

    fun mediaAllowed(policy: CommonNetworkPolicy, url: String): Boolean =
        if (policy.publicLiveMedia) UserIptvNetwork.publicAddress(url) != null
        else policy.allows(url, CommonNetworkPolicy.Use.MEDIA)

    fun dynamicChannels(result: JSONObject, site: JSONObject, namespace: String, source: String): List<LiveChannel> {
        val base = requireNotNull(address(site.getString("base")))
        val rows = result.getJSONArray("channels")
        require(rows.length() <= 128)
        if (rows.length() == 0) return emptyList()
        val validated = org.json.JSONArray()
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val url = requireNotNull(address(row.getString("url")))
            require(url.host == base.host)
            validated.put(JSONObject().put("id", row.getString("id")).put("name", row.getString("name"))
                .put("group", row.optString("group")).put("kind", row.getString("kind"))
                .put("logo", row.optString("logo")).put("url", url.toString()).put("mode", "media"))
        }
        return siteChannels(JSONObject().put("base", base.toString()).put("liveChannels", validated), namespace, source)
            .map { it.copy(liveSiteId = site.getString("id")) }
    }

    fun siteChannels(site: JSONObject, namespace: String, source: String): List<LiveChannel> {
        val rows = site.optJSONArray("liveChannels") ?: return emptyList()
        require(rows.length() in 1..128)
        val ids = mutableSetOf<String>()
        val base = requireNotNull(address(site.getString("base")))
        return (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            val key = row.getString("id")
            require(key.matches(Regex("[a-z0-9][a-z0-9-]{0,63}")) && ids.add(key))
            val name = row.getString("name")
            val group = row.optString("group")
            require(name.isNotBlank() && name.length <= 160 && group.length <= 80)
            require((name + group).none(Char::isISOControl))
            val kind = row.getString("kind")
            require(kind in setOf("channel", "match"))
            val mode = row.getString("mode")
            val url = requireNotNull(address(row.getString("url")))
            require(mode == "media" || mode == "web" && url.host == base.host)
            val playlistPage = row.optString("playlistPage").takeIf(String::isNotEmpty)?.let {
                val page = requireNotNull(address(it))
                require(mode == "media" && page.host == base.host && url.query == null &&
                    url.encodedPath.endsWith(".m3u8", ignoreCase = true))
                page.toString()
            }.orEmpty()
            val logo = row.optString("logo").takeIf(String::isNotEmpty)?.let { requireNotNull(address(it)).toString() }.orEmpty()
            val guidePage = row.optString("guidePage")
            val guideFormat = row.optString("guideFormat")
            if (guidePage.isNotEmpty() || guideFormat.isNotEmpty()) {
                require(mode == "media" && address(guidePage)?.host == base.host &&
                    guideFormat in setOf("broadcast-event", "dated-schedule"))
            }
            LiveChannel(UpdateProtocol.sha("$namespace/$key".toByteArray()),name,group,url.toString(),mode=="web",
                logo=logo,event=kind=="match",source=source,sitePackage=true,playlistPage=playlistPage,
                guidePage=guidePage,guideFormat=guideFormat)
        }
    }

    fun advertisedPlaylist(body: String, target: okhttp3.HttpUrl): String? {
        val prefix = Regex.escape(target.toString())
        val pattern = Regex(prefix + """\?[^\s"'<>\\]{1,2048}""")
        return pattern.findAll(body.replace("&amp;", "&"))
            .mapNotNull { address(it.value)?.takeIf { url ->
                url.host == target.host && url.encodedPath == target.encodedPath
            } }
            .maxByOrNull { url -> url.queryParameter("e")?.toLongOrNull() ?: 0L }
            ?.toString()
    }
    fun verified(manager:DistributionManager,m:UpdateProtocol.Module,key:String):List<LiveChannel>{
        val file=File(manager.store.directory,"objects/"+m.hash+".jar")
        require(file.length()==m.size.toLong()&&UpdateProtocol.sha(file.readBytes())==m.hash)
        return readPackage(file,key)
    }
}
