package app.filmmerkezi.tv.tv

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.fragment.app.FragmentActivity
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import app.filmmerkezi.tv.PlaybackSession
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import app.filmmerkezi.tv.settings.PlaybackOverrides
import com.bumptech.glide.Glide
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

/** Bounded Leanback screens; one attached playback surface across navigation. */
@androidx.annotation.OptIn(markerClass=[androidx.media3.common.util.UnstableApi::class])
class TvActivity:FragmentActivity() {
    companion object {
        @Volatile internal var dataFactoryForTests:((Context)->TvData)?=null
        @Volatile internal var forceSetupForTests=false
        @Volatile internal var siteCheckTransportForTests:WebTransport?=null
        private val canvasColor=ClassicUi.background
        private val muted=ClassicUi.muted
    }
    private val backNavigation=BackNavigation(this)
    private val exitScreen=ExitScreen(this)
    internal val collectionScreen=CollectionDetailScreen(this)
    private val detailScreen=DetailScreen(this)
    private val homeScreen=HomeScreen(this)
    internal val libraryEditor=LibraryEditor(this)
    private val settingsLink=SettingsLink(this)
    internal val sourceLink=SourceLink(this)
    private val browseScreen=BrowseScreen(this)
    internal val playbackNav=PlaybackNav(this)
    private val focusNavigator=FocusNavigator(this)
    internal val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val pluginPlaybackSession=app.filmmerkezi.tv.updates.PluginPlaybackSession(scope)
    internal val work=mutableListOf<Job>()
    internal lateinit var services:TvServices
    internal lateinit var data:TvData
    internal lateinit var settings:app.filmmerkezi.tv.settings.SettingsRepository
    internal var settingsScreen:SettingsScreen?=null
    internal var liveTv: LiveTv? = null
    private var updateNotices:UpdateNoticeController?=null
    private var transferPanel:DataTransferPanel?=null
    internal fun openDataTransfer(){transferPanel=DataTransferPanel(this,scope,{::playback.isInitialized&&playback.active}).also{it.open()}}
    @Deprecated("Framework file picker bridge")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?){if(settingsScreen?.iptvResult(requestCode,resultCode,data)==true||transferPanel?.result(requestCode,resultCode,data)==true)return;super.onActivityResult(requestCode,resultCode,data)}
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        settingsScreen?.iptvPermissionResult(requestCode, grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }
    internal val uiState=TvUiState()
    internal var playbackOverrides:PlaybackOverrides
        get()=uiState.playbackOverrides
        set(value){uiState.playbackOverrides=value}
    internal var preferenceRevision:Int
        get()=uiState.preferenceRevision
        set(value){uiState.preferenceRevision=value}
    internal var adultBlocked:Boolean
        get()=uiState.adultBlocked
        set(value){uiState.adultBlocked=value}
    internal var sleepMinutes:Int
        get()=uiState.sleepMinutes
        set(value){uiState.sleepMinutes=value}
    internal var sleepDeadline:Long
        get()=uiState.sleepDeadline
        set(value){uiState.sleepDeadline=value}
    internal lateinit var host:FrameLayout
    internal lateinit var ui:LinearLayout
    internal val uiInitialized:Boolean get()=::ui.isInitialized
    internal var episodeGrid:ClassicEpisodeGridFragment?=null
    internal var classicSort:ClassicSort
        get()=uiState.classicSort
        set(value){uiState.classicSort=value}
    internal var classicFilter:ClassicFilter
        get()=uiState.classicFilter
        set(value){uiState.classicFilter=value}
    internal var setupShowing:Boolean
        get()=uiState.setupShowing
        set(value){uiState.setupShowing=value}
    internal var setupView:ClassicSetup?=null
    internal var suggestionJob:Job?=null
    internal var keyboardVisible=false
    internal lateinit var body:LinearLayout
    internal lateinit var status:TextView
    internal val navigation=linkedMapOf<TvScreen,Button>()
    internal var rows:TvRowsFragment?=null
    internal var grid:TvGridFragment?=null
    internal var current=TvNav()
    internal val stack=ArrayDeque<TvNav>()
    internal val focuses=mutableMapOf<TvScreen,Pair<Long,String>>()
    private var generation=0
    internal var foreground=false
    private var started=false
    internal val homePages=mutableMapOf<TvScreen,UnifiedPage>()
    internal val homeScreens=listOf(TvScreen.MOVIES,TvScreen.SERIES,TvScreen.ANIMATION,TvScreen.DRAMA_SHORT)
    internal val refreshScreens=setOf(TvScreen.HOME,TvScreen.MOVIES,TvScreen.SERIES,TvScreen.DISCOVER,TvScreen.ANIMATION,TvScreen.DRAMA_SHORT)
    internal var library=emptyList<LibraryRecord>()
    internal val feeds=mutableMapOf<TvScreen,UnifiedPage>()
    internal val feedLimits=mutableMapOf<Pair<TvScreen,SearchType>,Int>()
    internal val firstPages by lazy { CatalogReads(scope) }
    internal val qaCatalogFrame=QaCatalogFrame()
    private var distributionStartupReady=false
    private val catalogJobs=linkedMapOf<TvScreen,Job>()
    internal val catalogVisits=mutableMapOf<TvScreen,CatalogVisit>()
    internal val liveFeeds=mutableMapOf<TvScreen,UnifiedPage>()
    internal val homeLoaded=mutableSetOf<TvScreen>()
    internal var refreshHomeView:(()->Unit)?=null
    internal var homeDraw:Job?=null
    private var catalogShell:ClassicUi.Shell?=null
    private var shellStyle:Triple<String,Boolean,Boolean>?=null
    private var shellScope=""
    internal var refreshSiteStatus:(()->Unit)?=null
    internal var catalogScope:Triple<String,CatalogRequestOptions,List<SiteSpec>>?=null
    private var searchQuery=""
    internal val feedBusy get()=current.screen in catalogJobs
    internal var renderedCatalog=emptyList<UnifiedItem>()
    internal var feedAction:Button?=null
    private var feedActionLabel=0
    internal var detailValue:Detail?=null
    internal var episodeValues=emptyList<Episode>()
    internal var unnumberedValues=emptyList<Card>()
    internal var unnumberedNext:PageCursor?=null
    internal var unnumberedMode=false
    internal var declaredSeasons=emptyList<Int>()
    internal var applySeriesCatalog:((SeriesEpisodes)->Unit)?=null
    internal var episodeBusy=false
    internal var seriesWatch:SeriesTracking?=null
    internal var following=emptyList<SeriesTracking>()
    internal var homeCollections=emptyList<Card>()
    internal var lastHomeFollowScan:Long?=null
    internal var collectionContext:Pair<Detail,Int>?=null
    internal var collectionPage=0
    internal var heroCard:Card?=null
    internal var heroImage:ImageView?=null
    internal var detailImage:ImageView?=null
internal var firstContent:View?=null
    internal var queryView:EditText?=null
    internal var contentReturn:View?=null
    internal var cardEntry:View?=null
    internal var heroButton:Button?=null
    private var homeHero:View?=null
    internal var homeStatus:View?=null
    internal lateinit var playback:PlaybackSession
    internal val playbackInitialized:Boolean get()=::playback.isInitialized
    internal var playerView:PlayerView?=null
    internal var playerNotice:TextView?=null
    internal var playingCard:Card?=null
    internal var checkpoint:PlaybackCheckpoint?=null
    internal var pendingCheckpoint:PlaybackCheckpoint?=null
    internal var exitOpen=false
    internal var exitWasPlaying=false
    internal var finishBusy=false
    internal var entryBusy=false
    internal var entryJob:Job?=null
    internal var entryRevision=0
    internal var sourceEpisode:UnifiedItem?=null
    internal var returnEpisodeKey:String?=null
    internal var initialSourceDetail:Detail?=null
    internal var initialSourceResume=0L
    internal var neighbours=emptyList<Episode>()
    internal var neighbourJob:Job?=null
    internal var dialog:ClassicDialog?=null
    internal var classicOverlay:ClassicOverlay?=null
    internal val searchTabs=linkedMapOf<SearchType,Button>()
    internal val quickFilterButtons=linkedMapOf<String,Button>()
    internal fun overlay(title:String,side:Boolean=false,origin:View?=currentFocus,header:View?=null,back:()->Unit={}):ClassicOverlay {
        classicOverlay?.close()
        return ClassicOverlay(this,title,side,origin,back,header).also{window->classicOverlay=window;window.onClosed={if(classicOverlay===window)classicOverlay=null}}
    }
    internal lateinit var playerPreferences:PlayerPreferences
    internal lateinit var catalogPreferences:CatalogPreferences
    internal var playerControls:TvPlayerControls?=null
    internal var subtitleAppearance:SubtitleAppearance?=null
    internal var nextEpisodeJob:Job?=null
    internal var nextCountdown:Job?=null
    internal var backupJob:Job?=null
    internal var preparedBackup=false
    internal var playbackHasFrame=false
    internal var explicitSourceScan=false
    internal var sourcePoolJob:Job?=null
    internal var sourceStartJob:Job?=null
    internal var sourceDeadlineJob:Job?=null
    internal var sourceRevision=0
    internal val sourceState=MutableStateFlow(SourcePool(emptyList(),false))
    internal val sourceOptions=linkedMapOf<String,SourceOption>()
    internal val primedSources=mutableMapOf<String,ResolvedSource>()
    internal val sourceResolutionFailures=mutableMapOf<String,String>()
    internal fun cancelSources(){sourceRevision++;sourcePoolJob?.cancel();backupJob?.cancel();sourceStartJob?.cancel();sourceDeadlineJob?.cancel();if(::playback.isInitialized&&playback.active)playback.appendCandidates(emptyList(),false)}
    internal lateinit var mediaButtons:TvMediaButtons
    internal val playbackSettings=PlaybackSettings(this)
    internal val entryController=PlaybackEntry(this)
    internal val catalogQueries=CatalogQueries(this)
    internal val aboutScreen=AboutScreen(this)
    internal val catalogControls=CatalogControls(this)
    internal val siteStatus=SiteStatus(this)
    internal val miscUi=MiscUi(this)

    override fun attachBaseContext(newBase:android.content.Context){super.attachBaseContext(UiPreferences.localized(newBase))}

    internal val inputController by lazy{NativeInputController{settings.value.inputMode}}
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        QaCatalogFrame.phase("activity-created")
        if(dataFactoryForTests==null)try{app.filmmerkezi.tv.updates.DataTransferStore(this).applyPending()?.let{Toast.makeText(this,it,Toast.LENGTH_LONG).show()}}catch(e:Exception){Toast.makeText(this,e.message,Toast.LENGTH_LONG).show()}
        if(dataFactoryForTests==null)app.filmmerkezi.tv.updates.ModuleRuntime.prepare(applicationContext)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        services=TvServices.get(this);data=dataFactoryForTests?.invoke(this)?:services;settings=services.settings;settings.reload()
        QaCatalogFrame.phase("services-ready")
        scope.launch{try{settings.migrate()}catch(_:Exception){Toast.makeText(this@TvActivity,R.string.settings_saved_error,Toast.LENGTH_LONG).show()}}
        playerPreferences=PlayerPreferences(this)
        catalogPreferences=CatalogPreferences(this)
        Posters.initialize(this,services)
        QaCatalogFrame.phase("posters-ready")
        host=FrameLayout(this);setContentView(host)
        inputController.install(window)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(host){_,insets->
            val visible=insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
            if(keyboardVisible&&!visible)showSuggestions()
            keyboardVisible=visible
            insets
        }
        mediaButtons=TvMediaButtons(this,{if(!exitOpen&&!finishBusy&&!adultBlocked)playback.setPlaying(it)},::stopFromMediaButton,::changeEpisode,{settings.value.player.seekSeconds})
        playback=PlaybackSession(this,object:PlaybackSession.Listener{
            override fun onEngineChanged(player:ExoPlayer?){playerView?.player=player;subtitleAppearance?.bind(player);mediaButtons.bind(player)}
            override fun onMessage(resource:Int,label:String){
                val notice=playerNotice?:return
                val message=getString(resource,label)
                notice.text=message
                if(resource==R.string.player_switch_success)notice.postDelayed({
                    if(playerNotice===notice&&notice.text==message)notice.text=getString(R.string.player_source,label)
                },4500)
            }
            override fun describeResolutionError(error:Throwable)=sourceFailureText(this@TvActivity,error)
            override fun onEnded(){nextEpisode()}
            override fun onSourcesExhausted(message:String){
                playerNotice?.text=message
                if(foreground&&!exitOpen&&!finishBusy&&!adultBlocked&&settingsScreen==null){
                    if(playerPreferences.automaticSources)sourceLink.scanSources(false)
                    playerControls?.openSources(message)
                }
            }
            override fun onFirstFrame(){sourceDeadlineJob?.cancel();playbackHasFrame=true;sourceLink.planBackup()}
            override fun onActiveSource(source:JSONObject?){pluginPlaybackSession.activate(source)}
        })
        val restored=savedInstanceState?.let{state->
            val screen=runCatching{TvScreen.valueOf(state.getString("screen").orEmpty())}.getOrDefault(TvScreen.HOME)
            val card=state.getBundle("card")?.let(::readCard)
            TvNav(if(screen==TvScreen.DETAIL&&card==null)TvScreen.HOME else screen,card?.let{UnifiedItem(ContentIdentity.key(it),it,listOf(it))},
                state.getString("query").orEmpty(),state.getInt("season",-1),state.getInt("episodePage"),state.getBoolean("history"),state.getInt("libraryPage"),runCatching{SearchType.valueOf(state.getString("searchType").orEmpty())}.getOrDefault(SearchType.ALL),state.getInt("searchPage"))
        }?:TvNav(if(dataFactoryForTests==null)runCatching{TvScreen.valueOf(settings.value.startScreen)}.getOrDefault(TvScreen.HOME)else TvScreen.HOME)
        if(restored.screen!=TvScreen.HOME)stack.addLast(TvNav())
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if(savedInstanceState?.getBoolean("interfaceSetup")==true||!UiPreferences(this).configured&&(dataFactoryForTests==null||forceSetupForTests))showInterfaceSetup()else render(restored)
        scope.launch{while(isActive){delay(15000);if(foreground&&playback.active)saveProgress()}}
        scope.launch{while(isActive){delay(1000);if(sleepExpired()&&playback.active&&!finishBusy&&!exitOpen)finishForSleep()}}
        if(dataFactoryForTests==null){
            val distribution=app.filmmerkezi.tv.updates.DistributionManager.get(this)
            // Let the shell and saved catalog draw before automatic distribution work.
            // Opening Update Center explicitly still checks immediately.
            scope.launch{
                delay(3000)
                distributionStartupReady=true
                startUpdateNotices()
                val owner=java.lang.ref.WeakReference(this@TvActivity)
                while(isActive){
                    if(foreground){
                        distribution.foreground(playback.active||entryBusy||pendingCheckpoint!=null)
                        distribution.autoRepairForeground { owner.get()?.let{a->
                            a.foreground&&!a.playback.active&&!a.entryBusy&&a.pendingCheckpoint==null&&
                                !a.finishBusy&&a.current.screen!=TvScreen.LIVE_TV&&!a.setupShowing
                        }==true }
                    }
                    delay(60000)
                }
            }
        }
        scope.launch{var previous=settings.value;settings.changes.collect{v->
            if(v.inputMode!=previous.inputMode)inputController.refresh()
            if(v.showPosters!=previous.showPosters&&!playback.active){
                if(v.showPosters)Glide.with(this@TvActivity).resumeRequestsRecursive()
                else Glide.with(this@TvActivity).pauseRequestsRecursive()
            }
            if(playback.active){applyPlayerSettings()
                if(v.sourceScan!=previous.sourceScan){explicitSourceScan=false;preparedBackup=false;backupJob?.cancel();sourceLink.planBackup()}
                if(v.disabledSources!=previous.disabledSources||v.crossSiteSources!=previous.crossSiteSources||v.automaticSources!=previous.automaticSources||v.sourceScan!=previous.sourceScan)sourceSettingsChanged()
                if(v.hideAdult&&!previous.hideAdult)playingCard?.let{card->try{if(AdultContent.blocked(data.work(card)))blockAdultPlayback()}catch(_:Exception){}}
                if(!v.hideAdult&&adultBlocked){adultBlocked=false;classicOverlay?.close()}
            };previous=v
        }}
    }
    internal fun dp(v:Int)=ClassicUi.u(this,v.toFloat())
    internal fun text(value:String,size:Float=16f,color:Int=ClassicUi.foreground)=ClassicUi.text(this,value,size,color)
    private fun label(id:Int,size:Float=16f)=text(getString(id),size)
    internal fun button(title:String,id:Int=View.generateViewId(),action:()->Unit)=ClassicUi.button(this,title,id,action=action)

    internal fun active(token:Int)=token==generation&&!isFinishing&&!isDestroyed
    internal fun launchScreen(block:suspend(Int)->Unit):Job {
        val token=generation
        return scope.launch{try{block(token);if(active(token)&&data.storageWarning)status.setText(R.string.tv_storage_damaged)}
            catch(e:CancellationException){throw e}catch(e:Exception){if(active(token)){if((e as? DataFailure)?.stage=="adult-filter"){
                status.setText(R.string.settings_filtered);grid?.show(listOf(statusTile(R.string.settings_filtered,"settings")))
            }else if(current.screen==TvScreen.DETAIL){showDetailStatus(e)
            }else if((e as? DataFailure)?.stage=="plugin"){
                status.text=e.message
                if(grid!=null)grid?.show(listOf(TvTile("status:updates",e.message.orEmpty(),action="updates")))
                else{body.addView(text(e.message.orEmpty()));body.addView(button(getString(R.string.updates_title)){showSettings("updates")})}
            }else showError()}}}.also{work.add(it)}
    }
    internal suspend fun quiesceForDistribution(){
        check(!playback.active)
        val pending=work.toList()+catalogJobs.values+firstPages.cancelActive();cancelWork();cancelCatalogLoads();pending.joinAll()
        val sources=listOfNotNull(sourcePoolJob,sourceStartJob,sourceDeadlineJob,neighbourJob,entryJob)
        sources.forEach{it.cancel()};sources.joinAll()
    }
    internal fun cancelWork(){generation++;work.forEach{it.cancel()};work.clear()}
    internal fun prioritizePlayback(active:Boolean){
        services.prioritizePlayback(active)
        if(dataFactoryForTests==null)app.filmmerkezi.tv.updates.DistributionManager.get(this).foreground(active||!foreground)
    }
    private fun cancelCatalogLoad(screen:TvScreen){
        liveFeeds.remove(screen)
        catalogVisits.remove(screen)?.visible=false
        catalogJobs.remove(screen)?.cancel()
    }
    internal fun cancelCatalogLoads(){catalogJobs.keys.toList().forEach(::cancelCatalogLoad)}
    internal fun clearCatalogScreen(screen:TvScreen){
        cancelCatalogLoad(screen);feeds.remove(screen);feedLimits.keys.removeAll{it.first==screen}
        if(screen==TvScreen.HOME){homeLoaded.clear();homePages.clear()}
    }
    internal fun catalogVisible(screen:TvScreen)=current.screen==screen&&!setupShowing&&settingsScreen==null&&!playback.active&&!isFinishing&&!isDestroyed
    internal fun launchCatalogLoad(screen:TvScreen,load:suspend()->Unit){
        if(screen in catalogJobs)return
        // Retain one recent load during quick navigation. Provider requests still share two network slots.
        if(catalogJobs.size>=2)cancelCatalogLoad(catalogJobs.keys.first())
        val visit=CatalogVisit(catalogVisible(screen))
        val job=scope.launch(visit,start=CoroutineStart.LAZY){
            try{load()}catch(e:CancellationException){throw e}catch(_:Exception){if(catalogVisible(screen))showError()}
            finally{
                if(catalogJobs[screen]===currentCoroutineContext()[Job]){
                    catalogJobs.remove(screen);catalogVisits.remove(screen);liveFeeds.remove(screen)
                    if(catalogVisible(screen)){
                        if(screen==TvScreen.HOME)refreshHomeView?.invoke()else feeds[screen]?.let(::showFeed)
                        if(data.storageWarning)status.setText(R.string.tv_storage_damaged)
                    }
                }
            }
        }
        catalogVisits[screen]=visit;catalogJobs[screen]=job;job.start()
    }
    internal fun navigate(next:TvNav,push:Boolean=false) {
        if(next.screen!=TvScreen.DETAIL)collectionContext=null
        if(push){stack.addLast(current);while(stack.size>12)stack.removeFirst()}
        else {stack.clear();if(next.screen!=TvScreen.HOME)stack.addLast(TvNav())}
        render(next)
    }
    internal fun render(state:TvNav) {
        liveTv?.dispose(); liveTv=null
        if(!playback.active)cancelSources()
        setupShowing=false;setupView?.dispose();setupView=null;suggestionJob?.cancel();cancelWork();applySeriesCatalog=null;classicOverlay?.close();dialog?.dismiss();dialog=null;homeDraw?.cancel();homeDraw=null;refreshHomeView=null;renderedCatalog=emptyList();searchTabs.clear();quickFilterButtons.clear()
        heroImage?.let{Posters.clear(it)};detailImage?.let{Posters.clear(it)};detailImage=null
        current=if(state.screen==TvScreen.HISTORY)state.copy(history=true)else state
        catalogVisits.forEach{(screen,visit)->visit.visible=screen==current.screen}
        val newScope=Triple(catalogPreferences.siteId,settings.value.catalog(),Sites.all)
        if(catalogScope!=newScope){
            cancelCatalogLoads();firstPages.clear();feeds.clear();feedLimits.clear();clearCatalogScreen(TvScreen.HOME);catalogScope=newScope
        }
        firstPages.prioritize(visibleCatalogKeys())
        if(state.screen==TvScreen.SEARCH&&searchQuery!=state.query){clearCatalogScreen(TvScreen.SEARCH);searchQuery=state.query;focuses.remove(TvScreen.SEARCH)}
        val previousStatus=homeStatus as? FrameLayout
        rows=null;grid=null;episodeGrid=null;firstContent=null;feedAction=null;feedActionLabel=0;contentReturn=null;queryView=null;heroButton=null;heroCard=null;heroImage=null;homeHero=null;homeStatus=null
        cardEntry=null
        supportFragmentManager.findFragmentById(R.id.tv_content)?.let{supportFragmentManager.beginTransaction().remove(it).commitNow()}
        val style=Triple(scopeName(),supports(ContentKind.MOVIE),supports(ContentKind.SERIES))
        val layoutScope="${resources.displayMetrics.widthPixels}:${settings.value.largeText}"
        val reuse=catalogShell?.takeIf{shellStyle==style&&shellScope==layoutScope&&::body.isInitialized&&body.parent===ui}
        if(reuse!=null){
            ui.removeView(body)
        }else{
            if(::ui.isInitialized)host.removeView(ui)
            ui=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(canvasColor)}
            host.addView(ui,FrameLayout.LayoutParams(-1,-1))
        }
        // The reused catalog shell may still be hidden after fullscreen playback.
        ui.visibility=View.VISIBLE
        val shell=reuse?:ClassicUi.shell(this,style.first,
            {screen->!(screen==TvScreen.MOVIES&&!supports(ContentKind.MOVIE)||screen==TvScreen.SERIES&&!supports(ContentKind.SERIES))},
            {screen->if(current.screen!=screen)navigate(TvNav(screen,history=screen==TvScreen.HISTORY))},
            ::submitSearch,::recentSearches,::chooseSite,{showSettings()},{dialog=SupportQr.dialog(this)}){
                if(queryView?.hasFocus()==true)(navigation[current.screen]?:navigation[TvScreen.HOME])?.requestFocus()else focusAboveContent()
            }.also{catalogShell=it;shellStyle=style;shellScope=layoutScope}
        shell.select(current.screen,current.query)
        navigation.clear();navigation.putAll(shell.navigation);queryView=shell.query
        navigation[TvScreen.LIVE_TV]?.isFocusableInTouchMode=false
        if(dataFactoryForTests==null){val update=app.filmmerkezi.tv.updates.DistributionManager.get(this).status.value;updateOptionsBadge(updateNotices?.hasUpdates==true||update.release!=null||update.moduleUpdates>0,shell.root)}
        if(reuse==null)ui.addView(shell.root,LinearLayout.LayoutParams(-1,dp(88)))
        body=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(37),0,dp(37),0)}
        ui.addView(body,1,LinearLayout.LayoutParams(-1,0,1f))
        val statusPanel=previousStatus?.takeIf{reuse!=null}?.also{(it.parent as? ViewGroup)?.removeView(it)}
            ?:FrameLayout(this).apply{
                val statusRow=LinearLayout(this@TvActivity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
                statusRow.addView(ClassicUi.text(this@TvActivity,"",22f,bold=true).apply{
                    tag="catalog:title";gravity=Gravity.CENTER_VERTICAL;visibility=View.GONE;maxLines=1
                    ellipsize=android.text.TextUtils.TruncateAt.END;maxWidth=dp(480)
                },LinearLayout.LayoutParams(-2,dp(30)))
                statusRow.addView(ClassicUi.text(this@TvActivity,"",9.5f,muted).apply{id=R.id.tv_site_status;gravity=Gravity.END or Gravity.CENTER_VERTICAL},
                    LinearLayout.LayoutParams(0,dp(30),1f).apply{marginStart=dp(10)})
                statusRow.addView(ClassicUi.text(this@TvActivity,"",9.5f,muted).apply{tag="catalog:count";gravity=Gravity.CENTER_VERTICAL},
                    LinearLayout.LayoutParams(-2,dp(30)).apply{marginStart=dp(8);marginEnd=dp(8)})
                statusRow.addView(button(getString(R.string.classic_site_responses)){showSiteStatus()}.apply{
                    tag="catalog:responses";setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,dp(8).toFloat());setPadding(dp(5),0,dp(5),0)
                },LinearLayout.LayoutParams(dp(76),dp(24)))
                statusRow.addView(button(getString(R.string.catalog_refresh_label)){refreshCatalogScreen()}.apply{
                    tag="catalog:refresh";setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,dp(8).toFloat());setPadding(dp(5),0,dp(5),0)
                },LinearLayout.LayoutParams(dp(58),dp(24)).apply{marginStart=dp(4);marginEnd=dp(4)})
                addView(statusRow,FrameLayout.LayoutParams(-1,dp(30),Gravity.BOTTOM))
            }
        homeStatus=statusPanel
        statusPanel.visibility=if(state.screen==TvScreen.DETAIL)View.GONE else View.VISIBLE
        status=statusPanel.findViewById<TextView>(R.id.tv_site_status).apply{text="";gravity=Gravity.END or Gravity.CENTER_VERTICAL}
        statusPanel.findViewWithTag<TextView>("catalog:title")?.visibility=View.GONE
        statusPanel.findViewWithTag<View>("library:heading-edit")?.let{(it.parent as? ViewGroup)?.removeView(it)}
        statusPanel.findViewWithTag<View>("library:undo-notice")?.let{(it.parent as? ViewGroup)?.removeView(it)}
        statusPanel.findViewWithTag<TextView>("catalog:count")?.apply{
            visibility=if(state.screen in refreshScreens||state.screen in setOf(TvScreen.SEARCH,TvScreen.LIBRARY,TvScreen.HISTORY))View.VISIBLE else View.GONE
            text=""
        }
        statusPanel.findViewWithTag<Button>("catalog:refresh")?.apply{
            visibility=if(state.screen in refreshScreens)View.VISIBLE else View.GONE
            text=getString(if(feedBusy)R.string.catalog_refresh_busy else R.string.catalog_refresh_label)
        }
        body.addView(statusPanel,LinearLayout.LayoutParams(-1,if(state.screen==TvScreen.DETAIL)0 else dp(40)))
        if(reuse==null){val footer=FrameLayout(this).apply{setPadding(dp(37),0,dp(37),0)}
        footer.addView(View(this).apply{setBackgroundColor(0xFF263040.toInt())},FrameLayout.LayoutParams(-1,1))
        footer.addView(ClassicUi.text(this,getString(R.string.classic_footer),10f,muted).apply{gravity=Gravity.CENTER_VERTICAL},FrameLayout.LayoutParams(-2,dp(22),Gravity.LEFT or Gravity.BOTTOM))
        footer.addView(ClassicUi.text(this,getString(R.string.classic_enjoy),10f,0xFFA69370.toInt()).apply{gravity=Gravity.CENTER_VERTICAL},FrameLayout.LayoutParams(-2,dp(22),Gravity.RIGHT or Gravity.BOTTOM))
        ui.addView(footer,LinearLayout.LayoutParams(-1,dp(26)))}
        playerView?.apply{useController=false;keepScreenOn=false;isFocusable=false;descendantFocusability=android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS}
        val needsRepository=dataFactoryForTests==null&&!app.filmmerkezi.tv.BuildConfig.MIGRATION&&Sites.all.isEmpty()&&state.screen in setOf(TvScreen.HOME,TvScreen.MOVIES,TvScreen.SERIES,TvScreen.DISCOVER,TvScreen.SEARCH,TvScreen.ANIMATION,TvScreen.DRAMA_SHORT)
        if(needsRepository){
            statusPanel.visibility=View.GONE
            body.addView(label(R.string.updates_no_sites,18f));body.addView(label(R.string.updates_no_sites_help,12f))
            val hasRepository=app.filmmerkezi.tv.updates.DistributionManager.get(this).store.repositoryCount>0
            body.addView(button(getString(if(hasRepository)R.string.hub_catalog else R.string.updates_add_repository)){openUpdate(app.filmmerkezi.tv.updates.UpdateRoute(app.filmmerkezi.tv.updates.UpdatePage.CATALOG))}.also{firstContent=it;it.tag="catalog:add-repository";ClassicDirections.standalone(it)},LinearLayout.LayoutParams(dp(260),dp(38)))
        }else when(state.screen){
            TvScreen.HOME->home()
            TvScreen.MOVIES,TvScreen.SERIES,TvScreen.DISCOVER,TvScreen.ANIMATION,TvScreen.DRAMA_SHORT->catalog()
            TvScreen.FOLLOWING->showFollowing()
            TvScreen.LIVE_TV->{
                statusPanel.visibility=View.GONE
                val live = LiveTv(this, host, { full -> ui.visibility = if (full) View.INVISIBLE else View.VISIBLE },
                    {showSettings("iptv")})
                liveTv = live
                body.addView(live,LinearLayout.LayoutParams(-1,0,1f))
                firstContent = live.firstEntry
            }
            TvScreen.SEARCH->search()
            TvScreen.LIBRARY,TvScreen.HISTORY->library()
            TvScreen.DETAIL->detail()
            TvScreen.ABOUT->about()
        }
        if(state.screen==TvScreen.SEARCH)queryView?.requestFocus()
        else if(state.screen==TvScreen.DETAIL)firstContent?.requestFocus()
        else navigation[state.screen]?.requestFocus()
    }

    internal fun rowsContainer(compact:Boolean=false):TvRowsFragment {
        body.addView(FrameLayout(this).apply{id=R.id.tv_content},LinearLayout.LayoutParams(-1,0,1f))
        return TvRowsFragment().also{f->
            if(!compact){preparePosterPools();f.reuse=posterShelfPool}
            f.arguments=Bundle().apply{putBoolean("compact",compact)}
            rows=f;f.click=::tileClick
            f.selection={row,tile->focuses[current.screen]=row to tile.key
                if(current.screen==TvScreen.HOME){val visibility=if(f.selectedPosition>0)View.GONE else View.VISIBLE
                    homeHero?.visibility=visibility;homeStatus?.visibility=visibility}
            }
            supportFragmentManager.beginTransaction().replace(R.id.tv_content,f).commitNow()
        }
    }
    internal fun gridContainer(collection:Boolean=false):TvGridFragment {
        body.addView(FrameLayout(this).apply{id=R.id.tv_content},LinearLayout.LayoutParams(-1,0,1f))
        return TvGridFragment().also{f->
            if(!collection){
                preparePosterPools()
                f.reuse=posterViewPool
            }
            f.arguments=Bundle().apply{putBoolean("collection",collection)}
            grid=f;f.click=::tileClick;f.selection={focuses[current.screen]=0L to it.key}
            supportFragmentManager.beginTransaction().replace(R.id.tv_content,f).commitNow()
        }
    }
    private var posterPoolStyle=""
    private var posterViewPool=CatalogViewPool()
    private var posterShelfPool=CatalogShelfPool()
    private fun preparePosterPools(){
        val style="${resources.displayMetrics.widthPixels}:${settings.value.largeText}"
        if(posterPoolStyle!=style){posterViewPool=CatalogViewPool();posterShelfPool=CatalogShelfPool();posterPoolStyle=style}
    }
    internal fun statusTile(message:Int,action:String="retry")=TvTile("status:$action",getString(message),action=action)
    internal fun shown(items:List<UnifiedItem>)=CatalogPresentation.project(items,settings.value.catalog())
    internal fun tiles(items:List<UnifiedItem>)=items.map{TvTile(it.displayKey.ifBlank{it.identity},ContentIdentity.displayTitle(it.card)+(if(it.displayKey.isNotBlank())"  ·  "+catalogPluginCode(it.card.ref.siteId) else ""),it)}
    internal fun libraryTile(record:LibraryRecord)=TvPolicy.tile(record.card,record.positionMs,record.durationMs).copy(key=record.identity)
    private fun catalog() {
        val collections=current.screen==TvScreen.DISCOVER
        classicHeading(getString(if(collections)R.string.fm_collections else if(current.screen==TvScreen.SERIES)R.string.tv_series else if(current.screen==TvScreen.ANIMATION)R.string.catalog_animation else if(current.screen==TvScreen.DRAMA_SHORT)R.string.catalog_drama_short else R.string.tv_movies),!collections&&current.screen.section==null)
        gridContainer()
        if(collections){showCollections();return}
        addFeedAction()
        val screen=current.screen
        (liveFeeds[screen]?:feeds[screen])?.let(::showFeed)?:run{status.text=responseSummary(catalogResponses(screen))}
        if(feeds[screen]==null||firstPages.expired(feedKey(screen,catalogPreferences.siteId,screenQuery(screen))))loadFeed(false)
    }
    private fun home()=homeScreen.home()
    internal fun scheduleHomeDraw()=homeScreen.scheduleHomeDraw()
    private fun homeFeatured()=homeScreen.homeFeatured()
    internal fun showHomeRows()=homeScreen.showHomeRows()
    internal fun showFeed(page:UnifiedPage)=homeScreen.showFeed(page)
    internal fun addFeedAction(){
        feedAction=button(""){}.apply{tag="feed:action";visibility=View.GONE}
        body.addView(feedAction,LinearLayout.LayoutParams(dp(184),dp(31)).apply{gravity=Gravity.CENTER_HORIZONTAL;topMargin=dp(3)})
    }
    private fun catalogQuery(kind:ContentKind=ContentKind.MOVIE)=catalogQueries.catalogQuery(kind)
    internal fun screenQuery(screen:TvScreen)=catalogQueries.screenQuery(screen)
    private fun browseKey(site:String,query:CatalogQuery)=catalogQueries.browseKey(site,query)
    internal fun feedKey(screen:TvScreen,site:String,query:CatalogQuery)=catalogQueries.feedKey(screen,site,query)
    private fun homeKeys()=catalogQueries.homeKeys()
    internal fun visibleCatalogKeys()=catalogQueries.visibleCatalogKeys()
    internal fun feedLimit()=catalogQueries.feedLimit()
    internal fun selectedFeed(page:UnifiedPage)=catalogQueries.selectedFeed(page)
    internal fun loadFeed(more:Boolean)=homeScreen.loadFeed(more)
    internal fun setFeedAction(label:Int,action:()->Unit){
        val control=feedAction?:return
        if(label==0&&control.hasFocus()){
            if(grid?.focusContent()==true)Unit else (navigation[current.screen]?:navigation[TvScreen.HOME])?.requestFocus()
        }
        if(label!=feedActionLabel&&label!=0)control.setText(label)
        feedActionLabel=label;control.visibility=if(label==0)View.GONE else View.VISIBLE
        control.setOnClickListener{action()}
    }
    internal fun addQuickFilterBar()=catalogControls.addQuickFilterBar()
    internal fun classicHeading(title:String,filters:Boolean=true)=catalogControls.classicHeading(title,filters)
    internal fun updateSearchTabs(items:List<UnifiedItem>)=catalogControls.updateSearchTabs(items)
    internal fun refreshCatalogScreen()=catalogControls.refreshCatalogScreen()
    private fun showRecommendations(){
        val form=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(12),dp(20),dp(12))}
        form.addView(ClassicUi.text(this,getString(R.string.fm_recommend_scope),12f))
        val genres=mutableListOf(getString(R.string.classic_any));if(classicFilter.genre.isNotBlank())genres.add(classicFilter.genre)
        val genre=ClassicChoice(this).apply{contentDescription=getString(R.string.fm_genre);setOptions(genres);form.addView(this,LinearLayout.LayoutParams(-1,dp(34)))}
        val ratings=listOf(0.0,6.0,7.0,8.0)
        val rating=ClassicChoice(this).apply{contentDescription=getString(R.string.classic_filter_rating,"");setOptions(ratings.map{if(it==0.0)getString(R.string.classic_any)else "IMDb $it+"});setSelection(ratings.indexOf(classicFilter.minimumRating).coerceAtLeast(0));form.addView(this,LinearLayout.LayoutParams(-1,dp(34)))}
        scope.launch{val options=data.filterOptions(catalogPreferences.siteId);val more=options.values["genre"].orEmpty().map{it.label};genres.addAll(more.filter{g->genres.none{GenreKey.key(it)==GenreKey.key(g)}});if(genre.isAttachedToWindow)genre.setOptions(genres)}
        dialog=ClassicDialog.Builder(this).setTitle(R.string.classic_recommend).setView(form).setPositiveButton(R.string.classic_recommend){_,_->
            val query=CatalogQuery(genre=genres.getOrNull(genre.selectedItemPosition)?.takeUnless{genre.selectedItemPosition==0}.orEmpty(),minRating=ratings[rating.selectedItemPosition],origin=classicFilter.origin.takeIf{genres.getOrNull(genre.selectedItemPosition)?.takeUnless{genre.selectedItemPosition==0}.isNullOrEmpty()})
            launchScreen{token->
                val progress=ClassicUi.text(this@TvActivity,getString(R.string.tv_loading),13f).apply{setPadding(dp(20),dp(15),dp(20),dp(15))}
                dialog=ClassicDialog.Builder(this@TvActivity).setTitle(R.string.classic_recommend).setView(progress).setNegativeButton(R.string.tv_cancel){_,_->cancelWork()}.create().also{it.setOnCancelListener{cancelWork()};it.show()}
                data.recommendations(query,catalogPreferences.siteId).collect{result->if(active(token)){
                    progress.text=getString(R.string.fm_recommend_progress,result.completedSites,result.totalSites,result.checked)
                    if(result.finished){
                        dialog?.dismiss()
                        val builder=ClassicDialog.Builder(this@TvActivity).setTitle(R.string.classic_recommend)
                        if(result.items.isEmpty())builder.setMessage(getString(R.string.fm_recommend_count,0))
                        else builder.setItems(result.items.map{it.card.title+" · "+(it.card.year?:"")+" · IMDb "+(it.card.imdb?:"-")}.toTypedArray()){_,i->open(result.items[i])}
                        dialog=builder.setNeutralButton(R.string.pool_retry){_,_->showRecommendations()}.setNegativeButton(R.string.tv_cancel,null).create().also{it.show()}
                    }
                }}
            }
        }.setNegativeButton(R.string.tv_cancel,null).create().also{it.show()}
    }
    private fun showCollections()=collectionScreen.showCollections()
    private fun showCollectionDetail(detail:Detail)=collectionScreen.showCollectionDetail(detail)
    private fun openCollectionMember(collection:Detail,index:Int)=collectionScreen.openCollectionMember(collection,index)
    private fun recentSearches()=miscUi.recentSearches()
    private fun updateOptionsBadge(available:Boolean,root:View=window.decorView)=miscUi.updateOptionsBadge(available,root)
    private fun showInterfaceSetup(){exitScreen.showInterfaceSetup()}

    internal fun reopenSetup(){exitScreen.reopenSetup()}

    internal fun confirmFullReset(){exitScreen.confirmFullReset()}
    internal fun showSettings(category:String="general")=settingsLink.showSettings(category)
    private fun chooseSite()=settingsLink.chooseSite()
    internal fun selectSite(id:String)=settingsLink.selectSite(id)
    internal fun eligibleSites(screen:TvScreen)=settingsLink.eligibleSites(screen)
    internal fun catalogResponses(screen:TvScreen)=settingsLink.catalogResponses(screen)
    private fun openUpdate(route: app.filmmerkezi.tv.updates.UpdateRoute) { if (!foreground || isFinishing) return; showSettings("updates"); settingsScreen?.openUpdate(route) }
    private fun startUpdateNotices() {
        updateNotices?.close(); updateNotices = UpdateNoticeController(this, scope, app.filmmerkezi.tv.updates.DistributionManager.get(this),
            { foreground && hasWindowFocus() && !setupShowing && !playback.active && !entryBusy && pendingCheckpoint == null && !finishBusy && settingsScreen == null && classicOverlay?.showing != true && dialog?.isShowing != true }, ::openUpdate, { updateOptionsBadge(it) })
    }
    internal fun localPlaybackLog(): String {
        if (!settings.value.diagnostics) return getString(R.string.settings_log_disabled)
        val s = playback.snapshot(); val events = s.optJSONArray("events") ?: org.json.JSONArray()
        return getString(R.string.settings_log_summary, s.optInt("rebufferCount"), s.optLong("rebufferMs"), s.optLong("averageDownloadBps") / 1000) + "\n\n" +
            (0 until events.length()).map { events.getJSONObject(it) }.joinToString("\n") { "${it.optLong("atMs")} ms  ·  ${it.optString("kind")}" }
    }
    private fun scopeName() = catalogPreferences.siteId.takeIf(Sites::isInstalled)?.let(::catalogPluginCode) ?: getString(R.string.tv_all_sites)
    internal fun supports(kind: ContentKind): Boolean {
        val site = Sites.all.firstOrNull { it.id == catalogPreferences.siteId } ?: return true
        return site.supports(kind)
    }
    internal fun pageStatus(page: UnifiedPage, count: Int) = when {
        page.cached -> getString(if (page.completedSites < page.requestedSites) R.string.catalog_cached_loading else R.string.catalog_cached_stale)
        page.requestedSites > 0 && page.completedSites < page.requestedSites -> ""
        page.failures.isEmpty() -> getString(R.string.tv_result_count, count)
        else -> getString(R.string.tv_partial, count)
    }
    internal fun responseSummary(responses:CatalogResponses)=
        if(feedBusy)getString(R.string.catalog_response_loading,responses.installed.size,responses.eligible.size,responses.completed)
        else getString(R.string.catalog_response_summary,responses.installed.size,responses.eligible.size)

    private fun showSiteStatus()=siteStatus.show()
    private fun search()=browseScreen.search()
    internal fun catalogFlow(state:TvNav,site:String,cursors:Map<String,PageCursor> = emptyMap(),query:CatalogQuery=screenQuery(state.screen))=browseScreen.catalogFlow(state,site,cursors,query)
    internal fun retryCatalogSite(id:String)=browseScreen.retryCatalogSite(id)
    private fun showSuggestions()=browseScreen.showSuggestions()
    internal fun submitSearch(query:String)=browseScreen.submitSearch(query)
    internal fun openFollowing()=browseScreen.openFollowing()
    private fun showFollowing()=browseScreen.showFollowing()
    internal fun showFollowedCards(values:List<SeriesTracking>)=browseScreen.showFollowedCards(values)
    private fun library()=browseScreen.library()
    internal fun showLibrary()=browseScreen.showLibrary()
    internal fun open(item:UnifiedItem){
        if(settings.value.hideAdult&&AdultContent.blocked(item)){Toast.makeText(this,R.string.settings_filtered,Toast.LENGTH_LONG).show();return}
        if(item.card.ref.kind==ContentKind.EPISODE){requestEpisode(item);return}
        if(item.card.ref.kind==ContentKind.COLLECTION)collectionPage=0
        if(current.item?.card?.ref?.kind!=ContentKind.COLLECTION)collectionContext=null
        navigate(TvNav(TvScreen.DETAIL,item),true)
    }
    private fun detail()=detailScreen.detail()
    internal fun showDetailStatus(error:Throwable?=null)=detailScreen.showDetailStatus(error)
    private fun showDetail(detail:Detail)=detailScreen.showDetail(detail)
    private fun showFullText(title:String,value:String)=detailScreen.showFullText(title,value)
    private fun seriesOperations(detail:Detail)=detailScreen.seriesOperations(detail)
    internal fun episodeOptions(tile:TvTile)=detailScreen.episodeOptions(tile)
    internal fun episodeLabel(number:EpisodeNumber,continuous:Boolean=false)=detailScreen.episodeLabel(number,continuous)
    private fun showEpisodes()=detailScreen.showEpisodes()
    internal fun chooseProvider(item:UnifiedItem)=detailScreen.chooseProvider(item)
    internal fun updateProviders()=detailScreen.updateProviders()
    internal fun findOtherSites()=detailScreen.findOtherSites()
    internal fun episodeItem(card:Card):UnifiedItem {
        val row=episodeValues.firstOrNull{it.card.ref.id==card.ref.id||it.number==card.episodeNumber}
        return UnifiedItem(ContentIdentity.key(card),card,(listOf(card)+row?.alternatives.orEmpty()).distinctBy(SeriesIdentity::sourceKey))
    }
    internal fun requestEpisode(item:UnifiedItem,restart:Boolean=false){
        val parent=detailValue?.card?.takeIf{it.ref.kind==ContentKind.SERIES&&current.screen==TvScreen.DETAIL&&current.item?.card?.ref?.id==it.ref.id&&
            (episodeValues.any{e->SeriesIdentity.sourceKey(e.card)==SeriesIdentity.sourceKey(item.card)}||unnumberedValues.any{it.ref.id==item.card.ref.id})}
        val card=item.card.copy(seriesRef=item.card.seriesRef?:parent?.ref,
            seriesIdentity=item.card.seriesIdentity.ifBlank{parent?.let{current.item?.identity?:ContentIdentity.key(it)}.orEmpty()})
        val episode=item.copy(card=card,alternatives=item.alternatives.map{if(SeriesIdentity.sourceKey(it)==SeriesIdentity.sourceKey(card))card else it})
        if(current.screen==TvScreen.DETAIL&&parent!=null)returnEpisodeKey=card.ref.id
        requestStart(Detail(card),episode,restart)
    }
    internal fun requestStart(detail:Detail,episode:UnifiedItem?=null,restart:Boolean=false)=entryController.requestStart(detail,episode,restart)
    internal fun cancelEntry()=exitScreen.cancelEntry()
    internal fun cancelEntry(restore:Boolean)=exitScreen.cancelEntry(restore)
    internal fun requestExit()=exitScreen.requestExit()
    internal fun stopFromMediaButton()=exitScreen.stopFromMediaButton()
    private fun drawExit(message:String=""){exitScreen.drawExit(message)}
    internal fun resumeExit(play:Boolean,restart:Boolean=false){exitScreen.resumeExit(play,restart)}
    internal fun finishPlayback(mode:PlaybackFinish){exitScreen.finishPlayback(mode)}
    internal fun blockAdultPlayback(){exitScreen.blockAdultPlayback()}
internal fun applyPlayerSettings()=playbackSettings.applyPlayerSettings()
    internal fun resetContentPreferences()=playbackSettings.resetContentPreferences()
    internal fun rememberTrack(type:Int,choice:PlaybackSession.TrackChoice?)=playbackSettings.rememberTrack(type,choice)
    internal fun setSleep(minutes:Int)=playbackSettings.setSleep(minutes)
    internal fun sleepExpired()=playbackSettings.sleepExpired()
    internal fun finishForSleep()=playbackSettings.finishForSleep()
    internal fun sleepForTest(milliseconds:Long)=playbackSettings.sleepForTest(milliseconds)
    internal fun endForTest()=playbackSettings.endForTest()
    internal fun sourceSettingsChanged(){
        applyPlayerSettings()
        if(pendingCheckpoint!=null&&sourceEpisode!=null){sourceLink.chooseSource(Detail(checkNotNull(sourceEpisode).card),initialSourceResume);return}
        if(!playerPreferences.crossSiteSources){sourcePoolJob?.cancel();if(playback.active)playback.appendCandidates(emptyList(),false)}
        else if(playback.active)playingCard?.let{sourceLink.startSourceUpdates(it,sourceOptions.values.toList(),sourceRevision)}
    }
    private fun about()=aboutScreen.show()
    internal fun tileClick(tile:TvTile){
        if(tile.action.startsWith("library:edit:")){libraryEditor.open(tile.action.substringAfterLast(':'));return}
        tile.item?.let{focuses[current.screen]=(focuses[current.screen]?.first?:0L) to tile.key;open(it);return}
        when{
            tile.action=="settings"->showSettings()
            tile.action=="updates"->showSettings("updates")
            tile.action=="movies"->navigate(TvNav(TvScreen.MOVIES))
            tile.action=="series"->navigate(TvNav(TvScreen.SERIES))
            tile.action=="animation"->navigate(TvNav(TvScreen.ANIMATION))
            tile.action=="collections"->navigate(TvNav(TvScreen.DISCOVER))
            tile.action=="drama-short"->navigate(TvNav(TvScreen.DRAMA_SHORT))
            tile.action=="library"->navigate(TvNav(TvScreen.LIBRARY))
            tile.action=="feed:more"->loadFeed(true)
            tile.action=="feed:wait"->Unit
            tile.action=="retry"&&(current.screen==TvScreen.HOME||current.screen==TvScreen.SEARCH&&current.query.isNotBlank()||
                current.screen in setOf(TvScreen.MOVIES,TvScreen.SERIES,TvScreen.ANIMATION,TvScreen.DRAMA_SHORT))->refreshCatalogScreen()
            tile.action=="library:next"->{current=current.copy(libraryPage=current.libraryPage+1);showLibrary()}
            tile.action=="library:previous"->{current=current.copy(libraryPage=(current.libraryPage-1).coerceAtLeast(0));showLibrary()}
            tile.action=="search:focus"->queryView?.requestFocus()
            tile.action.startsWith("query:")->{val q=tile.action.removePrefix("query:");queryView?.setText(q);submitSearch(q)}
            tile.action=="episodes:next"->{
                val next=unnumberedNext;val parent=detailValue?.card
                if(unnumberedMode&&next!=null&&parent!=null&&(current.episodePage+2)*TvPolicy.EPISODE_PAGE>unnumberedValues.size){
                    launchScreen{t->try{val page=data.unnumberedEpisodes(parent,next);if(active(t)){unnumberedValues=(unnumberedValues+page.cards).distinctBy{it.ref.id};unnumberedNext=page.next;current=current.copy(episodePage=current.episodePage+1);showEpisodes();episodeGrid?.focusContent()}}
                        catch(e:CancellationException){throw e}catch(e:Exception){if(active(t))status.setText(R.string.tv_episodes_failed)}}
                }else{current=current.copy(episodePage=current.episodePage+1);showEpisodes();episodeGrid?.focusContent()}
            }
            tile.action=="episodes:previous"->{current=current.copy(episodePage=(current.episodePage-1).coerceAtLeast(0));showEpisodes();episodeGrid?.focusContent()}
            tile.action=="episodes:retry"->{detailValue=null;render(current)}
            else->if(current.screen==TvScreen.SEARCH&&current.query.isBlank())queryView?.requestFocus()else render(current)
        }
    }
    private fun showError()=miscUi.showError()
    internal fun focusAboveContent(fromGrid:Boolean=false){
        if(fromGrid&&cardEntry?.takeIf{it.isShown&&it.isEnabled}?.requestFocus()==true)return
        if(current.screen==TvScreen.SEARCH){
            val target=searchTabs[current.searchType]
            if(target?.isShown==true&&target.requestFocus())return
        }
        if(firstContent?.isShown==true){firstContent?.requestFocus();return}
        if(fromGrid)(navigation[current.screen]?:navigation[TvScreen.HOME])?.requestFocus()else focusContent()
    }
    /** Explicit TV focus zones; asynchronous catalog replies never choose the zone. */
    private fun catalogDirection(key:Int):Boolean=focusNavigator.direction(key)
    internal fun focusContent(){
        if(firstContent?.isShown==true){firstContent?.requestFocus();return}
        if(episodeGrid!=null)episodeGrid?.focusContent()else if(rows!=null)rows?.focusContent()
        else if(grid?.focusContent()!=true){if(feedAction?.isShown==true)feedAction?.requestFocus()else navigation[current.screen]?.requestFocus()}
    }
    // Framework Activity override: route TV keys before child views consume them.
    // Core's legacy ComponentActivity marks its implementation library-restricted.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event:KeyEvent):Boolean {
        // The full-screen settings view owns navigation, even while a paused player exists below it.
        if(settingsScreen!=null){
            if(event.keyCode in listOf(KeyEvent.KEYCODE_MEDIA_PLAY,KeyEvent.KEYCODE_MEDIA_PAUSE,KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_STOP,KeyEvent.KEYCODE_MEDIA_REWIND,KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,KeyEvent.KEYCODE_MEDIA_NEXT,KeyEvent.KEYCODE_MEDIA_PREVIOUS))return true
            return super.dispatchKeyEvent(event)
        }
        liveTv?.let { live ->
            if(event.keyCode==KeyEvent.KEYCODE_MEDIA_STOP && event.action==KeyEvent.ACTION_DOWN && live.handleBack()) return true
            if(live.handleRemoteKey(event)) return true
            if(live.revealControls(event)) return true
            if(live.containsFocus()) return super.dispatchKeyEvent(event)
        }
        // Open on release: the same Back key's UP must not immediately dismiss the new dialog.
        if(playback.active&&event.keyCode==KeyEvent.KEYCODE_BACK){if(event.action==KeyEvent.ACTION_UP)onBackPressed();return true}
        if(playback.active&&event.keyCode==KeyEvent.KEYCODE_MEDIA_STOP){
            if(event.action==KeyEvent.ACTION_UP&&!event.isCanceled)stopFromMediaButton()
            return true
        }
        if(playback.active&&(event.keyCode==KeyEvent.KEYCODE_MEDIA_REWIND||event.keyCode==KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)){
            if(event.action==KeyEvent.ACTION_DOWN&&!exitOpen&&!finishBusy)seekFromMediaButton(event.keyCode==KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            return true
        }
        if(exitOpen&&classicOverlay?.handleDirectional(event)==true)return true
        if(playback.active&&!exitOpen&&!finishBusy&&classicOverlay?.showing!=true&&dialog?.isShowing!=true&&playerControls?.handleDirectional(event)==true)return true
        if(playback.active&&event.action==KeyEvent.ACTION_DOWN){
            if(exitOpen||finishBusy)return true
            when(event.keyCode){KeyEvent.KEYCODE_MEDIA_NEXT->{changeEpisode(1);return true};KeyEvent.KEYCODE_MEDIA_PREVIOUS->{changeEpisode(-1);return true}}
            when(event.keyCode){
                KeyEvent.KEYCODE_MEDIA_PAUSE->{playback.setPlaying(false);return true}
                KeyEvent.KEYCODE_MEDIA_PLAY->{playback.setPlaying(true);return true}
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE->{playback.setPlaying(playback.player?.playWhenReady!=true);return true}
            }
        }
        if(!playback.active&&pendingCheckpoint==null&&!entryBusy&&classicOverlay?.showing!=true&&dialog?.isShowing!=true&&event.action==KeyEvent.ACTION_DOWN&&catalogDirection(event.keyCode))return true
        if(playback.active&&playerView?.dispatchKeyEvent(event)==true)return true
        return super.dispatchKeyEvent(event)
    }
    internal suspend fun play(card:Card,options:List<SourceOption>,position:Long)=playbackNav.play(card,options,position)
    private fun loadNeighbours(card:Card)=playbackNav.loadNeighbours(card)
    private fun episodeIndex(card:Card)=playbackNav.episodeIndex(card)
    private fun nextEpisode()=playbackNav.nextEpisode()
    internal fun openPlayerEpisodes()=playbackNav.openPlayerEpisodes()
    internal fun changeEpisode(direction:Int)=playbackNav.changeEpisode(direction)
    private fun changeToEpisode(target:Episode)=playbackNav.changeToEpisode(target)
    private fun saveProgress()=playbackNav.saveProgress()
@Deprecated("TV remote Back")
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed(){
        backNavigation.onBack()
    }
    override fun onKeyDown(key:Int,event:KeyEvent):Boolean {
        if(settingsScreen!=null)return super.onKeyDown(key,event)
        if(!playback.active&&(pendingCheckpoint!=null||entryBusy)&&key==KeyEvent.KEYCODE_MEDIA_STOP){cancelEntry();return true}
        val p=playback.player
        if(adultBlocked&&playback.active&&key in listOf(KeyEvent.KEYCODE_MEDIA_PLAY,KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))return true
        if(playback.active&&p!=null)when(key){
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE->{if(p.playWhenReady)p.pause()else p.play();return true}
            KeyEvent.KEYCODE_MEDIA_PLAY->{p.play();return true}
            KeyEvent.KEYCODE_MEDIA_PAUSE->{p.pause();return true}
        }
        return super.onKeyDown(key,event)
    }
    private fun seekFromMediaButton(forward:Boolean){
        val p=playback.player?:return
        if(!p.isCurrentMediaItemSeekable)return
        val step=settings.value.player.seekSeconds*1000L
        p.seekTo((p.currentPosition+if(forward)step else -step).coerceIn(0,if(p.duration>0)p.duration else Long.MAX_VALUE))
    }
    override fun onStart(){super.onStart();foreground=true;if(settingsScreen!=null)return;if(started&&!playback.active){if(!setupShowing)render(current)}else if(started&&playback.active){playingCard?.let{sourceLink.startSourceUpdates(it,sourceOptions.values.toList(),sourceRevision)}};started=true;if(android.os.Build.VERSION.SDK_INT>=24)playback.resumePlayback()}
    @Suppress("DEPRECATION")
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus&&!exitOpen&&settingsScreen==null)playerControls?.restorePanelFocus()
        if(hasFocus)window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }
    override fun onResume(){super.onResume();foreground=true;if(android.os.Build.VERSION.SDK_INT<=23)playback.resumePlayback()
        if(dataFactoryForTests==null&&distributionStartupReady)app.filmmerkezi.tv.updates.DistributionManager.get(this).foreground(playback.active||entryBusy||pendingCheckpoint!=null)
    }
    override fun onPause(){if(android.os.Build.VERSION.SDK_INT<=23){foreground=false;saveProgress();playback.suspendPlayback()};super.onPause()}
    override fun onStop(){liveTv?.suspendScreen();foreground=false;updateNotices?.hide();if(!finishBusy&&(pendingCheckpoint!=null||entryBusy))cancelEntry(false);cancelSources();nextCountdown?.cancel();nextEpisodeJob?.cancel();playerControls?.close();cancelWork();cancelCatalogLoads();firstPages.cancelActive();saveProgress();if(android.os.Build.VERSION.SDK_INT>=24)playback.suspendPlayback();super.onStop()}
    override fun onTrimMemory(level:Int){
        super.onTrimMemory(level)
        if(::services.isInitialized)Posters.trim(this,level)
        if(::playback.isInitialized)playback.trimIdle()
        // Preserve the current screen's active pagination state; evict other screens.
        if(level==TRIM_MEMORY_UI_HIDDEN||level<TRIM_MEMORY_RUNNING_LOW)return
        posterViewPool.pool.clear()
        posterShelfPool.pool.clear()
        if(::services.isInitialized)services.trim()
        firstPages.trimTo(2)
        (catalogJobs.keys+feeds.keys+TvScreen.HOME).distinct().filter{it!=current.screen}.forEach(::clearCatalogScreen)
        if(current.screen!=TvScreen.DETAIL){detailValue=null;episodeValues=emptyList()}
        if(current.screen!=TvScreen.HOME&&current.screen!=TvScreen.DETAIL)library=emptyList()
    }
    override fun onLowMemory(){super.onLowMemory();onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)}
    override fun onDestroy(){inputController.close();liveTv?.dispose();setupView?.dispose();subtitleAppearance?.close();settingsScreen?.dispose();classicOverlay?.close();neighbourJob?.cancel();cancelSources();cancelWork();nextEpisodeJob?.cancel();playerControls?.close();mediaButtons.close();dialog?.dismiss();saveProgress();playback.close();prioritizePlayback(false);heroImage?.let{Posters.clear(it)};scope.cancel();super.onDestroy()}
    override fun onSaveInstanceState(out:Bundle){
        out.putString("searchType",current.searchType.name);out.putInt("searchPage",current.searchPage)
        out.putBoolean("interfaceSetup",setupShowing)
        out.putString("screen",current.screen.name);out.putString("query",current.query);out.putInt("season",current.season);out.putInt("episodePage",current.episodePage);out.putBoolean("history",current.history);out.putInt("libraryPage",current.libraryPage)
        current.item?.card?.let{c->out.putBundle("card",Bundle().apply{
            putString("site",c.ref.siteId);putString("url",c.ref.pageUrl);putString("kind",c.ref.kind.name)
            putString("title",c.title);putString("poster",c.poster);c.year?.let{putInt("year",it)}
            putString("seriesIdentity",c.seriesIdentity)
            c.episodeNumber?.let{putInt("episodeSeason",it.season);putInt("episodeNumber",it.number)}
            c.seriesRef?.let{parent->putBundle("seriesRef",Bundle().apply{putString("site",parent.siteId);putString("url",parent.pageUrl)})}
        })}
        super.onSaveInstanceState(out)
    }
    private fun readCard(b:Bundle):Card?=runCatching{
        Card(ContentRef(b.getString("site")!!,b.getString("url")!!,ContentKind.valueOf(b.getString("kind")!!)),
            b.getString("title")!!,b.getString("poster").orEmpty(),if(b.containsKey("year"))b.getInt("year")else null,
            seriesIdentity=b.getString("seriesIdentity").orEmpty(),
            episodeNumber=if(b.containsKey("episodeSeason"))EpisodeNumber(b.getInt("episodeSeason"),b.getInt("episodeNumber"))else null,
            seriesRef=b.getBundle("seriesRef")?.let{ContentRef(it.getString("site")!!,it.getString("url")!!,ContentKind.SERIES)})
    }.getOrNull()
    internal fun time(ms:Long)=String.format(java.util.Locale.ROOT,"%d:%02d",ms/60000,ms/1000%60)
    internal fun snapshotForUiTest()=playback.snapshot().put("controllerVisible",playerView?.isControllerFullyVisible==true).put("uiDialog",dialog?.isShowing==true).put("playingTitle",playingCard?.title).put("entry",pendingCheckpoint!=null).put("exit",exitOpen).put("classicWindow",classicOverlay?.showing==true)
        .put("screen",current.screen.name).put("detailKind",detailValue?.card?.ref?.kind?.name).put("preparing",entryBusy||pendingCheckpoint!=null)
        .put("poolPending",sourceState.value.pending).put("poolErrorCount",sourceState.value.errors.size)
        .put("poolErrors",org.json.JSONArray(sourceState.value.errors.map{it.message}))
        .put("subtitleText",playback.player?.currentCues?.cues.orEmpty().mapNotNull{it.text?.toString()}.joinToString("|"))
    internal fun settingsForTest(){showSettings()}
    internal fun playerPanelForTest()=playerControls?.overlayForTest()
    internal fun subtitleOffsetForTest()=subtitleAppearance?.offsetMs?:0
    internal fun speedForTest()=playback.player?.playbackParameters?.speed
    internal fun sleepAtEndForTest()=setSleep(-1)
    internal fun noticesForTest(enable:Boolean=true){
        if(enable)startUpdateNotices()
        else{updateNotices?.close();updateNotices=null}
    }
    internal fun noticePopupForTest()=updateNotices?.popupForTest()
    internal fun withdrawalPopupForTest()=updateNotices?.withdrawalForTest()
    internal fun settingsDialogForTest()=settingsScreen?.dialogForTest()
    internal fun updateCenterForTest()=settingsScreen?.updateCenterForTest()
    internal fun playerNoticeForTest()=playerNotice?.text?.toString().orEmpty()
    internal fun playbackSessionForTest()=playback
    internal fun siteDialogForTest()=dialog
    internal fun classicOverlayForTest()=classicOverlay
    internal fun playerOverlayForTest()=playerControls?.overlayForTest()
    internal fun transferOverlayForTest()=transferPanel?.overlayForTest()
    internal fun saveForTest()=saveProgress()
    internal fun homeCatalogForTest()=homePages.toMap() to homeLoaded.toSet()
}

