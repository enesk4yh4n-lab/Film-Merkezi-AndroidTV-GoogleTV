package app.filmmerkezi.tv.updates

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.zip.ZipFile

internal data class LiveChannel(val id:String,val name:String,val group:String,val url:String,val web:Boolean,val repository:String="")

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
                    channels.putIfAbsent(key,LiveChannel(key,name,group,addr.toString(),isWeb))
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

    fun installed(manager:DistributionManager):List<LiveChannel>{
        val state=manager.store.snapshot()
        return PluginInventory.modules(state.getJSONObject("packages")).values
            .filter{it.enabled&&it.module.type=="iptv"&&it.module.minApp<=manager.installedCode}
            .filter{state.getJSONObject("repositories").optJSONObject(it.repo)?.optBoolean("enabled",true)==true}
            .sortedBy{it.module.id}.flatMap{module->
                runCatching{
                    val policy=CommonPolicyRuntime.iptvPolicy(state,module.repo)
                    verified(manager,module.module,module.key).filter{it.web||policy.allows(it.url,CommonNetworkPolicy.Use.MEDIA)}
                        .map{it.copy(repository=module.repo)}
                }.getOrDefault(emptyList())
            }
    }
    fun verified(manager:DistributionManager,m:UpdateProtocol.Module,key:String):List<LiveChannel>{
        val file=File(manager.store.directory,"objects/"+m.hash+".jar")
        require(file.length()==m.size.toLong()&&UpdateProtocol.sha(file.readBytes())==m.hash)
        return readPackage(file,key)
    }
}
