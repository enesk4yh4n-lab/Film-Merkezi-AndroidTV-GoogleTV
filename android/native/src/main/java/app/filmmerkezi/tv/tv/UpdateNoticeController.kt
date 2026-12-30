package app.filmmerkezi.tv.tv

import android.app.Activity
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.updates.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal class UpdateNoticeController(private val activity:Activity,parent:CoroutineScope,private val manager:DistributionManager,
    private val canShow:()->Boolean,private val route:(UpdateRoute)->Unit,private val badge:(Boolean)->Unit):AutoCloseable {
    private val lifetime=SupervisorJob(parent.coroutineContext[Job]);private val scope=CoroutineScope(parent.coroutineContext+lifetime)
    private var catalog:PluginCatalog?=null
    private var popup:UpdateNoticePopup?=null
    private var restartDialog:ClassicDialog?=null
    private var withdrawalPopup:ClassicOverlay?=null
    private var withdrawals:List<WithdrawalNotice> = emptyList()
    private var installReady=false
    private var lastClosed=0L
    var hasUpdates=false;private set
    init {
        scope.launch{combine(manager.status,manager.store.revision,manager.notices.changes){status,_,_->status}.collectLatest{status->
            try{catalog=withContext(Dispatchers.IO){manager.catalog()};withdrawals=withContext(Dispatchers.IO){WithdrawalNotices.pending(manager.store.snapshot(),manager.notices.value.ignored)};hasUpdates=status.release!=null||status.moduleUpdates>0||catalog!!.fresh.any{it.token !in manager.notices.value.ignored};badge(hasUpdates)}
            catch(e:CancellationException){throw e}catch(e:Exception){catalog=null;manager.recordIssue(e)}
        }}
        scope.launch{combine(manager.pluginInstall,manager.store.revision){run,_->run}.collectLatest{run->
            installReady=try{!run.busy&&run.failure==null&&withContext(Dispatchers.IO){
                manager.pluginRestartState()==PluginRestartState.READY
            }}catch(e:CancellationException){throw e}catch(e:Exception){manager.recordIssue(e);false}
        }}
        scope.launch{while(isActive){delay(1000)
            if(canShow()&&withdrawals.isNotEmpty()&&withdrawalPopup?.showing!=true&&popup?.showing!=true&&restartDialog?.isShowing!=true){
                showWithdrawals(withdrawals);continue
            }
            if(withdrawalPopup?.showing==true)continue
            if(manager.pluginInstall.value.automatic||PluginAutoRepair.quietNotices(manager.store.snapshot()))continue
            if(canShow()&&popup?.showing!=true&&restartDialog?.isShowing!=true&&installReady&&!manager.restartPromptShown&&!PluginAutoRepair.quietRestart(manager.store.snapshot())){
                if(withContext(Dispatchers.IO){manager.pluginRestartState()!=PluginRestartState.READY}){installReady=false;continue}
                manager.restartPromptShown=true
                restartDialog=pluginRestartDialog(activity,restart={scope.launch{
                    try{DistributionRestart.applyPlugins(activity,manager)}
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){manager.restartPromptShown=false;manager.recordIssue(e);restartDialog=ClassicDialog.Builder(activity)
                        .setMessage(R.string.updates_operation_failed).setPositiveButton(android.R.string.ok,null).show()}
                }}).show()
                continue
            }
            if(popup?.showing!=true&&restartDialog?.isShowing!=true&&android.os.SystemClock.elapsedRealtime()-lastClosed>=15000&&canShow())catalog?.let{c->
            UpdateNoticePolicy.next(c,manager.status.value,manager.notices.policyState(),System.currentTimeMillis(),manager.installedCode,android.os.Build.VERSION.SDK_INT)?.let{offer->
                popup=UpdateNoticePopup(activity,scope,manager.notices,offer,route).also{window->window.onClosed={lastClosed=android.os.SystemClock.elapsedRealtime();if(popup===window)popup=null}}
            }
        }}}
    }
    private fun showWithdrawals(items:List<WithdrawalNotice>) {
        val window=ClassicOverlay(activity,activity.getString(R.string.plugin_withdrawal_title),origin=activity.currentFocus)
        withdrawalPopup=window
        var busy=false
        var failed=false
        fun draw() {
            fun acknowledge(inspect:Boolean) {
                if(busy)return
                busy=true
                scope.launch {
                    try {
                        manager.notices.update{it.copy(ignored=it.ignored+items.map{n->n.token})}
                        withdrawals=withdrawals.filter{pending->items.none{it.token==pending.token}}
                        window.close();if(withdrawalPopup===window)withdrawalPopup=null
                        lastClosed=android.os.SystemClock.elapsedRealtime()
                        if(inspect)route(UpdateRoute(UpdatePage.INSTALLED))
                    } catch(e:CancellationException){throw e}
                    catch(_:Exception){busy=false;failed=true;draw()}
                }
            }
            window.canDismiss={acknowledge(false);false}
            window.update(items.map{ClassicRow(it.token,pluginCode(it.id),it.reason,enabled=false)},listOf(
                ClassicAction("withdrawal-ok",activity.getString(android.R.string.ok),enabled=!busy){acknowledge(false)},
                ClassicAction("withdrawal-inspect",activity.getString(R.string.plugin_withdrawal_inspect),enabled=!busy){acknowledge(true)}
            ),activity.getString(if(failed)R.string.hub_notice_save_error else R.string.plugin_withdrawal_message))
        }
        draw()
    }
    fun hide(){popup?.close();popup=null;withdrawalPopup?.close();withdrawalPopup=null;restartDialog?.dismiss();restartDialog=null}
    internal fun popupForTest()=popup
    internal fun withdrawalForTest()=withdrawalPopup
    override fun close(){hide();lifetime.cancel()}
}
