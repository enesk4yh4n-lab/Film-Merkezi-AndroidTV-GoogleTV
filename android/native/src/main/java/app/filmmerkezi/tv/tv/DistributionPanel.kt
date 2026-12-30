package app.filmmerkezi.tv.tv

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.EditText
import androidx.core.content.FileProvider
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.updates.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import org.json.JSONObject

/** Single update flow embedded in Options. Dialogs are limited to input and confirmation. */
internal class DistributionPanel(private val activity:Activity,parentScope:CoroutineScope,private val playing:()->Boolean,left:()->Unit={},up:()->Unit=left,
    private val setupExit:(()->Unit)?=null,private val setupInstalled:(()->Unit)?=null,private val setupTrusted:(()->Unit)?=null,
    private val setupApplied:(()->Unit)?=null,private val setupSkip:(()->Unit)?=null) {
    private val lifetime=SupervisorJob(parentScope.coroutineContext[Job])
    private val scope=CoroutineScope(parentScope.coroutineContext+lifetime)
    private val manager=DistributionManager.get(activity)
    private val installer=PackageInstaller(manager)
    val view=UpdateCenterView(activity,left,up)
    private var returnPage:(()->Unit)?=null
    private var generation=0
    private var observer:Job?=null
    private var work:Job?=null
    private var searchWork:Job?=null
    private var dialog:ClassicDialog?=null
    private val selected=linkedSetOf<String>()
    private var setupSelectionInitialized=false
    private var noticePopup:UpdateNoticePopup?=null
    private var homeShowing=false
    private fun s(id:Int)=activity.getString(id)
    private fun display(builder:ClassicDialog.Builder){dialog?.dismiss();dialog=builder.show()}
    private fun problemText(e:Throwable)=if(e is UpdateHttpFailure&&e.rateLimited)e.message else problemText(UpdateProblem.classify(e))
    private fun problemText(problem:UpdateProblem)=s(when(problem){
        UpdateProblem.NETWORK->R.string.updates_error_network
        UpdateProblem.TIMEOUT->R.string.updates_error_timeout
        UpdateProblem.INTEGRITY->R.string.updates_error_integrity
        UpdateProblem.STORAGE->R.string.updates_error_storage
        UpdateProblem.CONFLICT->R.string.updates_error_conflict
        UpdateProblem.UNSUPPORTED->R.string.updates_error_unsupported
        UpdateProblem.ADDRESS->R.string.updates_error_address
        UpdateProblem.OTHER->R.string.updates_error_other
    })
    private fun notice(message:String){display(ClassicDialog.Builder(activity).setMessage(message).setPositiveButton(android.R.string.ok,null))}
    private fun error(e:Throwable){manager.recordIssue(e);display(ClassicDialog.Builder(activity).setTitle(R.string.updates_operation_failed).setMessage(problemText(e))
        .setPositiveButton(android.R.string.ok,null).setNeutralButton(R.string.updates_diagnostics){_,_->diagnostics()})}
    private fun launchWork(block:suspend()->Unit){if(work?.isActive==true)return;work=scope.launch{try{block()}catch(e:CancellationException){throw e}catch(e:Exception){error(e)}}}
    private fun inventoryPage(p:UpdateCenterView,render:(PluginInventory)->Unit){val token=generation;p.loading(true);p.update(emptyList());work=scope.launch{
        try{val value=withContext(Dispatchers.IO){manager.inventory()};if(token==generation){p.loading(false);render(value)}}catch(e:CancellationException){throw e}catch(e:Exception){if(token==generation){p.loading(false);error(e)}}}}
    private fun idle():Boolean {if(!playing())return true;notice(s(R.string.updates_busy_playing));return false}
    private fun show(title:String,parent:(()->Unit)?=null,key:String="",actionsOnTop:Boolean=false,home:Boolean=false):UpdateCenterView {
        observer?.cancel();searchWork?.cancel();generation++;returnPage=parent?.let{{it();view.requestKey(key)}}
        homeShowing=home
        view.page(title,parent!=null,actionsOnTop,home)
        view.onBack={if(!back())(activity as? TvActivity)?.onBackPressed()}
        return view
    }
    fun back():Boolean {
        if(dialog?.isShowing==true){dialog?.dismiss();return true}
        work?.cancel();work=null;searchWork?.cancel()
        returnPage?.let{it();return true};return false
    }
    fun dispose(){generation++;noticePopup?.close();dialog?.dismiss();lifetime.cancel()}
    fun openSetupRepositories(){
        results(RepositoryDiscovery.DEFAULT_QUERY,false,1)
    }
    fun openSetupPackages(){when{
        manager.pluginRestartState()==PluginRestartState.VERIFYING->showInstallJob()
        manager.pluginRestartState()==PluginRestartState.READY->ready()
        manager.pluginInstall.value.busy||manager.pluginInstall.value.failure!=null||manager.store.hasInstallJob->showInstallJob()
        else->addPlugins()
    }}
    internal fun dialogForTest()=dialog
    private fun applicationStatus(v:DistributionStatus):String=when(v.appCheck){
        CheckState.UNCHECKED->s(R.string.updates_app_unchecked)
        CheckState.CHECKING->s(R.string.updates_app_checking)
        CheckState.CURRENT->s(R.string.updates_app_current)
        CheckState.AVAILABLE->activity.getString(R.string.updates_version_available,v.release?.name.orEmpty())
        CheckState.FAILED->s(R.string.updates_app_failed)
        CheckState.CANCELLED->s(R.string.updates_check_cancelled)
    }
    fun open(){
        val p=show(s(R.string.updates_title),actionsOnTop=true,home=true)
        val epoch=generation
        p.loading(true)
        p.update(emptyList(),actions=listOf(ClassicAction("troubleshoot",s(R.string.plugin_repair_title)){troubleshoot()}))
        observer=scope.launch{
            launch {
                combine(manager.status,manager.apkDownload,manager.store.revision){v,run,_->v to run}.collectLatest{(v,run)->
                    val repos=manager.store.repositoryCount
                    val failed=v.repositoryChecks.values.count{it.state==CheckState.FAILED}
                    val repositoryText=if(repos==0)s(R.string.updates_no_repositories)else
                        listOfNotNull(activity.resources.getQuantityString(R.plurals.hub_repository_total,repos,repos),
                            failed.takeIf{it>0}?.let{activity.getString(R.string.hub_repository_errors_short,it)}).joinToString("\n")
                    val policy=withContext(Dispatchers.IO){manager.networkPolicyStatus()}
                    p.homeCards(apkCard(v,run),UpdateCard(
                        repositoryText,
                        ClassicAction("repositories",s(if(repos==0)R.string.updates_add_repository else R.string.hub_manage)){
                            if(repos==0)addRepository()else repositories()
                        }),ClassicAction("technical",s(R.string.hub_advanced)){technical()},repositoryFirst=repos==0,policy=policyCard(policy,v.busy))
                }
            }
            combine(manager.store.revision,manager.pluginInstall){_,run->run}.collectLatest{run->
                val (catalog,inventory,job)=try{withContext(Dispatchers.IO){
                    Triple(manager.catalog(),manager.inventory(),installer.jobSummary())
                }}catch(e:CancellationException){throw e}catch(e:Exception){
                    manager.recordIssue(e);p.loading(false);p.message(s(R.string.updates_inventory_failed));return@collectLatest
                }
                p.loading(run.busy)
                if(run.busy&&job.total>0)p.installProgress(job.percent,installCount(job,run))
                val groups=inventory.providers.associateBy{it.key}
                val verifying=manager.store.snapshot().optBoolean("bootPending")
                val entries=catalog.plugins.associateBy{it.key}
                val keys=(entries.keys+groups.keys).sortedWith(compareBy<String>{pluginCode(it)}.thenBy{it})
                val rows=buildList{
                    if(run.busy||run.failure!=null||job.items.isNotEmpty()||catalog.pending){
                        add(ClassicRow("install-job",s(if(verifying)R.string.updates_boot_verifying else if(run.busy)R.string.install_in_progress else R.string.setup_install_pending),
                            if(verifying)s(R.string.updates_boot_verifying_help)else installCount(job,run),enabled=!verifying,
                            actionLabel=if(verifying)""else s(if(catalog.pending||job.complete)R.string.install_apply_restart else R.string.hub_manage)))
                    }
                    keys.forEach{key->add(pluginRow(key,entries[key],groups[key],catalog.pending||run.busy))}
                }
                val actions=buildList{
                    add(ClassicAction("troubleshoot",s(R.string.plugin_repair_title)){troubleshoot()})
                    if(catalog.updates.size>1)add(ClassicAction("update-all",activity.getString(R.string.hub_update_all_count,catalog.updates.size),!catalog.pending&&!run.busy){
                        installKeys(catalog.updates.map{it.key},::open,"update-all")
                    })
                    if(catalog.fresh.size>1)add(ClassicAction("install-all",activity.getString(R.string.hub_install_all_count,catalog.fresh.size),!catalog.pending&&!run.busy){
                        installKeys(catalog.fresh.map{it.key},::open,"install-all")
                    })
                }
                val message=listOf(activity.getString(R.string.hub_plugin_totals,catalog.installedCount,catalog.fresh.size,catalog.updates.size),
                    catalog.errors.size.takeIf{it>0}?.let{activity.getString(R.string.hub_repository_errors,it)}).filterNotNull().joinToString("\n")
                p.update(rows,actions,message){key->
                    val plugin=entries[key]
                    val group=groups[key]
                    when{
                        key=="install-job"->if(catalog.pending||job.complete)restartPrompt()else showInstallJob()
                        !catalog.pending&&!run.busy&&plugin!=null&&(plugin.fresh||plugin.update)->installKeys(listOf(key),::open,key)
                        group!=null->installedPlugin(group)
                    }
                }
                if(catalog.repositoryCount==0&&p.hasFocus()&&p.findFocus()==null)p.focusFirst()
                if(!verifying&&!run.busy&&run.failure==null&&job.complete&&!manager.restartPromptShown&&dialog?.isShowing!=true)
                    p.post{if(epoch==generation&&activity.hasWindowFocus())restartPrompt()}
            }
        }
    }
    private fun pluginRow(key:String,entry:CatalogPlugin?,group:PluginGroup?,busy:Boolean):ClassicRow {
        val code=pluginCode(key)
        val active=group?.active?.module?.version?:entry?.installed?.module?.version
        val available=entry?.entry?.version
        val state=when{
            group?.state in setOf(PluginState.READY,PluginState.REMOVAL_READY)->pluginState(checkNotNull(group))
            entry?.update==true->s(R.string.updates_plugin_update)
            group!=null&&group.state!=PluginState.ACTIVE->pluginState(group)
            active!=null->s(R.string.hub_already_installed)
            entry?.compatible==false->s(if(entry.enabled)R.string.updates_plugin_newer_app else R.string.updates_plugin_repository_off)
            else->s(R.string.updates_plugin_not_installed)
        }
        val action=when{
            !busy&&entry?.fresh==true->s(R.string.hub_install_plugin)
            !busy&&entry?.update==true->s(R.string.updates_plugin_update_action)
            group!=null->s(R.string.hub_manage)
            else->""
        }
        val version=if(entry?.update==true&&active!=null&&active!=available)"$active → $available"else active?:available.orEmpty()
        return ClassicRow(key,code,listOf(state,version).filter(String::isNotBlank).joinToString(" · "),enabled=action.isNotEmpty(),actionLabel=action)
    }
    fun navigate(route:UpdateRoute){
        if(route.install.isNotEmpty()){open();installKeys(route.install,::open);return}
        when(route.page){
            UpdatePage.REPOSITORIES->repositories()
            UpdatePage.ADVANCED->{open();technical()}
            UpdatePage.CATALOG->if(manager.store.repositoryCount==0)addRepository()else open()
            else->{
                open()
                if(route.page==UpdatePage.APPLICATION){
                    view.requestKey("application")
                    if(route.downloadApplication&&manager.status.value.release?.code==route.applicationCode)downloadApplication()
                }
            }
        }
    }
    private fun summary(c:PluginCatalog)=activity.getString(R.string.hub_summary,c.repositoryCount,c.availableCount,c.installedCount)+(if(c.errors.isEmpty())""else"\n"+activity.getString(R.string.hub_repository_errors,c.errors.size))
    private fun addPlugins(){val p=show(s(R.string.hub_catalog),setupExit?: ::open,"add",actionsOnTop=setupInstalled!=null);p.loading(true)
        observer=scope.launch{combine(manager.store.revision,manager.status){_,v->v}.collectLatest{
            val catalog=withContext(Dispatchers.IO){manager.catalog()};p.loading(false)
            val available=catalog.plugins.filter{it.compatible&&!it.ready&&(it.fresh||it.update)}.map{it.key}.toSet();selected.retainAll(available)
            if(catalog.repositoryCount==0){repositoryChoices(p);return@collectLatest}
            val initialSelection=setupInstalled!=null&&!setupSelectionInitialized&&available.isNotEmpty()&&!catalog.pending
            if(initialSelection){selected.addAll(available);setupSelectionInitialized=true}
            val rows=catalog.plugins.map{plugin->val reason=when{!plugin.enabled->s(R.string.updates_plugin_repository_off);plugin.entry.minApp>manager.installedCode->s(R.string.updates_plugin_newer_app);plugin.ready->s(R.string.updates_plugin_prepared);plugin.update->s(R.string.updates_plugin_update);plugin.installed!=null->s(R.string.hub_already_installed);else->s(R.string.hub_can_install)}
                ClassicRow("catalog:"+plugin.key,pluginCode(plugin.entry.id),plugin.entry.version+" · "+reason+"\n"+plugin.repositoryName,selected=plugin.key in selected,enabled=plugin.key in available)}
            p.update(rows,actions=listOf(
                ClassicAction("install-selected",if(catalog.pending)s(R.string.hub_finish_install)else activity.getString(R.string.hub_install_selected,selected.size),enabled=catalog.pending||selected.isNotEmpty()){if(catalog.pending)ready()else installKeys(selected.toList())},
                ClassicAction("select-all",s(if(selected.containsAll(available)&&available.isNotEmpty())R.string.hub_deselect else R.string.hub_select_all),enabled=available.isNotEmpty()){
                    if(selected.containsAll(available))selected.clear()else selected.addAll(available);addPlugins();view.requestKey("select-all")},
                ClassicAction("add-repo",s(R.string.updates_add_repository)){addRepository()},
                *listOfNotNull(setupInstalled?.let{action->ClassicAction("setup-later",s(R.string.updates_later),run=action)}).toTypedArray(),
                ClassicAction("refresh-catalog",s(R.string.hub_refresh)){refreshCatalog()}
            ),message=summary(catalog)+(if(catalog.plugins.isEmpty())"\n"+s(R.string.updates_empty_repository)else "")){key->
                val id=key.removePrefix("catalog:");if(id in selected)selected.remove(id)else selected.add(id);addPlugins();view.requestKey(key)
            }
            if(initialSelection)p.requestKey("install-selected")
        }}
    }
    private fun repositoryChoices(p:UpdateCenterView){
        p.update(listOf(ClassicRow("search",s(R.string.updates_search)),ClassicRow("search-user",s(R.string.updates_search_user)),ClassicRow("address",s(R.string.updates_add_address))),message=s(R.string.updates_add_plugins_help)){key->when(key){
            "address"->address()
            "search"->results(RepositoryDiscovery.DEFAULT_QUERY,false,1)
            "search-user"->editSearch("",true)
        }}
    }
    private fun addRepository(){
        val parent=if(setupExit!=null)::addPlugins else if(manager.store.repositoryCount==0)::open else ::repositories
        val p=show(s(R.string.updates_add_repository),parent,if(manager.store.repositoryCount==0)"repositories"else"add")
        repositoryChoices(p);p.requestKey("search")
    }
    private fun refreshCatalog(){launchWork{val errors=mutableListOf<String>();for(repo in manager.repositories().filter{it.optBoolean("enabled",true)})try{manager.refresh(repo.getString("key"))}catch(e:CancellationException){throw e}catch(e:Exception){errors.add(repo.getString("name"))};addPlugins();if(errors.isNotEmpty())notice(activity.getString(R.string.hub_repository_errors,errors.size))}}
    private fun installKeys(keys:List<String>,parent:()->Unit=if(setupExit!=null)::addPlugins else ::open,focusKey:String="install-selected")=prepareInstall(parent,focusKey,oneClick=setupInstalled!=null){
        val catalog=manager.catalog();val choices=catalog.plugins.filter{it.key in keys&&it.compatible&&!it.ready&&(it.fresh||it.update)}
            require(choices.isNotEmpty()){s(R.string.hub_selection_changed)}
            installer.planBatch(choices.map{it.repository to it.entry.id},s(R.string.updates_error_conflict))
    }
    private fun technical(){
        if(!homeShowing)open()
        val state=manager.store.snapshot()
        val options=buildList<Pair<Int,()->Unit>>{
            add(R.string.hub_notifications to ::notifications)
            add(R.string.updates_diagnostics to ::diagnostics)
            add(R.string.updates_cleanup to {if(idle())display(ClassicDialog.Builder(activity)
                .setMessage(R.string.updates_cleanup_help).setPositiveButton(android.R.string.ok){_,_->launchWork{
                    val freed=withContext(Dispatchers.IO){installer.cleanup()}
                    notice(activity.getString(R.string.updates_cleaned,freed/1024))
                }}.setNegativeButton(R.string.tv_cancel,null))})
            if(state.getJSONObject("packages").let{set->set.keys().asSequence().any{
                JSONObject(set.getJSONObject(it).getString("manifest")).optString("type")=="resolver"
            }})add(R.string.updates_unused_resolvers to ::unusedResolvers)
            if(state.has("pending"))add(R.string.updates_cancel_pending to {if(idle())launchWork{installer.clearPending();open()}})
            if(state.has("previous")){
                add(R.string.updates_previous to {if(idle())launchWork{installer.rollback();open()}})
                add(R.string.updates_forget_previous to {if(idle())display(ClassicDialog.Builder(activity)
                    .setMessage(R.string.updates_forget_previous_confirm).setPositiveButton(android.R.string.ok){_,_->launchWork{
                        manager.store.commit{it.remove("previous")};technical()
                    }}.setNegativeButton(R.string.tv_cancel,null))})
            }
            add(R.string.plugin_repair_title to ::troubleshoot)
        }
        val epoch=generation
        view.requestKey("technical")
        display(ClassicDialog.Builder(activity).setTitle(R.string.hub_advanced)
            .setItems(options.map{s(it.first)}.toTypedArray()){_,index->options[index].second()})
        dialog?.setOnDismissListener{if(epoch==generation)view.requestKey("technical")}
    }
    private fun notifications(){val p=show(s(R.string.hub_notifications),::technical,"notifications");observer=scope.launch{manager.notices.changes.collectLatest{v->
        p.update(NoticeKind.entries.map{kind->ClassicRow("notice:"+kind.name,s(when(kind){NoticeKind.APPLICATION->R.string.hub_app_notices;NoticeKind.NEW_PLUGINS->R.string.hub_new_notices;NoticeKind.PLUGIN_UPDATES->R.string.hub_plugin_notices}),s(if(kind in v.disabled)R.string.settings_off else R.string.settings_on))},actions=listOf(ClassicAction("reset-notices",s(R.string.hub_reset_notices)){launchWork{manager.notices.update{NoticeState()}}}),message=s(R.string.hub_notice_rules)){key->val kind=NoticeKind.valueOf(key.removePrefix("notice:"));launchWork{manager.notices.update{it.copy(disabled=if(kind in it.disabled)it.disabled-kind else it.disabled+kind)}}}
    }}}
    private fun troubleshoot(){
        val p=show(s(R.string.plugin_repair_title),::open,"troubleshoot")
        observer=scope.launch {
            combine(manager.pluginInstall,manager.store.revision){run,_->run}.collectLatest { run ->
                p.loading(run.busy)
                val rows=if(run.busy)listOf(ClassicRow("repair-progress",s(R.string.plugin_repair_progress)))else listOf(
                    ClassicRow("repair-check",s(R.string.plugin_repair_check)),
                    ClassicRow("repair",s(R.string.plugin_repair_action)),
                    ClassicRow("repair-reset",s(R.string.plugin_repair_reset)))
                p.update(rows,message=s(R.string.plugin_repair_help)){key->when(key){
                    "repair-progress"->showInstallJob()
                    "repair-check"->launchWork {
                        p.loading(true)
                        try {
                            val problems=manager.inspectPlugins()
                            notice(if(problems.isEmpty())s(R.string.plugin_repair_healthy)else problems.joinToString("\n\n"))
                        } finally {p.loading(false)}
                    }
                    "repair"->confirmRepair(false)
                    "repair-reset"->confirmRepair(true)
                }}
            }
        }
    }
    private fun confirmRepair(redownload:Boolean){
        if(!idle()||manager.pluginInstall.value.busy)return
        display(ClassicDialog.Builder(activity).setTitle(if(redownload)R.string.plugin_repair_reset else R.string.plugin_repair_action)
            .setMessage(R.string.plugin_repair_confirm)
            .setPositiveButton(R.string.plugin_repair_begin){_,_->
                if(idle()){
                    manager.startPluginRepair(redownload){!playing()}
                    showInstallJob()
                }
            }.setNegativeButton(R.string.tv_cancel,null))
    }
    private fun diagnostics(){val v=manager.status.value;val errors=buildList{
        if(v.appError.isNotBlank())add(s(R.string.updates_application)+": "+v.appError)
        if(v.pluginError.isNotBlank())add(s(R.string.updates_my_plugins)+": "+v.pluginError)
        v.repositoryChecks.values.filter{it.error.isNotBlank()}.forEach{add(it.name+": "+it.error)}
        if(manager.lastIssue.isNotBlank())add(manager.lastIssue)
        if(v.message.isNotBlank())add(v.message)
        manager.store.failure?.let{add(it)}
    }.distinct().joinToString("\n\n").take(4000)
        display(ClassicDialog.Builder(activity).setTitle(R.string.updates_diagnostics).setMessage(errors.ifBlank{s(R.string.updates_no_diagnostics)}).setPositiveButton(android.R.string.ok,null))
    }
    private fun apkCard(v:DistributionStatus,operation:ApkDownload):UpdateCard {
        val run=operation.takeIf{it.code==v.release?.code}?:ApkDownload()
        val ready=manager.readyApk()!=null&&!run.running
        val info=when(run.phase){
            ApkDownloadPhase.STARTING->s(R.string.apk_download_starting)
            ApkDownloadPhase.DOWNLOADING->activity.getString(R.string.apk_download_progress,run.percent,
                run.bytes/(1024.0*1024),run.total/(1024.0*1024))
            ApkDownloadPhase.VERIFYING->s(R.string.apk_download_verifying)
            ApkDownloadPhase.CANCELLED->if(run.bytes>0)activity.getString(R.string.apk_download_paused,run.percent)else s(R.string.apk_download_cancelled)
            ApkDownloadPhase.FAILED->problemText(run.failure?:UpdateProblem.OTHER)
            else->if(ready)s(R.string.updates_apk_ready)else ""
        }
        val action=when{
            run.running->ClassicAction("application",s(R.string.apk_download_pause_action),run.phase!=ApkDownloadPhase.VERIFYING){manager.cancelApkDownload()}
            ready->ClassicAction("application",s(R.string.updates_install)){if(idle())installApk()}
            v.release==null->ClassicAction("application",s(R.string.updates_check),!v.busy){launchWork{manager.checkApplication()}}
            else->ClassicAction("application",s(when{
                run.bytes>0->R.string.apk_download_resume
                run.phase==ApkDownloadPhase.FAILED->R.string.apk_download_retry
                else->R.string.updates_download
            }),!v.busy){downloadApplication()}
        }
        return UpdateCard(listOf(applicationStatus(v),info,if(run.running&&run.restarted)s(R.string.apk_download_restarted)else "").filter(String::isNotBlank).joinToString("\n"),action,
            run.percent.takeIf{run.phase==ApkDownloadPhase.DOWNLOADING||run.bytes>0&&!ready&&!run.running})
    }
    private fun downloadApplication(){
        if(idle()) manager.startApkDownload()
    }
    private fun policyCard(value:NetworkPolicyStatus,busy:Boolean):UpdateCard {
        val message=s(when(value.state){
            PolicyState.NONE->R.string.hub_policy_none
            PolicyState.CACHED->R.string.hub_policy_cached
            PolicyState.CHECKING->R.string.hub_policy_checking
            PolicyState.CURRENT->R.string.hub_policy_current
            PolicyState.UPDATED->R.string.hub_policy_updated
            PolicyState.FAILED->R.string.hub_policy_failed
            PolicyState.CANCELLED->R.string.hub_policy_cancelled
        })
        val details=if(value.revisions.isBlank())""else activity.getString(R.string.hub_policy_details,value.revisions,value.ruleCount)
        return UpdateCard(listOf(message,details).filter(String::isNotBlank).joinToString("\n"),ClassicAction("policy",
            s(if(value.state==PolicyState.FAILED)R.string.hub_policy_retry else R.string.updates_check),value.canCheck&&!busy){launchWork{manager.checkPolicies()}})
    }
    private fun installApk(){
        if(Build.VERSION.SDK_INT>=26&&!activity.packageManager.canRequestPackageInstalls()){
            display(ClassicDialog.Builder(activity).setMessage(R.string.updates_unknown_sources).setPositiveButton(android.R.string.ok){_,_->activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.packageName)))}.setNegativeButton(R.string.tv_cancel,null));return
        }
        val file=manager.readyApk()?:return
        val uri=FileProvider.getUriForFile(activity,activity.packageName+".updates",file)
        activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    private fun prompt(title:Int,hint:Int,initial:String="",submit:(String)->Unit){val input=EditText(activity).apply{tag="updates:input";setTextColor(ClassicUi.foreground);setHintTextColor(ClassicUi.muted);setSingleLine();setHint(hint);setText(initial);setSelection(text.length)}
        display(ClassicDialog.Builder(activity).setTitle(title).setView(input).setPositiveButton(R.string.updates_probe){_,_->submit(input.text.toString().trim())}.setNegativeButton(R.string.tv_cancel,null))
    }
    private fun trust(probe:RepositoryProbe){display(ClassicDialog.Builder(activity).setTitle(R.string.updates_probe)
        .setMessage(activity.getString(R.string.updates_trust_message,probe.index.name,probe.fingerprint,probe.index.packages.filter{app.filmmerkezi.tv.updates.UpdateProtocol.isInstallable(it.type)&&it.minApp<=manager.installedCode}.map{it.id}.distinct().size))
        .setPositiveButton(R.string.updates_trust){_,_->launchWork{manager.trust(probe);if(setupTrusted!=null){setupTrusted.invoke();return@launchWork};open()
            val catalog=withContext(Dispatchers.IO){manager.catalog()};val items=catalog.fresh.filter{it.repository==probe.fingerprint+"/"+probe.index.id&&manager.notices.policyState().permits(it.token,NoticeKind.NEW_PLUGINS,System.currentTimeMillis())}
            repeat(5){if(!activity.hasWindowFocus())delay(100)}
            if(items.isNotEmpty()&&activity.hasWindowFocus()&&!activity.isFinishing&&!playing()){noticePopup?.close();noticePopup=UpdateNoticePopup(activity,scope,manager.notices,UpdateNotice(NoticeKind.NEW_PLUGINS,items.map{it.token},items)){route->navigate(route)}}
        }}.setNegativeButton(R.string.tv_cancel,null))}
    private fun repositories(){val p=show(s(R.string.updates_repositories),::open,"repositories");val repos=manager.repositories();p.update(repos.map{r->val check=manager.status.value.repositoryChecks[r.getString("key")];ClassicRow(r.getString("key"),r.getString("name"),when{!r.optBoolean("enabled",true)->s(R.string.updates_off);check?.state==CheckState.FAILED->s(R.string.updates_repo_failed);check?.state==CheckState.CURRENT->s(R.string.updates_repo_current);else->s(R.string.updates_repos_unchecked)})},actions=listOf(ClassicAction("add",s(R.string.updates_add_repository)){addRepository()}),message=if(repos.isEmpty())s(R.string.updates_no_repositories)else ""){key->repository(repos.single{it.getString("key")==key})}}
    private fun repository(repo:JSONObject){
        val p=show(repo.getString("name"),::repositories,repo.getString("key"));val enabled=repo.optBoolean("enabled",true)
        p.update(listOf(
            ClassicRow("refresh",s(R.string.updates_refresh_repository)),
            ClassicRow("enabled",s(R.string.updates_repository_enabled),if(enabled)s(R.string.updates_on)else s(R.string.updates_off)),
            ClassicRow("address",s(R.string.updates_change_address),repo.getString("url")),
            ClassicRow("remove",s(R.string.updates_remove_repository))
        )){key->
            val id=repo.getString("key")
            when(key){
                "refresh"->launchWork{manager.refresh(id);repository(manager.repositories().single{it.getString("key")==id})}
                "enabled"->if(idle())launchWork{manager.setRepositoryEnabled(id,!enabled);repository(manager.repositories().single{it.getString("key")==id})}
                "address"->prompt(R.string.updates_change_address,R.string.updates_address_hint){url->launchWork{manager.changeAddress(id,url);repository(manager.repositories().single{it.getString("key")==id})}}
                "remove"->if(idle())display(ClassicDialog.Builder(activity).setTitle(R.string.updates_remove_repository).setMessage(R.string.updates_remove_repository_confirm).setPositiveButton(R.string.updates_remove){_,_->launchWork{manager.removeRepository(id);repositories()}}.setNegativeButton(R.string.tv_cancel,null))
            }
        }
    }
    private fun pluginState(group:PluginGroup)=s(when(group.state){
        PluginState.ACTIVE->R.string.updates_plugin_current
        PluginState.UPDATE_AVAILABLE->R.string.updates_plugin_update
        PluginState.READY->R.string.updates_plugin_prepared
        PluginState.REMOVAL_READY->R.string.updates_plugin_removal_prepared
        PluginState.DISABLED->R.string.updates_plugin_disabled
        PluginState.WITHDRAWN->R.string.updates_plugin_withdrawn
        PluginState.UNLISTED->R.string.plugin_unlisted
        PluginState.NEWER_APP_REQUIRED->R.string.updates_plugin_newer_app
    })
    private fun groupRows(group:PluginGroup)=listOf(ClassicRow("active-version",s(R.string.updates_plugin_active_version),group.active?.module?.version?:s(R.string.updates_plugin_not_installed),enabled=false))+
        (group.prepared?.let{listOf(ClassicRow("prepared-version",s(R.string.updates_plugin_ready_version),it.module.version,enabled=false))}?:emptyList())+
        group.resolvers.map{ClassicRow("resolver:"+it.key,pluginCode(it.module.id),it.module.version,enabled=false)}+
        group.missingResolvers.map{ClassicRow("missing:"+it,pluginCode(it),s(R.string.updates_plugin_missing_resolver),enabled=false)}+
        (group.withdrawalReason.takeIf{it.isNotBlank()}?.let{listOf(ClassicRow("withdrawal",s(R.string.updates_plugin_withdrawn),it,enabled=false))}?:emptyList())
    private fun prepareInstall(parent:()->Unit,key:String,oneClick:Boolean=false,plan:suspend()->List<PackageInstaller.Candidate>){
        if(!idle()||work?.isActive==true)return
        if(manager.pluginInstall.value.busy||manager.store.hasInstallJob){showInstallJob();return}
        val p=show(s(R.string.setup_install_pending),parent,key,actionsOnTop=oneClick)
        p.loading(true);p.update(emptyList(),message=s(R.string.install_preparing));p.focusFirst()
        val token=generation
        launchWork{
            val candidates=try{withContext(Dispatchers.IO){plan()}}catch(e:CancellationException){throw e}catch(e:Exception){
                if(token==generation){parent();view.requestKey(key);error(e)}
                return@launchWork
            }
            if(token!=generation)return@launchWork
            if(oneClick){startInstall(candidates);return@launchWork}
            p.loading(false)
            p.update(emptyList(),actions=listOf(ClassicAction("continue",s(R.string.hub_confirm_install)){confirmInstall(candidates)}),
                message=s(R.string.install_confirm_prepared))
            confirmInstall(candidates)
        }
    }

    private fun confirmInstall(plan:List<PackageInstaller.Candidate>){display(ClassicDialog.Builder(activity).setTitle(R.string.hub_install_title).setMessage(plan.filter{app.filmmerkezi.tv.updates.UpdateProtocol.isInstallable(it.manifest.type)}.joinToString("\n"){pluginCode(it.manifest.id)+" · "+it.manifest.version+it.replaces.joinToString(""){key->"\n"+activity.getString(R.string.updates_replaces_package,pluginCode(key))}}+"\n\n"+s(R.string.hub_install_help))
        .setPositiveButton(R.string.hub_confirm_install){_,_->startInstall(plan)}
        .setNegativeButton(R.string.tv_cancel){_,_->returnPage?.invoke()})
    }

    private fun startInstall(plan:List<PackageInstaller.Candidate>){
        if(!idle())return
        manager.startPluginInstall(plan)
        showInstallJob()
    }

    private fun installCount(job:InstallJobSummary,run:PluginInstallRun):String {
        val total=if(job.total>0)job.total else run.plannedProviders
        return if(total==0)"" else activity.getString(R.string.install_count,job.completed,total,job.percent)
    }

    private fun showInstallJob(){
        val p=show(s(R.string.setup_install_pending),setupExit?: ::open,"install-job",actionsOnTop=setupInstalled!=null)
        val token=generation
        val run=manager.pluginInstall.value
        val count=installCount(InstallJobSummary(emptyList()),run)
        if(count.isNotBlank())p.installProgress(0,count)else p.loading(true)
        val initialActions=if(run.busy)listOf(ClassicAction("background",s(R.string.install_background)){setupInstalled?.invoke()?:open()})else emptyList()
        p.update(emptyList(),actions=initialActions,message=listOf(count,s(R.string.install_preparing)).filter(String::isNotBlank).joinToString("\n"));p.focusContent()
        observer=scope.launch{combine(manager.pluginInstall,manager.store.revision){run,_->run}.collectLatest{run->
            val (job,pending)=withContext(Dispatchers.IO){installer.jobSummary() to manager.store.snapshot().has("pending")}
            val verifying=manager.pluginRestartState()==PluginRestartState.VERIFYING
            val total=if(job.total>0)job.total else run.plannedProviders
            val count=installCount(job,run)
            if(total>0)p.installProgress(job.percent,count)else p.loading(run.busy)
            val step=run.step
            val phase=when{
                verifying->s(R.string.updates_boot_verifying_help)
                run.busy&&step!=null->s(if(step.phase==InstallPhase.DOWNLOADING)R.string.updates_phase_downloading else R.string.updates_phase_verifying)+" · "+pluginCode(step.key)
                run.busy->s(R.string.install_preparing)
                run.failure!=null->problemText(run.failure)
                pending||job.complete->s(R.string.install_verified)
                job.items.any{it.status=="failed"}->s(R.string.install_incomplete)
                else->s(R.string.setup_install_waiting)
            }
            val rows=job.items.map{item->
                val state=when{
                    item.key in job.readyKeys->s(R.string.install_package_verified)
                    run.busy&&step?.key==item.key->s(if(step.phase==InstallPhase.DOWNLOADING)R.string.updates_phase_downloading else R.string.updates_phase_verifying)
                    item.status=="failed"->item.httpCode?.let{activity.getString(R.string.install_http_error,it)}
                        ?:item.problem?.let(::problemText)?:s(R.string.updates_operation_failed)
                    item.status=="ready"->s(R.string.install_waiting_dependency)
                    else->s(R.string.setup_install_waiting)
                }
                ClassicRow(item.key,pluginCode(item.key),state,enabled=false)
            }
            val actions=buildList{
                if(run.busy)add(ClassicAction("background",s(R.string.install_background)){setupInstalled?.invoke()?:open()})
                else if(!verifying){
                    if(pending)add(ClassicAction("apply",s(R.string.install_apply_restart)){if(idle())ready()})
                    else{
                        if(!job.complete&&(job.items.isNotEmpty()||run.plannedProviders>0||run.repair&&run.failure!=null))
                            add(ClassicAction("retry",s(R.string.setup_install_retry)){if(idle()){
                                if(run.repair)manager.startPluginRepair{!playing()}else manager.startPluginInstall()
                            }})
                        if(job.completed>0)add(ClassicAction("continue",s(if(job.complete)R.string.install_apply_restart else R.string.setup_install_ready)){
                            if(job.complete)restartPrompt()
                            else if(idle())launchWork{withContext(Dispatchers.IO){installer.stageReady()};ready()}
                        })
                    }
                    add(ClassicAction("later",s(R.string.updates_later)){setupInstalled?.invoke()?:open()})
                    if(run.failure!=null)add(ClassicAction("diagnostics",s(R.string.updates_diagnostics)){diagnostics()})
                    if(job.items.isNotEmpty())add(ClassicAction("cancel",s(R.string.setup_install_discard)){display(ClassicDialog.Builder(activity)
                        .setMessage(R.string.setup_install_discard_confirm).setPositiveButton(android.R.string.ok){_,_->
                            launchWork{withContext(Dispatchers.IO){installer.cancelJob()};setupExit?.invoke()?:open()}
                        }.setNegativeButton(R.string.tv_cancel,null))})
                }
            }
            p.update(rows,actions,message=listOf(count,phase).filter{it.isNotBlank()}.joinToString("\n"))
            if(!verifying&&!run.busy&&run.failure==null&&job.complete&&!manager.restartPromptShown)
                p.post{if(token==generation&&activity.hasWindowFocus())restartPrompt()}
        }}
    }
    private fun ready(){
        if(setupExit==null)open()
        restartPrompt()
    }
    private fun restartPrompt(){
        if(dialog?.isShowing==true||activity.isFinishing)return
        if(manager.pluginRestartState()!=PluginRestartState.READY)return
        manager.restartPromptShown=true
        display(pluginRestartDialog(activity,restart={if(idle())launchWork{
                try {
                    if (!DistributionRestart.applyPlugins(activity, manager) { setupApplied?.invoke() }) open()
                } catch(e:Exception){manager.restartPromptShown=false;throw e}
            }},later={setupInstalled?.invoke()?:open()}))
    }
    private fun installedPlugin(group:PluginGroup){val p=show(pluginCode(group.current.module.id),::open,group.key)
        p.update(groupRows(group),actions=buildList{
            val repo=manager.repositories().firstOrNull{it.getString("key")==group.current.repo}
            if(group.state in listOf(PluginState.READY,PluginState.REMOVAL_READY))add(ClassicAction("apply",s(R.string.updates_phase_ready)){ready()})
            else if(group.available!=null&&repo!=null&&repo.optBoolean("enabled",true)&&group.available.minApp<=manager.installedCode)
                add(ClassicAction("update",s(R.string.updates_plugin_update_action)){
                    prepareInstall({installedPlugin(group)},"update"){installer.plan(group.current.repo,group.current.module.id)}
                })
            if(group.state!=PluginState.REMOVAL_READY)add(ClassicAction("remove",s(R.string.updates_remove)){removal(group.key)})
            group.active?.takeIf { it.module.serviceContract.settings.isNotEmpty() }?.let { installed->
                add(ClassicAction("plugin-settings",s(R.string.plugin_settings_title)){pluginSettings(installed)})
            }
        },message=pluginState(group))
    }
    private fun pluginSettings(installed:InstalledModule,focus:String?=null) {
        val p=show(pluginCode(installed.module.id)+" · "+s(R.string.plugin_settings_title),::open,installed.key)
        val token=generation
        val fields=installed.module.serviceContract.settings
        val preferences=PluginPreferences(activity,installed.key,fields)
        p.loading(true)
        observer=scope.launch {
            try {
                val values=withContext(Dispatchers.IO){preferences.values()}
                if(token!=generation)return@launch
                p.loading(false)
                fun save(field:PluginSetting,value:Any) { launchWork {
                    withContext(Dispatchers.IO) {
                        val current=manager.store.snapshot().getJSONObject("packages").optJSONObject(installed.key)
                        check(current!=null&&current.getString("artifact")==installed.module.hash) { "Eklenti değişti; ayarları yeniden açın" }
                        preferences.set(field.key,value)
                    }
                    if(token==generation)pluginSettings(installed,field.key)
                } }
                p.update(fields.map { field->
                    val value=values.get(field.key)
                    val label=when(field.type) {
                        "toggle" -> s(if(value as Boolean)R.string.settings_on else R.string.settings_off)
                        "choice" -> field.choices.single{it.first==value}.second
                        else -> if(field.secret&&value.toString().isNotEmpty())"••••••"else value.toString()
                    }
                    ClassicRow(field.key,field.label,label)
                }) { key->
                    val field=fields.single{it.key==key}
                    when(field.type) {
                        "toggle" -> save(field,!values.getBoolean(key))
                        "choice" -> display(ClassicDialog.Builder(activity).setTitle(field.label)
                            .setSingleChoiceItems(field.choices.map{it.second}.toTypedArray(),field.choices.indexOfFirst{it.first==values.getString(key)}) { d,index->
                                d.dismiss();save(field,field.choices[index].first)
                            })
                        else -> {
                            val input=EditText(activity).apply {
                                tag="plugin-setting-input"
                                setSingleLine();setTextColor(ClassicUi.foreground)
                                inputType=android.text.InputType.TYPE_CLASS_TEXT or if(field.secret)android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD else android.text.InputType.TYPE_TEXT_VARIATION_NORMAL
                                filters=arrayOf(android.text.InputFilter.LengthFilter(field.maxLength))
                                setText(values.getString(key));setSelection(text.length)
                            }
                            display(ClassicDialog.Builder(activity).setTitle(field.label).setView(input)
                                .setPositiveButton(R.string.plugin_settings_save){_,_->save(field,input.text.toString())}
                                .setNegativeButton(R.string.tv_cancel,null))
                        }
                    }
                }
                focus?.let(p::requestKey)
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { if(token==generation){p.loading(false);error(e)} }
        }
    }
    private fun unusedResolvers(){val p=show(s(R.string.updates_unused_resolvers),::technical,"technical");inventoryPage(p){inventory->val entries=inventory.unusedResolvers
        p.update(entries.map{ClassicRow(it.key,pluginCode(it.module.id),it.module.version)},message=s(R.string.updates_unused_resolvers_help)){key->
            removal(key)}}
    }
    private fun removal(key:String){if(!idle())return;launchWork{
        val plan=withContext(Dispatchers.IO){installer.removalPlan(key)}
        val message=buildList{
            add(s(R.string.updates_remove_package_confirm))
            if(plan.unused.isNotEmpty())add(s(R.string.updates_remove_unused_help)+"\n"+plan.unused.joinToString("\n"){pluginCode(it.module.id)})
            if(plan.shared.isNotEmpty())add(s(R.string.updates_remove_shared_help)+"\n"+plan.shared.joinToString("\n"){pluginCode(it.module.id)})
        }.joinToString("\n\n")
        fun remove(includeUnused:Boolean){launchWork{withContext(Dispatchers.IO){installer.remove(plan,includeUnused)};ready()}}
        val window=ClassicDialog.Builder(activity).setTitle(pluginCode(plan.key)).setMessage(message)
            .setPositiveButton(if(plan.unused.isEmpty())R.string.updates_remove else R.string.updates_remove_together){_,_->remove(plan.unused.isNotEmpty())}
            .setNegativeButton(R.string.tv_cancel,null)
        if(plan.unused.isNotEmpty())window.setNeutralButton(R.string.updates_remove_only){_,_->remove(false)}
        display(window)
    }}
    private fun address(){prompt(R.string.updates_add_address,R.string.updates_address_hint){url->launchWork{trust(withContext(Dispatchers.IO){manager.probe(url)})}}}
    private fun editSearch(query:String,user:Boolean){prompt(if(user)R.string.updates_search_user else R.string.updates_search,R.string.updates_search_hint,query){q->results(q,user,1)}}
    private fun results(query:String,user:Boolean,page:Int,refresh:Boolean=false){
        work?.cancel()
        val p=show(s(if(user)R.string.updates_search_user else R.string.updates_search),setupExit?.takeIf{setupSkip!=null}?: ::addRepository,
            if(user)"search-user"else"search")
        val token=generation
        val term=query.trim().ifBlank{if(user)""else RepositoryDiscovery.DEFAULT_QUERY}
        val addressAction=ClassicAction("address",s(R.string.updates_add_address)){address()}
        val setupActions=setupSkip?.let{skip->listOf(
            ClassicAction("search-user",s(R.string.updates_search_user)){editSearch("",true)},
            ClassicAction("setup-skip",s(if(manager.store.repositoryCount==0)R.string.setup_skip_repository else R.string.setup_keep_repositories),run=skip)
        )}.orEmpty()
        fun waitingOnDefaultFocus()=setupSkip!=null&&dialog?.isShowing!=true&&
            p.findFocus()?.tag.let{it==null||it=="updates:address"}
        p.loading(true)
        val loadingActions=if(setupSkip!=null)listOf(addressAction)+setupActions else listOf(
            ClassicAction("cancel",s(R.string.tv_cancel)){back()},ClassicAction("address",s(R.string.updates_add_address)){back();address()})
        p.update(emptyList(),actions=loadingActions,message=activity.getString(R.string.updates_searching,term))
        if(setupSkip!=null)p.requestKey("address")else p.focusFirst()
        fun render(result:RepositorySearchPage,searching:Boolean=false){
            p.loading(searching)
            val known=manager.repositories().map{it.getString("url")}.toSet()
            val rows=result.items.map{r->ClassicRow(r.fullName,r.fullName,
                (if(r.iptv>0)activity.getString(R.string.live_repository_package_count,r.iptv)
                else activity.getString(R.string.updates_search_package_counts,r.sites,r.resolvers))+
                (if(r.address in known)" · "+s(R.string.updates_repository_added)else "")+
                r.description.takeIf{it.isNotBlank()}?.let{"\n$it"}.orEmpty())}+buildList{
                if(page>1)add(ClassicRow("previous",s(R.string.updates_search_previous)))
                if(result.next)add(ClassicRow("next",s(R.string.updates_search_next)))
            }
            val message=buildList{
                add(activity.getString(R.string.updates_search_summary,result.query,page,result.items.size))
                if(result.items.isEmpty())add(s(R.string.updates_no_search_results))
                if(result.incomplete)add(s(R.string.updates_search_incomplete))
                if(result.verificationFailures>0)add(activity.getString(R.string.updates_search_unverified,result.verificationFailures))
            }.joinToString("\n")
            val promote=waitingOnDefaultFocus()
            p.update(rows,actions=listOf(
                ClassicAction("edit",s(R.string.updates_search_edit)){editSearch(result.query,user)},
                ClassicAction("refresh",s(R.string.updates_search_retry)){results(result.query,user,page,true)},
                addressAction
            )+setupActions,message=message){key->when(key){
                "previous"->results(result.query,user,page-1)
                "next"->results(result.query,user,page+1)
                else->launchWork{p.loading(true);try{val candidate=result.items.single{it.fullName==key};trust(withContext(Dispatchers.IO){manager.probe(candidate.address)})}finally{if(token==generation)p.loading(false)}}
            }}
            if(promote)result.items.firstOrNull()?.let{p.requestKey(it.fullName)}
        }
        searchWork=scope.launch {
            var starter:app.filmmerkezi.tv.updates.RepositorySearchResult?=null
            var normal:RepositorySearchPage?=null
            var failed=false
            fun combined():RepositorySearchPage {
                val base=normal?:RepositorySearchPage(term,user,page,emptyList(),incomplete=failed)
                return base.copy(items=(listOfNotNull(starter)+base.items).distinctBy{it.fullName})
            }
            val fast=if(setupSkip!=null&&!user&&page==1&&term==RepositoryDiscovery.DEFAULT_QUERY)launch {
                try{
                    starter=withContext(Dispatchers.IO){manager.setupRepositoryCandidate()}
                    if(token==generation&&starter!=null)render(combined(),normal==null&&!failed)
                }catch(e:CancellationException){throw e}catch(_:Exception){ /* GitHub search still runs. */ }
            }else null
            try {
                normal=withContext(Dispatchers.IO){manager.search(term,user,page,refresh)}
                if(token==generation)render(combined())
            }catch(e:CancellationException){if(token==generation)p.loading(false);throw e}
            catch(e:Exception){
                failed=true
                if(token==generation){
                    if(starter!=null)render(combined())
                    else {
                        val promote=waitingOnDefaultFocus()
                        p.loading(false)
                        p.update(emptyList(),actions=listOf(
                            ClassicAction("retry",s(R.string.updates_search_retry)){results(term,user,page,true)},
                            ClassicAction("edit",s(R.string.updates_search_edit)){editSearch(term,user)},addressAction
                        )+setupActions,message=activity.getString(R.string.updates_search_failed,e.message?:e.javaClass.simpleName))
                        if(promote&&fast?.isActive!=true)p.requestKey("retry")
                    }
                }
            }
        }
    }
}

internal fun pluginRestartDialog(activity:Activity,restart:()->Unit,later:(()->Unit)?=null)=ClassicDialog.Builder(activity)
    .setTitle(R.string.hub_restart_title).setMessage(R.string.hub_restart_message)
    .setPositiveButton(R.string.updates_restart){_,_->restart()}
    .setNegativeButton(R.string.updates_later){_,_->later?.invoke()}

/** Restart is independent of update-page construction, including after a data import. */
internal object DistributionRestart {
    suspend fun applyPlugins(activity: Activity, manager: DistributionManager, applied: () -> Unit = {}): Boolean {
        val progress = RestartProgress.show(activity)
        try {
            if (!manager.applyPreparedPlugins()) return false
            applied()
            run(activity)
            return true
        } finally {
            progress.dismiss()
        }
    }

    suspend fun run(activity:Activity){
        (activity as? TvActivity)?.quiesceForDistribution()
        ModuleRuntime.stop()
        activity.startActivity(Intent(activity,RestartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        activity.finishAffinity();android.os.Process.killProcess(android.os.Process.myPid())
    }
}
