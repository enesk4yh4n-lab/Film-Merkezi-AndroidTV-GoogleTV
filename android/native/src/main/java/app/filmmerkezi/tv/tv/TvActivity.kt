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
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val work=mutableListOf<Job>()
    private lateinit var services:TvServices
    private lateinit var data:TvData
    private lateinit var settings:app.filmmerkezi.tv.settings.SettingsRepository
    private var settingsScreen:SettingsScreen?=null
    private var liveTv: LiveTv? = null
    private var updateNotices:UpdateNoticeController?=null
    private var transferPanel:DataTransferPanel?=null
    internal fun openDataTransfer(){transferPanel=DataTransferPanel(this,scope,{::playback.isInitialized&&playback.active}).also{it.open()}}
    @Deprecated("Framework file picker bridge")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?){if(settingsScreen?.iptvResult(requestCode,resultCode,data)==true||transferPanel?.result(requestCode,resultCode,data)==true)return;super.onActivityResult(requestCode,resultCode,data)}
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        settingsScreen?.iptvPermissionResult(requestCode, grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }
    private var playbackOverrides=app.filmmerkezi.tv.settings.PlaybackOverrides()
    private var preferenceRevision=0
    private var adultBlocked=false
    private var sleepMinutes=0
    private var sleepDeadline=0L
    private lateinit var host:FrameLayout
    private lateinit var ui:LinearLayout
    private var episodeGrid:ClassicEpisodeGridFragment?=null
    private var classicSort=ClassicSort.DEFAULT
    private var classicFilter=ClassicFilter()
    private var setupShowing=false
    private var setupView:ClassicSetup?=null
    private var suggestionJob:Job?=null
    private var keyboardVisible=false
    private lateinit var body:LinearLayout
    private lateinit var status:TextView
    private val navigation=linkedMapOf<TvScreen,Button>()
    private var rows:TvRowsFragment?=null
    private var grid:TvGridFragment?=null
    private var current=TvNav()
    private val stack=ArrayDeque<TvNav>()
    private val focuses=mutableMapOf<TvScreen,Pair<Long,String>>()
    private var generation=0
    private var foreground=false
    private var started=false
    private val homePages=mutableMapOf<TvScreen,UnifiedPage>()
    private val homeScreens=listOf(TvScreen.MOVIES,TvScreen.SERIES,TvScreen.ANIMATION,TvScreen.DRAMA_SHORT)
    private var library=emptyList<LibraryRecord>()
    private val feeds=mutableMapOf<TvScreen,UnifiedPage>()
    private val feedLimits=mutableMapOf<Pair<TvScreen,SearchType>,Int>()
    private val firstPages by lazy { CatalogReads(scope) }
    private val qaCatalogFrame=QaCatalogFrame()
    private var distributionStartupReady=false
    private val catalogJobs=linkedMapOf<TvScreen,Job>()
    private val catalogVisits=mutableMapOf<TvScreen,CatalogVisit>()
    private val liveFeeds=mutableMapOf<TvScreen,UnifiedPage>()
    private val homeLoaded=mutableSetOf<TvScreen>()
    private var refreshHomeView:(()->Unit)?=null
    private var homeDraw:Job?=null
    private var catalogShell:ClassicUi.Shell?=null
    private var shellStyle:Triple<String,Boolean,Boolean>?=null
    private var shellScope=""
    private var refreshSiteStatus:(()->Unit)?=null
    private var catalogScope:Triple<String,CatalogRequestOptions,List<SiteSpec>>?=null
    private var searchQuery=""
    private val feedBusy get()=current.screen in catalogJobs
    private var renderedCatalog=emptyList<UnifiedItem>()
    private var feedAction:Button?=null
    private var feedActionLabel=0
    private var detailValue:Detail?=null
    private var episodeValues=emptyList<Episode>()
    private var unnumberedValues=emptyList<Card>()
    private var unnumberedNext:PageCursor?=null
    private var unnumberedMode=false
    private var declaredSeasons=emptyList<Int>()
    private var applySeriesCatalog:((SeriesEpisodes)->Unit)?=null
    private var episodeBusy=false
    private var seriesWatch:SeriesTracking?=null
    private var following=emptyList<SeriesTracking>()
    private var lastHomeFollowScan:Long?=null
    private var collectionContext:Pair<Detail,Int>?=null
    private var collectionPage=0
    private var heroCard:Card?=null
    private var heroImage:ImageView?=null
    private var detailImage:ImageView?=null
    private var firstContent:View?=null
    private var contentReturn:View?=null
    private var cardEntry:View?=null
    private var queryView:EditText?=null
    private var heroButton:Button?=null
    private var homeHero:View?=null
    private data class HomeShowcase(val root:FrameLayout,val image:ImageView,val title:TextView,val meta:TextView,val explore:Button)
    private var showcase:HomeShowcase?=null
    private var homeStatus:View?=null
    private lateinit var playback:PlaybackSession
    private var playerView:PlayerView?=null
    private var playerNotice:TextView?=null
    private var playingCard:Card?=null
    private var checkpoint:PlaybackCheckpoint?=null
    private var pendingCheckpoint:PlaybackCheckpoint?=null
    private var exitOpen=false
    private var exitWasPlaying=false
    private var finishBusy=false
    private var entryBusy=false
    private var entryJob:Job?=null
    private var entryRevision=0
    private var sourceEpisode:UnifiedItem?=null
    private var returnEpisodeKey:String?=null
    private var initialSourceDetail:Detail?=null
    private var initialSourceResume=0L
    private var neighbours=emptyList<Episode>()
    private var neighbourJob:Job?=null
    private var dialog:ClassicDialog?=null
    private var classicOverlay:ClassicOverlay?=null
    private val searchTabs=linkedMapOf<SearchType,Button>()
    private fun overlay(title:String,side:Boolean=false,origin:View?=currentFocus,header:View?=null,back:()->Unit={}):ClassicOverlay {
        classicOverlay?.close()
        return ClassicOverlay(this,title,side,origin,back,header).also{window->classicOverlay=window;window.onClosed={if(classicOverlay===window)classicOverlay=null}}
    }
    private lateinit var playerPreferences:PlayerPreferences
    private lateinit var catalogPreferences:CatalogPreferences
    private var playerControls:TvPlayerControls?=null
    private var subtitleAppearance:SubtitleAppearance?=null
    private var nextEpisodeJob:Job?=null
    private var nextCountdown:Job?=null
    private var backupJob:Job?=null
    private var preparedBackup=false
    private var playbackHasFrame=false
    private var explicitSourceScan=false
    private var sourcePoolJob:Job?=null
    private var sourceStartJob:Job?=null
    private var sourceDeadlineJob:Job?=null
    private var sourceRevision=0
    private val sourceState=MutableStateFlow(SourcePool(emptyList(),false))
    private val sourceOptions=linkedMapOf<String,SourceOption>()
    private val primedSources=mutableMapOf<String,ResolvedSource>()
    private val sourceResolutionFailures=mutableMapOf<String,String>()
    private fun candidate(o:SourceOption)=JSONObject().put("id",o.id).put("label",o.label).put("lazyOptionId",o.id)
    private fun cancelSources(){sourceRevision++;sourcePoolJob?.cancel();backupJob?.cancel();sourceStartJob?.cancel();sourceDeadlineJob?.cancel();if(::playback.isInitialized&&playback.active)playback.appendCandidates(emptyList(),false)}
    private lateinit var mediaButtons:TvMediaButtons

    override fun attachBaseContext(newBase:android.content.Context){super.attachBaseContext(UiPreferences.localized(newBase))}

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        QaCatalogFrame.phase("activity-created")
        if(dataFactoryForTests==null)try{app.filmmerkezi.tv.updates.DataTransferStore(this).applyPending()?.let{Toast.makeText(this,it,Toast.LENGTH_LONG).show()}}catch(e:Exception){Toast.makeText(this,e.message,Toast.LENGTH_LONG).show()}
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
                    if(playerPreferences.automaticSources)scanSources(false)
                    playerControls?.openSources(message)
                }
            }
            override fun onFirstFrame(){sourceDeadlineJob?.cancel();playbackHasFrame=true;planBackup()}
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
                while(isActive){if(foreground)distribution.foreground(playback.active||entryBusy||pendingCheckpoint!=null);delay(60000)}
            }
        }
        scope.launch{var previous=settings.value;settings.changes.collect{v->
            if(v.showPosters!=previous.showPosters&&!playback.active){
                if(v.showPosters)Glide.with(this@TvActivity).resumeRequestsRecursive()
                else Glide.with(this@TvActivity).pauseRequestsRecursive()
            }
            if(playback.active){applyPlayerSettings()
                if(v.sourceScan!=previous.sourceScan){explicitSourceScan=false;preparedBackup=false;backupJob?.cancel();planBackup()}
                if(v.disabledSources!=previous.disabledSources||v.crossSiteSources!=previous.crossSiteSources||v.automaticSources!=previous.automaticSources||v.sourceScan!=previous.sourceScan)sourceSettingsChanged()
                if(v.hideAdult&&!previous.hideAdult)playingCard?.let{card->try{if(AdultContent.blocked(data.work(card)))blockAdultPlayback()}catch(_:Exception){}}
                if(!v.hideAdult&&adultBlocked){adultBlocked=false;classicOverlay?.close()}
            };previous=v
        }}
    }
    private fun dp(v:Int)=ClassicUi.u(this,v.toFloat())
    private fun text(value:String,size:Float=16f,color:Int=ClassicUi.foreground)=ClassicUi.text(this,value,size,color)
    private fun label(id:Int,size:Float=16f)=text(getString(id),size)
    private fun button(title:String,id:Int=View.generateViewId(),action:()->Unit)=ClassicUi.button(this,title,id,action=action)

    private fun active(token:Int)=token==generation&&!isFinishing&&!isDestroyed
    private fun launchScreen(block:suspend(Int)->Unit):Job {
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
    private fun cancelWork(){generation++;work.forEach{it.cancel()};work.clear()}
    private fun prioritizePlayback(active:Boolean){
        services.prioritizePlayback(active)
        if(dataFactoryForTests==null)app.filmmerkezi.tv.updates.DistributionManager.get(this).foreground(active||!foreground)
    }
    private fun cancelCatalogLoad(screen:TvScreen){
        liveFeeds.remove(screen)
        catalogVisits.remove(screen)?.visible=false
        catalogJobs.remove(screen)?.cancel()
    }
    private fun cancelCatalogLoads(){catalogJobs.keys.toList().forEach(::cancelCatalogLoad)}
    private fun clearCatalogScreen(screen:TvScreen){
        cancelCatalogLoad(screen);feeds.remove(screen);feedLimits.keys.removeAll{it.first==screen}
        if(screen==TvScreen.HOME){homeLoaded.clear();homePages.clear()}
    }
    private fun catalogVisible(screen:TvScreen)=current.screen==screen&&!setupShowing&&settingsScreen==null&&!playback.active&&!isFinishing&&!isDestroyed
    private fun launchCatalogLoad(screen:TvScreen,load:suspend()->Unit){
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
    private fun navigate(next:TvNav,push:Boolean=false) {
        if(next.screen!=TvScreen.DETAIL)collectionContext=null
        if(push){stack.addLast(current);while(stack.size>12)stack.removeFirst()}
        else {stack.clear();if(next.screen!=TvScreen.HOME)stack.addLast(TvNav())}
        render(next)
    }
    private fun render(state:TvNav) {
        liveTv?.dispose(); liveTv=null
        if(!playback.active)cancelSources()
        setupShowing=false;setupView?.dispose();setupView=null;suggestionJob?.cancel();cancelWork();applySeriesCatalog=null;classicOverlay?.close();dialog?.dismiss();dialog=null;homeDraw?.cancel();homeDraw=null;refreshHomeView=null;renderedCatalog=emptyList();searchTabs.clear()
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
        showcase?.root?.let{(it.parent as? ViewGroup)?.removeView(it)}
        if(reuse==null)showcase=null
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
                addView(ClassicUi.text(this@TvActivity,"",9.5f,muted).apply{id=R.id.tv_site_status},
                    FrameLayout.LayoutParams(-1,dp(19),Gravity.BOTTOM).apply{leftMargin=dp(6);rightMargin=dp(90)})
                val response=button(getString(R.string.classic_site_responses)){showSiteStatus()}.apply{
                    tag="catalog:responses";setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,dp(8).toFloat());setPadding(dp(5),0,dp(5),0)
                }
                addView(response,FrameLayout.LayoutParams(dp(69),dp(19),Gravity.RIGHT or Gravity.BOTTOM).apply{rightMargin=dp(6)})
                addView(button(""){chooseSort()}.apply{tag="catalog:home-sort"},
                    FrameLayout.LayoutParams(dp(146),dp(24),Gravity.RIGHT or Gravity.TOP).apply{topMargin=dp(16);rightMargin=dp(8)})
            }
        homeStatus=statusPanel
        statusPanel.visibility=if(state.screen==TvScreen.DETAIL)View.GONE else View.VISIBLE
        status=statusPanel.findViewById<TextView>(R.id.tv_site_status).apply{text="";gravity=Gravity.CENTER_VERTICAL}
        statusPanel.findViewWithTag<Button>("catalog:home-sort").apply{
            visibility=if(state.screen==TvScreen.HOME)View.VISIBLE else View.GONE
            id=if(visibility==View.VISIBLE)R.id.classic_sort else View.NO_ID
            if(visibility==View.VISIBLE)text=getString(R.string.classic_sort,sortLabels()[classicSort.ordinal])
        }
        body.addView(statusPanel,LinearLayout.LayoutParams(-1,if(state.screen==TvScreen.DETAIL)0 else dp(if(state.screen==TvScreen.HOME)70 else 28)))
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

    private fun rowsContainer(compact:Boolean=false):TvRowsFragment {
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
    private fun gridContainer(collection:Boolean=false):TvGridFragment {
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
    private fun statusTile(message:Int,action:String="retry")=TvTile("status:$action",getString(message),action=action)
    private fun shown(items:List<UnifiedItem>)=CatalogPresentation.project(items,settings.value.catalog())
    private fun tiles(items:List<UnifiedItem>)=items.map{TvTile(it.displayKey.ifBlank{it.identity},ContentIdentity.displayTitle(it.card)+(if(it.displayKey.isNotBlank())" · "+catalogPluginCode(it.card.ref.siteId) else ""),it)}
    private fun libraryTile(record:LibraryRecord)=TvPolicy.tile(record.card,record.positionMs,record.durationMs)
    private fun createShowcase():HomeShowcase {
        val hero=FrameLayout(this).apply{background=ClassicUi.shape(this@TvActivity,0xFF192A3C.toInt(),7f);clipToOutline=true}
        val image=ImageView(this).apply{scaleType=ImageView.ScaleType.CENTER_CROP;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        hero.addView(image,FrameLayout.LayoutParams(dp(400),-1,Gravity.RIGHT))
        hero.addView(View(this).apply{background=android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,intArrayOf(0xFF192A3C.toInt(),0xFF172638.toInt(),0x00172638))},FrameLayout.LayoutParams(-1,-1))
        val info=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(14),dp(10),0,0)}
        info.addView(ClassicUi.text(this,getString(R.string.classic_showcase),9f,ClassicUi.gold).apply{letterSpacing=0.12f})
        val title=ClassicUi.text(this,getString(R.string.native_app_name),17f,bold=true).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END}
        info.addView(title,LinearLayout.LayoutParams(dp(500),dp(25)))
        val meta=ClassicUi.text(this,"",9f,muted);info.addView(meta,LinearLayout.LayoutParams(dp(500),dp(14)))
        val actions=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        val explore=ClassicUi.button(this,"▶ "+getString(R.string.tv_explore),R.id.tv_hero_action,goldFill=true){
            heroCard?.let{c->open(homeFeatured().firstOrNull{it.card.ref.id==c.ref.id}?:UnifiedItem(ContentIdentity.key(c),c,listOf(c)))}
        }
        actions.addView(explore,LinearLayout.LayoutParams(dp(64),dp(23)))
        actions.addView(ClassicUi.button(this,getString(R.string.classic_recommend),R.id.classic_recommend,goldFill=true){showRecommendations()},LinearLayout.LayoutParams(dp(88),dp(23)).apply{marginStart=dp(8)})
        ClassicDirections.horizontal(actions)
        info.addView(actions);hero.addView(info)
        return HomeShowcase(hero,image,title,meta,explore)
    }

    private fun home() {
        val (hero,image,title,meta,explore)=showcase?:createShowcase().also{showcase=it}
        homeHero=hero;heroImage=image;heroButton=explore;firstContent=explore
        hero.visibility=View.VISIBLE
        title.setText(R.string.native_app_name);meta.text=""
        body.addView(hero,LinearLayout.LayoutParams(-1,dp(104)).apply{bottomMargin=dp(8)})
        rowsContainer()
        fun update(){
            showHomeRows()
            val c=shown(homeFeatured()).firstOrNull{it.card.ref.kind!=ContentKind.COLLECTION}?.card
            if(c!=null&&heroCard?.ref?.id!=c.ref.id){heroCard=c;title.text=ContentIdentity.displayTitle(c)
                meta.text=listOfNotNull(c.year?.toString(),c.language.takeIf{it.isNotBlank()},c.imdb?.let{"IMDb "+it}).joinToString(" · ")
                Posters.load(heroImage!!,c,dp(400),dp(104))}
        }
        refreshHomeView=::update
        update();launchScreen{t->
            library=data.records();following=data.followed();if(active(t))update()
            val now=android.os.SystemClock.elapsedRealtime()
            if(following.isNotEmpty()&&!playback.active&&lastHomeFollowScan?.let{now-it<1800000}!=true){
                lastHomeFollowScan=now;following=data.refreshFollowing();if(active(t))update()
            }
        }
        homeScreens.filter{firstPages.expired(feedKey(it,catalogPreferences.siteId,
            CatalogQuery(if(it==TvScreen.SERIES)ContentKind.SERIES else ContentKind.MOVIE)))}.forEach{homeLoaded.remove(it)}
        val pending=homeScreens.filter{it !in homeLoaded&&eligibleSites(it).isNotEmpty()}
        val site=catalogPreferences.siteId
        if(pending.isNotEmpty())launchCatalogLoad(TvScreen.HOME){
            supervisorScope { pending.forEach{screen->launch{
                try{
                    val query=CatalogQuery(if(screen==TvScreen.SERIES)ContentKind.SERIES else ContentKind.MOVIE)
                    firstPages.observe(feedKey(screen,site,query)){catalogFlow(TvNav(screen),site,query=query)}.distinctUntilChanged().collect{page->
                        homePages[screen]=page
                        if(current.screen==TvScreen.HOME)firstPages.prioritize(visibleCatalogKeys())
                        scheduleHomeDraw()
                    }
                    homeLoaded.add(screen)
                }catch(e:CancellationException){throw e}catch(_:Exception){
                    val failed=eligibleSites(screen).map{SiteFailure(it,FailureKind.NETWORK,"")}
                    homePages[screen]=homePages[screen]?.copy(failures=failed)?:UnifiedPage(emptyList(),emptyMap(),failed)
                    homeLoaded.add(screen)
                }
                if(current.screen==TvScreen.HOME)firstPages.prioritize(visibleCatalogKeys())
                scheduleHomeDraw()
            }} }
        }
    }

    private fun scheduleHomeDraw(){
        if(!catalogVisible(TvScreen.HOME)||homeDraw?.isActive==true)return
        homeDraw=scope.launch{
            // Coalesce later provider replies, but do not delay the first saved content.
            if(heroCard!=null)delay(100)
            if(catalogVisible(TvScreen.HOME))refreshHomeView?.invoke()
        }
    }

    private fun homeFeatured()=homePages[TvScreen.MOVIES]?.items.orEmpty()+homePages[TvScreen.SERIES]?.items.orEmpty()

    private fun showHomeRows(){
        if(settings.value.catalog().sites.isEmpty()){
            rows?.show(listOf(TvSection(0,getString(R.string.settings_catalog),listOf(statusTile(R.string.settings_disabled_sites,"settings")))))
            status.setText(R.string.settings_disabled_sites);return
        }
        fun shelf(values:List<TvTile>,more:String,screen:TvScreen?=null):List<TvTile>{
            if(values.isNotEmpty())return values.take(TvPolicy.ROW_CARDS)+TvTile("more:$more",getString(R.string.tv_more),action=more)
            if(screen!=null&&eligibleSites(screen).isEmpty())return listOf(statusTile(R.string.catalog_section_unavailable,more))
            if(screen !in homeLoaded)return listOf(statusTile(R.string.tv_loading,"feed:wait"))
            val page=homePages[screen]
            return listOf(if(page?.failures.isNullOrEmpty()&&page?.coverage.orEmpty().none{it.partial})
                statusTile(R.string.tv_no_results,more)else statusTile(R.string.catalog_section_failed,more))
        }
        fun items(screen:TvScreen)=shown(homePages[screen]?.items.orEmpty())
        fun visibleTiles(items:List<UnifiedItem>)=tiles(items.take(TvPolicy.ROW_CARDS))
        val sections=buildList{
            if(supports(ContentKind.MOVIE))add(TvSection(2,getString(R.string.classic_new_movies),shelf(visibleTiles(ClassicCatalogPolicy.apply(items(TvScreen.MOVIES),classicFilter,classicSort)),"movies",TvScreen.MOVIES)))
            val continuing=TvPolicy.continuing(library).take(TvPolicy.ROW_CARDS).map(::libraryTile)
            if(continuing.isNotEmpty())add(TvSection(1,getString(R.string.tv_continue),shelf(continuing,"library")))
            if(supports(ContentKind.SERIES))add(TvSection(4,getString(R.string.classic_new_series),shelf(visibleTiles(items(TvScreen.SERIES)),"series",TvScreen.SERIES)))
            add(TvSection(7,getString(R.string.catalog_animation),shelf(visibleTiles(items(TvScreen.ANIMATION)),"animation",TvScreen.ANIMATION)))
            add(TvSection(8,getString(R.string.catalog_drama_short),shelf(visibleTiles(items(TvScreen.DRAMA_SHORT)),"drama-short",TvScreen.DRAMA_SHORT)))
            if(following.isNotEmpty())add(TvSection(6,getString(R.string.fm_following),following.take(TvPolicy.ROW_CARDS).map{r->val item=UnifiedItem(ContentIdentity.key(r.card),r.card,listOf(r.card));TvTile(item.identity,ContentIdentity.displayTitle(r.card)+if(r.pending.isNotEmpty())" · "+getString(R.string.fm_new_episodes,r.pending.size)else "",item)}))
            val saved=library.filter{it.listed}.take(TvPolicy.ROW_CARDS).map(::libraryTile)
            if(saved.isNotEmpty())add(TvSection(5,getString(R.string.tv_my_list),shelf(saved,"library")))
        }
        val keys=mapOf(1L to "continue",2L to "movies",4L to "series",5L to "library",6L to "following",7L to "animation",8L to "drama-short")
        rows?.show(sections.filter{keys[it.id] !in settings.value.hiddenRows}.sortedBy{settings.value.rowOrder.indexOf(keys[it.id])})
        qaCatalogFrame.observe(body,homePages.values.any{it.items.isNotEmpty()})
        status.text=responseSummary(catalogResponses(TvScreen.HOME))
        refreshSiteStatus?.invoke()
    }

    private fun catalog() {
        classicHeading(getString(if(current.screen==TvScreen.SERIES)R.string.tv_series else if(current.screen==TvScreen.DISCOVER)R.string.classic_discover else if(current.screen==TvScreen.ANIMATION)R.string.catalog_animation else if(current.screen==TvScreen.DRAMA_SHORT)R.string.catalog_drama_short else R.string.tv_movies),current.screen.section==null)
        gridContainer()
        addFeedAction()
        val screen=current.screen
        (liveFeeds[screen]?:feeds[screen])?.let(::showFeed)?:run{status.text=responseSummary(catalogResponses(screen))}
        if(feeds[screen]==null||firstPages.expired(feedKey(screen,catalogPreferences.siteId,screenQuery(screen))))loadFeed(false)
    }
    private fun loadFeed(more:Boolean) {
        val state=current;val previous=liveFeeds[state.screen]?:feeds[state.screen]
        if(settings.value.catalog().sites.isEmpty()){if(!feedBusy)showFeed(UnifiedPage(emptyList(),emptyMap(),emptyList()));return}
        val key=state.screen to state.searchType
        if(more){
            val page=previous?:return
            val limit=feedLimit()
            val count=selectedFeed(page).size
            val target=minOf(limit,count)+TvPolicy.CATALOG_BATCH
            if(count>limit){
                feedLimits[key]=target
                showFeed(page)
                return
            }
            if(feedBusy||page.next.isEmpty())return
            feedLimits[key]=maxOf(TvPolicy.CATALOG_BATCH,target)
        }
        if(feedBusy)return
        val cursors=if(more)previous!!.next else emptyMap()
        val old=if(more)previous!!.items else emptyList()
        status.setText(R.string.tv_loading)
        val site=catalogPreferences.siteId
        val query=screenQuery(state.screen)
        val flow=if(more||state.screen==TvScreen.SEARCH)catalogFlow(state,site,cursors)
            else firstPages.observe(feedKey(state.screen,site,query)){catalogFlow(state,site,query=query)}
        launchCatalogLoad(state.screen){
            var completed:UnifiedPage?=null
            flow.distinctUntilChanged().collect{page->
                val combined=if(!more)page else withContext(Dispatchers.Default){
                    val options=settings.value.catalog()
                    val base=checkNotNull(previous)
                    val cards=old+page.items
                    val seen=page.siteCounts.keys+page.failures.map{it.siteId}
                    page.copy(items=if(options.merge)CatalogPresentation.project(ContentIdentity.merge(cards.flatMap{it.alternatives}),options)
                        else cards.distinctBy{it.displayKey.ifBlank{it.card.ref.id}},
                        next=cursors.filterKeys{it !in page.siteCounts} + page.next.filter{(id,next)->next!=cursors[id]},
                        siteCounts=base.siteCounts+page.siteCounts.mapValues{(id,count)->count+(base.siteCounts[id]?:0)},
                        failures=base.failures.filter{it.siteId !in seen}+page.failures,
                        coverage=base.coverage.filter{it.siteId !in seen}+page.coverage)
                }
                val previousItems=liveFeeds[state.screen]?.items?:previous?.items.orEmpty()
                val result=combined.copy(items=stableContentOrder(previousItems,combined.items))
                completed=result
                liveFeeds[state.screen]=result
                if(catalogVisible(state.screen))showFeed(result)
            }
            completed?.let{feeds[state.screen]=it}
        }
    }
    private fun catalogQuery(kind:ContentKind=ContentKind.MOVIE)=CatalogQuery(kind,classicFilter.genre,classicFilter.yearFrom.takeIf{it>0},classicFilter.language,classicFilter.minimumRating,CatalogOrder.entries[classicSort.ordinal])
    private fun screenQuery(screen:TvScreen)=catalogQuery(if(screen==TvScreen.SERIES)ContentKind.SERIES else ContentKind.MOVIE)
    private fun browseKey(site:String,query:CatalogQuery)="$site:${query.signature}"
    private fun feedKey(screen:TvScreen,site:String,query:CatalogQuery)=screen.section?.let{"$site:$it"}?:browseKey(site,query)
    private fun homeKeys()=homeScreens.map{feedKey(it,catalogPreferences.siteId,CatalogQuery(if(it==TvScreen.SERIES)ContentKind.SERIES else ContentKind.MOVIE))}.toSet()
    private fun visibleCatalogKeys()=when(current.screen){
        TvScreen.HOME->{
            val preferences=settings.value
            val lead=homeScreens.mapNotNull{ screen->
                val row=when(screen){
                    TvScreen.MOVIES->"movies"
                    TvScreen.SERIES->"series"
                    TvScreen.ANIMATION->"animation"
                    else->"drama-short"
                }
                (screen to preferences.rowOrder.indexOf(row)).takeIf{row !in preferences.hiddenRows&&eligibleSites(screen).isNotEmpty()}
            }.minByOrNull{it.second}?.first
            // Reserve the first requests for the first available shelf, then share slots.
            val giveLead=lead!=null&&lead !in homeLoaded&&
                homePages.values.none{it.items.isNotEmpty()}&&(homePages[lead]?.completedSites?:0)<2
            val keys=homeKeys().associateWith{1}
            if(!giveLead||lead==null)keys else{
                val kind=if(lead==TvScreen.SERIES)ContentKind.SERIES else ContentKind.MOVIE
                keys+(feedKey(lead,catalogPreferences.siteId,CatalogQuery(kind)) to 2)
            }
        }
        TvScreen.MOVIES,TvScreen.SERIES,TvScreen.DISCOVER,TvScreen.ANIMATION,TvScreen.DRAMA_SHORT->mapOf(feedKey(current.screen,catalogPreferences.siteId,screenQuery(current.screen)) to 5)
        else->emptyMap()
    }
    private fun feedLimit()=feedLimits[current.screen to current.searchType]?:TvPolicy.CATALOG_BATCH
    private fun selectedFeed(page:UnifiedPage)=ClassicCatalogPolicy.apply(shown(page.items),
        if(current.screen==TvScreen.SEARCH)classicFilter else ClassicFilter(),classicSort)
        .filter{current.screen!=TvScreen.SEARCH||current.searchType.accepts(it)}
    private fun addFeedAction(){
        feedAction=button(""){}.apply{tag="feed:action";visibility=View.GONE}
        body.addView(feedAction,LinearLayout.LayoutParams(dp(184),dp(31)).apply{gravity=Gravity.CENTER_HORIZONTAL;topMargin=dp(3)})
    }
    private fun showFeed(page:UnifiedPage){
        if(settings.value.catalog().sites.isEmpty()){
            grid?.show(emptyList());status.setText(R.string.settings_disabled_sites)
            setFeedAction(R.string.settings_catalog){showSettings()};return
        }
        val ordered=ClassicCatalogPolicy.apply(shown(page.items),if(current.screen==TvScreen.SEARCH)classicFilter else ClassicFilter(),classicSort)
        val all=stableContentOrder(renderedCatalog,ordered)
        renderedCatalog=all
        if(current.screen==TvScreen.SEARCH)updateSearchTabs(all)
        val selected=if(current.screen==TvScreen.SEARCH)all.filter{current.searchType.accepts(it)}else all
        val values=tiles(selected.take(feedLimit()))
        qaCatalogFrame.observe(body,values.any{it.item!=null})
        val localMore=selected.size>values.size
        val more=localMore||page.next.isNotEmpty()
        val section=current.screen.section!=null
        val sectionFailed=section&&page.coverage.any{"section" in it.local}
        grid?.show(values)
        val message=when{
            feedBusy&&values.isEmpty()&&!page.cached->getString(R.string.tv_loading)
            !feedBusy&&values.isEmpty()&&section&&page.requestedSites==0->getString(R.string.catalog_section_unavailable)
            !feedBusy&&values.isEmpty()&&section&&(sectionFailed||page.failures.isNotEmpty())->getString(R.string.catalog_section_failed)
            !feedBusy&&values.isEmpty()&&page.failures.isEmpty()->getString(if(section)R.string.catalog_section_empty else R.string.tv_no_results)
            else->pageStatus(page,values.size)
        }
        val summary=responseSummary(catalogResponses(current.screen))
        status.text=if(values.isEmpty()&&!feedBusy&&section)message else
            listOf(summary,message).filter(String::isNotBlank).joinToString(" · ")+
                if(page.coverage.any{it.partial})" · "+getString(R.string.fm_partial_scope,page.coverage.count{it.partial})else ""
        refreshSiteStatus?.invoke()
        when{
            localMore||!feedBusy&&more->setFeedAction(R.string.tv_more){loadFeed(true)}
            feedBusy&&feedAction?.hasFocus()==true->setFeedAction(R.string.tv_more){}
            !feedBusy&&(page.failures.isNotEmpty()||sectionFailed)->setFeedAction(R.string.tv_retry){refreshCatalogScreen()}
            else->setFeedAction(0){}
        }
    }
    private fun setFeedAction(label:Int,action:()->Unit){
        val control=feedAction?:return
        if(label==0&&control.hasFocus()){
            if(grid?.focusContent()==true)Unit else (navigation[current.screen]?:navigation[TvScreen.HOME])?.requestFocus()
        }
        if(label!=feedActionLabel&&label!=0)control.setText(label)
        feedActionLabel=label;control.visibility=if(label==0)View.GONE else View.VISIBLE
        control.setOnClickListener{action()}
    }
    private fun sortLabels()=arrayOf(getString(R.string.classic_default_order),getString(R.string.classic_newest_order),getString(R.string.classic_rating_order),getString(R.string.classic_title_order))
    private fun classicHeading(title:String,filters:Boolean=true){
        val row=FrameLayout(this)
        row.addView(ClassicUi.text(this,title,22f,bold=true),FrameLayout.LayoutParams(dp(340),dp(32)).apply{topMargin=dp(9)})
        if(filters)row.addView(button(getString(R.string.classic_filters),R.id.classic_filter){showFilters()},FrameLayout.LayoutParams(dp(81),dp(32)).apply{leftMargin=dp(351);topMargin=dp(8)})
        row.addView(button(getString(R.string.classic_sort,sortLabels()[classicSort.ordinal]),R.id.classic_sort){chooseSort()},FrameLayout.LayoutParams(dp(146),dp(31),Gravity.RIGHT).apply{rightMargin=dp(8);topMargin=dp(8)})
        body.addView(row,LinearLayout.LayoutParams(-1,dp(49)))
        if(filters&&current.screen==TvScreen.SEARCH){
            val tabs=LinearLayout(this).apply{setPadding(0,dp(2),0,0)}
            SearchType.entries.forEach{type->val b=button(""){current=current.copy(searchType=type,searchPage=0);grid?.resetSelection();(liveFeeds[TvScreen.SEARCH]?:feeds[TvScreen.SEARCH])?.let(::showFeed)}
                b.tag="search-type:$type";searchTabs[type]=b;tabs.addView(b,LinearLayout.LayoutParams(-2,dp(29)).apply{marginEnd=dp(8)})}
            body.addView(tabs,LinearLayout.LayoutParams(-1,dp(45)));updateSearchTabs(emptyList())
        }else if(filters){
            val tabs=LinearLayout(this).apply{setPadding(0,dp(2),0,0)}
            tabs.addView(button(getString(R.string.tv_new)){classicFilter=ClassicFilter();reloadFiltered()}.apply{tag="catalog:new";firstContent=this;isSelected=true;setTextColor(ClassicUi.gold)},LinearLayout.LayoutParams(dp(105),dp(28)))
            if(current.screen==TvScreen.DISCOVER)tabs.addView(button(getString(R.string.fm_collections),R.id.fm_collections){showCollections()},LinearLayout.LayoutParams(-2,dp(28)).apply{marginStart=dp(8)})
            body.addView(tabs,LinearLayout.LayoutParams(-1,dp(45)))
        }
    }
    private fun updateSearchTabs(items:List<UnifiedItem>){
        val labels=listOf(R.string.ux_all_count,R.string.ux_movies_count,R.string.ux_series_count,R.string.ux_collections_count)
        SearchType.entries.forEachIndexed{i,t->searchTabs[t]?.apply{text=getString(labels[i],items.count{t.accepts(it)});isSelected=t==current.searchType;setTextColor(if(isSelected)ClassicUi.gold else ClassicUi.foreground)}}
    }
    private fun reloadFiltered(){
        listOf(TvScreen.MOVIES,TvScreen.SERIES,TvScreen.DISCOVER).forEach(::clearCatalogScreen)
        renderedCatalog=emptyList()
        firstPages.prioritize(visibleCatalogKeys())
        refreshClassicResults()
    }
    private fun refreshCatalogScreen(){
        val keys=visibleCatalogKeys().keys
        firstPages.refresh(keys)
        val seen=TvScreen.entries.filter{it!=TvScreen.HOME&&it!=TvScreen.SEARCH&&
            feedKey(it,catalogPreferences.siteId,screenQuery(it)) in keys}
            .filter{it in setOf(TvScreen.MOVIES,TvScreen.SERIES,TvScreen.DISCOVER,TvScreen.ANIMATION,TvScreen.DRAMA_SHORT)}
        (seen+current.screen).distinct().forEach(::clearCatalogScreen)
        if(current.screen!=TvScreen.HOME&&keys.any{it in homeKeys()})clearCatalogScreen(TvScreen.HOME)
        data.invalidateCatalog();render(current)
    }
    private fun refreshClassicResults(){
        findViewById<Button>(R.id.classic_sort)?.text=getString(R.string.classic_sort,sortLabels()[classicSort.ordinal])
        if(current.screen==TvScreen.HOME)render(current)
        else feeds[current.screen]?.let(::showFeed)?:if(current.screen==TvScreen.LIBRARY||current.screen==TvScreen.HISTORY)showLibrary()else render(current)
    }
    private fun chooseSort(){dialog=ClassicDialog.Builder(this).setTitle(R.string.classic_sort_title).setSingleChoiceItems(sortLabels(),classicSort.ordinal){d,i->
        classicSort=ClassicSort.entries[i];d.dismiss();reloadFiltered()
    }.setNegativeButton(R.string.tv_cancel,null).create().also{it.show()}}
    private fun showFilters(after:(()->Unit)?=null){
        val form=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(12),dp(20),dp(10))}
        form.addView(ClassicUi.text(this,if(current.screen==TvScreen.SEARCH)getString(R.string.classic_filter_scope)else getString(R.string.fm_filter_scope),11f,muted))
        fun field(title:String,values:Array<String>,selected:Int):ClassicChoice{
            form.addView(ClassicUi.text(this,title,12f,ClassicUi.gold).apply{setPadding(0,dp(10),0,dp(4))})
            return ClassicChoice(this).apply{contentDescription=title;setOptions(values.toList());setSelection(selected.coerceAtLeast(0));form.addView(this,LinearLayout.LayoutParams(-1,dp(31)))}
        }
        val years=listOf(0)+(java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) downTo 1920).toList();val ratings=listOf(0.0,6.0,7.0,8.0);val languages=listOf("","dublaj","altyazi")
        val year=field(getString(R.string.classic_filter_year,""),years.map{if(it==0)getString(R.string.classic_any)else "$it"}.toTypedArray(),years.indexOf(classicFilter.yearFrom))
        val rating=field(getString(R.string.classic_filter_rating,""),ratings.map{if(it==0.0)getString(R.string.classic_any)else it.toString()}.toTypedArray(),ratings.indexOf(classicFilter.minimumRating))
        val language=field(getString(R.string.classic_filter_language,""),arrayOf(getString(R.string.classic_any),getString(R.string.classic_dubbed),getString(R.string.classic_subtitled)),languages.indexOf(classicFilter.language))
        val genreNames=mutableListOf(getString(R.string.classic_any))
        val genre=field(getString(R.string.fm_genre),genreNames.toTypedArray(),0)
        scope.launch{val options=data.filterOptions(catalogPreferences.siteId);genreNames.addAll(options.values["genre"].orEmpty().map{it.label}.distinctBy{GenreKey.key(it)}.sorted());if(genre.isAttachedToWindow){genre.setOptions(genreNames);genre.setSelection(genreNames.indexOf(classicFilter.genre).coerceAtLeast(0))}}
        dialog=ClassicDialog.Builder(this).setTitle(R.string.classic_filters).setView(form).setPositiveButton(R.string.classic_filter_apply){_,_->
            classicFilter=ClassicFilter(years[year.selectedItemPosition],ratings[rating.selectedItemPosition],languages[language.selectedItemPosition],genreNames.getOrNull(genre.selectedItemPosition)?.takeUnless{genre.selectedItemPosition==0}.orEmpty());if(after!=null)after()else reloadFiltered()
        }.setNeutralButton(R.string.classic_filter_clear){_,_->classicFilter=ClassicFilter();if(after!=null)after()else reloadFiltered()}
            .setNegativeButton(R.string.tv_cancel,null).create().also{it.show()}
    }
    private fun showRecommendations(){
        val form=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(12),dp(20),dp(12))}
        form.addView(ClassicUi.text(this,getString(R.string.fm_recommend_scope),12f))
        val genres=mutableListOf(getString(R.string.classic_any));if(classicFilter.genre.isNotBlank())genres.add(classicFilter.genre)
        val genre=ClassicChoice(this).apply{contentDescription=getString(R.string.fm_genre);setOptions(genres);form.addView(this,LinearLayout.LayoutParams(-1,dp(34)))}
        val ratings=listOf(0.0,6.0,7.0,8.0)
        val rating=ClassicChoice(this).apply{contentDescription=getString(R.string.classic_filter_rating,"");setOptions(ratings.map{if(it==0.0)getString(R.string.classic_any)else "IMDb $it+"});setSelection(ratings.indexOf(classicFilter.minimumRating).coerceAtLeast(0));form.addView(this,LinearLayout.LayoutParams(-1,dp(34)))}
        scope.launch{val options=data.filterOptions(catalogPreferences.siteId);val more=options.values["genre"].orEmpty().map{it.label};genres.addAll(more.filter{g->genres.none{GenreKey.key(it)==GenreKey.key(g)}});if(genre.isAttachedToWindow)genre.setOptions(genres)}
        dialog=ClassicDialog.Builder(this).setTitle(R.string.classic_recommend).setView(form).setPositiveButton(R.string.classic_recommend){_,_->
            val query=CatalogQuery(genre=genres.getOrNull(genre.selectedItemPosition)?.takeUnless{genre.selectedItemPosition==0}.orEmpty(),minRating=ratings[rating.selectedItemPosition])
            launchScreen{token->
                val progress=ClassicUi.text(this@TvActivity,getString(R.string.tv_loading),13f).apply{setPadding(dp(20),dp(15),dp(20),dp(15))}
                dialog=ClassicDialog.Builder(this@TvActivity).setTitle(R.string.classic_recommend).setView(progress).setNegativeButton(R.string.tv_cancel){_,_->cancelWork()}.create().also{it.setOnCancelListener{cancelWork()};it.show()}
                data.recommendations(query,catalogPreferences.siteId).collect{result->if(active(token)){
                    progress.text=getString(R.string.fm_recommend_progress,result.completedSites,result.totalSites,result.checked)
                    if(result.finished){
                        dialog?.dismiss()
                        val builder=ClassicDialog.Builder(this@TvActivity).setTitle(R.string.classic_recommend)
                        if(result.items.isEmpty())builder.setMessage(getString(R.string.fm_recommend_count,0))
                        else builder.setItems(result.items.map{it.card.title+" · "+(it.card.year?:"")+" · IMDb "+(it.card.imdb?:"—")}.toTypedArray()){_,i->open(result.items[i])}
                        dialog=builder.setNeutralButton(R.string.pool_retry){_,_->showRecommendations()}.setNegativeButton(R.string.tv_cancel,null).create().also{it.show()}
                    }
                }}
            }
        }.setNegativeButton(R.string.tv_cancel,null).create().also{it.show()}
    }
    private fun showCollections(){launchScreen{token->
        status.setText(R.string.tv_loading)
        val cards=data.collections()
        if(active(token))dialog=ClassicDialog.Builder(this@TvActivity).setTitle(R.string.fm_collections).apply{
            if(cards.isEmpty())setMessage(R.string.tv_no_results)else setItems(cards.map{it.title}.toTypedArray()){_,i->open(UnifiedItem(ContentIdentity.key(cards[i]),cards[i],listOf(cards[i])))}
        }.setNegativeButton(R.string.tv_cancel,null).create().also{it.show()}
    }}
    private fun showCollectionDetail(detail:Detail){
        supportFragmentManager.findFragmentById(R.id.tv_content)?.let{supportFragmentManager.beginTransaction().remove(it).commitNow()}
        while(body.childCount>1)body.removeViewAt(1)
        val actions=LinearLayout(this)
        actions.addView(button(getString(R.string.classic_back)){onBackPressed()}.also{firstContent=it},LinearLayout.LayoutParams(-2,dp(31)))
        var listed=library.any{it.identity==ContentIdentity.key(detail.card)&&it.listed}
        lateinit var listButton:Button
        listButton=button(getString(if(listed)R.string.tv_remove else R.string.tv_add)){
            val heldFocus=listButton.hasFocus()
            // Disabling a focused TV button moves focus elsewhere before the write completes.
            listButton.isClickable=false;launchScreen{t->try{data.update(detail.card,listed=!listed);library=data.records();if(active(t)){listed=!listed;listButton.setText(if(listed)R.string.tv_remove else R.string.tv_add)}}finally{
                listButton.isClickable=true;if(heldFocus&&listButton.isAttachedToWindow&&(currentFocus==null||currentFocus===listButton))listButton.requestFocus()
            }}
        }
        actions.addView(listButton,LinearLayout.LayoutParams(-2,dp(31)))
        if(collectionPage>0)actions.addView(button(getString(R.string.tv_previous)){collectionPage--;showCollectionDetail(detail)},LinearLayout.LayoutParams(-2,dp(31)))
        if((collectionPage+1)*24<detail.collectionItems.size)actions.addView(button(getString(R.string.tv_more)){collectionPage++;showCollectionDetail(detail)},LinearLayout.LayoutParams(-2,dp(31)))
        ClassicDirections.horizontal(actions)
        body.addView(actions,LinearLayout.LayoutParams(-1,dp(42)))
        body.addView(ClassicUi.text(this,detail.card.title,20f,bold=true))
        body.addView(ClassicUi.text(this,getString(R.string.fm_collection_scope),11f,muted))
        val fragment=gridContainer(true);val entries=detail.collectionItems.drop(collectionPage*24).take(24)
        launchScreen{token->val visible=entries.mapIndexedNotNull{i,e->if(data.hiddenCollectionEntry(e))null else TvTile("collection:"+(collectionPage*24+i),if(e.knownYear==null)getString(R.string.fm_collection_member_without_year,e.ordinal,e.title)else getString(R.string.fm_collection_member,e.ordinal,e.title,e.year))};if(active(token))fragment.show(visible)}
        fragment.click={tile->tile.key.substringAfter("collection:").toIntOrNull()?.let{openCollectionMember(detail,it)}}
        fragment.focusContent()
    }
    private fun openCollectionMember(collection:Detail,index:Int){
        val entry=collection.collectionItems.getOrNull(index)?:return
        launchScreen{token->status.setText(R.string.tv_loading);val matches=data.collectionMatches(entry,true)
            fun openMatch(item:UnifiedItem){collectionContext=collection to index;if(current.item?.card?.ref?.kind==ContentKind.COLLECTION)open(item)else render(TvNav(TvScreen.DETAIL,item))}
            if(active(token))when {matches.isEmpty()->status.setText(R.string.tv_no_results);matches.size==1&&entry.knownYear!=null->openMatch(matches.single());else->dialog=ClassicDialog.Builder(this@TvActivity).setTitle(entry.title).setItems(matches.map{it.card.title+(it.card.year?.let{year->" · $year"}?:"")}.toTypedArray()){_,i->openMatch(matches[i])}.setNegativeButton(R.string.tv_cancel,null).create().also{it.show()}}
        }
    }
    private fun recentSearches(){launchScreen{token->val values=data.searches();if(active(token))dialog=ClassicDialog.Builder(this@TvActivity).setTitle(R.string.tv_search_history)
        .setItems(values.toTypedArray()){_,i->submitSearch(values[i])}.setNegativeButton(R.string.tv_cancel,null).create().also{it.show()}}}
    private fun updateOptionsBadge(available:Boolean,root:View=window.decorView){root.findViewById<Button>(R.id.tv_nav_about)?.apply{
        text=getString(if(available)R.string.updates_options_badge else R.string.classic_options)
        contentDescription=getString(R.string.classic_options)+(if(available)" · "+getString(R.string.updates_new_badge)else "")
        setTextColor(if(available)ClassicUi.gold else ClassicUi.foreground)
    }}
    private fun showInterfaceSetup(){
        setupShowing=true;cancelWork();cancelCatalogLoads();setupView?.dispose();if(::ui.isInitialized)host.removeView(ui)
        supportFragmentManager.findFragmentById(R.id.tv_content)?.let{supportFragmentManager.beginTransaction().remove(it).commitNow()}
        heroImage?.let(Posters::clear);detailImage?.let(Posters::clear)
        val view=ClassicSetup(this,scope,settings){render(TvNav())}
        setupView=view;ui=view
        host.addView(view,FrameLayout.LayoutParams(-1,-1))
    }

    internal fun reopenSetup(){
        if(playback.active||entryBusy||pendingCheckpoint!=null)return
        if(!UiPreferences(this).step(0)){Toast.makeText(this,R.string.settings_saved_error,Toast.LENGTH_SHORT).show();return}
        settingsScreen?.let{it.dispose();host.removeView(it)};settingsScreen=null
        showInterfaceSetup()
    }

    internal fun confirmFullReset(){
        val distribution=app.filmmerkezi.tv.updates.DistributionManager.get(this)
        fun busy()=playback.active||entryBusy||pendingCheckpoint!=null||distribution.store.restartRequired||
            distribution.store.snapshot().has("pending")||distribution.store.snapshot().has("installJob")
        if(busy()){Toast.makeText(this,R.string.updates_busy_playing,Toast.LENGTH_SHORT).show();return}
        dialog=ClassicDialog.Builder(this).setTitle(R.string.setup_reset_all).setMessage(R.string.setup_reset_confirm)
            .setNegativeButton(R.string.tv_cancel,null).setPositiveButton(R.string.setup_reset_all){_,_->
                val manager=getSystemService(android.app.ActivityManager::class.java)
                if(busy()||manager?.clearApplicationUserData()!=true)
                    Toast.makeText(this,R.string.settings_saved_error,Toast.LENGTH_SHORT).show()
            }.show()
    }
    private fun showSettings(category:String="general"){
        settingsScreen?.let{it.openCategory(category);return}
        catalogVisits.values.forEach{it.visible=false}
        liveTv?.suspendScreen()
        dialog?.dismiss();classicOverlay?.close();cancelWork()
        val before=settings.value;val revision=Sites.revision;val savedFocus=focuses[current.screen];val wasPlaying=playback.player?.playWhenReady==true
        if(playback.active){playback.setPlaying(false);mediaButtons.controlsEnabled(false)}
        ui.visibility=View.GONE
        lateinit var screen:SettingsScreen
        screen=SettingsScreen(this,scope,settings,{
            host.removeView(screen);settingsScreen=null;ui.visibility=View.VISIBLE
            if(before.catalog()!=settings.value.catalog()||before.siteAddresses!=settings.value.siteAddresses||revision!=Sites.revision){
                catalogScope=null;cancelCatalogLoads()
            }
            if(playback.active){ui.visibility=View.GONE;mediaButtons.controlsEnabled(true);applyPlayerSettings();if(adultBlocked)blockAdultPlayback()else{playback.setPlaying(wasPlaying);playerControls?.show()}}
            else{render(current);savedFocus?.let{(row,key)->body.post{rows?.restore(row,key);grid?.restore(key)}};findViewById<View>(R.id.tv_nav_about)?.requestFocus()}
        },SettingsMaintenance(this,data,services.network.client,{playback.active||pendingCheckpoint!=null||entryBusy},::localPlaybackLog,siteCheckTransportForTests?:services.network), {sleepMinutes},::setSleep,category)
        settingsScreen=screen;host.addView(screen,FrameLayout.LayoutParams(-1,-1))
    }
    internal fun settingsForTest(){showSettings()}
    internal fun playerPanelForTest()=playerControls?.overlayForTest()
    internal fun subtitleOffsetForTest()=subtitleAppearance?.offsetMs?:0
    internal fun speedForTest()=playback.player?.playbackParameters?.speed
    internal fun sleepAtEndForTest()=setSleep(-1)
    private fun openUpdate(route:app.filmmerkezi.tv.updates.UpdateRoute){if(!foreground||isFinishing)return;showSettings("updates");settingsScreen?.openUpdate(route)}
    private fun startUpdateNotices(){
        updateNotices?.close();updateNotices=UpdateNoticeController(this,scope,app.filmmerkezi.tv.updates.DistributionManager.get(this),
            {foreground&&hasWindowFocus()&&!setupShowing&&!playback.active&&!entryBusy&&pendingCheckpoint==null&&!finishBusy&&settingsScreen==null&&classicOverlay?.showing!=true&&dialog?.isShowing!=true},::openUpdate,{updateOptionsBadge(it)})
    }
    internal fun noticesForTest(enable:Boolean=true){if(enable)startUpdateNotices()else{updateNotices?.close();updateNotices=null}}
    internal fun noticePopupForTest()=updateNotices?.popupForTest()
    internal fun settingsDialogForTest()=settingsScreen?.dialogForTest()
    internal fun updateCenterForTest()=settingsScreen?.updateCenterForTest()
    private fun localPlaybackLog():String {
        if(!settings.value.diagnostics)return getString(R.string.settings_log_disabled)
        val s=playback.snapshot();val events=s.optJSONArray("events")?:org.json.JSONArray()
        return getString(R.string.settings_log_summary,s.optInt("rebufferCount"),s.optLong("rebufferMs"),s.optLong("averageDownloadBps")/1000)+"\n\n"+
            (0 until events.length()).map{events.getJSONObject(it)}.joinToString("\n"){"${it.optLong("atMs")} ms · ${it.optString("kind")}"}
    }
    private fun scopeName()=catalogPreferences.siteId.takeIf(Sites::isInstalled)?.let(::catalogPluginCode)?:getString(R.string.tv_all_sites)
    private fun supports(kind:ContentKind):Boolean {
        val site=Sites.all.firstOrNull{it.id==catalogPreferences.siteId}?:return true
        return site.supports(kind)
    }
    private fun pageStatus(page:UnifiedPage,count:Int)=when{
        page.cached->getString(if(page.completedSites<page.requestedSites)R.string.catalog_cached_loading else R.string.catalog_cached_stale)
        page.requestedSites>0&&page.completedSites<page.requestedSites->""
        page.failures.isEmpty()->getString(R.string.tv_result_count,count)
        else->getString(R.string.tv_partial,count)
    }
    private fun chooseSite(){
        val enabled=settings.value.catalog().sites
        val installed=settings.value.installedSites().map{it.id}
        val window=overlay(getString(R.string.tv_sites),origin=findViewById(R.id.tv_site_picker))
        val rows=listOf(ClassicRow("site:",getString(R.string.tv_all_sites),selected=catalogPreferences.siteId.isEmpty()))+installed.map{id->
            ClassicRow("site:$id",catalogPluginCode(id),if(id in enabled)""else getString(R.string.catalog_site_disabled),
                selected=id==catalogPreferences.siteId,enabled=id in enabled)
        }
        window.update(rows,message=getString(R.string.catalog_site_selection,installed.size,enabled.size)){key->
            window.close();selectSite(key.removePrefix("site:"))
        }
    }
    private fun selectSite(id:String){
        if(catalogPreferences.siteId==id)return
        scope.launch{try{catalogPreferences.select(id);focuses.clear();stack.clear()
            detailValue=null;episodeValues=emptyList();navigate(TvNav())
        }catch(_:Exception){Toast.makeText(this@TvActivity,R.string.settings_saved_error,Toast.LENGTH_LONG).show()}}
    }
    private fun eligibleSites(screen:TvScreen)=settings.value.catalog().sites.filter{id->
        (catalogPreferences.siteId.isBlank()||catalogPreferences.siteId==id)&&when(screen){
            TvScreen.MOVIES,TvScreen.DISCOVER->Sites.get(id).supports(ContentKind.MOVIE)
            TvScreen.SERIES->Sites.get(id).supports(ContentKind.SERIES)
            TvScreen.SEARCH->current.query.isNotBlank()
            else->screen.section?.routes(id)?.isNotEmpty()==true
        }
    }
    private fun catalogResponses(screen:TvScreen):CatalogResponses {
        val screens=if(screen==TvScreen.HOME)homeScreens else listOf(screen)
        val installed=settings.value.installedSites().map{it.id}
        val eligible=linkedMapOf<String,MutableList<TvScreen>>()
        screens.forEach{tab->eligibleSites(tab).forEach{id->eligible.getOrPut(id){mutableListOf()}.add(tab)}}
        val pages=if(screen==TvScreen.HOME)homePages else (liveFeeds[screen]?:feeds[screen])?.let{mapOf(screen to it)}.orEmpty()
        return CatalogResponses(installed,eligible,pages)
    }
    private fun responseSummary(responses:CatalogResponses)=getString(R.string.catalog_response_summary,
        responses.installed.size,responses.eligible.size,responses.completed)

    private fun showSiteStatus(){
        val screen=current.screen
        if(screen !in homeScreens&&screen !in setOf(TvScreen.HOME,TvScreen.DISCOVER,TvScreen.SEARCH))return
        val window=overlay(getString(R.string.tv_sites_status))
        fun update(){
            if(!window.showing||current.screen!=screen)return
            val responses=catalogResponses(screen)
            val enabled=settings.value.catalog().sites.toSet()
            val rows=responses.installed.map{id->
                val answer=responses.answer(id)
                val description=when{
                    id !in enabled->getString(R.string.catalog_site_disabled)
                    catalogPreferences.siteId.isNotBlank()&&catalogPreferences.siteId!=id->getString(R.string.catalog_site_outside_selection)
                    screen==TvScreen.SEARCH&&current.query.isBlank()->getString(R.string.tv_search_prompt)
                    id !in responses.eligible->getString(R.string.catalog_site_unsupported)
                    else->buildList{
                        answer.counts?.let{count->if(count>0)add(getString(R.string.tv_result_count,count))
                            else if(answer.complete&&answer.failure==null)add(getString(R.string.tv_site_no_results))}
                        if(data.pausedFor(id)>0)add(getString(R.string.catalog_site_paused))
                        else answer.failure?.let{failure->add(when{
                            failure.code!=null->getString(R.string.catalog_site_http,failure.code)
                            failure.kind==FailureKind.TIMEOUT->getString(R.string.catalog_site_timeout)
                            else->getString(R.string.catalog_site_failed)
                        })}
                        if(answer.partial)add(getString(R.string.catalog_site_partial))
                        if(!answer.complete)add(getString(R.string.tv_site_loading))
                    }.joinToString(" · ")
                }
                ClassicRow(id,catalogPluginCode(id),description)
            }
            window.update(rows,actions=listOf(ClassicAction("refresh",getString(R.string.hub_refresh),!feedBusy&&responses.eligible.isNotEmpty()){
                window.close();refreshCatalogScreen()
            }),message=responseSummary(responses)){id->
                if(id in enabled){
                    window.close()
                    if(data.pausedFor(id)>0&&id in responses.eligible)retryCatalogSite(id)else selectSite(id)
                }
            }
        }
        refreshSiteStatus=::update
        val onClosed=window.onClosed
        window.onClosed={if(classicOverlay===window)refreshSiteStatus=null;onClosed?.invoke()}
        update()
    }
    private fun search() {
        classicHeading(if(current.query.isBlank())getString(R.string.tv_search)else getString(R.string.ux_search_title,current.query));gridContainer();addFeedAction()
        if(current.query.isNotBlank()){
            (liveFeeds[TvScreen.SEARCH]?:feeds[TvScreen.SEARCH])?.let(::showFeed)
                ?:status.setText(R.string.tv_loading)
            if(feeds[TvScreen.SEARCH]==null)loadFeed(false)
        }else{
            status.setText(R.string.tv_search_prompt)
            grid?.show(listOf(statusTile(R.string.tv_search_prompt,"search:focus")))
            launchScreen{t->val history=data.searches();if(active(t)&&history.isNotEmpty())grid?.show(history.take(20).map{TvTile("query:$it",it,action="query:$it")})}
        }
    }
    private fun catalogFlow(state:TvNav,site:String,cursors:Map<String,PageCursor> = emptyMap(),query:CatalogQuery=screenQuery(state.screen))=when {
        state.screen==TvScreen.SEARCH->data.searchSite(site,state.query,cursors)
        state.screen.section!=null->data.section(site,checkNotNull(state.screen.section),cursors)
        query==CatalogQuery(query.kind)->data.browseSite(site,query.kind,cursors)
        else->data.filteredBrowse(site,query,cursors)
    }

    private fun retryCatalogSite(id:String){
        if(feedBusy)return
        data.retrySite(id)
        val state=current
        status.setText(R.string.tv_loading)
        fun update(old:UnifiedPage?,page:UnifiedPage):UnifiedPage {
            if(old==null)return page
            val refreshed=id in page.siteCounts
            val remaining=old.items.flatMap{it.alternatives}.filter{!refreshed||it.ref.siteId!=id}
            val cards=remaining+page.items.flatMap{it.alternatives}
            return old.copy(items=shown(ContentIdentity.merge(cards)),failures=old.failures.filter{it.siteId!=id}+page.failures,
                next=(if(refreshed)old.next-id else old.next)+page.next,siteCounts=old.siteCounts+page.siteCounts,
                coverage=old.coverage.filter{it.siteId!=id}+page.coverage)
        }
        launchScreen{token->
            if(state.screen==TvScreen.HOME){
                for(screen in homeScreens.filter{id in eligibleSites(it)}){
                    val query=CatalogQuery(if(screen==TvScreen.SERIES)ContentKind.SERIES else ContentKind.MOVIE)
                    val page=catalogFlow(TvNav(screen),id,query=query).last()
                    if(active(token))homePages[screen]=update(homePages[screen],page)
                }
                if(active(token))showHomeRows()
            }else{
                val result=catalogFlow(state,id).last()
                if(active(token))update(liveFeeds[state.screen]?:feeds[state.screen],result).let{
                    feeds[state.screen]=it;liveFeeds[state.screen]=it;showFeed(it)
                }
            }
        }
    }

    private fun showSuggestions(){
        val input=queryView?:return
        val preferences=settings.value
        val site=preferences.suggestionSite
        val query=TextKey.clean(input.text.toString()).take(100)
        if(!preferences.searchSuggestions||site.isBlank()||query.length<2||!input.hasFocus()||setupShowing||settingsScreen!=null||playback.active)return
        suggestionJob?.cancel()
        suggestionJob=scope.launch{
            val titles=try{data.suggestions(site,query).map(ContentIdentity::displayTitle).filter{it.isNotBlank()}.distinct()}
                catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}
            if(titles.isEmpty()||queryView!==input||!input.hasFocus()||keyboardVisible||
                TextKey.clean(input.text.toString()).take(100)!=query||settingsScreen!=null||playback.active)return@launch
            val panel=overlay(getString(R.string.setup_search_suggestions))
            panel.update(titles.mapIndexed{i,title->ClassicRow(i.toString(),title)}){key->panel.close();submitSearch(titles[key.toInt()])}
        }
    }

    private fun submitSearch(query:String){
        suggestionJob?.cancel()
        keyboardVisible=false
        val q=TextKey.clean(query).take(100)
        if(q.isBlank()){queryView?.requestFocus();return}
        (getSystemService(INPUT_METHOD_SERVICE)as InputMethodManager).hideSoftInputFromWindow(queryView?.windowToken,0)
        if(current.screen!=TvScreen.SEARCH)navigate(TvNav(TvScreen.SEARCH,query=q))
        else if(current.query!=q)render(current.copy(query=q,searchType=SearchType.ALL,searchPage=0))
        launchScreen{data.remember(q)}
    }
    internal fun openFollowing(){
        if(playback.active)return
        settingsScreen?.let{it.dispose();host.removeView(it)};settingsScreen=null
        navigate(TvNav(TvScreen.FOLLOWING))
    }

    private fun showFollowing(){
        classicHeading(getString(R.string.fm_following),false)
        val refresh=button(getString(R.string.catalog_check_followed)){
            launchScreen{token->val followed=data.refreshFollowing(true);if(active(token))showFollowedCards(followed)}
        }
        body.addView(refresh,LinearLayout.LayoutParams(dp(140),dp(32)))
        firstContent=refresh
        gridContainer()
        launchScreen{token->val followed=data.followed();if(active(token))showFollowedCards(followed)}
        refresh.requestFocus()
    }

    private fun showFollowedCards(values:List<SeriesTracking>){
        grid?.show(values.take(TvPolicy.GRID_CARDS).map{record->
            val card=record.card
            val item=UnifiedItem(ContentIdentity.key(card),card,listOf(card))
            TvTile(item.identity,ContentIdentity.displayTitle(card)+if(record.pending.isEmpty())"" else " · "+getString(R.string.fm_new_episodes,record.pending.size),item)
        }.ifEmpty{listOf(statusTile(R.string.catalog_follow_no_results,"following:empty"))})
    }

    private fun library() {
        classicHeading(getString(if(current.history)R.string.tv_history else R.string.tv_my_list),false)
        gridContainer();showLibrary()
    }

    private fun showLibrary() {
        body.findViewWithTag<View>("tab:list")?.isSelected=!current.history
        body.findViewWithTag<View>("tab:history")?.isSelected=current.history
        val state=current
        launchScreen{token->
            val records=data.recordsPage(!state.history,state.libraryPage*60,61)
            if(active(token)&&current.history==state.history&&current.libraryPage==state.libraryPage){
                val visible=records.take(60)
                val ordered=when(classicSort){ClassicSort.DEFAULT->visible;ClassicSort.NEWEST->visible.sortedByDescending{it.card.year?:0}
                    ClassicSort.RATING->visible.sortedByDescending{it.card.imdb?:0.0};ClassicSort.TITLE->visible.sortedBy{TextKey.fold(it.card.title)}}
                val tiles=buildList{
                    if(state.libraryPage>0)add(TvTile("library:previous",getString(R.string.tv_previous),action="library:previous"))
                    addAll(ordered.map(::libraryTile))
                    if(records.size>60)add(TvTile("library:next",getString(R.string.tv_more),action="library:next"))
                }
                grid?.show(tiles.ifEmpty{listOf(statusTile(R.string.tv_empty_library,"movies"))})
            }
        }
        status.text=getString(if(current.history)R.string.tv_history else R.string.tv_my_list)
    }
    private fun open(item:UnifiedItem){
        if(settings.value.hideAdult&&AdultContent.blocked(item)){Toast.makeText(this,R.string.settings_filtered,Toast.LENGTH_LONG).show();return}
        if(item.card.ref.kind==ContentKind.EPISODE){requestEpisode(item);return}
        if(item.card.ref.kind==ContentKind.COLLECTION)collectionPage=0
        if(current.item?.card?.ref?.kind!=ContentKind.COLLECTION)collectionContext=null
        navigate(TvNav(TvScreen.DETAIL,item),true)
    }
    private fun detail(){
        status.setText(R.string.tv_loading)
        showDetailStatus()
        val item=current.item?:return
        launchScreen{token->
            val detail=data.detail(item.card)
            val unified=data.work(detail.card)
            seriesWatch=if(detail.card.ref.kind==ContentKind.SERIES)data.tracking(detail.card)else null
            library=data.records()
            if(active(token)){
                val display=if(settings.value.merge&&settings.value.matchingMode==MatchingMode.STRICT)
                    CatalogPresentation.project(listOf(unified),settings.value.catalog()).firstOrNull{group->group.alternatives.any{it.ref.id==detail.card.ref.id}}
                else unified
                current=current.copy(item=(display?:unified.copy(alternatives=listOf(detail.card))).copy(card=detail.card))
                detailValue=detail;showDetail(detail)
            }
        }
    }
    private fun showDetailStatus(error:Throwable?=null){
        val card=current.item?.card?:return
        val retainPanelFocus=body.hasFocus()||currentFocus==null
        supportFragmentManager.findFragmentById(R.id.tv_content)?.let{supportFragmentManager.beginTransaction().remove(it).commitNow()}
        rows=null;grid=null;episodeGrid=null
        while(body.childCount>1)body.removeViewAt(1)
        val code=(error as? DataFailure)?.httpCode
        val message=when{
            error==null->getString(R.string.detail_loading_hint)
            code!=null->getString(R.string.detail_load_http,code)
            else->getString(R.string.detail_load_failed_hint)
        }
        val panel=DetailStatusView(this,ContentIdentity.displayTitle(card),error!=null,message,
            retry={render(current)},back={onBackPressed()})
        body.addView(panel,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(24)})
        firstContent=panel.primary
        if(error!=null&&retainPanelFocus){
            val previousFocus=currentFocus
            panel.post{if(panel.parent===body&&current.screen==TvScreen.DETAIL&&
                (currentFocus===previousFocus||currentFocus==null))panel.primary.requestFocus()}
        }
        if(error!=null){status.setText(R.string.detail_load_failed)
            if(app.filmmerkezi.tv.BuildConfig.DEBUG||app.filmmerkezi.tv.BuildConfig.APPLICATION_ID.endsWith(".qa"))android.util.Log.w("FilmDetail","detail failed ${card.ref.siteId}",error)}
    }
    private fun showDetail(detail:Detail){
        if(current.screen!=TvScreen.DETAIL)return
        if(detail.card.ref.kind==ContentKind.COLLECTION){showCollectionDetail(detail);return}
        supportFragmentManager.findFragmentById(R.id.tv_content)?.let{supportFragmentManager.beginTransaction().remove(it).commitNow()}
        rows=null;grid=null;episodeGrid=null
        while(body.childCount>1)body.removeViewAt(1)
        val seriesDetail=detail.card.ref.kind==ContentKind.SERIES
        unnumberedValues=emptyList();unnumberedNext=null;unnumberedMode=false
        if(!seriesDetail)episodeValues=emptyList()
        applySeriesCatalog=null;declaredSeasons=detail.seasons
        if(seriesDetail)episodeValues=detail.episodes.map{it.copy(card=it.card.copy(seriesRef=it.series))}
        val back=FrameLayout(this)
        back.addView(button(getString(R.string.classic_back)){onBackPressed()}.also(ClassicDirections::standalone),FrameLayout.LayoutParams(dp(57),dp(31)).apply{topMargin=dp(14)})
        back.addView(ClassicUi.text(this,"",10f,ClassicUi.gold).apply{id=R.id.fm_detail_progress;gravity=Gravity.CENTER_VERTICAL},FrameLayout.LayoutParams(dp(680),dp(31),Gravity.RIGHT).apply{topMargin=dp(14)})
        body.addView(back,LinearLayout.LayoutParams(-1,dp(59)))
        val top=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        val poster=ImageView(this).apply{scaleType=ImageView.ScaleType.CENTER_CROP;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background=ClassicUi.shape(this@TvActivity,0xFF1D2B3D.toInt(),5f);clipToOutline=true}
        detailImage=poster
        val artWidth=if(seriesDetail)102 else 175;val artHeight=if(seriesDetail)145 else 249
        top.addView(poster,LinearLayout.LayoutParams(dp(artWidth),dp(artHeight)).apply{marginEnd=dp(if(seriesDetail)18 else 22)})
        Posters.load(poster,detail.card,dp(artWidth),dp(artHeight))
        val copy=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(0,dp(4),0,0)}
        copy.addView(ClassicUi.text(this,getString(if(seriesDetail)R.string.classic_series else R.string.classic_movie),9f,ClassicUi.gold).apply{letterSpacing=0.12f},LinearLayout.LayoutParams(-1,dp(17)))
        copy.addView(ClassicUi.text(this,ContentIdentity.displayTitle(detail.card),if(seriesDetail)18f else 23f,bold=true).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END})
        val durationText=TvPolicy.durationMinutes(detail.duration)?.let{getString(R.string.tv_duration_minutes,it)}?:detail.duration
        copy.addView(ClassicUi.text(this,listOfNotNull(detail.card.year?.toString(),durationText.takeIf{it.isNotBlank()&&it!="0"},detail.card.imdb?.let{"IMDb "+it},detail.card.language.takeIf{it.isNotBlank()}).joinToString(" · "),12f,ClassicUi.gold),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(if(seriesDetail)6 else 9)})
        copy.addView(ClassicUi.text(this,detail.genres.joinToString(" / "),12f,0xFFA5B7CE.toInt()).apply{maxLines=2},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(if(seriesDetail)6 else 9)})
        val controls=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        val record=library.firstOrNull{it.identity==ContentIdentity.key(detail.card)||ContentIdentity.equivalent(it.card,detail.card)}
        val progress=if(seriesDetail)TvPolicy.continuing(library).firstOrNull{it.card.seriesIdentity==ContentIdentity.key(detail.card)}else record
        val resume=progress?.positionMs?.takeIf{it>=10000&&(progress.durationMs<=0||it<progress.durationMs*95/100)}?:0
        val play=ClassicUi.button(this,if(resume>0)"▶ "+getString(R.string.tv_resume,time(resume))else getString(R.string.classic_watch),R.id.tv_play_action,goldFill=seriesDetail){
            if(seriesDetail){
                val episode=progress?.card?:episodeValues.firstOrNull{it.number.season==current.season}?.card?:episodeValues.firstOrNull()?.card?:unnumberedValues.firstOrNull()
                if(episode==null)status.setText(R.string.series_no_episode_links)
                else requestEpisode(episodeItem(episode))
            }else requestStart(detail)
        }
        controls.addView(play,LinearLayout.LayoutParams(-2,dp(31)));firstContent=play
        var listed=record?.listed==true
        val save=button(getString(if(listed)R.string.tv_remove else R.string.tv_add),R.id.tv_list_action){}
        save.setOnClickListener{
            save.isEnabled=false;val wanted=!listed
            launchScreen{t->try{data.update(detail.card,listed=wanted);library=data.records();if(active(t)){listed=wanted;save.setText(if(listed)R.string.tv_remove else R.string.tv_add)}}
                catch(e:CancellationException){throw e}catch(e:Exception){if(active(t))status.setText(R.string.tv_save_error)}finally{if(active(t))save.isEnabled=true}}
        }
        controls.addView(save,LinearLayout.LayoutParams(-2,dp(31)).apply{marginStart=dp(8)})
        if(seriesDetail)controls.addView(button(getString(R.string.classic_operations)){seriesOperations(detail)},LinearLayout.LayoutParams(-2,dp(31)).apply{marginStart=dp(8)})
        val item=current.item?:UnifiedItem(ContentIdentity.key(detail.card),detail.card,listOf(detail.card))
        controls.addView(button(getString(R.string.classic_sites_count,item.alternatives.filter{Sites.isInstalled(it.ref.siteId)}.map{it.ref.siteId}.distinct().size),R.id.fm_detail_sites){chooseProvider(current.item?:item)},LinearLayout.LayoutParams(-2,dp(31)).apply{marginStart=dp(8)})
        ClassicDirections.horizontal(controls)

        copy.addView(controls,LinearLayout.LayoutParams(-1,dp(31)).apply{topMargin=dp(10)})
        val secondary=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        secondary.addView(button(getString(R.string.pool_find_sites),R.id.fm_find_sites){findOtherSites()},LinearLayout.LayoutParams(-2,dp(29)))
        if(seriesDetail)secondary.addView(button(getString(if(seriesWatch?.following==true)R.string.fm_unfollow else R.string.fm_follow),R.id.fm_follow_series){
            launchScreen{t->data.follow(detail.card,episodeValues,seriesWatch?.following!=true);seriesWatch=data.tracking(detail.card);if(active(t))showDetail(detail)}
        },LinearLayout.LayoutParams(-2,dp(29)).apply{marginStart=dp(8)})
        if(settings.value.merge&&settings.value.matchingMode==MatchingMode.FLEXIBLE){
            val candidates=CatalogPresentation.possible(detail.card,feeds.values.flatMap{it.items}+homePages.values.flatMap{it.items})
            if(candidates.isNotEmpty())secondary.addView(button(getString(R.string.catalog_possible_matches)){
                val panel=overlay(getString(R.string.catalog_possible_matches))
                panel.update(candidates.mapIndexed{i,c->ClassicRow(i.toString(),ContentIdentity.displayTitle(c.card),catalogPluginCode(c.card.ref.siteId))}){
                    panel.close();open(candidates[it.toInt()])
                }
            },LinearLayout.LayoutParams(-2,dp(29)).apply{marginStart=dp(8)})
        }
        copy.addView(secondary,LinearLayout.LayoutParams(-1,dp(29)).apply{topMargin=dp(8)})
        ClassicDirections.horizontal(secondary)
        if(!seriesDetail){
            collectionContext?.let{(collection,index)->
                val actions=LinearLayout(this)
                if(index>0)actions.addView(button(getString(R.string.fm_previous_member)){openCollectionMember(collection,index-1)},LinearLayout.LayoutParams(-2,dp(28)))
                if(index+1<collection.collectionItems.size)actions.addView(button(getString(R.string.fm_next_member)){openCollectionMember(collection,index+1)},LinearLayout.LayoutParams(-2,dp(28)))
                copy.addView(actions)
            }
            copy.addView(ClassicUi.text(this,detail.description.ifBlank{getString(R.string.tv_no_description)},13.5f,0xFFC4CFDD.toInt()).apply{maxLines=4;ellipsize=android.text.TextUtils.TruncateAt.END;setLineSpacing(dp(4).toFloat(),1f)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(16)})
            copy.addView(button(getString(R.string.classic_read_more)){showFullText(ContentIdentity.displayTitle(detail.card),detail.description.ifBlank{getString(R.string.tv_no_description)})}.also(ClassicDirections::standalone),LinearLayout.LayoutParams(-2,dp(31)).apply{topMargin=dp(10)})
        }else copy.addView(button(getString(R.string.classic_cast)){showFullText(getString(R.string.classic_cast),detail.cast.joinToString("\n").ifBlank{getString(R.string.classic_no_cast)})}.also(ClassicDirections::standalone),LinearLayout.LayoutParams(-2,dp(31)).apply{topMargin=dp(6)})
        if(seriesDetail)top.addView(ScrollView(this).apply{addView(copy)},LinearLayout.LayoutParams(0,-1,1f))else top.addView(copy,LinearLayout.LayoutParams(0,-2,1f))
        if(seriesDetail)body.addView(top,LinearLayout.LayoutParams(-1,dp(199)))
        else body.addView(ScrollView(this).apply{isFillViewport=false;addView(top)},LinearLayout.LayoutParams(-1,0,1f))
        play.requestFocus();status.text=""
        if(seriesDetail){
            val watched=episodeValues.count{e->seriesWatch?.marks?.get(e.number.trackingKey())?:library.any{it.card.seriesIdentity==ContentIdentity.key(detail.card)&&it.card.episodeNumber==e.number&&it.durationMs>0&&it.positionMs>=it.durationMs*95/100}}
            val summary=ClassicUi.text(this,getString(R.string.classic_episode_progress,watched,episodeValues.size),12f,ClassicUi.gold)
            body.addView(summary,LinearLayout.LayoutParams(-1,dp(22)).apply{marginStart=dp(120)})
            body.addView(ClassicUi.text(this,getString(R.string.classic_episodes),15.5f,bold=true),LinearLayout.LayoutParams(-1,dp(27)))
            val seasons=SeasonButtons(this).apply{id=R.id.tv_season;down={episodeGrid?.focusContent()}}
            body.addView(seasons,LinearLayout.LayoutParams(-1,dp(28)).apply{bottomMargin=dp(9)})
            body.addView(FrameLayout(this).apply{id=R.id.tv_content},LinearLayout.LayoutParams(-1,0,1f))
            episodeGrid=ClassicEpisodeGridFragment().also{f->f.click=::tileClick;f.options=::episodeOptions
                supportFragmentManager.beginTransaction().replace(R.id.tv_content,f).commitNow()}
            // An archive may initially contain only the newest season. That automatic
            // provisional choice must not masquerade as a user's saved season choice.
            var requestedSeason=current.season
            fun updateSeasons(){
                val numbers=(declaredSeasons+episodeValues.map{it.number.season}+if(unnumberedMode)listOf(1)else emptyList()).distinct().sorted()
                val chosen=requestedSeason.takeIf{it in numbers}?:episodeValues.map{it.number.season}.filter{it>0}.minOrNull()?:numbers.firstOrNull()?:1
                current=current.copy(season=chosen,episodePage=if(current.season==chosen)current.episodePage else 0)
                seasons.continuousEpisodes=unnumberedMode||Sites.continuousArchive(detail.card.ref.siteId)
                seasons.bind(numbers,chosen)
                seasons.select={n->
                    if(current.season!=n){requestedSeason=n;current=current.copy(season=n,episodePage=0)};showEpisodes()
                }
                val updatedWatched=episodeValues.count{e->seriesWatch?.marks?.get(e.number.trackingKey())?:library.any{it.card.seriesIdentity==ContentIdentity.key(detail.card)&&it.card.episodeNumber==e.number&&it.durationMs>0&&it.positionMs>=it.durationMs*95/100}}
                summary.text=getString(R.string.classic_episode_progress,updatedWatched,if(unnumberedMode)unnumberedValues.size else episodeValues.size);showEpisodes()
            }
            episodeBusy=true;updateSeasons()
            applySeriesCatalog={catalog->episodeValues=catalog.episodes.map{it.copy(card=it.card.copy(seriesRef=it.series))};declaredSeasons=catalog.seasons;detailValue=detail.copy(episodes=episodeValues,seasons=declaredSeasons);episodeBusy=false;updateSeasons()
                val info=listOfNotNull(catalog.failures.size.takeIf{it>0}?.let{getString(R.string.series_incomplete_sites,it)},catalog.unverifiedParts.takeIf{it>0}?.let{getString(R.string.series_unverified_parts,it)}).joinToString(" · ")
                status.text=info;findViewById<TextView>(R.id.fm_detail_progress)?.text=info}
            launchScreen{t->try{val catalog=data.episodeCatalog(detail.card);val tracking=data.tracking(detail.card)
                val siteId=detail.card.ref.siteId
                val named=if(Sites.supportsUnnumberedArchives(siteId)&&catalog.episodes.isEmpty())
                    data.unnumberedEpisodes(detail.card).takeIf{it.cards.isNotEmpty()||Sites.continuousArchive(siteId)}else null
                if(active(t)){unnumberedMode=named!=null;unnumberedValues=named?.cards.orEmpty();unnumberedNext=named?.next;seriesWatch=tracking;applySeriesCatalog?.invoke(catalog)}}
                catch(e:CancellationException){throw e}catch(e:Exception){if(active(t)){episodeBusy=false;status.setText(R.string.tv_episodes_failed);showEpisodes()}}}
        }
    }
    private fun showFullText(title:String,value:String){
        val scroll=ScrollView(this);scroll.addView(ClassicUi.text(this,value,13.5f).apply{setPadding(dp(20),dp(16),dp(20),dp(16));isFocusable=true})
        dialog=ClassicDialog.Builder(this).setTitle(title).setView(scroll).setPositiveButton(R.string.tv_back,null).create().also{it.show()}
    }
    private fun seriesOperations(detail:Detail){
        val labels=arrayOf(getString(R.string.tv_add),getString(R.string.classic_reload_episodes),getString(R.string.fm_season_watched),getString(R.string.fm_season_unwatched),getString(R.string.fm_clear_new),getString(R.string.tv_history))
        val actions=if(unnumberedMode)listOf(0,1,5)else labels.indices.toList()
        dialog=ClassicDialog.Builder(this).setTitle(R.string.classic_operations)
        .setItems(actions.map{labels[it]}.toTypedArray()){_,index->val i=actions[index]
            when(i){0->findViewById<View>(R.id.tv_list_action)?.performClick();1->{services.trim();render(current)};2,3->launchScreen{t->data.markEpisodes(detail.card,episodeValues.filter{it.number.season==current.season}.map{it.number},i==2);seriesWatch=data.tracking(detail.card);if(active(t))showDetail(detail)}
                4->launchScreen{t->data.clearNew(detail.card);seriesWatch=data.tracking(detail.card);if(active(t))showDetail(detail)};5->navigate(TvNav(TvScreen.HISTORY,history=true),true)}
        }.setNegativeButton(R.string.tv_cancel,null).create().also{it.show()}}
    private fun episodeOptions(tile:TvTile){
        val card=tile.item?.card?:return;val parent=detailValue?.card?:return;val number=card.episodeNumber
        val watched=number?.let{seriesWatch?.marks?.get(it.trackingKey())}==true
        val actions=buildList{add(getString(R.string.classic_watch));add(getString(R.string.classic_episode_restart));if(number!=null)add(getString(if(watched)R.string.fm_unwatched else R.string.fm_watched))}.toTypedArray()
        dialog=ClassicDialog.Builder(this).setTitle(tile.label).setItems(actions){_,i->
            when(i){0->tileClick(tile);1->requestEpisode(checkNotNull(tile.item),true)
                2->if(number!=null)launchScreen{t->data.markEpisodes(parent,listOf(number),!watched);seriesWatch=data.tracking(parent);if(active(t))detailValue?.let(::showDetail)}}
        }.setNegativeButton(R.string.tv_cancel,null).create().also{it.show()}
    }
    private fun episodeLabel(number:EpisodeNumber,continuous:Boolean=false)=if(continuous)getString(R.string.continuous_episode_title,number.number)else if(number.season==0)getString(R.string.catalog_special_number,number.number)
        else getString(R.string.classic_episode_title,number.season,number.number)

    private fun showEpisodes(){
        if(unnumberedMode){
            val offset=current.episodePage*TvPolicy.EPISODE_PAGE
            val values=buildList{
                if(offset>0)add(TvTile("episodes:previous",getString(R.string.tv_previous_episodes),action="episodes:previous"))
                addAll(unnumberedValues.drop(offset).take(TvPolicy.EPISODE_PAGE).map{card->TvTile(card.ref.id,card.title,UnifiedItem(ContentIdentity.key(card),card,listOf(card)))})
                if(unnumberedValues.size>offset+TvPolicy.EPISODE_PAGE||unnumberedNext!=null)add(TvTile("episodes:next",getString(R.string.tv_more_episodes),action="episodes:next"))
                if(isEmpty())add(statusTile(if(episodeBusy)R.string.tv_loading else R.string.series_no_episode_links,"episodes:retry"))
            }
            episodeGrid?.show(values)
            if(!playback.active&&pendingCheckpoint==null&&!entryBusy&&ui.visibility==View.VISIBLE)returnEpisodeKey?.let{key->
                if(values.any{it.key==key}){episodeGrid?.restore(key);returnEpisodeKey=null}
            }
            return
        }
        val season=episodeValues.filter{it.number.season==current.season}.sortedBy{it.number.number}
        val page=current.episodePage.coerceIn(0,((season.size-1).coerceAtLeast(0))/TvPolicy.EPISODE_PAGE)
        if(page!=current.episodePage)current=current.copy(episodePage=page)
        val offset=page*TvPolicy.EPISODE_PAGE
        val values=buildList{
            if(offset>0)add(TvTile("episodes:previous",getString(R.string.tv_previous_episodes),action="episodes:previous"))
            addAll(season.drop(offset).take(TvPolicy.EPISODE_PAGE).map{e->TvTile(e.card.ref.id,(if(seriesWatch?.marks?.get(e.number.trackingKey())==true)"✓ "else "")+episodeLabel(e.number,Sites.continuousArchive(e.card.ref.siteId)),UnifiedItem(ContentIdentity.key(e.card),e.card,(listOf(e.card)+e.alternatives).distinctBy{SeriesIdentity.sourceKey(it)}))})
            if(season.size>offset+TvPolicy.EPISODE_PAGE)add(TvTile("episodes:next",getString(R.string.tv_more_episodes),action="episodes:next"))
            if(isEmpty())add(statusTile(if(episodeBusy)R.string.tv_loading else R.string.series_no_episode_links,"episodes:retry"))
        };episodeGrid?.show(values)
        if(!playback.active&&pendingCheckpoint==null&&!entryBusy&&ui.visibility==View.VISIBLE)returnEpisodeKey?.let{key->
            if(values.any{it.key==key}){episodeGrid?.restore(key);returnEpisodeKey=null}
        }
    }
    private fun chooseProvider(item:UnifiedItem){
        val window=overlay(getString(R.string.ux_watch_site),origin=findViewById(R.id.fm_detail_sites));providerOverlay=window;updateProviders()
    }
    private var providerOverlay:ClassicOverlay?=null
    private fun updateProviders(){val window=providerOverlay?.takeIf{it.showing}?:return;val item=current.item?:return
        window.update(item.alternatives.filter{Sites.isInstalled(it.ref.siteId)}.map{c->ClassicRow(c.ref.id,catalogPluginCode(c.ref.siteId)+" · "+ContentIdentity.displayTitle(c),listOfNotNull(c.sourceSeason?.let{getString(R.string.tv_season,it)},c.language.takeIf{it.isNotBlank()}).joinToString(" · "),c.ref.id==item.card.ref.id)},
            listOf(ClassicAction("find",getString(R.string.pool_find_sites)){findOtherSites()}),findViewById<TextView>(R.id.fm_detail_progress)?.text?.toString().orEmpty()){id->
                item.alternatives.firstOrNull{it.ref.id==id}?.let{c->window.close();current=current.copy(item=item.copy(card=c));detailValue=null;render(current)}
            }
    }
    private fun findOtherSites(){
        val detail=detailValue?:return
        launchScreen{token->data.discoverAlternatives(detail.card,true).collect{found->if(active(token)){
            current=current.copy(item=found.item.copy(card=detail.card))
            findViewById<Button>(R.id.fm_detail_sites)?.text=getString(R.string.classic_sites_count,found.item.alternatives.filter{Sites.isInstalled(it.ref.siteId)}.map{it.ref.siteId}.distinct().size)
            findViewById<TextView>(R.id.fm_detail_progress)?.text=getString(R.string.fm_alternatives_progress,found.completed,found.total,found.item.alternatives.map{it.ref.siteId}.distinct().size,found.failures.size)
            updateProviders()
            if(!found.running&&detail.card.ref.kind==ContentKind.SERIES){val catalog=data.episodeCatalog(detail.card);if(active(token))applySeriesCatalog?.invoke(catalog)}
        }}}
    }
    private suspend fun backgroundGate(){
        while(playback.active&&playback.player?.let{it.playbackState==androidx.media3.common.Player.STATE_BUFFERING}==true)delay(250)
    }
    private fun startSourceUpdates(card:Card,initial:List<SourceOption>,revision:Int,force:Boolean=false){
        sourcePoolJob?.cancel()
        if(playback.active&&playbackHasFrame&&!explicitSourceScan&&
            (settings.value.sourceScan!=app.filmmerkezi.tv.settings.SourceScanProfile.BACKUP||preparedBackup))return
        sourcePoolJob=scope.launch{try{
            val episode=sourceEpisode?.takeIf{it.card.ref.id==card.ref.id}
            val updates=if(force)data.refreshSourcePool(card,episode,initial,playerPreferences.crossSiteSources,::backgroundGate)
                else if(episode!=null)data.episodeSourcePool(episode,playerPreferences.crossSiteSources,::backgroundGate)
                else data.sourcePool(card,initial,playerPreferences.crossSiteSources,::backgroundGate)
            updates.collect{pool->
                if(revision!=sourceRevision)return@collect
                sourceState.value=pool.withResolutionFailures(sourceResolutionFailures)
                pool.options.forEach{sourceOptions[it.id]=it}
                if(playback.active){playback.appendCandidates(pool.options.filter{it.state==OptionState.AVAILABLE}.map(::candidate),pool.pending);playerControls?.sourcesChanged(pool.pending);planBackup()}
                else {status.text=pool.progress.ifBlank{getString(R.string.pool_searching)};playerNotice?.text=status.text;findViewById<TextView>(R.id.fm_detail_progress)?.text=status.text;initialSourceDetail?.let{drawInitialSources(it,initialSourceResume)}}
            }
        }catch(e:CancellationException){throw e}catch(e:Exception){if(revision==sourceRevision){sourceState.value=sourceState.value.copy(pending=false,progress=e.message.orEmpty());if(playback.active)playback.appendCandidates(emptyList(),false)}}}
    }
    private fun scanSources(force:Boolean){
        val card=playingCard?:return
        explicitSourceScan=true
        if(force){primedSources.clear();sourceResolutionFailures.clear()}
        startSourceUpdates(card,sourceOptions.values.toList(),sourceRevision,force)
    }

    private fun planBackup(){
        if(!playback.active||!playbackHasFrame||explicitSourceScan)return
        val profile=settings.value.sourceScan
        if(profile!=app.filmmerkezi.tv.settings.SourceScanProfile.BACKUP||!settings.value.automaticSources){
            sourcePoolJob?.cancel();sourceState.value=sourceState.value.copy(pending=false)
            playback.appendCandidates(emptyList(),false)
            return
        }
        if(preparedBackup)return
        val current=playback.sourceEntries().firstOrNull{it.selected}?.id?:return
        val candidate=sourceOptions.values.firstOrNull{it.id!=current&&it.state==OptionState.AVAILABLE&&!usesBrowser(it)&&
            (playerPreferences.crossSiteSources||it.content.siteId==current.substringBefore('|'))}?:return
        preparedBackup=true
        sourcePoolJob?.cancel();sourceState.value=sourceState.value.copy(pending=false)
        playback.appendCandidates(emptyList(),false)
        val revision=sourceRevision
        backupJob=scope.launch{
            try{
                backgroundGate()
                val resolved=withTimeoutOrNull(15_000){data.resolve(candidate)}
                if(revision==sourceRevision&&resolved!=null&&playback.sourceEntries().none{it.id==candidate.id&&it.selected})primedSources[candidate.id]=resolved
            }catch(e:CancellationException){throw e}catch(_:Exception){}
        }
    }

    private fun chooseSource(detail:Detail,resume:Long){
        cancelSources();sourceOptions.clear();primedSources.clear();sourceResolutionFailures.clear()
        initialSourceResume=resume
        val revision=sourceRevision
        sourceState.value=SourcePool(detail.options.map{it.scoped()},sourceEpisode!=null||playerPreferences.crossSiteSources)
        sourceState.value.options.forEach{sourceOptions[it.id]=it}
        startSourceUpdates(detail.card,detail.options,revision)
        if(!playerPreferences.automaticSources){showInitialSources(detail,resume);return}
        status.setText(R.string.pool_searching);playerNotice?.setText(R.string.pool_searching)
        sourceStartJob=scope.launch{
            try{
                val priority=sourceLanguagePriority(detail.card)
                val ready=FirstReadySource.await(sourceState,onFailure={option,error->
                    if(revision==sourceRevision) {
                        sourceResolutionFailures[option.id]=sourceFailureText(this@TvActivity,error)
                        sourceState.value=sourceState.value.withResolutionFailures(sourceResolutionFailures)
                    }
                },priority=priority){resolveSource(it)}
                if(revision!=sourceRevision||!foreground)return@launch
                primedSources[ready.first.id]=ready.second
                val options=listOf(ready.first)+sourceState.value.options.filter{it.id!=ready.first.id&&it.state==OptionState.AVAILABLE}
                play(detail.card,options,resume);playback.appendCandidates(emptyList(),sourceState.value.pending)
            }catch(e:CancellationException){if(e !is TimeoutCancellationException)throw e;if(revision==sourceRevision){sourceProblem(getString(R.string.fm_start_timeout));showInitialSources(detail,resume)}}
            catch(e:Exception){if(revision==sourceRevision){sourceProblem(sourceFailureText(this@TvActivity,e));showInitialSources(detail,resume)}}
        }
        sourceDeadlineJob=scope.launch{delay(60000);if(revision==sourceRevision&&playback.active&&!playback.snapshot().optBoolean("firstFrame")){
            sourceStartJob?.cancel();playerNotice?.text=getString(R.string.fm_start_timeout);playerControls?.openSources()
        }}
    }
    private suspend fun sourceLanguagePriority(card:Card):(SourceOption)->Int {
        val general=settings.value.player
        val effective=data.playbackPreferences(card).apply(general)
        val preferTurkish=!effective.sourceAudio&&app.filmmerkezi.tv.PlaybackPreferencePolicy.matches(effective.audio,"tr")
        return {option->if(preferTurkish)app.filmmerkezi.tv.PlaybackPreferencePolicy.turkishSourcePriority(option.label.substringAfter(" · "))else 0}
    }
    private fun sourceProblem(message:String){
        status.text=message;findViewById<TextView>(R.id.fm_detail_progress)?.text=message
        Toast.makeText(this,message.take(160),Toast.LENGTH_LONG).show()
    }
    private fun showInitialSources(detail:Detail,resume:Long){
        initialSourceDetail=detail;initialSourceResume=resume
        overlay(getString(R.string.ux_sources),true,back=::cancelEntry)
        drawInitialSources(detail,resume)
    }
    private fun sourceRows(pool:SourcePool):List<ClassicRow> = buildList {
        pool.options.groupBy{it.content.siteId}.forEach{(site,options)->
            add(ClassicRow("header:$site",catalogPluginCode(site),header=true))
            options.forEach{o->add(ClassicRow(o.id,o.label,o.reason.ifBlank{getString(if(o.state==OptionState.AVAILABLE)R.string.ux_untried else R.string.tv_no_source)},enabled=o.state==OptionState.AVAILABLE))}
        }
        pool.errors.forEachIndexed{i,e->add(ClassicRow("error:$i:${e.siteId}",catalogPluginCode(e.siteId),
            sourceFailureText(this@TvActivity,e.kind,e.code),enabled=false))}
    }
    private fun drawInitialSources(detail:Detail,resume:Long){
        val pool=sourceState.value
        val browserOption = pool.options.firstOrNull { option ->
            option.extractor == "lider-playerjs" && option.content.kind == ContentKind.EPISODE &&
                Sites.embeddedPlayback(option.content.siteId)?.let { it.interactive && it.acceptsPlayer(option.content.pageUrl) } == true
        }
        val actions = buildList {
            if (browserOption != null) add(ClassicAction("browser", getString(R.string.tv_interactive_browser_open)) {
                startInteractiveEpisode(detail, browserOption, resume)
            })
            if (!pool.pending) add(ClassicAction("retry", getString(R.string.tv_retry)) { chooseSource(detail, resume) })
        }
        classicOverlay?.update(sourceRows(pool),
            actions=actions,
            message=pool.progress){id->
            val option=sourceState.value.options.firstOrNull{it.id==id&&it.state==OptionState.AVAILABLE}?:return@update
            initialSourceDetail=null;classicOverlay?.close();sourceStartJob?.cancel()
            sourceStartJob=scope.launch{play(detail.card,listOf(option)+sourceState.value.options.filter{it.id!=id&&it.state==OptionState.AVAILABLE},resume)}
        }
    }

    private fun startInteractiveEpisode(detail: Detail, option: SourceOption, resume: Long) {
        val site = option.content.siteId
        val policy = Sites.embeddedPlayback(site)?.takeIf { it.interactive } ?: return
        val revision = sourceRevision
        initialSourceDetail = null
        classicOverlay?.close()
        sourceStartJob?.cancel()
        sourceStartJob = scope.launch {
            try {
                data.checkSourceAllowed(option)
                val source = InteractiveEpisodePlayback.resolve(this@TvActivity, option.copy(url = option.content.pageUrl), policy)
                if (!foreground || revision != sourceRevision) return@launch
                if (source == null) {
                    showInitialSources(detail, resume)
                    return@launch
                }
                data.checkSourceAllowed(option)
                if (Sites.embeddedPlayback(site) != policy || !foreground || revision != sourceRevision) return@launch
                primedSources[option.id] = source
                play(detail.card, listOf(option) + sourceState.value.options.filter {
                    it.id != option.id && it.state == OptionState.AVAILABLE
                }, resume)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (foreground && revision == sourceRevision) {
                    val message = when (error) {
                        is InteractiveEpisodePlayback.BrowserUpdateRequired -> getString(R.string.tv_interactive_browser_update)
                        is InteractiveEpisodePlayback.PlaylistNotReady -> getString(if (error.foundCandidate)
                            R.string.tv_interactive_playlist_unreachable else R.string.tv_interactive_playlist_missing)
                        else -> sourceFailureText(this@TvActivity, error)
                    }
                    sourceProblem(message)
                    showInitialSources(detail, resume)
                }
            }
        }
    }
    private fun ensurePlayerView(){
        if(playerView!=null)return
        val root=FrameLayout(this).apply{setBackgroundColor(Color.BLACK)}
        playerView=(layoutInflater.inflate(R.layout.tv_player,root,false)as PlayerView).apply{
            setBackgroundColor(Color.BLACK);setControllerAnimationEnabled(false)
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener{visible->subtitleAppearance?.controls(visible==View.VISIBLE)})
        }
        subtitleAppearance=SubtitleAppearance(playerView!!).also{it.apply(playbackOverrides.apply(settings.value.player));it.bind(playback.player)}
        root.addView(playerView,FrameLayout.LayoutParams(-1,-1))
        playerControls=TvPlayerControls(this,playerView!!,playback,playerPreferences,::sourceSettingsChanged,::requestExit,::changeEpisode,
            {sourceState.value},::rememberTrack,{sleepMinutes},::setSleep,{subtitleAppearance?.seeking(it)},{showSettings()},::resetContentPreferences,
            onSourcesOpened={
                if(settings.value.sourceScan!=app.filmmerkezi.tv.settings.SourceScanProfile.SELECTED&&!explicitSourceScan)scanSources(false)
            },onRefreshSources={scanSources(true)},openEpisodes=::openPlayerEpisodes,
            hasEpisodes={playingCard?.ref?.kind==ContentKind.EPISODE},
            playbackIdentity={playingCard?.let(ContentIdentity::key).orEmpty()},subtitles={subtitleAppearance})
        playerNotice=text("",15f).apply{setBackgroundColor(0xA0090B10.toInt());setPadding(dp(12),dp(6),dp(12),dp(6))}
        root.addView(playerNotice,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.START))
        host.addView(root,0,FrameLayout.LayoutParams(-1,-1))
    }
    private fun episodeItem(card:Card):UnifiedItem {
        val row=episodeValues.firstOrNull{it.card.ref.id==card.ref.id||it.number==card.episodeNumber}
        return UnifiedItem(ContentIdentity.key(card),card,(listOf(card)+row?.alternatives.orEmpty()).distinctBy(SeriesIdentity::sourceKey))
    }
    private fun requestEpisode(item:UnifiedItem,restart:Boolean=false){
        val parent=detailValue?.card?.takeIf{it.ref.kind==ContentKind.SERIES&&current.screen==TvScreen.DETAIL&&current.item?.card?.ref?.id==it.ref.id&&
            (episodeValues.any{e->SeriesIdentity.sourceKey(e.card)==SeriesIdentity.sourceKey(item.card)}||unnumberedValues.any{it.ref.id==item.card.ref.id})}
        val card=item.card.copy(seriesRef=item.card.seriesRef?:parent?.ref,
            seriesIdentity=item.card.seriesIdentity.ifBlank{parent?.let{current.item?.identity?:ContentIdentity.key(it)}.orEmpty()})
        val episode=item.copy(card=card,alternatives=item.alternatives.map{if(SeriesIdentity.sourceKey(it)==SeriesIdentity.sourceKey(card))card else it})
        if(current.screen==TvScreen.DETAIL&&parent!=null)returnEpisodeKey=card.ref.id
        requestStart(Detail(card),episode,restart)
    }
    private fun requestStart(detail:Detail,episode:UnifiedItem?=null,restart:Boolean=false){
        if(settings.value.hideAdult&&AdultContent.blocked(detail.card)){sourceProblem(getString(R.string.settings_filtered));return}
        if(pendingCheckpoint!=null||finishBusy||entryBusy)return
        cancelCatalogLoads();entryBusy=true;prioritizePlayback(true);sourceEpisode=episode;val revision=++entryRevision
        entryJob=scope.launch{
            var opened:PlaybackCheckpoint?=null;var handedOff=false
            try{
            val browserOption=browserSource(detail)
            if(revision!=entryRevision||!foreground)return@launch
            val address=browserOption?.let{Uri.parse(it.url)}
            val embedded=browserOption?.takeIf{option->
                address!=null&&Sites.embeddedPlayback(option.content.siteId)?.let{EmbeddedHlsPlayback.accepts(it,address)}==true
            }
            if(address!=null&&embedded==null){openBrowser(address);return@launch}
            withContext(NonCancellable){opened=data.beginPlayback(detail.card)}
            currentCoroutineContext().ensureActive()
            if(revision!=entryRevision||!foreground)return@launch
            val cp=checkNotNull(opened);pendingCheckpoint=cp;handedOff=true
            if(!foreground){cancelEntry();return@launch}
            ensurePlayerView();ui.visibility=View.GONE;playerControls?.title(ContentIdentity.displayTitle(detail.card));playerControls?.episodes(false,false)
            Glide.with(this@TvActivity).pauseRequestsRecursive();playerView?.requestFocus();playerControls?.show()
            playerNotice?.text=if(episode!=null)getString(R.string.ux_episode_loading)else getString(R.string.player_preparing,ContentIdentity.displayTitle(detail.card))
            val canResume=cp.positionMs>=10000&&(cp.durationMs<=0||cp.positionMs<cp.durationMs*95/100)
            val resume=(cp.positionMs-settings.value.resumeRewind*1000L).coerceAtLeast(0)
            fun startAt(position:Long){
                if(embedded==null)chooseSource(detail,position)else chooseEmbedded(detail.card,embedded,position)
            }
            if(restart||settings.value.entry=="RESTART"){startAt(0);return@launch}
            if(settings.value.entry=="RESUME"){startAt(if(canResume)resume else 0);return@launch}
            if(!canResume){startAt(0);return@launch}
            val window=overlay(getString(R.string.ux_start_title),back=::cancelEntry)
            window.update(emptyList(),listOf(
                ClassicAction("continue",if(canResume)getString(R.string.ux_continue_time,time(resume))else getString(R.string.ux_continue),canResume){window.close();startAt(resume)},
                ClassicAction("restart",getString(R.string.ux_restart)){window.close();startAt(0)},
                ClassicAction("exit",getString(R.string.tv_exit)){window.close();cancelEntry()}
            ),if(canResume)getString(R.string.ux_last_position,time(cp.positionMs))else getString(R.string.ux_no_position))
            window.focus(if(canResume)"continue"else "restart")
        }catch(e:CancellationException){throw e}catch(e:Exception){sourceProblem(getString(R.string.ux_storage_retry))}
        finally{
            if(!handedOff)opened?.let{cp->services.storageScope.launch{try{data.abandonPlayback(cp)}catch(_:Exception){android.util.Log.e("FilmStorage","Unused entry checkpoint")}}}
            if(revision==entryRevision){entryBusy=false;if(!handedOff){sourceEpisode=null;if(!playback.active)prioritizePlayback(false)}}
        }}
    }
    private suspend fun browserSource(detail:Detail):SourceOption? {
        val ref=detail.card.ref
        val policy=Sites.embeddedPlayback(ref.siteId)?:return null
        if (policy.recipe != null || policy.interactive) return null
        val origin=Sites.browserPlaybackOrigin(ref.siteId)?:return null
        if(!settings.value.sourceAllowed(ref.siteId))return null
        val options=if(detail.options.isNotEmpty())detail.options else try {
            data.detail(detail.card).options
        } catch(e:CancellationException) {throw e}
        catch(_:DataFailure) {return null}
        if(!settings.value.sourceAllowed(ref.siteId)||Sites.browserPlaybackOrigin(ref.siteId)!=origin)return null
        val own=options.filter{it.content==ref}
        if(own.any{it.state==OptionState.AVAILABLE})return null
        return own.firstOrNull{it.state==OptionState.UNSUPPORTED&&EmbeddedHlsPlayback.accepts(policy,Uri.parse(it.url))}
    }

    private fun usesBrowser(option: SourceOption): Boolean = option.fields["preparation"] == "browser-v1"

    private suspend fun resolveSource(option: SourceOption): ResolvedSource {
        if (!usesBrowser(option)) return data.resolve(option)
        data.checkSourceAllowed(option)
        return withContext(Dispatchers.Main.immediate) {
            val site = option.content.siteId
            val policy = Sites.embeddedPlayback(site)
            if (!foreground || policy?.recipe == null || !policy.acceptsPlayer(option.url)) {
                throw DataFailure(FailureKind.ACCESS, getString(R.string.tv_embedded_failed), "browser")
            }
            val source = EmbeddedHlsPlayback.resolve(host, option, policy)
                ?: throw DataFailure(FailureKind.UNSUPPORTED, getString(R.string.tv_embedded_failed), "browser")
            data.checkSourceAllowed(option)
            if (Sites.embeddedPlayback(site) != policy) {
                throw DataFailure(FailureKind.ACCESS, getString(R.string.tv_embedded_failed), "browser")
            }
            source
        }
    }
    private fun openBrowser(address:Uri){
        try {
            startActivity(Intent(Intent.ACTION_VIEW,address).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_:ActivityNotFoundException) {
            Toast.makeText(this,R.string.tv_browser_not_available,Toast.LENGTH_LONG).show()
        } catch (_:SecurityException) {
            Toast.makeText(this,R.string.tv_browser_not_available,Toast.LENGTH_LONG).show()
        }
    }
    private fun chooseEmbedded(card:Card,option:SourceOption,position:Long){
        if(playerPreferences.automaticSources){startEmbedded(card,option,position);return}
        val window=overlay(getString(R.string.ux_sources),true,back=::cancelEntry)
        window.update(listOf(ClassicRow(option.id,option.scoped().label))){id->
            if(id==option.id){window.close();startEmbedded(card,option,position)}
        }
    }
    private fun startEmbedded(card:Card,option:SourceOption,position:Long){
        if(!foreground||pendingCheckpoint==null)return
        cancelSources()
        val revision=sourceRevision
        sourceStartJob=scope.launch{
            try{
                val site=option.content.siteId
                val policy=Sites.embeddedPlayback(site)
                val resolved=if(policy!=null&&settings.value.sourceAllowed(site)&&EmbeddedHlsPlayback.accepts(policy,Uri.parse(option.url)))
                    EmbeddedHlsPlayback.resolve(host,option.scoped(),policy) else null
                if(revision!=sourceRevision||!foreground)return@launch
                if(resolved==null||!settings.value.sourceAllowed(site)||Sites.embeddedPlayback(site)!=policy){
                    embeddedFailure(card,option,position);return@launch
                }
                val ready=option.copy(state=OptionState.AVAILABLE,reason="").scoped()
                sourceOptions.clear();primedSources.clear();sourceResolutionFailures.clear()
                primedSources[ready.id]=resolved
                sourceState.value=SourcePool(listOf(ready),false)
                play(card,listOf(ready),position)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){if(revision==sourceRevision&&foreground)embeddedFailure(card,option,position)}
        }
    }
    private fun embeddedFailure(card:Card,option:SourceOption,position:Long){
        val allowed=settings.value.sourceAllowed(option.content.siteId)
        val window=overlay(getString(R.string.ux_sources),back=::cancelEntry)
        window.update(emptyList(),listOf(
            ClassicAction("retry",getString(R.string.tv_retry),allowed){window.close();startEmbedded(card,option,position)},
            ClassicAction("browser",getString(R.string.tv_embedded_browser),allowed){cancelEntry();openBrowser(Uri.parse(option.url))}
        ),getString(R.string.tv_embedded_failed))
    }
    private fun cancelEntry()=cancelEntry(true)
    private fun cancelEntry(restore:Boolean){
        entryRevision++;entryJob?.cancel();entryJob=null;entryBusy=false
        cancelSources();initialSourceDetail=null;sourceEpisode=null;classicOverlay?.close()
        val cp=pendingCheckpoint;pendingCheckpoint=null
        if(cp!=null)services.storageScope.launch{try{data.abandonPlayback(cp)}catch(e:Exception){android.util.Log.e("FilmStorage","Entry checkpoint",e)}}
        if(!playback.active){prioritizePlayback(false);Glide.with(this@TvActivity).resumeRequestsRecursive();ui.visibility=View.VISIBLE;if(restore&&foreground)render(current)}
    }
    private fun requestExit(){
        if(!playback.active){if(pendingCheckpoint!=null||entryBusy)cancelEntry();return}
        if(finishBusy)return
        if(exitOpen)return
        nextCountdown?.cancel();nextEpisodeJob?.cancel();playerControls?.close()
        exitWasPlaying=playback.player?.playWhenReady==true;exitOpen=true;playback.setPlaying(false)
        drawExit()
    }
    private fun stopFromMediaButton(){
        if(app.filmmerkezi.tv.BuildConfig.DEBUG)android.util.Log.d("FilmMediaStop","active=${::playback.isInitialized&&playback.active} exit=$exitOpen busy=$finishBusy settings=${settingsScreen!=null}")
        if(!::playback.isInitialized||!playback.active||settingsScreen!=null||exitOpen||finishBusy)return
        requestExit()
    }
    private fun drawExit(message:String=""){
        val window=overlay(getString(R.string.ux_exit_title),header=SupportQr.content(this),back={resumeExit(false)})
        if(app.filmmerkezi.tv.BuildConfig.DEBUG)android.util.Log.d("FilmMediaStop","exit window showing=${window.showing}")
        window.canDismiss={!finishBusy}
        window.update(emptyList(),listOf(
            ClassicAction("continue",getString(R.string.ux_continue)){resumeExit(true)},
            ClassicAction("restart",getString(R.string.ux_restart)){resumeExit(true,true)},
            ClassicAction("save",getString(R.string.ux_save_exit)){finishPlayback(PlaybackFinish.SAVE)},
            ClassicAction("discard",getString(R.string.ux_discard_exit)){finishPlayback(PlaybackFinish.DISCARD)}
        ),message)
    }
    private fun resumeExit(play:Boolean,restart:Boolean=false){
        if(finishBusy)return
        finishBusy=true
        scope.launch{try{
            checkpoint?.let{data.cancelPlaybackFinish(it)}
            classicOverlay?.close();exitOpen=false
            if(restart)playback.player?.seekTo(0)
            playback.setPlaying(if(play)true else exitWasPlaying)
        }catch(e:Exception){drawExit(getString(R.string.ux_storage_retry))}finally{finishBusy=false}}
    }
    private fun finishPlayback(mode:PlaybackFinish){
        if(finishBusy)return
        val cp=checkpoint?:return;finishBusy=true
        val position=playback.snapshot().optLong("positionMs");val duration=playback.durationMs()
        classicOverlay?.update(emptyList(),message=getString(R.string.ux_saving))
        scope.launch{try{
            data.finishPlayback(cp,mode,position,duration)
            checkpoint=null;exitOpen=false;adultBlocked=false;sleepMinutes=0;sleepDeadline=0;classicOverlay?.close();cancelSources();playerControls?.close();mediaButtons.close()
            settingsScreen?.let{it.dispose();host.removeView(it)};settingsScreen=null
            playback.stopPlayback();playingCard=null;sourceEpisode=null;prioritizePlayback(false);Glide.with(this@TvActivity).resumeRequestsRecursive();render(current);firstContent?.requestFocus()
        }catch(e:CancellationException){throw e}catch(e:Exception){drawExit(getString(R.string.ux_storage_retry))}finally{finishBusy=false}}
    }
    private fun applyPlayerSettings(){
        val v=settings.value
        val overrides=if(v.rememberTracks)playbackOverrides else playbackOverrides.copy(audio=null,audioRole=null,text=null,textRole=null,subtitles=null)
        val display=overrides.apply(v.player)
        subtitleAppearance?.apply(display);playerControls?.applySettings();playback.configure(display);playback.diagnosticsEnabled=v.diagnostics
        playback.automaticSources=v.automaticSources;playback.crossSiteSources=v.crossSiteSources
        playback.candidateAllowed={candidate->!adultBlocked&&sourceOptions[candidate.optString("lazyOptionId")]?.let{v.sourceAllowed(it.content.siteId)}!=false}
        playerView?.resizeMode=when(playbackOverrides.apply(v.player).sizing){app.filmmerkezi.tv.VideoSizing.FIT->androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT;app.filmmerkezi.tv.VideoSizing.ZOOM->androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM;else->androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL}
    }
    private fun resetContentPreferences(){
        val card=playingCard?:return
        val wasPlaying=playback.player?.playWhenReady==true;playback.setPlaying(false)
        dialog=ClassicDialog.Builder(this).setTitle(R.string.settings_reset_this).setMessage(R.string.settings_clear_overrides_help)
            .setPositiveButton(R.string.settings_apply){_,_->scope.launch{try{playbackOverrides=data.updatePlaybackPreferences(card){app.filmmerkezi.tv.settings.PlaybackOverrides()};preferenceRevision++;playback.clearSessionTracks();applyPlayerSettings();playback.setPlaying(wasPlaying)}catch(_:Exception){Toast.makeText(this@TvActivity,R.string.settings_operation_error,Toast.LENGTH_LONG).show()}}}
            .setNegativeButton(R.string.tv_cancel){_,_->playback.setPlaying(wasPlaying)}.create().also{it.setOnCancelListener{playback.setPlaying(wasPlaying)};it.show()}
    }
    private fun rememberTrack(type:Int,choice:PlaybackSession.TrackChoice?){
        if(type!=androidx.media3.common.C.TRACK_TYPE_VIDEO&&!settings.value.rememberTracks)return
        val card=playingCard?:return;val revision=sourceRevision
        val lang=choice?.format?.language?.takeIf{it!="und"&&it.matches(Regex("[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,8})*"))}
        if(type!=androidx.media3.common.C.TRACK_TYPE_VIDEO&&choice!=null&&lang==null)return
        if(type==androidx.media3.common.C.TRACK_TYPE_VIDEO&&choice!=null&&choice.format.height<=0)return
        val change:(app.filmmerkezi.tv.settings.PlaybackOverrides)->app.filmmerkezi.tv.settings.PlaybackOverrides={old->when(type){
                androidx.media3.common.C.TRACK_TYPE_VIDEO->old.copy(height=choice?.format?.height?:0)
                androidx.media3.common.C.TRACK_TYPE_AUDIO->old.copy(audio=lang,audioRole=choice?.format?.roleFlags)
                else->old.copy(subtitles=if(choice==null)app.filmmerkezi.tv.SubtitlePolicy.OFF else app.filmmerkezi.tv.SubtitlePolicy.ON,text=lang,textRole=choice?.format?.roleFlags)
            }}
        playbackOverrides=change(playbackOverrides);val preferenceTicket=++preferenceRevision
        scope.launch{try{
            val saved=data.updatePlaybackPreferences(card,change)
            if(playingCard?.ref?.id==card.ref.id&&revision==sourceRevision&&preferenceTicket==preferenceRevision){playbackOverrides=saved;applyPlayerSettings()}
        }catch(_:Exception){Toast.makeText(this@TvActivity,R.string.settings_saved_error,Toast.LENGTH_LONG).show()}}
    }
    private fun setSleep(minutes:Int){sleepMinutes=minutes;sleepDeadline=if(minutes>0&&playback.active)android.os.SystemClock.elapsedRealtime()+minutes*60000L else 0}
    private fun sleepExpired()=sleepDeadline>0&&android.os.SystemClock.elapsedRealtime()>=sleepDeadline
    private fun finishForSleep(){nextCountdown?.cancel();nextEpisodeJob?.cancel();playback.setPlaying(false);finishPlayback(PlaybackFinish.SAVE)}
    private fun blockAdultPlayback(){
        adultBlocked=true;playback.setPlaying(false);cancelSources()
        val w=overlay(getString(R.string.settings_adult),back={});w.canDismiss={false}
        w.update(emptyList(),listOf(ClassicAction("exit",getString(R.string.ux_save_exit)){finishPlayback(PlaybackFinish.SAVE)},ClassicAction("settings",getString(R.string.settings_title)){w.close();showSettings()}),getString(R.string.settings_filtered))
    }
    internal fun sleepForTest(milliseconds:Long){sleepMinutes=1;sleepDeadline=android.os.SystemClock.elapsedRealtime()+milliseconds}
    internal fun endForTest(){playback.player?.let{it.seekTo(it.duration.coerceAtLeast(0))}}
    private fun sourceSettingsChanged(){
        applyPlayerSettings()
        if(pendingCheckpoint!=null&&sourceEpisode!=null){chooseSource(Detail(checkNotNull(sourceEpisode).card),initialSourceResume);return}
        if(!playerPreferences.crossSiteSources){sourcePoolJob?.cancel();if(playback.active)playback.appendCandidates(emptyList(),false)}
        else if(playback.active)playingCard?.let{startSourceUpdates(it,sourceOptions.values.toList(),sourceRevision)}
    }
    private fun about(){
        body.addView(label(R.string.tv_about_description,23f).apply{setPadding(dp(15),dp(25),0,dp(12))})
        val version=packageManager.getPackageInfo(packageName,0).versionName.orEmpty()
        body.addView(text(getString(R.string.tv_about_version,version),16f,muted))
        val licenses=button(getString(R.string.tv_licenses)){launchScreen{token->
            val content=withContext(Dispatchers.IO){assets.open("THIRD_PARTY_NOTICES.txt").bufferedReader().use{it.readText()}}
            if(active(token)){
                val scroll=ScrollView(this@TvActivity);val text=text(content,14f).apply{setPadding(dp(18),dp(18),dp(18),dp(18));isFocusable=true}
                scroll.addView(text)
                dialog=ClassicDialog.Builder(this@TvActivity).setTitle(R.string.tv_licenses).setView(scroll).setPositiveButton(R.string.tv_back,null).create().also{it.show()}
            }
        }}
        body.addView(licenses,LinearLayout.LayoutParams(dp(410),dp(50)).apply{topMargin=dp(25)});firstContent=licenses
    }
    private fun tileClick(tile:TvTile){
        tile.item?.let{focuses[current.screen]=(focuses[current.screen]?.first?:0L) to tile.key;open(it);return}
        when{
            tile.action=="settings"->showSettings()
            tile.action=="updates"->showSettings("updates")
            tile.action=="movies"->navigate(TvNav(TvScreen.MOVIES))
            tile.action=="series"->navigate(TvNav(TvScreen.SERIES))
            tile.action=="animation"->navigate(TvNav(TvScreen.ANIMATION))
            tile.action=="drama-short"->navigate(TvNav(TvScreen.DRAMA_SHORT))
            tile.action=="library"->navigate(TvNav(TvScreen.LIBRARY))
            tile.action=="feed:more"->loadFeed(true)
            tile.action=="feed:wait"->Unit
            tile.action=="retry"&&(current.screen==TvScreen.HOME||current.screen==TvScreen.SEARCH&&current.query.isNotBlank()||
                current.screen in setOf(TvScreen.MOVIES,TvScreen.SERIES,TvScreen.DISCOVER,TvScreen.ANIMATION,TvScreen.DRAMA_SHORT))->refreshCatalogScreen()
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
    private fun showError(){
        if(current.screen==TvScreen.DETAIL){showDetailStatus(IllegalStateException("detail unavailable"));return}
        status.setText(R.string.tv_network_error)
        if(feedAction!=null)setFeedAction(R.string.tv_retry){refreshCatalogScreen()}
        else grid?.show(listOf(statusTile(R.string.tv_retry)))
        if(rows==null&&grid==null)body.addView(button(getString(R.string.tv_retry)){render(current)}.also{firstContent=it})
    }
    private fun focusAboveContent(fromGrid:Boolean=false){
        if(fromGrid&&cardEntry?.takeIf{it.isShown&&it.isEnabled}?.requestFocus()==true)return
        if(current.screen==TvScreen.SEARCH){
            val target=searchTabs[current.searchType]
            if(target?.isShown==true&&target.requestFocus())return
        }
        if(firstContent?.isShown==true){firstContent?.requestFocus();return}
        if(fromGrid)(navigation[current.screen]?:navigation[TvScreen.HOME])?.requestFocus()else focusContent()
    }
    /** Explicit TV focus zones; asynchronous catalog replies never choose the zone. */
    private fun catalogDirection(key:Int):Boolean {
        if(setupShowing||!::body.isInitialized)return false
        val focus=currentFocus?:return false
        val nav=navigation.values.toList()
        val chips=searchTabs.values.toList()
        val query=queryView
        val header=listOfNotNull(query,findViewById<View>(R.id.tv_search_submit),findViewById(R.id.classic_search_clear),findViewById(R.id.classic_search_recent),findViewById(R.id.tv_support),findViewById(R.id.tv_nav_about))
            .filter{it.isShown&&it.isEnabled&&it.isFocusable}
        val sites=findViewById<View>(R.id.tv_site_picker)
        val responses=body.findViewWithTag<View>("catalog:responses")?.takeIf{it.isShown}
        val filters=findViewById<View>(R.id.classic_filter)?.takeIf{it.isShown}
        val sort=findViewById<View>(R.id.classic_sort)?.takeIf{it.isShown}
        val added=body.findViewWithTag<View>("catalog:new")
        val collections=findViewById<View>(R.id.fm_collections)
        fun go(target:View?):Boolean{target?.takeIf{it.isShown&&it.isEnabled&&it.isFocusable}?.requestFocus();return true}
        // Both header rows are laid out in the same Classic shell.
        fun nearestInRow(row:List<View>):View?=row.minByOrNull{
            kotlin.math.abs(it.left+it.right-focus.left-focus.right)
        }
        fun down():Boolean{if(focus!==firstContent)contentReturn=focus;focusAboveContent();return true}
        fun cards():Boolean{
            cardEntry=focus
            if(grid?.focusContent()!=true){if(feedAction?.isShown==true)feedAction?.requestFocus()else if(grid==null)focusContent()}
            return true
        }
        // Home has Sort above Site responses; catalog/search screens have the reverse layout.
        // Follow their current on-screen positions rather than imposing a shared hard-coded order.
        if((focus===sites||focus===sort||focus===responses)&&
            (key==KeyEvent.KEYCODE_DPAD_UP||key==KeyEvent.KEYCODE_DPAD_DOWN)){
            val location=IntArray(2)
            val column=listOfNotNull(sites,sort,responses).filter{it.isShown&&it.isFocusable}
                .sortedBy{it.getLocationOnScreen(location);location[1]}
            val tool=column.indexOf(focus)
            if(tool>=0)return if(key==KeyEvent.KEYCODE_DPAD_UP)go(column.getOrNull(tool-1)?:header.lastOrNull())
                else if(tool<column.lastIndex)go(column[tool+1])else down()
        }
        if(focus===query){
            if(key==KeyEvent.KEYCODE_DPAD_DOWN)return go(navigation[current.screen]?:navigation[TvScreen.HOME]?:nav.firstOrNull())
            if(key==KeyEvent.KEYCODE_DPAD_UP)return true
            if(key==KeyEvent.KEYCODE_DPAD_LEFT&&query.selectionStart==0&&query.selectionEnd==0)return true
            if(key==KeyEvent.KEYCODE_DPAD_RIGHT&&query.selectionStart==query.text.length&&query.selectionEnd==query.text.length)return go(header.getOrNull(1))
            return false
        }
        val h=header.indexOf(focus)
        if(h>=0)return when(key){KeyEvent.KEYCODE_DPAD_LEFT->go(header.getOrNull(h-1));KeyEvent.KEYCODE_DPAD_RIGHT->go(header.getOrNull(h+1));KeyEvent.KEYCODE_DPAD_DOWN->go(if(focus.id==R.id.tv_nav_about)sites else nearestInRow(nav));KeyEvent.KEYCODE_DPAD_UP->true;else->false}
        val n=nav.indexOf(focus)
        if(n>=0)return when(key){KeyEvent.KEYCODE_DPAD_LEFT->go(nav.getOrNull(n-1));KeyEvent.KEYCODE_DPAD_RIGHT->go(nav.getOrNull(n+1)?:sites);KeyEvent.KEYCODE_DPAD_UP->go(nearestInRow(header));KeyEvent.KEYCODE_DPAD_DOWN->down();else->false}
        if(focus===sites)return when(key){KeyEvent.KEYCODE_DPAD_LEFT->go(nav.lastOrNull());KeyEvent.KEYCODE_DPAD_RIGHT->true;else->false}
        if(focus===responses)return when(key){
            KeyEvent.KEYCODE_DPAD_LEFT->go(chips.lastOrNull()?:filters?:nav.lastOrNull())
            KeyEvent.KEYCODE_DPAD_RIGHT->true
            else->false
        }
        if(focus===filters||focus===sort)return when(key){
            KeyEvent.KEYCODE_DPAD_UP->go(navigation[current.screen]?:navigation[TvScreen.HOME]?:nav.firstOrNull())
            KeyEvent.KEYCODE_DPAD_DOWN->down()
            KeyEvent.KEYCODE_DPAD_LEFT->go(if(focus===sort)filters?:chips.lastOrNull()?:collections?:added
                else chips.lastOrNull()?:collections?:added)
            KeyEvent.KEYCODE_DPAD_RIGHT->if(focus===filters)go(sort)else true
            else->false}
        val chip=chips.indexOf(focus)
        if(chip>=0)return when(key){
            KeyEvent.KEYCODE_DPAD_UP->go(contentReturn?.takeIf{it in nav}?:navigation[TvScreen.HOME]?:nav.firstOrNull())
            KeyEvent.KEYCODE_DPAD_DOWN->cards()
            KeyEvent.KEYCODE_DPAD_LEFT->go(chips.getOrNull(chip-1))
            KeyEvent.KEYCODE_DPAD_RIGHT->go(chips.getOrNull(chip+1)?:filters?:sort)
            else->false}
        if(focus===added||focus===collections)return when(key){KeyEvent.KEYCODE_DPAD_UP->go(contentReturn?.takeIf{it.isShown}?:navigation[current.screen]?:nav.firstOrNull());KeyEvent.KEYCODE_DPAD_DOWN->cards();KeyEvent.KEYCODE_DPAD_LEFT->go(added);KeyEvent.KEYCODE_DPAD_RIGHT->go(if(focus===added)collections?:filters?:sort else filters?:sort);else->false}
        if(current.screen==TvScreen.HOME&&rows!=null&&(focus===heroButton||focus.id==R.id.classic_recommend)&&key==KeyEvent.KEYCODE_DPAD_DOWN){
            cardEntry=focus
            rows?.focusContent()
            return true
        }
        if(focus===feedAction)return when(key){
            KeyEvent.KEYCODE_DPAD_UP->{if(grid?.focusContent()!=true)focusAboveContent(true);true}
            KeyEvent.KEYCODE_DPAD_DOWN,KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT->true
            else->false
        }
        if(key==KeyEvent.KEYCODE_DPAD_DOWN&&grid?.atBottom()==true&&grid?.hasContentFocus()==true&&feedAction?.isShown==true)return go(feedAction)
        if(rows?.move(key)==true)return true
        if(key==KeyEvent.KEYCODE_DPAD_UP){
            val inContent=findViewById<View>(R.id.tv_content)?.hasFocus()==true
            if(inContent&&episodeGrid?.atTop()==true){
                if(findViewById<SeasonButtons>(R.id.tv_season)?.requestFocus()!=true)
                    go(findViewById<View>(R.id.tv_play_action)?:firstContent)
                return true
            }
            if(inContent&&(grid?.atTop()==true||episodeGrid?.atTop()==true||rows?.atTop()==true)){focusAboveContent(true);return true}
            if(current.screen==TvScreen.LIVE_TV&&focus is android.widget.ListView){
                if(focus.selectedItemPosition>0)return false
                return go(navigation[TvScreen.LIVE_TV])
            }
            if(focus===firstContent||heroButton?.hasFocus()==true||focus.id==R.id.classic_recommend)return go(contentReturn?.takeIf{it.isShown}?:navigation[current.screen]?:nav.firstOrNull())
        }
        return episodeGrid?.move(key)==true||grid?.move(key)==true
    }
    private fun focusContent(){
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
    private suspend fun play(card:Card,options:List<SourceOption>,position:Long){
        if(!foreground)return
        if(sleepExpired()){finishForSleep();return}
        val cp=pendingCheckpoint?:data.beginPlayback(card)
        try{
            checkpoint?.takeIf{it.token!=cp.token}?.let{previous->data.finishPlayback(previous,PlaybackFinish.SAVE,playback.snapshot().optLong("positionMs"),playback.durationMs())}
        }catch(e:Exception){sourceProblem(getString(R.string.ux_storage_retry));return}
        checkpoint=cp;pendingCheckpoint=null;initialSourceDetail=null;classicOverlay?.close()
        nextCountdown?.cancel();playerControls?.close();cancelWork();cancelCatalogLoads();prioritizePlayback(true);playback.stopPlayback();playingCard=card
        subtitleAppearance?.clearOffset();playbackHasFrame=false;preparedBackup=false;explicitSourceScan=false
        ensurePlayerView()
        ui.visibility=View.GONE
        Glide.with(this@TvActivity).pauseRequestsRecursive()
        playerView!!.apply{isFocusable=true;useController=true;keepScreenOn=true;descendantFocusability=android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS}
        options.forEach{sourceOptions[it.id]=it}
        val lookup=PlaybackSession.SourceLookup{candidate,done->
            val id=candidate.getString("lazyOptionId");val primed=primedSources.remove(id);val option=sourceOptions[id]
            val task=scope.launch{try{
                val json=withContext(Dispatchers.Default){Contracts.source(primed?:resolveSource(checkNotNull(option)))}
                done(json,null)
            }catch(e:CancellationException){throw e}catch(e:Exception){done(null,e)}}
            AutoCloseable{task.cancel()}
        }
        playbackOverrides=data.playbackPreferences(card);applyPlayerSettings()
        if(sleepMinutes>0&&sleepDeadline==0L)sleepDeadline=android.os.SystemClock.elapsedRealtime()+sleepMinutes*60000L
        playback.start(options.map{JSONObject().put("id",it.id).put("label",it.label).put("lazyOptionId",it.id)},services.network.client,lookup=lookup,resumePositionMs=position)
        playerControls?.title(ContentIdentity.displayTitle(card));mediaButtons.title(ContentIdentity.displayTitle(card));playerControls?.show();playback.appendCandidates(emptyList(),sourceState.value.pending);loadNeighbours(card);if(!foreground)playback.suspendPlayback()
    }
    private fun loadNeighbours(card:Card){
        neighbours=emptyList();playerControls?.episodes(false,false);neighbourJob?.cancel()
        if(card.ref.kind!=ContentKind.EPISODE)return
        if(detailValue?.card?.ref?.kind==ContentKind.SERIES&&card.seriesIdentity==current.item?.identity&&episodeValues.any{it.number==card.episodeNumber}){
            neighbours=episodeValues.sortedWith(compareBy<Episode>{it.number.season}.thenBy{it.number.number})
            val index=episodeIndex(card);playerControls?.episodes(index>0,index>=0&&index<neighbours.lastIndex);return
        }
        val parent=card.seriesRef?:return
        neighbourJob=scope.launch{try{
            val found=data.episodes(Card(parent,card.title,year=card.year)).sortedWith(compareBy<Episode>{it.number.season}.thenBy{it.number.number})
            if(playingCard?.ref?.id!=card.ref.id)return@launch
            neighbours=found;val index=episodeIndex(card)
            playerControls?.episodes(index>0,index>=0&&index<found.lastIndex)
        }catch(e:CancellationException){throw e}catch(e:Exception){playerControls?.episodes(false,false)}}
    }
    private fun episodeIndex(card:Card)=neighbours.indexOfFirst{it.card.ref.id==card.ref.id||card.episodeNumber==it.number}
    private fun nextEpisode(){
        if(adultBlocked||exitOpen||finishBusy)return
        if(sleepExpired()||sleepMinutes==-1){finishForSleep();return}
        saveProgress()
        if(!playerPreferences.autoNext)return
        val card=playingCard?:return
        nextCountdown?.cancel()
        nextCountdown=scope.launch{
            neighbourJob?.join()
            val index=episodeIndex(card)
            val target=neighbours.getOrNull(index+1)?.takeIf{index>=0}?:return@launch
            fun eligible()=foreground&&!exitOpen&&!finishBusy&&playingCard?.ref?.id==card.ref.id&&playerPreferences.autoNext&&
                playback.player?.playbackState==androidx.media3.common.Player.STATE_ENDED
            if(!eligible())return@launch
            val close=overlay(getString(R.string.player_next_title))
            fun advance(){close.close();if(eligible())changeToEpisode(target)}
            try{
                for(left in 10 downTo 1){
                    if(!eligible()||!close.showing)return@launch
                    close.update(emptyList(),listOf(
                        ClassicAction("play",getString(R.string.player_next_now)){advance()},
                        ClassicAction("cancel",getString(R.string.tv_cancel)){close.close()}
                    ),getString(R.string.player_next_countdown,episodeLabel(target.number,Sites.continuousArchive(target.card.ref.siteId)),left))
                    delay(1000L)
                }
                if(close.showing)advance()
            }finally{close.close()}
        }
    }

    private fun openPlayerEpisodes(){
        val playing=playingCard?:return
        val panel=overlay(getString(R.string.classic_episodes),true,playerView?.findViewById(R.id.fm_player_settings))
        fun draw(){
            if(!panel.showing||playingCard?.ref?.id!=playing.ref.id)return
            val items=neighbours.toList()
            val rows=items.groupBy{it.number.season}.flatMap{(season,episodes)->
                listOf(ClassicRow("season:$season",if(season==0)getString(R.string.catalog_specials)else getString(R.string.season_tab,season),header=true))+
                    episodes.map{episode->ClassicRow(episode.card.ref.id,episodeLabel(episode.number,Sites.continuousArchive(episode.card.ref.siteId)),selected=episode.number==playing.episodeNumber)}
            }
            panel.update(rows,message=if(rows.isEmpty())getString(R.string.series_no_episode_links)else ""){id->
                val selected=items.firstOrNull{it.card.ref.id==id}?:return@update
                panel.close()
                if(selected.number!=playing.episodeNumber)changeToEpisode(selected)
            }
        }
        if(neighbourJob?.isActive==true){
            panel.update(emptyList(),message=getString(R.string.tv_loading))
            scope.launch{neighbourJob?.join();draw()}
        }else draw()
    }

    private fun changeEpisode(direction:Int){
        val index=playingCard?.let(::episodeIndex)?:return
        if(index<0)return
        neighbours.getOrNull(index+direction)?.let(::changeToEpisode)
    }

    private fun changeToEpisode(target:Episode){
        if(adultBlocked)return
        if(sleepExpired()){finishForSleep();return}
        val previous=playingCard?:return
        if(exitOpen||finishBusy||nextEpisodeJob?.isActive==true||!foreground)return
        nextCountdown?.cancel()
        val wasPlaying=playback.player?.playWhenReady==true
        val previousSources=sourceEpisode
        val previousNotice=playerNotice?.text?.toString()
        playback.setPlaying(false);playerNotice?.setText(R.string.ux_episode_loading)
        nextEpisodeJob=scope.launch{
            var switched=false
            var discovery:Job?=null
            try{
                val card=target.card.copy(seriesRef=target.card.seriesRef?:previous.seriesRef,episodeNumber=target.number,seriesIdentity=previous.seriesIdentity)
                val item=UnifiedItem(ContentIdentity.key(card),card,(listOf(card)+target.alternatives).distinctBy(SeriesIdentity::sourceKey))
                val state=MutableStateFlow(SourcePool(emptyList(),true))
                val failures=mutableMapOf<String,String>()
                discovery=launch{data.episodeSourcePool(item,playerPreferences.crossSiteSources,::backgroundGate).collect{state.value=it.withResolutionFailures(failures)}}
                val ready=if(playerPreferences.automaticSources)FirstReadySource.await(state,onFailure={option,error->
                    failures[option.id]=sourceFailureText(this@TvActivity,error)
                    state.value=state.value.withResolutionFailures(failures)
                },priority=sourceLanguagePriority(card)){resolveSource(it)}else{
                    val selected=CompletableDeferred<SourceOption>()
                    val window=overlay(getString(R.string.ux_sources),true,back={selected.cancel()})
                    val painter=launch{state.collect{pool->window.update(sourceRows(pool),message=pool.progress){id->pool.options.firstOrNull{it.id==id&&it.state==OptionState.AVAILABLE}?.let{selected.complete(it)}}}}
                    try{val option=selected.await();option to resolveSource(option)}finally{painter.cancel();window.close()}
                }
                if(!foreground||playingCard?.ref?.id!=previous.ref.id)return@launch
                pendingCheckpoint=data.beginPlayback(card)
                sourceEpisode=item
                cancelSources();sourceOptions.clear();primedSources.clear()
                sourceResolutionFailures.clear();sourceResolutionFailures.putAll(failures)
                sourceState.value=state.value
                sourceState.value.options.forEach{sourceOptions[it.id]=it};primedSources[ready.first.id]=ready.second
                finishBusy=true
                try{withContext(NonCancellable){play(card,listOf(ready.first)+state.value.options.filter{it.state==OptionState.AVAILABLE&&it.id!=ready.first.id},0)}}finally{finishBusy=false}
                switched=playingCard?.ref?.id==card.ref.id
                if(switched){if(current.item?.card?.ref?.kind==ContentKind.EPISODE)current=current.copy(item=UnifiedItem(ContentIdentity.key(card),card,listOf(card)))
                    startSourceUpdates(card,state.value.options,sourceRevision)}
            }catch(e:CancellationException){
                if(playingCard?.ref?.id==previous.ref.id)playerNotice?.text=previousNotice
                throw e
            }catch(e:Exception){playerNotice?.setText(R.string.tv_player_next_failed)}
            finally{discovery?.cancel();if(!switched){sourceEpisode=previousSources;pendingCheckpoint?.let{cp->services.storageScope.launch{data.abandonPlayback(cp)}};pendingCheckpoint=null;if(foreground&&!exitOpen)playback.setPlaying(wasPlaying)}}
        }
    }
    private fun saveProgress(){
        val cp=checkpoint?:return;if(!playback.active||exitOpen||finishBusy)return
        val state=playback.snapshot();val position=state.optLong("positionMs");if(position<=0&&!state.optBoolean("firstFrame"))return
        val duration=playback.durationMs()
        services.storageScope.launch{try{data.savePlayback(cp,position,duration)}catch(e:CancellationException){throw e}catch(e:Exception){
            android.util.Log.w("FilmStorage","Progress save: "+e.javaClass.simpleName)
            scope.launch{if(foreground)Toast.makeText(this@TvActivity,R.string.tv_storage_save_failed,Toast.LENGTH_SHORT).show()}
        }}
    }
    @Deprecated("TV remote Back")
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed(){
        settingsScreen?.let{it.back();return}
        if(classicOverlay?.showing==true){if(classicOverlay?.canDismiss?.invoke()==true){if(exitOpen)resumeExit(false)else if(pendingCheckpoint!=null)cancelEntry()else classicOverlay?.close()};return}
        if(liveTv?.handleBack()==true)return
        if(playerControls?.handleBack()==true)return
        if(dialog?.isShowing==true){dialog?.dismiss();return}
        if(setupShowing){if(setupView?.back()==true)return;if(UiPreferences(this).configured)render(TvNav())else finish();return}
        if(playback.active){requestExit();return}
        if(pendingCheckpoint!=null||entryBusy){cancelEntry();return}
        if(stack.isNotEmpty()){
            val previous=stack.removeLast();val savedFocus=focuses[previous.screen];render(previous)
            savedFocus?.let{(row,key)->body.post{rows?.restore(row,key);grid?.restore(key);if(rows!=null)rows?.focusContent()else grid?.focusContent()}}
            return
        }
        if(current.screen!=TvScreen.HOME){navigate(TvNav());return}
        askAppExit()
    }
    private fun askAppExit(){
        if(!settings.value.exitConfirmation){finish();return}
        dialog=ClassicDialog.Builder(this).header(SupportQr.content(this),compact=true)
            .setMessage(R.string.tv_exit_message).setPositiveButton(R.string.tv_exit){_,_->finish()}
            .setNegativeButton(R.string.tv_cancel,null).create().also{it.setOnDismissListener{navigation[TvScreen.HOME]?.requestFocus()};it.show()}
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
    override fun onStart(){super.onStart();foreground=true;if(settingsScreen!=null)return;if(started&&!playback.active){if(!setupShowing)render(current)}else if(started&&playback.active){playingCard?.let{startSourceUpdates(it,sourceOptions.values.toList(),sourceRevision)}};started=true;if(android.os.Build.VERSION.SDK_INT>=24)playback.resumePlayback()}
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
    override fun onDestroy(){liveTv?.dispose();setupView?.dispose();subtitleAppearance?.close();settingsScreen?.dispose();classicOverlay?.close();neighbourJob?.cancel();cancelSources();cancelWork();nextEpisodeJob?.cancel();playerControls?.close();mediaButtons.close();dialog?.dismiss();saveProgress();playback.close();prioritizePlayback(false);heroImage?.let{Posters.clear(it)};scope.cancel();super.onDestroy()}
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
    private fun time(ms:Long)=String.format(java.util.Locale.ROOT,"%d:%02d",ms/60000,ms/1000%60)
    internal fun snapshotForUiTest()=playback.snapshot().put("controllerVisible",playerView?.isControllerFullyVisible==true).put("uiDialog",dialog?.isShowing==true).put("playingTitle",playingCard?.title).put("entry",pendingCheckpoint!=null).put("exit",exitOpen).put("classicWindow",classicOverlay?.showing==true)
        .put("screen",current.screen.name).put("detailKind",detailValue?.card?.ref?.kind?.name).put("preparing",entryBusy||pendingCheckpoint!=null)
        .put("poolPending",sourceState.value.pending).put("poolErrorCount",sourceState.value.errors.size)
        .put("poolErrors",org.json.JSONArray(sourceState.value.errors.map{it.message}))
        .put("subtitleText",playback.player?.currentCues?.cues.orEmpty().mapNotNull{it.text?.toString()}.joinToString("|"))
    internal fun playerNoticeForTest()=playerNotice?.text?.toString().orEmpty()
    internal fun playbackSessionForTest()=playback
    internal fun siteDialogForTest()=dialog
    internal fun classicOverlayForTest()=classicOverlay
    internal fun playerOverlayForTest()=playerControls?.overlayForTest()
    internal fun transferOverlayForTest()=transferPanel?.overlayForTest()
    internal fun saveForTest()=saveProgress()
    internal fun homeCatalogForTest()=homePages.toMap() to homeLoaded.toSet()
}
