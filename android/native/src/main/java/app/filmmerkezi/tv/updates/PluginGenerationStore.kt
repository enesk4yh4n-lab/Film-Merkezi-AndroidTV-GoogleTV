package app.filmmerkezi.tv.updates

import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Immutable signed snapshots and pinned artifact files for an already resolved source. */
internal class PluginGenerationStore(private val distribution:File,
    private val now:()->Long=System::currentTimeMillis,
    private val alive:(Int)->Boolean=::pluginProcessAlive,
    private val pin:(File,File)->Unit={source,target->
        try { android.system.Os.link(source.path,target.path) }
        catch(_:Exception) { source.inputStream().use{input->target.outputStream().use{out->check(target.setReadOnly());input.copyTo(out)}} }
    }) {
    data class Generation(val token:String,val owner:String,val siteId:String,val ownerPid:Int,
        val state:JSONObject,val objects:File,val operations:Set<String>,val memoryPin:Boolean) {
        fun metadata()=JSONObject().put("token",token).put("owner",owner).put("siteId",siteId)
    }
    private val root=File(distribution,"generations").apply{mkdirs()}
    companion object {private val guard=Any();private val tokenPattern=Regex("[a-f0-9]{32}")}
    private fun <T> locked(block:()->T):T=synchronized(guard) {
        java.io.RandomAccessFile(File(root,".lock"),"rw").use{file->file.channel.lock().use{block()}}
    }
    private fun folder(token:String):File {require(tokenPattern.matches(token));return File(root,token)}
    private fun read(folder:File)=JSONObject(File(folder,"snapshot.json").readText(Charsets.UTF_8))
    private fun lease(folder:File)=JSONObject(File(folder,"lease.json").readText(Charsets.UTF_8))
    private fun writeLease(folder:File,value:JSONObject) {
        val temporary=File(folder,"lease.tmp")
        temporary.writeText(value.toString(),Charsets.UTF_8)
        java.nio.file.Files.move(temporary.toPath(),File(folder,"lease.json").toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }
    private fun decode(token:String,record:JSONObject,l:JSONObject):Generation {
        require(record.getInt("schemaVersion")==1)
        return Generation(token,record.getString("owner"),record.getString("siteId"),record.getInt("ownerPid"),
            record.getJSONObject("state"),File(folder(token),"objects"),
            l.optJSONArray("operations")?.let{a->List(a.length()){a.getString(it)}.toSet()}.orEmpty(),l.optBoolean("memoryPin"))
    }
    private fun liveFolders():List<File> = root.listFiles().orEmpty().filter{it.isDirectory&&tokenPattern.matches(it.name)}
    private fun reapLocked() {
        liveFolders().forEach { dir->
            val remove=runCatching {
                val record=read(dir);val l=lease(dir)
                !alive(record.getInt("ownerPid")) || !l.optBoolean("claimed")&&l.getLong("expiresAt")<now()
            }.getOrDefault(true)
            if(remove)check(dir.deleteRecursively()) { "Eski eklenti oturumu temizlenemedi" }
        }
    }
    fun reap()=locked{reapLocked()}
    fun create(state:JSONObject,owner:String,ownerPid:Int):Generation=locked {
        require(ownerPid>0) { "Eklenti oturumu çağıran süreç kimliği alınamadı" };reapLocked();require(liveFolders().size<32) { "Hazırlanan eklenti oturumu sınırı" }
        val packages=state.getJSONObject("packages");val selected=JSONObject();val repos=JSONObject();val visiting=mutableSetOf<String>()
        fun select(identity:String) {
            if(selected.has(identity))return
            require(visiting.add(identity)) { "Eklenti bağımlılık döngüsü" }
            val record=packages.getJSONObject(identity)
            require(record.optBoolean("enabled",true))
            val repoKey=record.getString("repo");val repo=state.getJSONObject("repositories").getJSONObject(repoKey)
            val raw=record.getString("manifest").toByteArray(Charsets.UTF_8)
            UpdateProtocol.verify(raw,record.getString("signature"),repo.getString("publicKey"))
            val module=UpdateProtocol.module(raw)
            require(identity==repo.getString("fingerprint")+"/"+module.id&&record.getString("artifact")==module.hash)
            require(!PackageAvailability.blocked(state,identity,module)) { "Yayından kaldırılmış eklentiyle yeni oturum açılamaz" }
            module.dependencies.forEach { dependency->
                val key=dependency.publisher+"/"+dependency.id
                val target=UpdateProtocol.module(packages.getJSONObject(key).getString("manifest").toByteArray())
                require(dependency.accepts(target.version));select(key)
            }
            visiting.remove(identity);selected.put(identity,record);repos.put(repoKey,repo)
        }
        select(owner)
        val ownerModule=UpdateProtocol.module(selected.getJSONObject(owner).getString("manifest").toByteArray())
        val siteId=ownerModule.site?.getString("id")?:error("Oturum sahibi site eklentisi olmalı")
        val token=UUID.randomUUID().toString().replace("-","")
        val dir=folder(token);check(dir.mkdir())
        try {
            val objects=File(dir,"objects").apply{check(mkdir())}
            selected.keys().forEach { identity->
                val hash=selected.getJSONObject(identity).getString("artifact")
                val source=File(distribution,"objects/$hash.jar");val target=File(objects,"$hash.jar")
                if(!target.exists()) {
                    require(source.isFile) { "Oturum için sabitlenecek eklenti dosyası bulunamadı" }
                    pin(source,target)
                    require(UpdateProtocol.sha(target.readBytes())==hash) { "Sabitlenen eklenti dosyası bozuk" }
                }
            }
            val snapshot=JSONObject().put("schemaVersion",1).put("owner",owner).put("siteId",siteId).put("ownerPid",ownerPid)
                .put("state",JSONObject().put("packages",selected).put("repositories",repos))
            val bytes=snapshot.toString().toByteArray(Charsets.UTF_8);require(bytes.size<=2*1024*1024)
            File(dir,"snapshot.json").writeBytes(bytes)
            val l=JSONObject().put("claimed",false).put("expiresAt",now()+90000).put("operations",JSONArray()).put("memoryPin",false)
            writeLease(dir,l)
            decode(token,snapshot,l)
        } catch(e:Throwable) { dir.deleteRecursively();throw e }
    }
    fun configure(token:String,session:PluginSessionSpec?):Generation=locked {
        val dir=folder(token);val record=read(dir);val l=lease(dir)
        require(session==null||session.siteId==record.getString("siteId"))
        l.put("operations",JSONArray(session?.operations.orEmpty().toList())).put("memoryPin",session!=null)
        writeLease(dir,l);decode(token,record,l)
    }
    fun load(token:String,callerPid:Int):Generation=locked {
        val dir=folder(token);val record=read(dir);val l=lease(dir)
        require(record.getInt("ownerPid")==callerPid&&alive(callerPid)) { "Eklenti oturumu başka sürece ait" }
        require(l.optBoolean("claimed")||l.getLong("expiresAt")>=now()) { "Hazırlanan eklenti oturumu sona erdi" }
        decode(token,record,l)
    }
    fun claim(token:String,callerPid:Int)=locked {
        val dir=folder(token);val record=read(dir);val l=lease(dir)
        require(record.getInt("ownerPid")==callerPid&&alive(callerPid))
        require(l.optBoolean("claimed")||l.getLong("expiresAt")>=now())
        writeLease(dir,l.put("claimed",true))
    }
    fun release(token:String,callerPid:Int)=locked {
        val dir=folder(token)
        if(dir.exists()){require(read(dir).getInt("ownerPid")==callerPid);check(dir.deleteRecursively())}
    }
    fun pinnedEntries():Set<String> = locked {
        reapLocked()
        liveFolders().flatMap{dir->val record=read(dir);val l=lease(dir)
            if(!l.optBoolean("memoryPin"))emptyList() else record.getJSONObject("state").getJSONObject("packages").let{p->
                p.keys().asSequence().map{key->val m=UpdateProtocol.module(p.getJSONObject(key).getString("manifest").toByteArray());key+"@"+m.version+":"+m.hash}.toList()
            }
        }.toSet()
    }
    fun permissionState(current:JSONObject):JSONObject=locked {
        reapLocked()
        val merged=JSONObject(current.toString());val repos=merged.getJSONObject("repositories")
        val folders=liveFolders()
        merged.put("activePluginGenerations",folders.isNotEmpty())
        folders.forEach { dir->
            val old=read(dir).getJSONObject("state").getJSONObject("repositories")
            old.keys().forEach{key->repos.put("$key@${dir.name}",old.getJSONObject(key))}
        }
        merged
    }
}
