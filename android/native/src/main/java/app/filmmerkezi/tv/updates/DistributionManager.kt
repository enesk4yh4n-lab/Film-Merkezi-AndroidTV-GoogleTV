package app.filmmerkezi.tv.updates

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.*
import java.io.File
import java.security.MessageDigest

data class DistributionStatus(val release:UpdateProtocol.Release?=null,val busy:Boolean=false,val message:String="",val apk:File?=null,val checkedAt:Long=0,val moduleUpdates:Int=0,
    val appCheck:CheckState=CheckState.UNCHECKED,val appError:String="",val repositoryChecks:Map<String,RepositoryCheck> = emptyMap(),val pluginError:String="")
internal enum class ApkDownloadPhase { IDLE, STARTING, DOWNLOADING, VERIFYING, READY, CANCELLED, FAILED }
internal data class ApkDownload(
    val code:Int=0,
    val phase:ApkDownloadPhase=ApkDownloadPhase.IDLE,
    val bytes:Long=0,
    val total:Long=0,
    val failure:UpdateProblem?=null,
    val restarted:Boolean=false,
    val highestPercent:Int=0,
){
    val running get()=phase in setOf(ApkDownloadPhase.STARTING,ApkDownloadPhase.DOWNLOADING,ApkDownloadPhase.VERIFYING)
    private fun percentAt(value:Long)=if(total>0)(100L*value.coerceIn(0,total)/total).toInt()else 0
    val percent get()=maxOf(highestPercent.coerceIn(0,100),percentAt(bytes))
    fun withProgress(value:Long)=copy(bytes=value,highestPercent=maxOf(percent,percentAt(value)))
}
data class RepositoryProbe(val url:String,val raw:ByteArray,val signature:String,val index:UpdateProtocol.Index){val fingerprint get()=UpdateProtocol.fingerprint(index.publicKey)}
class DistributionManager internal constructor(private val context:Context,val transport:UpdateTransport=UpdateTransport(context),verificationKey:String?=null,
    internal val packageSpace:(File)->Long={it.usableSpace}) {
    val store=DistributionStore(context)
    val notices=UpdateNoticeStore(context)
    private val discovery=RepositoryDiscovery({url,limit->transport.bytes(url,limit,10000)})
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val installRun=MutableStateFlow(PluginInstallRun())
    internal val pluginInstall=installRun.asStateFlow()
    @Volatile internal var restartPromptShown=false
    @Volatile private var unrecordedInstall:List<PackageInstaller.Candidate>?=null
    @Volatile private var repairRedownload=false
    private val operation=Mutex()
    @Volatile internal var autoRepairError:Throwable?=null;private set
    internal val autoRepair by lazy { PluginAutoRepairCoordinator(this,context.applicationContext) }
    internal fun autoRepairForeground(canChange:()->Boolean)=autoRepair.foreground(canChange)
    internal suspend fun autoRepairPass(canChange:()->Boolean) {
        operation.lock()
        try {
            suspend fun allowed()=withContext(Dispatchers.Main){canChange()&&!app.filmmerkezi.tv.PlaybackSession.hasActivePlayback()}&&
                !installRun.value.busy&&!apkRun.value.running&&!state.value.busy&&
                ModuleRuntime.inFlight==0&&PluginGenerationStore(store.directory).pinnedEntries().isEmpty()
            if(store.failure!=null||!allowed())return
            var snapshot=store.snapshot()
            if(store.restartRequired||snapshot.has("pending"))return
            val journal=snapshot.optJSONObject(PluginAutoRepair.FIELD)
            val installer=PackageInstaller(this)
            var ownedJob=journal!=null&&snapshot.has("installJob")&&journal.optBoolean("ownsJob")
            if(snapshot.has("installJob")&&!ownedJob)return
            val scan=autoRepair.scan()
            if(!scan.needed&&!ownedJob)return
            val latestToken=scan.token(snapshot)
            if(ownedJob&&scan.needed&&journal!!.getString("token")!=latestToken) {
                installer.cancelJob()
                ownedJob=false
            }
            val token=if(ownedJob)journal!!.getString("token")else latestToken
            if(!PluginAutoRepair.eligible(journal,token,System.currentTimeMillis()))return
            var saved=if(journal?.optString("token")==token)JSONObject(journal.toString())else
                JSONObject().put("token",token).put("attempts",0)
            try {
                if(!ownedJob) {
                    val keys=(0 until scan.selection.length()).map{scan.selection.getJSONObject(it).getString("repo")}.distinct()
                    for(key in keys)refresh(key)
                    if(!allowed())return
                    // A newly signed repository revision gives a failed repair a new candidate identity.
                    snapshot=store.snapshot()
                    saved.put("token",scan.token(snapshot)).put("phase","planning")
                    store.commit{it.put(PluginAutoRepair.FIELD,saved)}
                    val requests=installer.repairRequests(scan.selection)
                    if(requests.isEmpty())return
                    val plan=installer.planBatch(requests,"Eklentiler için ortak uyumlu sürüm bulunamadı",reinstall=true)
                    if(!allowed())return
                    installer.beginAutoRepairJob(plan,scan.selection,saved)
                }
                if(!allowed())return
                installRun.value=PluginInstallRun(busy=true,repair=true,automatic=true)
                try {
                    installer.downloadJob { step -> installRun.update{it.copy(step=step)} }
                    if(!withContext(Dispatchers.Main){canChange()&&!app.filmmerkezi.tv.PlaybackSession.hasActivePlayback()}||
                        ModuleRuntime.inFlight!=0||store.snapshot().has("pending"))return
                    val summary=installer.jobSummary()
                    if(!summary.complete) {
                        val problem=summary.items.firstOrNull{it.problem!=null}?.problem?:UpdateProblem.OTHER
                        store.commit{it.put(PluginAutoRepair.FIELD,PluginAutoRepair.failed(it.getJSONObject(PluginAutoRepair.FIELD),problem,System.currentTimeMillis()))}
                        return
                    }
                    installer.stageReady(true)
                    restartPromptShown=true
                } finally {installRun.value=PluginInstallRun()}
            } catch(e:CancellationException){throw e}
            catch(e:Exception) {
                autoRepairError=e
                recordIssue(e)
                store.commit{current->current.put(PluginAutoRepair.FIELD,PluginAutoRepair.failed(
                    current.optJSONObject(PluginAutoRepair.FIELD)?:saved,UpdateProblem.classify(e),System.currentTimeMillis()))}
            }
        } finally {operation.unlock()}
    }

    private var foregroundJob:Job?=null
    private var apkJob:Job?=null
    private val apkRun=MutableStateFlow(ApkDownload())
    internal val apkDownload=apkRun.asStateFlow()
    @Volatile private var inventoryCache:Pair<Long,PluginInventory>?=null
    @Volatile private var catalogCache:Pair<Long,PluginCatalog>?=null
    @Volatile private var policyCache:Pair<Long,List<PolicyRepository>>?=null
    val installedCode=context.packageManager.getPackageInfo(context.packageName,0).versionCode
    private val state=MutableStateFlow(DistributionStatus(message=store.failure?:store.snapshot().optString("runtimeError")))
    @Volatile var lastIssue:String="";private set
    fun recordIssue(error:Throwable){lastIssue=(error.message?:error.javaClass.simpleName).take(2000)}
    @Synchronized internal fun startPluginInstall(plan:List<PackageInstaller.Candidate>?=null) {
        if(installRun.value.busy)return
        restartPromptShown=false
        val toRecord=plan?:unrecordedInstall
        unrecordedInstall=toRecord
        val planned=toRecord?.count{UpdateProtocol.isInstallable(it.manifest.type)}?:0
        installRun.value=PluginInstallRun(busy=true,plannedProviders=planned)
        scope.launch{
            val installer=PackageInstaller(this@DistributionManager)
            var failure:UpdateProblem?=null
            try{
                operation.withLock {
                    if(toRecord!=null){installer.beginJob(toRecord);unrecordedInstall=null}
                    installer.downloadJob{step->installRun.update{it.copy(step=step)}}
                }
            }catch(e:CancellationException){throw e}catch(e:Exception){recordIssue(e);failure=UpdateProblem.classify(e)}
            finally{installRun.value=PluginInstallRun(plannedProviders=if(unrecordedInstall==null)0 else planned,failure=failure)}
        }
    }

    @Synchronized internal fun startPluginRepair(redownload:Boolean=repairRedownload,canChange:()->Boolean) {
        if(installRun.value.busy)return
        repairRedownload=redownload
        restartPromptShown=false
        installRun.value=PluginInstallRun(busy=true,repair=true)
        scope.launch {
            var failure:UpdateProblem?=null
            var planned=0
            try {
                operation.withLock {
                    check(withContext(Dispatchers.Main){canChange()}){"Önce oynatmayı kapatın"}
                    check(store.failure==null){store.failure.orEmpty()}
                    val installer=PackageInstaller(this@DistributionManager)
                    val snapshot=store.snapshot()
                    if(snapshot.has("pluginRepair")&&snapshot.has("installJob")) {
                        planned=installer.jobSummary().total
                    } else {
                        val selection=PluginRepairState.selection(snapshot)
                        require(selection.length()>0){"Yeniden kurulacak eklenti bulunamadı"}
                        planned=selection.length()
                        installRun.update{it.copy(plannedProviders=planned)}
                        val repoKeys=(0 until selection.length()).map{selection.getJSONObject(it).getString("repo")}.distinct()
                        for(repoKey in repoKeys)refresh(repoKey)
                        val requests=installer.repairRequests(selection)
                        require(requests.isNotEmpty()){"Seçili eklentilerin tamamı yayından kaldırılmış; yeniden kurulacak paket yok"}
                        planned=requests.size
                        installRun.update{it.copy(plannedProviders=planned)}
                        val plan=installer.planBatch(requests,"Eklentiler için ortak uyumlu sürüm bulunamadı",reinstall=true)
                        check(withContext(Dispatchers.Main){canChange()}){"Önce oynatmayı kapatın"}
                        installer.beginRepairJob(plan,selection,requests,redownload)
                    }
                    unrecordedInstall=null
                    installer.downloadJob{step->installRun.update{it.copy(step=step,plannedProviders=planned)}}
                }
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { recordIssue(e);failure=UpdateProblem.classify(e) }
            finally { installRun.value=PluginInstallRun(plannedProviders=planned,failure=failure,repair=true) }
        }
    }

    internal suspend fun inspectPlugins():List<String> = withContext(Dispatchers.IO) {
        val problems=mutableListOf<String>()
        store.failure?.let{problems.add(it)}
        val snapshot=store.snapshot()
        runCatching{PackageSets.validate(snapshot,snapshot.getJSONObject("packages"),installedCode,Build.VERSION.SDK_INT)}
            .onFailure{problems.add(it.message?:"Eklenti takımı doğrulanamadı")}
        val installed=snapshot.getJSONObject("packages")
        for(key in installed.keys()) {
            runCatching {
                val record=installed.getJSONObject(key)
                val module=UpdateProtocol.module(record.getString("manifest").toByteArray(Charsets.UTF_8))
                val file=File(store.directory,"objects/${module.hash}.jar")
                require(file.isFile&&file.length()==module.size.toLong()&&UpdateProtocol.sha(file.readBytes())==module.hash){"${module.id.uppercase()} dosyası eksik veya bozuk"}
                val repo=snapshot.getJSONObject("repositories").getJSONObject(record.getString("repo"))
                if(index(repo).schema>module.repositorySchema)problems.add("${module.id.uppercase()} eski eklenti biçimini kullanıyor")
            }.onFailure{problems.add(it.message?:"Eklenti kaydı okunamadı")}
        }
        if(snapshot.has("installJob"))problems.add("Tamamlanmayı bekleyen eklenti kurulumu var")
        if(snapshot.has("pending")||store.restartRequired)problems.add("Uygulanmayı bekleyen eklenti değişiklikleri var")
        if(snapshot.has("pluginRepair"))problems.add("Eklenti onarımı tamamlanmayı bekliyor")
        snapshot.optString("runtimeError").takeIf{it.isNotBlank()}?.let(problems::add)
        PluginAutoRepair.failureMessage(snapshot)?.let(problems::add)
        problems.distinct()
    }
    val status:StateFlow<DistributionStatus> = state.asStateFlow()
    fun readyApk():File?=state.value.let{v->v.release?.let{release->v.apk?.takeIf{it==apkFile(release)&&it.length()==release.size.toLong()}}}
    private val key=verificationKey?:context.assets.open("update-public-key.txt").bufferedReader().use{it.readText().trim()}
    init {
        scope.launch { operation.withLock {
            try {
                val saved=store.snapshot()
                val raw=saved.optString("appFeed").takeIf{it.isNotBlank()}?.toByteArray(Charsets.UTF_8)?:return@withLock
                UpdateProtocol.verify(raw,saved.getString("appFeedSignature"),key)
                val release=UpdateProtocol.release(raw)
                require(release.code==saved.getInt("appHighestCode")&&UpdateProtocol.sha(raw)==saved.getString("appFeedHash"))
                if(release.code>installedCode&&state.value.release==null){
                    state.update{it.copy(release=release,appCheck=CheckState.AVAILABLE)}
                    restoreApk(release)
                }
            }catch(e:CancellationException){throw e}catch(e:Exception){recordIssue(e)}
        }}
    }
    companion object {
        const val APP_ROOT="https://raw.githubusercontent.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV/main/"
        private var singleton:DistributionManager?=null
        fun get(context:Context)=synchronized(this){singleton?:DistributionManager(context.applicationContext).also{singleton=it}}
    }
    @Synchronized fun foreground(playing:Boolean){if(playing){foregroundJob?.cancel();return}
        if(!apkRun.value.running&&!state.value.busy&&foregroundJob?.isActive!=true&&System.currentTimeMillis()-state.value.checkedAt>=1800000)foregroundJob=scope.launch{
        try{check()}catch(e:CancellationException){throw e}catch(e:Exception){recordIssue(e);state.update{it.copy(busy=false,pluginError=e.message.orEmpty())}}
    }}
    suspend fun check()=withContext(Dispatchers.IO){operation.withLock{
        DistributionChecks.run(state.value,installedCode,repositories().filter{it.optBoolean("enabled",true)}.map{RepositoryCheck(it.getString("key"),it.getString("name"))},application={
            readApplicationFeed()
        },refresh={refresh(it)},count={availableUpdates()},repositoryResult={state.value.repositoryChecks[it]},emit={state.value=it})
        restoreApk(state.value.release)
    }}
    private suspend fun readApplicationFeed():UpdateProtocol.Release {
            val bytes=transport.bytes(APP_ROOT+"update.json");val sig=transport.bytes(APP_ROOT+"update.sig",2048).toString(Charsets.US_ASCII);UpdateProtocol.verify(bytes,sig,key)
            val release=UpdateProtocol.release(bytes);val hash=UpdateProtocol.sha(bytes);val previous=store.snapshot()
            require(release.code>=previous.optInt("appHighestCode",0)){"Eski uygulama bildirimi reddedildi"}
            require(release.code!=previous.optInt("appHighestCode",0)||previous.optString("appFeedHash")==hash){"Aynı sürümde farklı bildirim reddedildi"}
            if(previous.optString("appFeedHash")!=hash||!previous.has("appFeed")){
                store.commit{it.put("appHighestCode",release.code).put("appFeedHash",hash)
                    .put("appFeed",bytes.toString(Charsets.UTF_8)).put("appFeedSignature",sig)}
            }
            return release
    }
    suspend fun checkApplication()=withContext(Dispatchers.IO){operation.withLock{
        state.update{it.copy(busy=true,appCheck=CheckState.CHECKING,appError="")}
        try{
            val release=readApplicationFeed()
            state.update{it.copy(release=release.takeIf{r->r.code>installedCode},appCheck=if(release.code>installedCode)CheckState.AVAILABLE else CheckState.CURRENT)}
            restoreApk(state.value.release)
        }catch(e:CancellationException){state.update{it.copy(appCheck=CheckState.CANCELLED)};throw e}
        catch(e:Exception){recordIssue(e);state.update{it.copy(appCheck=CheckState.FAILED,appError=e.message.orEmpty())}}
        finally{state.update{it.copy(busy=false)}}
    }}
    suspend fun checkPolicies()=withContext(Dispatchers.IO){operation.withLock{
        state.update{it.copy(busy=true)}
        try{for(repo in repositories().filter{it.optBoolean("enabled",true)&&it.has("networkPolicy")}){
            try{refresh(repo.getString("key"))}catch(e:CancellationException){throw e}catch(e:Exception){recordIssue(e)}
        }}finally{state.update{it.copy(busy=false)}}
    }}
    internal fun networkPolicyStatus():NetworkPolicyStatus {
        val revision=store.revision.value
        val facts=policyCache?.takeIf{it.first==revision}?.second?:NetworkPolicyStatus.facts(repositories()).also{policyCache=revision to it}
        return NetworkPolicyStatus.fromFacts(facts,state.value.repositoryChecks)
    }
    @OptIn(DelicateCoroutinesApi::class)
    @Synchronized internal fun startApkDownload():Job?{
        if(apkJob?.isCompleted==false)return apkJob
        val release=state.value.release?:return null
        if(readyApk()!=null)return null
        val previous=apkRun.value.takeIf{it.code==release.code}
        val bytes=previous?.bytes?:0
        val initial=ApkDownload(release.code,ApkDownloadPhase.STARTING,bytes,release.size.toLong(),
            highestPercent=if(bytes>0)previous?.percent?:0 else 0)
        apkRun.value=initial
        return scope.launch(start=CoroutineStart.ATOMIC){transferApk(release,initial)}.also{apkJob=it}
    }
    @Synchronized internal fun cancelApkDownload(){apkJob?.cancel()}
    suspend fun downloadApk(){startApkDownload()?.join()}

    private fun apkFile(release:UpdateProtocol.Release)=File(store.directory,"application-${release.code}.apk")
    private fun apkPart(release:UpdateProtocol.Release)=File(store.directory,"application-${release.code}-${release.hash}.partial.apk")
    private fun verifyApk(file:File,release:UpdateProtocol.Release) {
        require(file.length()==release.size.toLong()){"APK boyutu eşleşmiyor"}
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->
            val buffer=ByteArray(32768)
            while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}
        }
        require(digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}==release.hash){"Dosya özeti eşleşmiyor"}
        val info=context.packageManager.getPackageArchiveInfo(file.path,PackageManager.GET_SIGNATURES)?:error("APK okunamadı")
        require(info.packageName==context.packageName&&info.versionCode==release.code){"APK kimliği/sürümü eşleşmiyor"}
        require(info.signatures?.any{UpdateProtocol.sha(it.toByteArray())==release.certificate}==true){"APK imzası yayın bildirimiyle eşleşmiyor"}
        val own=context.packageManager.getPackageInfo(context.packageName,PackageManager.GET_SIGNATURES).signatures.orEmpty().map{UpdateProtocol.sha(it.toByteArray())}
        require(release.certificate in own){"Bu deneme kurulumundan kalıcı imzaya geçiş gerekiyor. Önce kayıtları dışa aktarın; uygulamayı kaldırarak devam etmeyin."}
    }
    private fun restoreApk(release:UpdateProtocol.Release?){
        if(apkRun.value.running)return
        if(release==null){state.update{it.copy(apk=null)};apkRun.value=ApkDownload();return}
        store.directory.listFiles().orEmpty().filter{file->
            apkArtifact.matches(file.name)&&!file.name.startsWith("application-${release.code}-")&&file!=apkFile(release)
        }.forEach{it.delete()}
        if(readyApk()!=null)return
        val file=apkFile(release)
        val partial=apkPart(release)
        val ready=file.isFile&&runCatching{verifyApk(file,release)}.onFailure{recordIssue(it);file.delete()}.isSuccess
        state.update{it.copy(apk=file.takeIf{ready})}
        val bytes=if(ready)release.size.toLong()else partial.length().takeIf{it in 1L..release.size.toLong()}?:0L
        val phase=when{ready->ApkDownloadPhase.READY;bytes>0->ApkDownloadPhase.CANCELLED;else->ApkDownloadPhase.IDLE}
        apkRun.value=ApkDownload(release.code,phase,bytes,release.size.toLong())
    }
    private val apkArtifact get()=Regex("application-[0-9]+(?:-[a-zA-Z0-9]+\\.partial)?\\.apk")
    internal fun pluginRestartState():PluginRestartState {
        val snapshot=store.snapshot()
        return PluginRestartState.from(snapshot,if(snapshot.has("installJob"))PackageInstaller(this).jobSummary().complete else false)
    }
    internal suspend fun applyPreparedPlugins():Boolean=withContext(Dispatchers.IO){
        val snapshot=store.snapshot()
        if(snapshot.optBoolean("bootPending"))return@withContext false
        if(snapshot.optBoolean("needsBoot"))return@withContext true
        if(pluginRestartState()!=PluginRestartState.READY)return@withContext false
        if(!store.restartRequired){
            val installer=PackageInstaller(this@DistributionManager)
            if(!store.snapshot().has("pending"))installer.stageReady(requireAll=true)
            installer.activate()
        }
        store.snapshot().optBoolean("needsBoot")
    }
    private suspend fun transferApk(release:UpdateProtocol.Release,initial:ApkDownload){
        val file=apkFile(release)
        val partial=apkPart(release)
        var outcome=initial.copy(phase=ApkDownloadPhase.CANCELLED)
        try{
            operation.withLock{
                require(state.value.release==release){"Yeni sürüm bildirimi değişti"}
                require(Build.VERSION.SDK_INT>=release.minSdk){"Bu Android sürümü yeni APK'yı desteklemiyor"}
                check(store.directory.isDirectory||store.directory.mkdirs()){"APK indirme klasörü açılamadı"}
                transport.downloadApkPart(release.url,partial,release.size,restarted={apkRun.update{it.copy(restarted=true)}}){n->
                    apkRun.update{if(it.running)it.withProgress(n).copy(phase=ApkDownloadPhase.DOWNLOADING)else it}
                }
                apkRun.value=initial.copy(phase=ApkDownloadPhase.VERIFYING,bytes=initial.total)
                try{verifyApk(partial,release)}catch(e:Exception){partial.delete();throw e}
                currentCoroutineContext().ensureActive()
                check(partial.renameTo(file)){"Doğrulanmış APK kaydedilemedi"}
                state.update{it.copy(apk=file,message="APK doğrulandı; kurulum için hazır")}
                outcome=initial.copy(phase=ApkDownloadPhase.READY,bytes=initial.total)
            }
        }catch(e:CancellationException){throw e}catch(e:Exception){
            recordIssue(e)
            state.update{it.copy(message=e.message?:"İndirme başarısız",apk=null)}
            outcome=initial.copy(phase=ApkDownloadPhase.FAILED,failure=UpdateProblem.classify(e))
        }finally{
            val highest=maxOf(outcome.percent,apkRun.value.takeIf{it.code==release.code}?.percent?:0)
            apkRun.value=if(outcome.phase==ApkDownloadPhase.READY)outcome.copy(highestPercent=highest)
                else outcome.copy(bytes=partial.length().coerceIn(0,outcome.total),highestPercent=highest)
        }
    }
    fun repositories():List<JSONObject>{val o=store.snapshot().getJSONObject("repositories");return o.keys().asSequence().map{o.getJSONObject(it)}.toList()}
    fun inventory():PluginInventory {val revision=store.revision.value;inventoryCache?.takeIf{it.first==revision}?.let{return it.second}
        val indices=repositories().mapNotNull{repo->
            runCatching{repo.getString("key") to index(repo)}.onFailure(::recordIssue).getOrNull()
        }.toMap()
        return PluginInventory(store.snapshot(),indices,installedCode).also{inventoryCache=revision to it}}
    fun catalog():PluginCatalog {
        val revision=store.revision.value;catalogCache?.takeIf{it.first==revision}?.let{return it.second}
        val snapshot=store.snapshot();val all=snapshot.getJSONObject("repositories");val repos=all.keys().asSequence().map{all.getJSONObject(it)}.toList()
        val errors=linkedMapOf<String,String>();val indices=repos.mapNotNull{repo->val id=repo.getString("key");try{id to index(repo)}catch(e:Exception){errors[id]=e.message?:"Depo okunamadı";null}}.toMap()
        return PluginCatalog(snapshot,repos,indices,installedCode,errors).also{catalogCache=revision to it}
    }
    fun availableUpdates():Int {
        val installed=store.snapshot().getJSONObject("packages")
        return repositories().filter{it.optBoolean("enabled",true)}.sumOf{repo->index(repo).packages.groupBy{it.id}.count{(id,rows)->
            val current=installed.optJSONObject(repo.getString("fingerprint")+"/"+id)?.let{UpdateProtocol.module(it.getString("manifest").toByteArray())}
            current!=null&&rows.any{it.minApp<=installedCode&&index(repo).packageStates[it.id]?.blocks(it.version)!=true&&UpdateProtocol.compare(it.version,current.version)>0}
        }}
    }
    suspend fun setRepositoryEnabled(key:String,enabled:Boolean){store.commit{it.getJSONObject("repositories").getJSONObject(key).put("enabled",enabled)}}
    suspend fun changeAddress(key:String,address:String){
        val old=repositories().single{it.getString("key")==key};val next=probe(address)
        require(next.fingerprint==old.getString("fingerprint")&&next.index.id==old.getString("id")){"Adres aynı yayıncı ve depo kimliğine ait olmalı"};trust(next)
    }
    suspend fun removeRepository(key:String)=withContext(Dispatchers.IO){operation.withLock{
        check(!app.filmmerkezi.tv.PlaybackSession.hasActivePlayback()){"Önce oynatıcıdan çıkın"}
        check(!installRun.value.busy){"Eklenti işleminin tamamlanmasını bekleyin"}
        PackageInstaller(this@DistributionManager).removeRepository(key)
        unrecordedInstall=null
        restartPromptShown=false
        ModuleRuntime.stop()
        runCatching{ModuleRuntime.refreshAvailability(store.snapshot())}.onFailure(::recordIssue)
        state.update{it.copy(repositoryChecks=it.repositoryChecks-key,message="Depo ve ona bağlı eklentiler kaldırıldı")}
    }}
    suspend fun probe(value:String):RepositoryProbe {
        val url=discovery.repository(value)
        return readProbe(url,transport.bytes(url,UpdateProtocol.INDEX_LIMIT))
    }
    private suspend fun readProbe(url:String,raw:ByteArray):RepositoryProbe {
        val index=UpdateProtocol.index(raw)
        val signature=transport.bytes(url.removeSuffix(".json")+".sig",2048).toString(Charsets.US_ASCII);UpdateProtocol.verify(raw,signature,index.publicKey)
        return RepositoryProbe(url,raw,signature,index)
    }
    suspend fun trust(probe:RepositoryProbe){
        UpdateProtocol.verify(probe.raw,probe.signature,probe.index.publicKey)
        val policyRecord=probe.index.policy?.let{descriptor->
            val saved=store.snapshot().getJSONObject("repositories").optJSONObject("${probe.fingerprint}/${probe.index.id}")
            val cached=saved?.optJSONObject("networkPolicy")
            if(cached!=null&&cached.getString("hash")==descriptor.hash&&cached.getLong("revision")==descriptor.revision){
                CommonPolicyRuntime.policy(saved)
                require(cached.getString("raw").toByteArray(Charsets.UTF_8).size==descriptor.size)
                return@let JSONObject(cached.toString())
            }
            val base=probe.url.substringBeforeLast('/')+"/"
            val raw=transport.bytes(base+descriptor.path,descriptor.size)
            require(raw.size==descriptor.size&&UpdateProtocol.sha(raw)==descriptor.hash){"Ortak CDN listesi özeti eşleşmiyor"}
            val signature=transport.bytes(base+descriptor.path.removeSuffix(".json")+".sig",2048).toString(Charsets.US_ASCII)
            UpdateProtocol.verify(raw,signature,probe.index.publicKey)
            val parsed=CommonNetworkPolicy.parse(raw)
            require(parsed.revision==descriptor.revision){"Ortak CDN listesi revizyonu eşleşmiyor"}
            JSONObject().put("raw",raw.toString(Charsets.UTF_8)).put("signature",signature).put("hash",descriptor.hash).put("revision",parsed.revision)
        }
        val fp=probe.fingerprint;val id=probe.index.id;val repoKey="$fp/$id"
        store.commit{s->val repos=s.getJSONObject("repositories");val old=repos.optJSONObject(repoKey)
            old?.optJSONObject("networkPolicy")?.let{previous->
                require(policyRecord!=null&&policyRecord.getLong("revision")>=previous.getLong("revision")){"Eski ortak CDN politikası reddedildi"}
                if(policyRecord.getLong("revision")==previous.getLong("revision"))require(policyRecord.getString("hash")==previous.getString("hash")){"Aynı CDN revizyonunda farklı içerik"}
            }
            require(repos.length()<16||old!=null){"16 depo sınırına ulaşıldı"}
            require(old==null||old.getString("id")==id){"Yayıncı depo kimliği değişti"}
            require(old==null||(probe.index.schema==UpdateProtocol.IPTV_SCHEMA)==(index(old).schema==UpdateProtocol.IPTV_SCHEMA)){"Depo türü değiştirilemez"}
            require(old==null||probe.index.schema>=index(old).schema){"Eski depo paket biçimi reddedildi"}
            old?.let{PackageAvailability.requireContinuity(index(it).packageStates,probe.index.packageStates)}
            val previousIndex=old?.let(::index)
            RepositoryTransition.requireRevision(previousIndex,probe.index,old?.optString("indexHash").orEmpty(),UpdateProtocol.sha(probe.raw))
            val versions=RepositoryTransition.versions(previousIndex,probe.index,old?.optJSONObject("versionHashes"))
            repos.put(repoKey,JSONObject().put("key",repoKey).put("id",id).put("name",probe.index.name).put("fingerprint",fp).put("publicKey",probe.index.publicKey).put("url",probe.url).put("enabled",old?.optBoolean("enabled",true)?:true).put("revision",probe.index.revision).put("indexHash",UpdateProtocol.sha(probe.raw)).put("index",probe.raw.toString(Charsets.UTF_8)).put("signature",probe.signature).put("versionHashes",versions))
            if(policyRecord!=null)repos.getJSONObject(repoKey).put("networkPolicy",policyRecord)
            if(probe.index.schema==UpdateProtocol.IPTV_SCHEMA)repos.getJSONObject(repoKey).put("iptvRepository",true)
        }
        val saved=store.snapshot()
        val modules=saved.getJSONObject("packages").let{set->set.keys().asSequence().filter{set.getJSONObject(it).optBoolean("enabled",true)}.map{UpdateProtocol.module(set.getJSONObject(it).getString("manifest").toByteArray())}.toList()}
        CommonPolicyRuntime.register(saved,modules)
        runCatching{ModuleRuntime.refreshAvailability(saved)}.onFailure(::recordIssue)
    }
    suspend fun refresh(repoKey:String){val old=repositories().single{it.getString("key")==repoKey};val checking=RepositoryCheck(repoKey,old.getString("name"),CheckState.CHECKING)
        state.update{it.copy(repositoryChecks=it.repositoryChecks+(repoKey to checking))}
        try{val p=probeRefresh(old);trust(p)
            val updated=p.index.policy?.revision?.let{it>(old.optJSONObject("networkPolicy")?.optLong("revision")?:0)}==true
            state.update{it.copy(repositoryChecks=it.repositoryChecks+(repoKey to checking.copy(state=CheckState.CURRENT,policyUpdated=updated)))}}
        catch(e:CancellationException){state.update{it.copy(repositoryChecks=it.repositoryChecks+(repoKey to checking.copy(state=CheckState.CANCELLED)))};throw e}
        catch(e:Exception){state.update{it.copy(repositoryChecks=it.repositoryChecks+(repoKey to checking.copy(state=CheckState.FAILED,error=e.message.orEmpty())))};throw e}
    }
    private suspend fun probeRefresh(old:JSONObject):RepositoryProbe {
        val url=old.getString("url")
        val previous=index(old)
        val next=if(previous.schema<3) {
            val candidate=standaloneIndexUrl(url)
            val raw=try { transport.bytes(candidate,UpdateProtocol.INDEX_LIMIT) }
            catch(e:UpdateHttpFailure){if(e.code==404)null else throw e}
            val upgrade=raw?.let { readProbe(candidate,it) }
            if(upgrade!=null) require(upgrade.index.schema==3){"Geçiş dizininde bağımsız eklenti indeksi bulunamadı."}
            upgrade?:probe(url)
        }else probe(url)
        require(next.fingerprint==old.getString("fingerprint")&&next.index.id==previous.id){"Depo kimliği veya yayıncı anahtarı değişti."}
        return next
    }
    fun index(repo:JSONObject):UpdateProtocol.Index {val raw=repo.getString("index").toByteArray(Charsets.UTF_8);UpdateProtocol.verify(raw,repo.getString("signature"),repo.getString("publicKey"));return UpdateProtocol.index(raw)}
    suspend fun search(text:String="",user:Boolean=false,page:Int=1,refresh:Boolean=false)=discovery.search(text,user,page,refresh)
    suspend fun setupRepositoryCandidate()=discovery.setupCandidate()
    suspend fun address(result:RepositorySearchResult)=discovery.address(result)
}
