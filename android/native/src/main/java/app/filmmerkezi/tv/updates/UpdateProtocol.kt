package app.filmmerkezi.tv.updates

import org.json.JSONObject
import org.json.JSONArray
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** All signatures cover the exact downloaded UTF-8 bytes, never re-serialized JSON. */
object UpdateProtocol {
    const val PLATFORM="android"
    const val RUNTIME="kotlin-dex-v1"
    const val INDEX="filmmerkezi-android-repository.json"
    const val SDK=2
    const val STANDALONE_SDK=3
    const val STANDALONE_RUNTIME="kotlin-dex-v3"
    const val IPTV_RUNTIME="iptv-m3u-v1"
    const val IPTV_SDK=1
    internal const val IPTV_SCHEMA=4 // Internal discriminator. IPTV has its own wire schema 1.
    const val INDEX_LIMIT=1024*1024
    const val MODULE_LIMIT=4*1024*1024
    fun sha(bytes:ByteArray):String {
        val digest=MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex="0123456789abcdef"
        return CharArray(digest.size*2).also { output ->
            digest.forEachIndexed { index, byte ->
                val value=byte.toInt() and 255
                output[index*2]=hex[value ushr 4];output[index*2+1]=hex[value and 15]
            }
        }.concatToString()
    }
    fun fingerprint(key:String)=sha(Base64.getDecoder().decode(key))
    fun verify(bytes:ByteArray,signature:String,key:String){
        require(signature.length<=2048){"İmza boyutu geçersiz"}
        val publicKey=KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(key)))
        require((publicKey as java.security.interfaces.RSAPublicKey).modulus.bitLength()>=2048){"Yayıncı anahtarı en az RSA-2048 olmalı"}
        require(Signature.getInstance("SHA256withRSA").run{initVerify(publicKey);update(bytes);verify(Base64.getMimeDecoder().decode(signature))}){"Yayıncı imzası doğrulanamadı"}
    }
    fun id(s:String):String {require(s.matches(Regex("[a-z][a-z0-9-]{0,63}"))){"Paket kimliği geçersiz"};return s}
    fun hash(s:String):String {require(s.matches(Regex("[a-f0-9]{64}"))){"Dosya özeti geçersiz"};return s}
    fun version(s:String):String {require(s.matches(Regex("[0-9]{1,4}\\.[0-9]{1,4}\\.[0-9]{1,4}"))){"Paket sürümü geçersiz"};return s}
    fun compare(a:String,b:String):Int {val x=version(a).split('.').map(String::toInt);val y=version(b).split('.').map(String::toInt);return (0..2).map{x[it].compareTo(y[it])}.firstOrNull{it!=0}?:0}
    fun path(s:String):String {require(s.length<=220&&s.matches(Regex("[A-Za-z0-9_./-]+"))&&!s.startsWith('/')&&s.split('/').all{it.isNotEmpty()&&it!="."&&it!=".."}){"Paket yolu geçersiz"};return s}
    private fun text(s:String,max:Int=200):String {require(s.isNotBlank()&&s.length<=max&&!s.any{it<' '&&it!='\n'}){"Paket metni geçersiz"};return s}
    private fun json(bytes:ByteArray,limit:Int):JSONObject {require(bytes.size<=limit){"Bildirim boyut sınırını aştı"};return JSONObject(bytes.toString(Charsets.UTF_8))}
    private fun positive(o:JSONObject,k:String)=o.getLong(k).also{require(it in 1..Int.MAX_VALUE.toLong()){"Geçersiz $k"}}.toInt()
    data class Entry(val id:String,val version:String,val type:String,val name:String,val manifest:String,val hash:String,val minApp:Int)
    data class PolicyFile(val path:String,val hash:String,val size:Int,val revision:Long)
    data class Index(val id:String,val name:String,val publicKey:String,val revision:Int,val packages:List<Entry>,val policy:PolicyFile?=null,val schema:Int=1,val publicLiveMedia:Boolean=false,val packageStateDeclaration:String?=null) {
        internal val packageStates:Map<String,PackageDecision> = PackageAvailability.parse(packageStateDeclaration?.let(::JSONArray))
    }
    private fun schema(o:JSONObject):Int {
        val number=o.getInt("schemaVersion")
        if(o.getString("runtime")==IPTV_RUNTIME){
            require(number==1&&o.getString("platform")==PLATFORM)
            return IPTV_SCHEMA
        }
        val runtime=when(number){1->RUNTIME;2->"kotlin-dex-v2";3->STANDALONE_RUNTIME;else->null}
        require(runtime!=null&&o.getString("platform")==PLATFORM&&o.getString("runtime")==runtime) {
            "Bu depo Android Kotlin eklenti deposu değil"
        }
        return number
    }
    fun index(bytes:ByteArray):Index {
        val o=json(bytes,INDEX_LIMIT)
        val schema=schema(o)
        val unified=schema>=2
        val all=o.getJSONArray("packages");require(all.length()<=512){"Depo paket sınırını aştı"}
        val entries=(0 until all.length()).map{i->val p=all.getJSONObject(i);val pid=id(p.getString("id"));val v=version(p.getString("version"));val type=p.getString("type")
            require(allowedKind(schema,type,pid));val manifest=path(p.getString("manifest"));require(manifest=="packages/$pid/$v/manifest.json")
            Entry(pid,v,type,text(p.getString("name")),manifest,hash(p.getString("manifestSha256")),positive(p,"minAppVersionCode"))}
        require(entries.map{it.id+"@"+it.version}.distinct().size==entries.size){"Depoda yinelenen sürüm"}
        val key=o.getString("publicKey");require(key.length in 300..1500);fingerprint(key)
        val policy=if(unified){val p=o.getJSONObject("networkPolicy");PolicyFile(path(p.getString("path")),hash(p.getString("sha256")),positive(p,"size"),p.getLong("revision")).also{require(it.path.endsWith(".json")&&it.size<=256*1024&&it.revision>0)}}else null
        val publicLiveMedia = if (o.has("publicLiveMedia")) {
            require(schema == STANDALONE_SDK || schema == IPTV_SCHEMA)
            o.get("publicLiveMedia").let { require(it is Boolean); it }
        } else false
        val decisions=if(o.has("packageStates"))o.getJSONArray("packageStates").toString() else null
        return Index(id(o.getString("id")),text(o.getString("name")),key,positive(o,"revision"),entries,policy,schema,publicLiveMedia,decisions)
    }
    data class Dependency(val publisher:String,val id:String,val min:String,val max:String){fun accepts(v:String)=compare(v,min)>=0&&compare(v,max)<0}
    fun isInstallable(type:String)=type=="site"||type=="iptv"
    private fun allowedKind(schema:Int,type:String,id:String)=when {
        schema==IPTV_SCHEMA -> type=="iptv"&&id.matches(Regex("iptv[0-9]{3}"))
        schema==1 -> type in setOf("site","resolver")
        type=="site" -> id.matches(Regex("[pc][0-9]{3}"))
        schema==3&&type=="resolver" -> id.matches(Regex("component-[a-z][a-z0-9-]{0,47}"))
        else -> false
    }
    data class Module(val id:String,val version:String,val type:String,val name:String,val minApp:Int,val minSdk:Int,val entry:String,val site:JSONObject?,val dependencies:List<Dependency>,val origins:List<String>,val artifact:String,val hash:String,val size:Int,val unified:Boolean=false,val minPolicy:Long=0,val standalone:Boolean=false,val extensionDeclaration:String?=null) {
        internal val serviceContract = PluginServiceContract.parse(extensionDeclaration?.let(::JSONObject))
        internal val repositorySchema get()=when{type=="iptv"->IPTV_SCHEMA;standalone->3;unified->2;else->1}
        internal val embeddedPlayback = site?.let(app.filmmerkezi.tv.core.EmbeddedPlaybackPolicy::fromManifest)
    }
    fun module(bytes:ByteArray):Module {
        val o=json(bytes,65536)
        val schema=schema(o)
        val unified=schema>=2
        val standalone=schema==STANDALONE_SDK
        val sdk=when(schema){IPTV_SCHEMA->IPTV_SDK;3->STANDALONE_SDK;2->SDK;else->1}
        require(o.getInt("sdkMin")<=sdk&&o.getInt("sdkMax")>sdk){"Eklenti için daha yeni bir uygulama gerekiyor"}
        val pid=id(o.getString("id"));val v=version(o.getString("version"));val type=o.getString("type")
        require(allowedKind(schema,type,pid)){"Eklenti veya bileşen kimliği geçersiz"}
        if(unified)require(!o.has("origins")){"Ortak ağ politikası gerekli"}
        val entry=if(type=="iptv"){require(!o.has("entryClass"));""}else o.getString("entryClass").also{require(it.matches(Regex("app\\.filmmerkezi\\.addon\\.[A-Za-z0-9_.$]+")))}
        val site=o.optJSONObject("site");require((type=="site")== (site!=null));site?.let{id(it.getString("id"));text(it.getString("name"));java.net.URI(it.getString("base")).let{u->require(u.scheme=="https"&&u.host!=null&&u.rawUserInfo==null&&u.port==-1&&(u.rawPath.isNullOrEmpty()||u.rawPath=="/"))}}
        site?.let{
            if(it.has("liveChannels")){
                require(standalone)
                LiveChannels.siteChannels(it,pid,pid)
            }
            if(it.has("episodeNumbering"))require(standalone&&it.getString("episodeNumbering") in setOf("seasoned","continuous","mixed"))
            app.filmmerkezi.tv.core.CatalogSection.fromManifest(it)
            app.filmmerkezi.tv.core.PluginImageHeaders.parse(it)
            if(it.optJSONObject("embeddedPlayback")?.optBoolean("commonNetwork",false)==true)require(unified){"Ortak oynatma izni SDK v2 gerektiriyor"}
            it.optJSONObject("embeddedPlayback")?.let{browser->
                require((browser.optString("profile") == "browser-hls-v1")==standalone) {
                    "Tarayıcı profili eklenti SDK sürümüyle uyuşmuyor"
                }
            }
            if(it.has("browserPlaybackOrigin")) {
                val value = it.get("browserPlaybackOrigin")
                require(value is String && value.matches(Regex("https://[a-z0-9.-]+/?")))
                require(java.net.URI(value).host != null)
            }
        }
        val deps=o.optJSONArray("dependencies")?:JSONArray();require(deps.length()<=16)
        val dependencies=(0 until deps.length()).map{i->val d=deps.getJSONObject(i);Dependency(hash(d.getString("publisher")),id(d.getString("id")),version(d.getString("minVersion")),version(d.getString("maxVersion"))).also{require(compare(it.min,it.max)<0)}}
        require(dependencies.map{it.publisher+"/"+it.id}.distinct().size==dependencies.size)
        if(schema==IPTV_SCHEMA)require(dependencies.isEmpty()&&!o.has("site"))
        if(schema==2)require(dependencies.isEmpty()){"Tek paket harici çözümleyici bağımlılığı içeremez"}
        if(standalone)require(if(type=="site")dependencies.all{it.id.startsWith("component-")}else dependencies.isEmpty()) {
            "Bağımsız eklentiler yalnız yönetilen bileşenleri kullanabilir"
        }
        val artifactName=if(schema==IPTV_SCHEMA)"channels.zip" else "plugin.jar"
        val a=o.getJSONObject("artifact");val p=path(a.getString("path"));require(p=="packages/$pid/$v/$artifactName");val size=positive(a,"size");require(size<=MODULE_LIMIT)
        val origins=if(unified)JSONArray()else o.getJSONArray("origins");require(unified||origins.length() in 1..256)
        val allowed=(0 until origins.length()).map{origins.getString(it).also{origin->require(origin.matches(Regex("https://(?:\\*\\.)?[a-z0-9][a-z0-9.{}-]+")))}}
        val minPolicy=if(unified)o.getLong("minNetworkPolicyRevision").also{require(it>0)}else 0
        if (o.has("extensionApi")) {
            require(standalone) { "Hizmet sözleşmesi bağımsız eklenti gerektirir" }
            PluginServiceContract.parse(o.getJSONObject("extensionApi")).also {
                it.requireSupported(PluginServiceContract.hostServices)
            }
        }
        return Module(pid,v,type,text(o.getString("name")),positive(o,"minAppVersionCode"),positive(o,"minSdk"),entry,site,dependencies,allowed,p,hash(a.getString("sha256")),size,unified,minPolicy,standalone,o.optJSONObject("extensionApi")?.toString())
    }
    data class Release(val code:Int,val name:String,val minSdk:Int,val url:String,val size:Int,val hash:String,val certificate:String,val notes:String)
    fun release(bytes:ByteArray):Release {
        val o=json(bytes,65536);require(o.getInt("schemaVersion")==1&&o.getString("packageName")=="app.filmmerkezi.tv")
        val size=positive(o,"size");require(size<=64*1024*1024)
        val url=o.getString("url");require(url.startsWith("https://github.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV/releases/download/"))
        return Release(positive(o,"versionCode"),text(o.getString("versionName"),40),positive(o,"minSdk"),url,size,hash(o.getString("sha256")),hash(o.getString("certificateSha256")),text(o.getString("notes"),4000))
    }
}
