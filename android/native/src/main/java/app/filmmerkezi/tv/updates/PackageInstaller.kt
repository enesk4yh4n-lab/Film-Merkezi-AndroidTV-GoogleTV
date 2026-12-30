package app.filmmerkezi.tv.updates

import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.*
import java.io.File
import java.util.zip.ZipFile

/** A downloaded set is staged atomically. Existing/previous sets stay referenced until acceptance. */
class PackageInstaller(private val manager:DistributionManager) {
    companion object{private val mutex=Mutex()}
    data class Candidate(val repo:JSONObject,val manifest:UpdateProtocol.Module,val raw:ByteArray,val signature:String,val replaces:List<String> = emptyList()){val identity get()=repo.getString("fingerprint")+"/"+manifest.id}
    private data class IndexedEntry(val repo:JSONObject,val entry:UpdateProtocol.Entry,val schema:Int)
    private suspend fun manifest(indexed:IndexedEntry):Candidate = coroutineScope {
        val (repo,e,schema)=indexed
        val base=repo.getString("url").substringBeforeLast('/')+"/"
        val signature=async{manager.transport.bytes(base+e.manifest.removeSuffix(".json")+".sig",2048)}
        val raw=manager.transport.bytes(base+e.manifest);require(UpdateProtocol.sha(raw)==e.hash){"Manifest özeti eşleşmiyor"}
        val sig=signature.await().toString(Charsets.US_ASCII)
        UpdateProtocol.verify(raw,sig,repo.getString("publicKey"));val m=UpdateProtocol.module(raw)
        require(PackageAvailability.decisions(repo)[m.id]?.blocks(m.version)!=true) { "${m.id.uppercase()} yayından kaldırıldı" }
        require(schema==m.repositorySchema){"Paket ve depo SDK biçimi uyuşmuyor"}
        CommonPolicyRuntime.validate(repo,m)
        if(m.standalone)require(m.dependencies.all{it.publisher==repo.getString("fingerprint")}){"Yönetilen bileşen aynı yayıncıya ait olmalı"}
        require(m.id==e.id&&m.version==e.version&&m.type==e.type&&m.minApp==e.minApp){"Depo kaydı ve manifest uyuşmuyor"}
        require(m.minApp<=manager.installedCode&&m.minSdk<=Build.VERSION.SDK_INT){"Bu eklenti için daha yeni uygulama/Android gerekiyor"}
        Candidate(repo,m,raw,sig)
    }
    suspend fun plan(repoKey:String,pluginId:String):List<Candidate> =
        planBatch(listOf(repoKey to pluginId),"Uyumlu bağımlılık takımı bulunamadı")

    internal suspend fun planBatch(requests:List<Pair<String,String>>,conflictMessage:String,
        reinstall:Boolean=false):List<Candidate> {
        val snapshot=manager.store.snapshot()
        val repositories=snapshot.getJSONObject("repositories")
        val all=repositories.keys().asSequence().map(repositories::getJSONObject).filter{it.optBoolean("enabled",true)}
            .flatMap{repo->val index=manager.index(repo);index.packages.asSequence()
                .filter{index.packageStates[it.id]?.blocks(it.version)!=true}.map{IndexedEntry(repo,it,index.schema)}}.toList()
        val existing=if(reinstall)JSONObject()else snapshot.optJSONObject("pending")?:snapshot.getJSONObject("packages")
        val verified=mutableMapOf<IndexedEntry,Candidate>()
        val combined=linkedMapOf<String,Candidate>()
        for((repoKey,pluginId) in requests){
            val root=all.filter{it.repo.getString("key")==repoKey&&it.entry.id==pluginId&&it.entry.minApp<=manager.installedCode}
                .maxWithOrNull{a,b->UpdateProtocol.compare(a.entry.version,b.entry.version)}
            requireNotNull(root){"Uyumlu paket yok; uygulamayı güncelleyin"}
            val plan=planRoot(root,all,existing){item->verified[item]?:manifest(item).also{verified[item]=it}}
            for(candidate in plan){
                val previous=combined[candidate.identity]
                require(previous==null||previous.manifest.version==candidate.manifest.version){conflictMessage}
                combined[candidate.identity]=candidate
            }
        }
        val staged=JSONObject(existing.toString())
        combined.values.forEach{replaceRecord(staged,it)}
        PackageSets.validate(snapshot,staged,manager.installedCode,Build.VERSION.SDK_INT)
        return combined.values.toList()
    }

    private suspend fun planRoot(rootEntry:IndexedEntry,all:List<IndexedEntry>,existing:JSONObject,
        read:suspend (IndexedEntry)->Candidate):List<Candidate> {
        var steps=0
        data class Need(val publisher:String,val id:String,val min:String,val max:String,val exact:Candidate?=null)
        suspend fun solve(todo:List<Need>,chosen:Map<String,Candidate>,visiting:Set<String>):Map<String,Candidate>? {
            check(++steps<=8192){"Bağımlılık çözümleme sınırı"};if(todo.isEmpty())return chosen
            val n=todo.first();val identity=n.publisher+"/"+n.id
            if(identity in visiting)return null
            val selected=chosen[identity];if(selected!=null)return if(n.exact?.manifest?.version?.let{it==selected.manifest.version}?:UpdateProtocol.Dependency(n.publisher,n.id,n.min,n.max).accepts(selected.manifest.version))solve(todo.drop(1),chosen,visiting)else null
            val options=if(n.exact!=null)listOf(n.exact)else all.filter{it.repo.getString("fingerprint")==n.publisher&&it.entry.id==n.id&&it.entry.type=="resolver"&&it.entry.minApp<=manager.installedCode&&UpdateProtocol.Dependency(n.publisher,n.id,n.min,n.max).accepts(it.entry.version)}.sortedWith{a,b->UpdateProtocol.compare(b.entry.version,a.entry.version)}.map{read(it)}
            for(c in options){
                val deps=c.manifest.dependencies.map{Need(it.publisher,it.id,it.min,it.max)}
                // The selected map catches incompatible diamonds; validate cycles separately after solving.
                val found=solve(deps+todo.drop(1),chosen+(identity to c),visiting)
                if(found!=null)return found
            };return null
        }
        val root=read(rootEntry);val chosen=solve(listOf(Need(root.repo.getString("fingerprint"),root.manifest.id,"0.0.0","9999.9999.9999",root)),emptyMap(),emptySet())?:error("Uyumlu bağımlılık takımı bulunamadı")
        val replacements=PackageSets.replacedProviders(existing,chosen.mapValues{it.value.manifest});val removed=replacements.values.flatten().toSet()
        val order=mutableListOf<Candidate>();val visiting=mutableSetOf<String>();val visited=mutableSetOf<String>()
        fun visit(c:Candidate){if(c.identity in visited)return;require(visiting.add(c.identity)){"Bağımlılık döngüsü"};c.manifest.dependencies.forEach{visit(chosen.getValue(it.publisher+"/"+it.id))};visiting.remove(c.identity);visited.add(c.identity);order.add(c)};chosen.values.forEach(::visit)
        for(c in chosen.values){existing.optJSONObject(c.identity)?.let{old->val previous=UpdateProtocol.module(old.getString("manifest").toByteArray());require(UpdateProtocol.compare(c.manifest.version,previous.version)>=0){"Normal guncelleme daha eski surume donemez; onceki paket setini kullanin"}}}
        require((existing.keys().asSequence().toSet()-removed+chosen.keys).size<=64){"64 kurulu paket sınırı"};return order.map{it.copy(replaces=replacements[it.identity].orEmpty())}
    }
    suspend fun install(plan:List<Candidate>,progress:(String,Long)->Unit={_,_->},onState:(InstallProgress)->Unit={})=mutex.withLock{
        require(plan.isNotEmpty());val total=plan.sumOf{it.manifest.size.toLong()};var completed=0L
        collectGarbage()
        val objects=File(manager.store.directory,"objects").apply{mkdirs()};val state=manager.store.snapshot();val staged=JSONObject((state.optJSONObject("pending")?:state.getJSONObject("packages")).toString())
        val replacements=PackageSets.replacedProviders(staged,plan.associate{it.identity to it.manifest})
        for(c in plan){require(c.replaces.toSet()==replacements[c.identity].orEmpty().toSet()){"Kurulum planı değişti; yeniden seçin."};requireNotOlder(staged,c)}
        for(c in plan){val m=c.manifest
            fetch(c,objects,completed,total,progress,onState)
            replaceRecord(staged,c)
            completed+=m.size
        }
        commitStaged(state,staged)
        onState(InstallProgress(InstallPhase.READY,"",total,total))
    }
    private fun record(c:Candidate)=JSONObject().put("repo",c.repo.getString("key"))
        .put("manifest",c.raw.toString(Charsets.UTF_8)).put("signature",c.signature)
        .put("artifact",c.manifest.hash).put("enabled",true)

    private fun replaceRecord(set:JSONObject,c:Candidate){
        val old=set.optJSONObject(c.identity)?:c.replaces.firstNotNullOfOrNull(set::optJSONObject)
        c.replaces.forEach(set::remove)
        set.put(c.identity,record(c).put("enabled",old?.optBoolean("enabled",true)?:true))
    }

    private suspend fun fetch(c:Candidate,objects:File,completed:Long,total:Long,
        progress:(String,Long)->Unit,onState:(InstallProgress)->Unit){
            val m=c.manifest
            val target=File(objects,m.hash+".jar")
            if(!target.exists()||target.length()!=m.size.toLong()||UpdateProtocol.sha(target.readBytes())!=m.hash){
                // Keep the accepted set available while its replacement is downloaded.
                val used=objects.listFiles().orEmpty().filter{it!=target}.sumOf{it.length()}
                require(used+m.size<=128L*1024*1024){"Eklenti alanı dolu; Sorun Giderme bölümünü açın"}
                // Do not remove even a damaged old object until a replacement can fit with journal headroom.
                require(manager.packageSpace(objects)>=m.size.toLong()+1024*1024){"Eklenti alanı dolu; boş alan açıp Sorun Giderme bölümünden yeniden deneyin"}
                if(target.exists())check(target.delete()){"Bozuk eklenti dosyası temizlenemedi"}
                val temporary=File(objects,"download-${m.hash}.jar")
                try{onState(InstallProgress(InstallPhase.DOWNLOADING,m.name,completed,total));manager.transport.download(c.repo.getString("url").substringBeforeLast('/')+"/"+m.artifact,temporary,m.size,m.hash){progress(m.name,it);onState(InstallProgress(InstallPhase.DOWNLOADING,m.name,completed+it,total))};onState(InstallProgress(InstallPhase.VERIFYING,m.name,completed+m.size,total));validateArtifact(temporary,m);require(temporary.renameTo(target)){"Doğrulanan paket yerleştirilemedi"}}finally{temporary.delete()}
            }
            currentCoroutineContext().ensureActive();onState(InstallProgress(InstallPhase.VERIFYING,m.name,completed+m.size,total))
            validateArtifact(target,m);require(target.setReadOnly()){"Paket salt okunur yapılamadı"}
    }
    private suspend fun commitStaged(state:JSONObject,staged:JSONObject,remaining:JSONObject?=null,finishJob:Boolean=false){
        PackageSets.validate(state,staged,manager.installedCode,Build.VERSION.SDK_INT)
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable){manager.store.commit{current->require(current.getJSONObject("packages").toString()==state.getJSONObject("packages").toString()){ "Kurulum sirasinda paket seti degisti; tekrar deneyin" };require(current.optJSONObject("pending")?.toString()==state.optJSONObject("pending")?.toString()){ "Hazir paket seti degisti; tekrar deneyin" };PackageSets.validate(current,staged,manager.installedCode,Build.VERSION.SDK_INT);current.put("pending",staged)
            if(finishJob){
                if(remaining==null) {
                    current.remove("installJob")
                    current.optJSONObject(PluginAutoRepair.FIELD)?.takeIf{it.optBoolean("ownsJob")}?.apply{put("phase","prepared");remove("problem")}
                } else current.put("installJob",remaining)
            }
        }}
    }

    data class JobItem(val key:String,val name:String,val status:String)

    fun job():List<JobItem> {
        val entries=manager.store.snapshot().optJSONObject("installJob")?:return emptyList()
        return entries.keys().asSequence().map{key->val entry=entries.getJSONObject(key)
            JobItem(key,entry.getString("name"),entry.getString("status"))}.toList()
    }

    internal fun jobSummary():InstallJobSummary {
        val state=manager.store.snapshot()
        val entries=state.optJSONObject("installJob")?:return InstallJobSummary(emptyList())
        val items=entries.keys().asSequence().map{key->
            val entry=entries.getJSONObject(key)
            val metadata=JSONObject(entry.getString("manifest"))
            val dependencies=metadata.optJSONArray("dependencies")?.let{a->List(a.length()){index->
                val d=a.getJSONObject(index);d.getString("publisher")+"/"+d.getString("id")
            }}.orEmpty()
            val problem=UpdateProblem.entries.firstOrNull{it.name==entry.optString("problem")}
            InstallJobItem(key,entry.getString("name"),entry.getString("status"),UpdateProtocol.isInstallable(metadata.optString("type")),dependencies,problem,
                entry.optInt("httpCode").takeIf{it in 400..599})
        }.toList()
        val available=(state.optJSONObject("pending")?:state.getJSONObject("packages")).keys().asSequence().toSet()
        return InstallJobSummary(items,available)
    }

    suspend fun beginJob(plan:List<Candidate>)=mutex.withLock {
        require(plan.isNotEmpty()&&plan.size<=64&&plan.map{it.identity}.distinct().size==plan.size)
        val entries=JSONObject()
        for(c in plan)entries.put(c.identity,record(c).put("name",c.manifest.name)
            .put("status","waiting").put("replaces",JSONArray(c.replaces)))
        manager.store.commit{state->
            require(!state.has("installJob")&&!state.has("pending")&&!manager.store.restartRequired)
            val staged=JSONObject(state.getJSONObject("packages").toString())
            val replacements=PackageSets.replacedProviders(staged,plan.associate{it.identity to it.manifest})
            for(c in plan){
                require(c.replaces.toSet()==replacements[c.identity].orEmpty().toSet()){"Kurulum planı değişti; yeniden seçin."}
                requireNotOlder(staged,c)
                replaceRecord(staged,c)
            }
            PackageSets.validate(state,staged,manager.installedCode,Build.VERSION.SDK_INT)
            // The current accepted set becomes the next rollback set at activation.
            // A previous rollback must not occupy the download budget indefinitely.
            state.remove("previous")
            state.put("installJob",entries)
        }
    }

    internal suspend fun repairRequests(selection:JSONArray):List<Pair<String,String>> {
        return (0 until selection.length()).mapNotNull { position ->
            val item=selection.getJSONObject(position)
            val repo=manager.repositories().singleOrNull{it.getString("key")==item.getString("repo")}
                ?:error("${item.getString("id").uppercase()} için eklenti deposu eksik")
            require(repo.optBoolean("enabled",true)){"Önce eklentinin deposunu etkinleştirin"}
            val index=manager.index(repo)
            if(index.packageStates[item.getString("id")]?.let{it.withdrawn&&it.beforeVersion==null}==true)return@mapNotNull null
            val options=index.packages.filter{UpdateProtocol.isInstallable(it.type)&&it.minApp<=manager.installedCode&&
                index.packageStates[it.id]?.blocks(it.version)!=true}
            val direct=options.firstOrNull{it.id==item.getString("id")}
            val entry=direct?:options.firstOrNull { entry ->
                item.optString("site").isNotBlank()&&
                    manifest(IndexedEntry(repo,entry,index.schema)).manifest.site?.optString("id")==item.getString("site")
            }
            requireNotNull(entry){"${item.getString("id").uppercase()} için uyumlu paket yok; eski paketlere dokunulmadı"}
            repo.getString("key") to entry.id
        }.distinct()
    }

    internal suspend fun beginRepairJob(plan:List<Candidate>,selection:JSONArray,requests:List<Pair<String,String>>,
        redownload:Boolean)=mutex.withLock {
        require(plan.isNotEmpty())
        check(PluginGenerationStore(manager.store.directory).pinnedEntries().isEmpty()){"Önce oynatmayı kapatın"}
        val staged=JSONObject()
        plan.forEach{staged.put(it.identity,record(it))}
        val enabled=JSONObject()
        requests.forEach { request ->
            val candidate=plan.single{it.repo.getString("key")==request.first&&it.manifest.id==request.second}
            val previous=(0 until selection.length()).map(selection::getJSONObject).first { item ->
                item.getString("repo")==request.first&&(item.getString("id")==request.second||
                    item.optString("site").isNotBlank()&&item.optString("site")==candidate.manifest.site?.optString("id"))
            }
            enabled.put(candidate.identity,previous.optBoolean("enabled",true))
        }
        val entries=JSONObject()
        plan.forEach{entries.put(it.identity,record(it).put("name",it.manifest.name)
            .put("status","waiting").put("replaces",JSONArray()))}
        manager.store.commit { state ->
            PackageSets.validate(state,staged,manager.installedCode,Build.VERSION.SDK_INT)
            PluginRepairState.reset(state,selection,enabled)
            state.put("installJob",entries)
        }
        ModuleRuntime.stop()
        ModuleRuntime.refreshAvailability(manager.store.snapshot())
        collectGarbage()
        if(redownload)plan.map{it.manifest.hash}.distinct().forEach { hash ->
            val file=File(manager.store.directory,"objects/$hash.jar")
            check(!file.exists()||file.delete()){"Eski eklenti dosyası temizlenemedi; onarımı yeniden deneyin"}
        }
    }

    /** Prepare a subset without resetting accepted packages or deleting unrelated objects. */
    internal suspend fun beginAutoRepairJob(plan:List<Candidate>,selection:JSONArray,journal:JSONObject)=mutex.withLock {
        require(plan.isNotEmpty())
        check(PluginGenerationStore(manager.store.directory).pinnedEntries().isEmpty()){"Önce oynatmayı kapatın"}
        val state=manager.store.snapshot()
        require(!state.has("installJob")&&!state.has("pending")&&!manager.store.restartRequired)
        val staged=JSONObject(state.getJSONObject("packages").toString())
        val enabled=JSONObject()
        for(i in 0 until selection.length()) {
            val item=selection.getJSONObject(i)
            val key=item.getString("publisher")+"/"+item.getString("id")
            enabled.put(key,item.optBoolean("enabled",true))
        }
        val entries=JSONObject()
        plan.forEach { candidate ->
            requireNotOlder(staged,candidate,repairing=true)
            replaceRecord(staged,candidate)
            val remembered=(0 until selection.length()).map(selection::getJSONObject).firstOrNull{item->
                item.getString("repo")==candidate.repo.getString("key")&&
                    (item.getString("id")==candidate.manifest.id||item.optString("site").isNotBlank()&&item.optString("site")==candidate.manifest.site?.optString("id"))
            }
            remembered?.let{enabled.put(candidate.identity,it.optBoolean("enabled",true))}
            entries.put(candidate.identity,record(candidate).put("name",candidate.manifest.name)
                .put("status","waiting").put("replaces",JSONArray(candidate.replaces)))
        }
        PackageSets.validate(state,staged,manager.installedCode,Build.VERSION.SDK_INT)
        manager.store.commit { current ->
            require(current.getJSONObject("packages").toString()==state.getJSONObject("packages").toString())
            require(!current.has("installJob")&&!current.has("pending")&&!manager.store.restartRequired)
            current.put("installJob",entries).put(PluginAutoRepair.FIELD,JSONObject(journal.toString())
                .put("phase","downloading").put("ownsJob",true).put("enabled",enabled))
        }
    }

    private fun requireNotOlder(set:JSONObject,c:Candidate,repairing:Boolean=false){
        val existing=set.optJSONObject(c.identity)?:return
        val raw=existing.getString("manifest").toByteArray(Charsets.UTF_8)
        if(repairing) {
            // A tampered local manifest is not an immutable signed version declaration.
            val repo=manager.store.snapshot().getJSONObject("repositories").getJSONObject(existing.getString("repo"))
            if(runCatching{UpdateProtocol.verify(raw,existing.getString("signature"),repo.getString("publicKey"))}.isFailure)return
        }
        val previous=UpdateProtocol.module(raw)
        val comparison=UpdateProtocol.compare(c.manifest.version,previous.version)
        require(comparison>0||comparison==0&&(raw.contentEquals(c.raw)||
            c.manifest.repositorySchema>previous.repositorySchema)){"Kurulu paket sürümü değişti; yeniden seçin."}
    }

    private fun readJob(state:JSONObject,entries:JSONObject):List<Candidate> {
        val repositories=state.getJSONObject("repositories")
        return entries.keys().asSequence().map{key->
            val e=entries.getJSONObject(key)
            val repo=repositories.getJSONObject(e.getString("repo"))
            require(repo.optBoolean("enabled",true)){"Depo kapalı"}
            val raw=e.getString("manifest").toByteArray(Charsets.UTF_8)
            val signature=e.getString("signature")
            UpdateProtocol.verify(raw,signature,repo.getString("publicKey"))
            val module=UpdateProtocol.module(raw)
            require(module.hash==e.getString("artifact")&&module.minApp<=manager.installedCode&&module.minSdk<=Build.VERSION.SDK_INT)
            require(PackageAvailability.decisions(repo)[module.id]?.blocks(module.version)!=true){"${module.id.uppercase()} yayından kaldırıldı"}
            Candidate(repo,module,raw,signature,e.getJSONArray("replaces").let{a->List(a.length()){a.getString(it)}}).also{require(it.identity==key)}
        }.toList()
    }

    internal suspend fun downloadJob(onState:(InstallJobStep)->Unit)=mutex.withLock {
        val state=manager.store.snapshot()
        val entries=state.getJSONObject("installJob")
        val plan=readJob(state,entries)
        val objects=File(manager.store.directory,"objects").apply{mkdirs()}
        collectGarbage()
        for(c in plan){
            val entry=entries.getJSONObject(c.identity)
            val target=File(objects,c.manifest.hash+".jar")
            if(entry.optString("status")=="ready"&&target.length()==c.manifest.size.toLong()&&UpdateProtocol.sha(target.readBytes())==c.manifest.hash)continue
            var failure:UpdateProblem?=null
            var httpCode:Int?=null
            val status=try{
                fetch(c,objects,0,c.manifest.size.toLong(),{_,_->}){update->
                    onState(InstallJobStep(c.identity,c.manifest.name,update.phase))
                }
                "ready"
            }catch(e:CancellationException){throw e}catch(e:Exception){manager.recordIssue(e);failure=UpdateProblem.classify(e);httpCode=(e as? UpdateHttpFailure)?.code;"failed"}
            manager.store.commit{state->state.getJSONObject("installJob").getJSONObject(c.identity).put("status",status).put("problem",failure?.name).put("httpCode",httpCode)}
        }
    }

    suspend fun stageReady(requireAll:Boolean=false)=mutex.withLock {
        val state=manager.store.snapshot()
        require(!manager.store.restartRequired)
        val entries=state.getJSONObject("installJob")
        val plan=readJob(state,entries).associateBy{it.identity}
        val existing=state.optJSONObject("pending")?:state.getJSONObject("packages")
        val staged=JSONObject(existing.toString())
        val used=mutableSetOf<String>()
        for(root in plan.values.filter{UpdateProtocol.isInstallable(it.manifest.type)}){
            val needed=linkedSetOf<String>()
            fun add(c:Candidate):Boolean {
                if(c.identity in needed)return true
                val file=File(manager.store.directory,"objects/"+c.manifest.hash+".jar")
                if(entries.getJSONObject(c.identity).optString("status")!="ready"||file.length()!=c.manifest.size.toLong()||
                    UpdateProtocol.sha(file.readBytes())!=c.manifest.hash)return false
                needed.add(c.identity)
                return c.manifest.dependencies.all{d->
                    val key=d.publisher+"/"+d.id
                    plan[key]?.let(::add)?:existing.optJSONObject(key)?.let{
                        d.accepts(UpdateProtocol.module(it.getString("manifest").toByteArray(Charsets.UTF_8)).version)
                    }?:false
                }
            }
            if(!add(root))continue
            val next=JSONObject(staged.toString())
            for(key in needed){val c=plan.getValue(key)
                requireNotOlder(next,c,repairing=state.optJSONObject(PluginAutoRepair.FIELD)?.optBoolean("ownsJob")==true)
                replaceRecord(next,c)
            }
            if(runCatching{PackageSets.validate(state,next,manager.installedCode,Build.VERSION.SDK_INT)}.isFailure)continue
            for(key in needed)replaceRecord(staged,plan.getValue(key))
            used.addAll(needed)
        }
        require(used.isNotEmpty()){ "Bağımlılıklarıyla birlikte hazır eklenti yok" }
        require(!requireAll||used.size==plan.size){"Seçilen eklentilerin tamamı doğrulanamadı"}
        used.forEach{entries.remove(it)}
        PluginRepairState.applyEnabled(state,staged)
        PluginAutoRepair.applyEnabled(state,staged)
        commitStaged(state,staged,entries.takeIf{it.length()>0},true)
    }

    suspend fun cancelJob()=mutex.withLock { manager.store.commit{it.remove("installJob")} }
    private fun validateArtifact(file:File,m:UpdateProtocol.Module){
        if(m.type=="iptv") LiveChannels.readPackage(file,m.id) else validateJar(file,m.standalone)
    }
    fun validateJar(file:File, standalone:Boolean=false){
        // Independent packages include their own resolver dependencies.
        val expandedLimit = (if (standalone) 12L else 8L) * 1024 * 1024
        ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().toList()
            require(entries.size in 1..64 && entries.any { it.name == "classes.dex" } &&
                entries.map { it.name }.distinct().size == entries.size) { "Geçerli Kotlin/DEX paketi değil" }
            var total = 0L
            val buffer = ByteArray(8192)
            for (entry in entries) {
                UpdateProtocol.path(entry.name.trimEnd('/'))
                require(!entry.name.endsWith(".so") && !entry.name.startsWith("lib/")) { "Native ikili site eklentisiyle kurulamaz" }
                if (entry.isDirectory) continue
                zip.getInputStream(entry).use { input ->
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= expandedLimit) { "Açılmış paket boyut sınırı" }
                    }
                }
            }
        }
    }
    suspend fun activate(){manager.store.commit{s->val pending=s.optJSONObject("pending")?:error("Hazir paket yok");PackageSets.validate(s,pending,manager.installedCode,Build.VERSION.SDK_INT);PackageSets.rememberSites(s,s.getJSONObject("packages"),pending);s.put("previous",s.getJSONObject("packages")).put("packages",pending).put("bootPending",false).put("needsBoot",true);s.remove("pending");s.optJSONObject(PluginAutoRepair.FIELD)?.put("phase","verifying")}}
    fun removalPlan(identity:String):PluginRemoval {val state=manager.store.snapshot();return PluginRemovals.plan(state.optJSONObject("pending")?:state.getJSONObject("packages"),identity)}
    suspend fun remove(identity:String)=remove(removalPlan(identity),false)
    internal suspend fun removeRepository(key:String)=mutex.withLock{
        check(PluginGenerationStore(manager.store.directory).pinnedEntries().isEmpty()){"Önce oynatıcıdan çıkın"}
        manager.store.commit{RepositoryRemoval.apply(it,key)}
        // Metadata removal is already durable. Failed file cleanup can be retried independently.
        runCatching{collectGarbage()}.onFailure(manager::recordIssue)
    }
    suspend fun remove(plan:PluginRemoval,includeUnused:Boolean)=mutex.withLock{manager.store.commit{s->
        val next=PluginRemovals.apply(s.optJSONObject("pending")?:s.getJSONObject("packages"),plan,includeUnused)
        PackageSets.validate(s,next,manager.installedCode,Build.VERSION.SDK_INT);s.put("pending",next)
    }}
    suspend fun clearPending(){manager.store.commit{it.remove("pending")}}
    fun collectGarbage(){
        PluginGenerationStore(manager.store.directory).reap()
        val state=manager.store.snapshot();val referenced=mutableSetOf<String>()
        for(name in listOf("packages","pending","previous","installJob","quarantinedPackages")){val set=state.optJSONObject(name)?:continue;set.keys().forEach{referenced.add(set.getJSONObject(it).getString("artifact")+".jar")}}
        File(manager.store.directory,"objects").listFiles().orEmpty().filter{it.isFile&&it.name !in referenced&&(it.name.matches(Regex("[a-f0-9]{64}\\.jar"))||it.name.matches(Regex("download-[a-f0-9]{64}\\.jar")))}.forEach{require(it.delete()){"Kullanılmayan paket temizlenemedi"}}
    }
    suspend fun cleanup():Long=mutex.withLock{val before=File(manager.store.directory,"objects").listFiles().orEmpty().sumOf{it.length()};collectGarbage();before-File(manager.store.directory,"objects").listFiles().orEmpty().sumOf{it.length()}}
    suspend fun accept(){manager.store.commit{
        it.put("bootPending",false);it.remove("runtimeError")
        if(it.optJSONObject(PluginAutoRepair.FIELD)?.optString("phase")=="verifying")it.remove(PluginAutoRepair.FIELD)
        if(PluginRepairState.completed(it)){it.remove("pluginRepair");it.remove("quarantinedPackages")}
    }}
    suspend fun recover(){manager.store.commit{s->if(s.optBoolean("bootPending")){s.put("packages",s.optJSONObject("previous")?:JSONObject()).put("bootPending",false).put("recovered",true);s.remove("needsBoot");s.optJSONObject(PluginAutoRepair.FIELD)?.put("phase","failed")?.put("problem","BOOT")}}}
    suspend fun rollback(){manager.store.commit{s->val previous=s.optJSONObject("previous")?:error("Onceki paket seti yok");PackageSets.validate(s,previous,manager.installedCode,Build.VERSION.SDK_INT);s.put("pending",previous)}}
}
