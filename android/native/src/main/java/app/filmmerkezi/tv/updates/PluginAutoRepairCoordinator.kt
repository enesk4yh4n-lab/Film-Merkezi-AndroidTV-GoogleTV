package app.filmmerkezi.tv.updates

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONObject

/** One application-scoped worker. UI supplies only a weak lifecycle/safety predicate. */
internal class PluginAutoRepairCoordinator(private val manager:DistributionManager,private val context:Context) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var job:Job?=null
    private var nextScan=0L
    internal fun connected():Boolean {
        val cm=context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager?:return false
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)==true
    }
    @Synchronized fun foreground(canChange:()->Boolean) {
        if(job?.isActive==true||System.currentTimeMillis()<nextScan)return
        job=scope.launch {
            try {
                if(!withContext(Dispatchers.Main){canChange()}||!connected())return@launch
                nextScan=System.currentTimeMillis()+PluginAutoRepair.SCAN_INTERVAL
                manager.autoRepairPass(canChange)
            } catch(e:CancellationException){throw e}
            catch(e:Exception){manager.recordIssue(e)}
        }
    }
    internal suspend fun scan():PluginAutoRepair.Scan = withContext(Dispatchers.IO) {
        val snapshot=manager.store.snapshot()
        PluginAutoRepair.scan(snapshot){identity,module->
            val record=snapshot.getJSONObject("packages").getJSONObject(identity)
            val repo=snapshot.getJSONObject("repositories").getJSONObject(record.getString("repo"))
            UpdateProtocol.verify(record.getString("manifest").toByteArray(Charsets.UTF_8),record.getString("signature"),repo.getString("publicKey"))
            require(identity==repo.getString("fingerprint")+"/"+module.id&&record.getString("artifact")==module.hash)
            val file=File(manager.store.directory,"objects/"+module.hash+".jar")
            file.isFile&&file.length()==module.size.toLong()&&UpdateProtocol.sha(file.readBytes())==module.hash
        }
    }
}
