package app.filmmerkezi.tv.updates

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Unknown/corrupt state is never silently replaced. One atomic commit owns the package set. */
class DistributionStore(context:Context,name:String="distribution") {
    companion object { private val diskGuard=Any() }
    val directory=java.io.File(context.filesDir,name).apply{mkdirs()}
    private val file=AtomicFile(java.io.File(directory,"state.json"))
    private fun <T> diskLocked(block:()->T):T=synchronized(diskGuard){
        java.io.RandomAccessFile(java.io.File(directory,"state.lock"),"rw").use{handle->
            handle.channel.lock().use{block()}
        }
    }
    private val lock=Mutex()
    private val changes=MutableStateFlow(0L)
    val revision=changes.asStateFlow()
    var failure:String?=null;private set
    @Volatile private var current:JSONObject=try{diskLocked{if(file.baseFile.exists())JSONObject(file.openRead().use{it.readBytes().toString(Charsets.UTF_8)}).also{
        require(it.getInt("schemaVersion")==1){"Güncelleme kaydı sürümü desteklenmiyor; dosya korundu"}
    }else empty()}}catch(e:Exception){failure=e.message?:"Güncelleme kaydı okunamadı; dosya korundu";empty()}
    private fun empty()=JSONObject().put("schemaVersion",1).put("repositories",JSONObject()).put("packages",JSONObject())
    fun snapshot()=JSONObject(current.toString())
    internal fun packageSnapshot()=JSONObject(current.getJSONObject("packages").toString())
    internal fun diskSnapshot()=diskLocked{JSONObject(file.openRead().use{it.readBytes().toString(Charsets.UTF_8)})}
    val repositoryCount get()=current.getJSONObject("repositories").length()
    val restartRequired get()=current.optBoolean("needsBoot")||current.optBoolean("bootPending")
    internal val bootVerificationPending get()=current.optBoolean("bootPending")
    internal val hasInstallJob get()=(current.optJSONObject("installJob")?.length()?:0)>0
    suspend fun commit(change:(JSONObject)->Unit)=lock.withLock{
        check(failure==null){failure.orEmpty()};val next=snapshot();change(next);val bytes=next.toString().toByteArray(Charsets.UTF_8);require(bytes.size<=2*1024*1024)
        diskLocked{val stream=file.startWrite();try{stream.write(bytes);file.finishWrite(stream);current=next;changes.value++}catch(e:Throwable){file.failWrite(stream);throw e}}
    }
}
