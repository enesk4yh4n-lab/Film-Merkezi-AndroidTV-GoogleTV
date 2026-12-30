package app.filmmerkezi.tv.updates

import android.content.*
import android.os.*
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.*
import java.util.concurrent.atomic.AtomicLong

class PluginWorkerClient(private val context:Context,private val manager:DistributionManager) {
    companion object {
        // The service indexes all callers in one jobs map. Per-client counters collide.
        private val ids=AtomicLong(SystemClock.elapsedRealtimeNanos())
    }
    private val binding=Mutex();private val health=Mutex()
    @Volatile private var connected:IBinder?=null
    @Volatile private var pid=0
    private var connection:ServiceConnection?=null
    private suspend fun binder():IBinder=binding.withLock{
        connected?.takeIf{it.isBinderAlive}?.let{return@withLock it}
        val ready=CompletableDeferred<IBinder>();val conn=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName,service:IBinder){connected=service;ready.complete(service)}
            override fun onServiceDisconnected(name:ComponentName){connected=null;pid=0}
            override fun onBindingDied(name:ComponentName){connected=null;pid=0;ready.completeExceptionally(IllegalStateException("Eklenti süreci kapandı"))}
        };connection=conn
        withContext(Dispatchers.Main){check(context.bindService(Intent(context,PluginWorkerService::class.java),conn,Context.BIND_AUTO_CREATE)){"Eklenti süreci başlatılamadı"}}
        val b=withTimeoutOrNull(10000){ready.await()}?:run{
            stop()
            throw DataFailure(FailureKind.TIMEOUT,"Eklenti süreci zamanında bağlanamadı","plugin")
        }
        withContext(Dispatchers.IO){val data=Parcel.obtain();val reply=Parcel.obtain();try{data.writeInterfaceToken(PluginWorkerService.TOKEN);b.transact(PluginWorkerService.PID,data,reply,0);reply.readException();pid=reply.readInt()}finally{data.recycle();reply.recycle()}};b
    }
    suspend fun verifyBoot(){
        health.withLock{
            if(manager.store.bootVerificationPending){
                val started=SystemClock.elapsedRealtime()
                var moduleCode=""
                try{val snapshot=manager.store.snapshot();val all=manager.store.packageSnapshot()
                    val modules=all.keys().asSequence().associateWith{UpdateProtocol.module(all.getJSONObject(it).getString("manifest").toByteArray())}
                    val activeModules=PackageSets.activeModules(snapshot,modules).toSet()
                    val active=modules.filterValues{it in activeModules}.keys
                    var checked=0;for(key in all.keys()){
                    val entry=all.getJSONObject(key)
                    if(!entry.optBoolean("enabled",true))continue
                    val m=modules.getValue(key)
                    if(key !in active)continue
                    moduleCode=m.id
                    checked++
                    if(m.type=="iptv"){LiveChannels.verified(manager,m,key);continue}
                    val spec=m.site?:Sites.known.firstOrNull()?.let(PluginWire::site)?:JSONObject().put("id","probe").put("name","Probe").put("base","https://example.com")
                    val payload=JSONObject().put("site",spec)
                    verifyPluginStartup(reconnect=::stop) {
                        request(key,"describe",payload,10000)
                    }
                };PackageInstaller(manager).accept()
                    if(app.filmmerkezi.tv.BuildConfig.DEBUG)
                        android.util.Log.d("FilmMerkeziBoot","Verified $checked packages in ${SystemClock.elapsedRealtime()-started} ms")
                }
                catch(e:CancellationException){throw e}
                catch(e:Exception){
                    val kind=(e as? DataFailure)?.kind?:FailureKind.PARSE
                    val failure=DataFailure(kind,"Eklenti başlatılamadı (${moduleCode.uppercase()}); önceki sete dönüldü.","plugin",cause=e)
                    android.util.Log.w("FilmMerkeziBoot","$moduleCode: ${kind.name}, ${e.javaClass.simpleName}")
                    manager.recordIssue(failure)
                    PackageInstaller(manager).recover()
                    stop()
                    ModuleRuntime.register(manager.store.snapshot())
                    throw failure
                }
            }
        }
    }
    suspend fun call(siteId:String,type:String,operation:String,payload:JSONObject):JSONObject {
        verifyBoot()
        val all=manager.store.packageSnapshot()
        val owners=all.keys().asSequence().map{key->key to UpdateProtocol.module(all.getJSONObject(key).getString("manifest").toByteArray())}
            .filter{(_,module)->module.type=="site"&&module.site!!.getString("id")==siteId}
        val (owner,ownerModule)=owners.singleOrNull()?:throw DataFailure(FailureKind.UNSUPPORTED,"Bu site için eklenti kurun: $siteId","plugin")
        val identity=if(type=="site"||ownerModule.unified)owner else{
            val fields=payload.optJSONObject("option")?.optJSONObject("fields");val requested=fields?.optString("_resolverId").orEmpty()
            val d=(if(requested.isBlank())ownerModule.dependencies.firstOrNull()else ownerModule.dependencies.singleOrNull{it.id==requested&&(fields?.optString("_resolverPublisher").isNullOrBlank()||it.publisher==fields!!.getString("_resolverPublisher"))})?:throw DataFailure(FailureKind.UNSUPPORTED,"Bildirilen çözümleyici bağımlılığı yok","plugin");d.publisher+"/"+d.id
        }
        val targetModule=if(identity==owner)ownerModule else UpdateProtocol.module(all.getJSONObject(identity).getString("manifest").toByteArray())
        return request(identity,operation,payload,targetModule.serviceContract.operations[operation]?:if(operation=="episodes")65000 else 35000)
    }
    suspend fun probe(identity:String,payload:JSONObject)=request(identity,"describe",payload,10000)
    internal suspend fun callGeneration(token:String,operation:String,sessionId:String):JSONObject {
        val generation=PluginGenerationStore(manager.store.directory).load(token,android.os.Process.myPid())
        require(operation in generation.operations) { "Oturum işlemi bildirilmemiş" }
        val module=UpdateProtocol.module(generation.state.getJSONObject("packages").getJSONObject(generation.owner).getString("manifest").toByteArray())
        val payload=JSONObject().put("site",module.site).put("sessionId",sessionId).put("_fmGeneration",token)
        return request(generation.owner,operation,payload,module.serviceContract.operations[operation]?:8000)
    }
    internal suspend fun generationControl(token:String,claim:Boolean) {
        val b=binder()
        withContext(Dispatchers.IO) {
            val data=Parcel.obtain();val reply=Parcel.obtain()
            try { data.writeInterfaceToken(PluginWorkerService.TOKEN);data.writeString(token)
                check(b.transact(if(claim)PluginWorkerService.CLAIM else PluginWorkerService.RELEASE,data,reply,0));reply.readException()
            } finally {data.recycle();reply.recycle()}
        }
    }
    fun trim(){val b=connected?:return;val data=Parcel.obtain();try{data.writeInterfaceToken(PluginWorkerService.TOKEN);b.transact(PluginWorkerService.TRIM,data,null,IBinder.FLAG_ONEWAY)}catch(_:Exception){}finally{data.recycle()}}
    @OptIn(InternalCoroutinesApi::class)
    private suspend fun request(identity:String,operation:String,payload:JSONObject,timeout:Long):JSONObject {
        val b=binder();val id=ids.incrementAndGet();val raw=payload.toString().toByteArray(Charsets.UTF_8);require(raw.size<=4*1024*1024)
        val done=java.util.concurrent.atomic.AtomicBoolean(false)
        val timedOut=java.util.concurrent.atomic.AtomicBoolean(false)
        val watchdogScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        val watchdog=watchdogScope.launch{delay(timeout);if(!done.get()){timedOut.set(true);stop()}}
        val cancellation=currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling=true,invokeImmediately=true){cause->if(cause!=null){
            val cancel=Parcel.obtain();try{cancel.writeInterfaceToken(PluginWorkerService.TOKEN);cancel.writeLong(id);b.transact(PluginWorkerService.CANCEL,cancel,null,IBinder.FLAG_ONEWAY)}catch(_:Exception){}finally{cancel.recycle()}
            watchdogScope.launch{delay(500);if(!done.get())stop()}
        }}
        return try{withTimeout(timeout){withContext(Dispatchers.IO){
            val input=ParcelFileDescriptor.createPipe();val writer=async(Dispatchers.IO){ParcelFileDescriptor.AutoCloseOutputStream(input[1]).use{it.write(raw)}}
            val data=Parcel.obtain();val reply=Parcel.obtain()
            try{
                data.writeInterfaceToken(PluginWorkerService.TOKEN);data.writeLong(id);data.writeString(identity);data.writeString(operation);data.writeParcelable(input[0],0)
                check(b.transact(PluginWorkerService.CALL,data,reply,0));reply.readException()
                @Suppress("DEPRECATION") val output=reply.readParcelable<ParcelFileDescriptor>(javaClass.classLoader)!!
                val result=withContext(Dispatchers.IO){ParcelFileDescriptor.AutoCloseInputStream(output).use{stream->val out=java.io.ByteArrayOutputStream();val bytes=ByteArray(16384);while(true){ensureActive();val n=stream.read(bytes);if(n<0)break;require(out.size()+n<=4*1024*1024);out.write(bytes,0,n)}
                    if(out.size()==0)throw DataFailure(if(timedOut.get())FailureKind.TIMEOUT else FailureKind.NETWORK,if(timedOut.get())"Eklenti zaman aşımına uğradı; yeniden deneyin"else"Eklenti süreci kapandı; yeniden deneyin","plugin")
                    JSONObject(out.toString("UTF-8"))}}
                writer.await();if(!result.getBoolean("ok"))throw DataFailure(runCatching{FailureKind.valueOf(result.getString("kind"))}.getOrDefault(FailureKind.PARSE),result.optString("message"),result.optString("stage"),result.optInt("httpCode").takeIf{it>0})
                result.getJSONObject("result")
            }finally{input[0].close();writer.cancel();data.recycle();reply.recycle()}
        }}}
        catch(e:CancellationException){val cancel=Parcel.obtain();try{cancel.writeInterfaceToken(PluginWorkerService.TOKEN);cancel.writeLong(id);b.transact(PluginWorkerService.CANCEL,cancel,null,IBinder.FLAG_ONEWAY)}catch(_:Exception){}finally{cancel.recycle()}
            // The process watchdog also stops code that ignores cooperative cancellation.
            if(e is TimeoutCancellationException){stop();throw DataFailure(FailureKind.TIMEOUT,"Eklenti zaman aşımına uğradı; yardımcı süreç yeniden başlatılacak","plugin",cause=e)};throw e
        }
        finally{done.set(true);cancellation?.dispose();watchdog.cancel();watchdogScope.cancel()}
    }
    fun stop(){val previousPid=pid;pid=0;connected=null;connection?.let{runCatching{context.unbindService(it)}};connection=null;if(previousPid>0&&previousPid!=android.os.Process.myPid())android.os.Process.killProcess(previousPid)}
}

/** An interrupted worker can be restarted once. A failed plugin check must still reach rollback. */
internal suspend fun verifyPluginStartup(reconnect:()->Unit,probe:suspend ()->Unit){
    try {
        probe()
    } catch(e:Exception) {
        if(e !is DeadObjectException && !(e is DataFailure &&
            (e.kind==FailureKind.TIMEOUT||e.kind==FailureKind.NETWORK)))throw e
        currentCoroutineContext().ensureActive()
        reconnect()
        probe()
    }
}

object ModuleRuntime {
    private val activeCalls=java.util.concurrent.atomic.AtomicInteger()
    internal val inFlight get()=activeCalls.get()
    @Volatile private var prepared=false
    private var client:PluginWorkerClient?=null
    private var generationDirectory:java.io.File?=null
    @Synchronized fun prepare(context:Context){if(prepared){
        val manager=DistributionManager.get(context)
        val saved=manager.store.snapshot()
        if(saved.optJSONObject(PluginAutoRepair.FIELD)?.optString("phase")=="prepared"&&saved.has("pending")&&
            inFlight==0&&!app.filmmerkezi.tv.PlaybackSession.hasActivePlayback()&&
            PluginGenerationStore(manager.store.directory).pinnedEntries().isEmpty()) {
            runBlocking(Dispatchers.IO) {
                PackageInstaller(manager).activate()
                manager.store.commit{it.remove("needsBoot");it.put("bootPending",true)}
            }
            stop();register(manager.store.snapshot())
            client=PluginWorkerClient(context.applicationContext,manager)
            CoroutineScope(SupervisorJob()+Dispatchers.IO).launch{runCatching{client!!.verifyBoot()}}
        }
        return
    }
        if(app.filmmerkezi.tv.BuildConfig.MIGRATION){Sites.installed(Sites.defaults);prepared=true;return}
        val manager=DistributionManager.get(context);val installer=PackageInstaller(manager)
        generationDirectory=manager.store.directory
        PluginGenerationStore(manager.store.directory).reap()
        runBlocking(Dispatchers.IO){
            val compatible=manager.store.snapshot()
            val migration=runCatching{PluginCompatibility.prepare(compatible)}.onFailure(manager::recordIssue).getOrDefault(false)
            if(migration)manager.store.commit { state ->
                for(name in listOf("packages","quarantinedPackages","pluginRepair"))state.put(name,compatible.getJSONObject(name))
                for(name in listOf("pending","previous","installJob","needsBoot","bootPending","runtimeError"))state.remove(name)
            }
            if(manager.store.snapshot().optBoolean("bootPending"))installer.recover()
            val pendingState=manager.store.snapshot()
            if(pendingState.has("pending")&&pendingState.optJSONObject(PluginAutoRepair.FIELD)?.optString("phase")=="prepared")installer.activate()
            if(manager.store.snapshot().optBoolean("needsBoot"))manager.store.commit{it.remove("needsBoot");it.put("bootPending",true)}
        }
        try{register(manager.store.snapshot())}catch(e:Exception){
            // Keep the broken state for review/removal; the native update UI remains usable.
            Sites.installed(emptyList())
            runBlocking(Dispatchers.IO){manager.store.commit{it.put("runtimeError",e.message?:"Eklenti seti doğrulanamadı")}}
        }
        client=PluginWorkerClient(context.applicationContext,manager);PluginGateway.remote={site,type,operation,payload->activeCalls.incrementAndGet();try{client!!.call(site,type,operation,payload)}finally{activeCalls.decrementAndGet()}};prepared=true
        CoroutineScope(SupervisorJob()+Dispatchers.IO).launch{runCatching{client!!.verifyBoot()}}
    }
    fun register(state:JSONObject){
        val modules=PackageSets.validate(state,state.getJSONObject("packages"),app.filmmerkezi.tv.BuildConfig.VERSION_CODE,Build.VERSION.SDK_INT)
        val runtimeState=generationDirectory?.let{PluginGenerationStore(it).permissionState(state)}?:state
        PackageSets.registerSites(runtimeState,modules)
        state.optJSONArray("knownSites")?.let{a->Sites.remember((0 until a.length()).map{PluginWire.site(a.getJSONObject(it))})}
    }
    fun stop(){client?.stop()}
    internal fun refreshAvailability(state:JSONObject){if(prepared)register(state)}
    internal suspend fun claimGeneration(token:String){checkNotNull(client){"Eklenti çalışma ortamı hazır değil"}.generationControl(token,true)}
    internal suspend fun releaseGeneration(token:String){checkNotNull(client){"Eklenti çalışma ortamı hazır değil"}.generationControl(token,false)}
    internal suspend fun sessionRequest(token:String,operation:String,id:String)=checkNotNull(client){"Eklenti çalışma ortamı hazır değil"}.callGeneration(token,operation,id)
    internal suspend fun awaitReady(){client?.verifyBoot()}
    fun trim(){client?.trim()}
}
