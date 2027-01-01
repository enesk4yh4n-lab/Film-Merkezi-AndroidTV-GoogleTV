package app.filmmerkezi.tv.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.BitmapFactory
import android.text.InputType
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import app.filmmerkezi.tv.NetworkPermissionGate
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.updates.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.text.DateFormat
import java.io.IOException
import java.util.Date

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class LiveTv(
    private val activity: Activity,
    private val host: FrameLayout,
    private val fullScreenChanged: (Boolean) -> Unit,
    openSettings: () -> Unit,
    private val repository: UserIptv = UserIptv.get(activity),
    private val mediaClientForTests:((okhttp3.HttpUrl)->okhttp3.OkHttpClient)?=null
) : LinearLayout(activity) {
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pluginPlaybackSession=PluginPlaybackSession(jobs)
    private val manager = DistributionManager.get(activity)
    private var active = true
    private val logoJobs = kotlinx.coroutines.sync.Semaphore(3)
    private val logos = android.util.LruCache<String, android.graphics.Bitmap>(20)
    private var refreshJob: Job? = null
    private var installed = emptyList<LiveChannel>()
    private var indexedRows = emptyList<LiveChannel>()
    private var indexedGroups = emptyList<Pair<String, String>>()
    private var indexedGuides = emptyMap<String, IptvGuide>()
    private var indexedJob: Job? = null
    private var groupRequest: Job? = null
    private var lastIndexedQuery: IndexedQuery? = null
    private var indexedReadLimit = 0
    private var indexedLimit = 200
    private var moreIndexed = false
    private var guides = emptyMap<String, IptvGuide>()
    private val siteGuides = mutableMapOf<String, Pair<Long, List<IptvProgram>>>()
    private var guideJob: Job? = null
    private var guideChannel: String? = null
    private var offsets = emptyMap<String, Int>()
    private var all = emptyList<LiveChannel>()
    private var groupedChannels = emptyMap<String, LiveChannel>()
    private var chosen: LiveChannel? = null
    private var playing: LiveChannel? = null
    private data class ChannelAttempt(
        val channels: List<LiveChannel>,
        val sourceChoices: List<LiveChannel> = channels,
        var index: Int = 0,
        var resumePosition: Long? = null
    )
    private var channelAttempt: ChannelAttempt? = null
    private var sourceGeneration = 0L
    private var previousChannelKey: String? = null
    private var engine: ExoPlayer? = null
    private var full = false
    private var tab = 0
    private var mediaKind = IptvMediaKind.LIVE
    private val mediaModes = LinearLayout(activity)
    private val previewHint=ClassicUi.text(activity,s(R.string.live_preview),14f,ClassicUi.muted).apply{gravity=android.view.Gravity.CENTER}
    private var group: String? = null
    private var source: String? = null
    private var alphabetical = false
    private var query = ""
    private var focusId: String? = null
    private var lastCategoryFocus: String? = null
    private var wantListFocus = false
    private val preview = FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) }
    private val layer = FrameLayout(activity).apply { setBackgroundColor(Color.BLACK); visibility = GONE }
    private val video = (activity.layoutInflater.inflate(R.layout.tv_player, layer, false) as PlayerView).apply {
        useController = false
        isFocusable = false
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        keepScreenOn = true
    }
    private var manualText=false
    private val controls = LivePlayerControls(activity, video, {
        playing?.let { prepareStream(it, channelAttempt) }
    }, { handleBack() },{type,automatic->if(type==androidx.media3.common.C.TRACK_TYPE_TEXT)manualText=!automatic},{!manualText},::choosePlayingSource)
    private val infoTitle = ClassicUi.text(activity, s(R.string.live_tv), 19f, bold = true).apply{tag="live:info-title"}
    private val info = ClassicUi.text(activity, "", 12f, ClassicUi.muted)
    private val syncTitle = ClassicUi.text(activity, "", 10f, ClassicUi.gold).apply { maxLines=1;ellipsize=TextUtils.TruncateAt.END }
    private val syncDetails = ClassicUi.text(activity, "", 9f, ClassicUi.muted).apply { maxLines=1;ellipsize=TextUtils.TruncateAt.END }
    private val syncBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        max=100;isFocusable=false;progressTintList=android.content.res.ColorStateList.valueOf(ClassicUi.gold)
    }
    private val syncStrip = LinearLayout(activity).apply {
        orientation=VERTICAL;tag="live:sync-strip";visibility=INVISIBLE
        addView(syncTitle);addView(syncDetails);addView(syncBar,LayoutParams(-1,dp(3)))
    }
    private var syncHide: Job? = null
    private val guideProgress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        progressTintList = android.content.res.ColorStateList.valueOf(0xFF5395EE.toInt())
        isFocusable = false
        visibility = GONE
    }
    private val empty = ClassicUi.text(activity, "")
    private val stateText = ClassicUi.text(activity, s(R.string.live_loading), 11f, ClassicUi.muted).apply{tag="live:state"}
    private val listTitle = ClassicUi.text(activity, s(R.string.live_all_channels), 14f, bold = true)
    private val videoStatus = ClassicUi.text(activity, "", 14f).apply {
        gravity = android.view.Gravity.CENTER
        setBackgroundColor(0xCC101928.toInt())
        visibility = GONE
    }
    private val adapter = Channels()
    private val list = RecyclerView(activity).apply {
        layoutManager = LinearLayoutManager(activity)
        adapter = this@LiveTv.adapter
        itemAnimator = null
        setItemViewCacheSize(3)
        isFocusable = false
        addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val last = (layoutManager as LinearLayoutManager).findLastVisibleItemPosition()
                if (dy > 0 && moreIndexed && indexedJob?.isActive != true && last >= this@LiveTv.adapter.itemCount - 8) {
                    indexedLimit += 200
                    readIndexedChannels()
                }
            }
        })
    }
    private val tabs = LinearLayout(activity).apply { orientation = VERTICAL }
    private val searchButton = ClassicUi.button(activity, s(R.string.live_search)) { editSearch() }.apply {
        tag = "live:search"
        gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
    }
    private val sources = ClassicUi.button(activity, s(R.string.live_all_sources)) { chooseSource() }.apply { tag = "live:sources" }
    private val settings = ClassicUi.button(activity, s(R.string.live_settings), action = openSettings).apply { tag = "live:settings" }
    private val sort = ClassicUi.button(activity, s(R.string.live_sort)) { chooseOrder() }.apply { tag = "live:sort" }
    private val refreshList = ClassicUi.button(activity, s(R.string.live_refresh)) { refresh(true) }.apply { tag = "live:refresh" }
    private val hidden = categoryButton(s(R.string.live_hidden)) { selectSection(3) }.apply { tag = "live:hidden" }
    private val categoryAdapter = Categories()
    private val categoryList = RecyclerView(activity).apply {
        layoutManager = LinearLayoutManager(activity)
        adapter = categoryAdapter
        itemAnimator = null
        isFocusable = false
    }
    private val fullscreen = ClassicUi.button(activity, s(R.string.live_fullscreen)) { if (engine != null) setFullscreen(true) }
    private val channelSources = ClassicUi.button(activity, s(R.string.live_source)) { chosen?.let(::chooseChannelSource) }
        .apply { tag = "live:channel-sources" }
    private val favourite = ClassicUi.button(activity, s(R.string.live_favourite)) { preference(false) }
    private val hideChannel = ClassicUi.button(activity, s(R.string.live_hide)) { preference(true) }
    private var dialog: ClassicDialog? = null
    private var previousLists: List<IptvList>? = null
    private val layoutListener = android.view.ViewTreeObserver.OnGlobalLayoutListener { positionVideo() }

    private fun s(res: Int) = activity.getString(res)
    private fun dp(n: Int) = ClassicUi.u(activity, n.toFloat())
    private fun liveFocus() = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused),
            ClassicUi.shape(activity, 0xFF153C73.toInt(), 6f, ClassicUi.gold, 1.5f))
        addState(intArrayOf(android.R.attr.state_selected),
            ClassicUi.shape(activity, 0xFF215AA1.toInt(), 6f, 0xFF5793D4.toInt()))
        addState(intArrayOf(), ClassicUi.shape(activity, 0xFF172A40.toInt(), 6f, 0xFF344C66.toInt()))
    }
    private fun control(row: LinearLayout, button: View, weight: Float = 1f) {
        button.isFocusableInTouchMode = false
        row.addView(button, LayoutParams(0, dp(33), weight).apply { marginEnd = dp(5) })
    }

    private fun categoryButton(title: String, action: () -> Unit) = ClassicUi.button(activity, title, action = action).apply {
        background = liveFocus()
        gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
    }

    private fun panel() = LinearLayout(activity).apply {
        orientation = VERTICAL
        background = ClassicUi.shape(activity, 0xFF142337.toInt(), 7f, 0xFF344A63.toInt())
        setPadding(dp(5), dp(3), dp(5), dp(5))
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(ClassicUi.background)
        val narrow = activity.resources.configuration.screenWidthDp < 560
        val columns = LinearLayout(activity).apply { orientation = if (narrow) VERTICAL else HORIZONTAL }
        val catalogue = LinearLayout(activity)
        val right = LinearLayout(activity).apply {
            orientation = VERTICAL
        }
        val filters = LinearLayout(activity)
        IptvMediaKind.entries.forEachIndexed { index, kind ->
            mediaModes.addView(ClassicUi.button(activity, s(when(kind) {
                IptvMediaKind.LIVE -> R.string.iptv_kind_live
                IptvMediaKind.VOD -> R.string.iptv_kind_movies
                IptvMediaKind.SERIES -> R.string.iptv_kind_series
            })) {
                if(mediaKind != kind) {
                    stop()
                    wantListFocus=false;focusId=null
                    groupRequest?.cancel();groupRequest=null
                    mediaKind=kind;group=null;tab=0;indexedGroups=emptyList();indexedRows=emptyList()
                    for(i in 0 until mediaModes.childCount)mediaModes.getChildAt(i).isSelected=i==index
                    (tabs.getChildAt(0) as Button).text=s(when(kind){IptvMediaKind.LIVE->R.string.live_all_channels;IptvMediaKind.VOD->R.string.iptv_kind_movies;IptvMediaKind.SERIES->R.string.iptv_kind_series})
                    tabs.getChildAt(1).visibility=if(kind==IptvMediaKind.LIVE)VISIBLE else GONE
                    searchButton.text=query.ifBlank{s(if(kind==IptvMediaKind.LIVE)R.string.live_search else R.string.iptv_media_search)}
                    previewHint.setText(if(kind==IptvMediaKind.LIVE)R.string.live_preview else R.string.iptv_media_preview)
                    updateRows()
                    mediaModes.getChildAt(index).requestFocus()
                    jobs.launch {
                        val groups=repository.indexedGroups(kind)
                        if(mediaKind==kind){indexedGroups=groups;updateRows()}
                    }
                }
            }.apply { tag="iptv:kind:${kind.name}";isSelected=kind==mediaKind }, LayoutParams(dp(140),dp(30)).apply{marginEnd=dp(8)})
        }
        addView(mediaModes,LayoutParams(-1,-2).apply{bottomMargin=dp(5)})
        control(filters, searchButton, if (narrow) 1.9f else 4f)
        if (!narrow) filters.addView(View(activity), LayoutParams(0, 1, 2f))
        control(filters, sources, if (narrow) 1.55f else 1.4f)
        control(filters, settings, 1.3f)
        addView(filters, LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        addView(columns, LayoutParams(-1, 0, 1f))
        columns.addView(catalogue, if (narrow) LayoutParams(-1, 0, 1f) else LayoutParams(0, -1, 51f))
        columns.addView(right, if (narrow) LayoutParams(-1, -2).apply { topMargin = dp(7) }
            else LayoutParams(0, -1, 49f).apply { marginStart = dp(9) })
        val sidebar = panel()
        val categoryTitle = ClassicUi.text(activity, s(R.string.live_categories), 14f, bold = true).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(7), 0, 0, 0)
        }
        sidebar.addView(categoryTitle, LayoutParams(-1, dp(31)))
        listOf(R.string.live_all_channels, R.string.live_matches, R.string.live_favourites).forEachIndexed { i, label ->
            val entry = categoryButton(s(label)) { selectSection(i) }.apply { tag = "live:tab:$i" }
            tabs.addView(entry, LayoutParams(-1, dp(26)).apply { bottomMargin = dp(2) })
            entry.setOnKeyListener { _, key, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (key) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        val previous=(0 until i).map{tabs.getChildAt(it)}.lastOrNull{it.isShown}
                        (previous?:searchButton).requestFocus()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        val next=(i+1 until tabs.childCount).map{tabs.getChildAt(it)}.firstOrNull{it.isShown}
                        if (next!=null) next.requestFocus()
                        else if (!focusCategory(0)) hidden.requestFocus()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> focusChannelColumn()
                    else -> false
                }
            }
        }
        sidebar.addView(tabs)
        sidebar.addView(View(activity).apply { setBackgroundColor(0xFF344A63.toInt()) }, LayoutParams(-1, dp(1)))
        sidebar.addView(categoryList, LayoutParams(-1, 0, 1f).apply { topMargin = dp(4) })
        sidebar.addView(hidden, LayoutParams(-1, dp(29)).apply { topMargin = dp(3) })
        catalogue.addView(sidebar, LayoutParams(0, -1, if (narrow) 0.39f else 0.32f))
        val channelCard = panel()
        catalogue.addView(channelCard, LayoutParams(0, -1, if (narrow) 0.61f else 0.68f).apply { marginStart = dp(8) })
        val toolbar = LinearLayout(activity).apply {
            setPadding(dp(6), 0, 0, 0)
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(LinearLayout(activity).apply {
                orientation = VERTICAL
                listTitle.setSingleLine()
                listTitle.ellipsize = TextUtils.TruncateAt.END
                stateText.maxLines = 2
                stateText.ellipsize = TextUtils.TruncateAt.END
                addView(listTitle)
                addView(stateText)
            }, LayoutParams(0, -2, 1f))
        }
        toolbar.addView(sort, LayoutParams(dp(if (narrow) 43 else 55), dp(27)).apply { marginEnd = dp(3) })
        toolbar.addView(refreshList, LayoutParams(dp(if (narrow) 47 else 59), dp(27)))
        channelCard.addView(toolbar, LayoutParams(-1, dp(36)))
        channelCard.addView(empty, LayoutParams(-1, -2).apply { marginStart = dp(8) })
        channelCard.addView(list, LayoutParams(-1, 0, 1f))
        val programmeCard = LinearLayout(activity).apply {
            orientation = VERTICAL
            background = ClassicUi.shape(activity, 0xFF15263D.toInt(), 8f, 0xFF3E5672.toInt())
            setPadding(dp(13), dp(9), dp(13), dp(9))
        }
        info.maxLines = if (narrow) 2 else 5
        info.ellipsize = TextUtils.TruncateAt.END
        programmeCard.addView(infoTitle)
        programmeCard.addView(info)
        programmeCard.addView(guideProgress, LayoutParams(-1, dp(6)).apply { topMargin = dp(5) })
        right.addView(syncStrip, LayoutParams(-1, dp(31)))
        right.addView(programmeCard, LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        preview.background = ClassicUi.shape(activity, 0xFF050B13.toInt(), 7f, 0xFF39516A.toInt())
        preview.addView(previewHint, FrameLayout.LayoutParams(-1, -1))
        right.addView(preview, LayoutParams(-1, if (narrow) dp(105) else 0, if (narrow) 0f else 1f))
        val actions = LinearLayout(activity)
        control(actions, fullscreen)
        control(actions, channelSources)
        control(actions, favourite)
        control(actions, hideChannel)
        right.addView(actions, LayoutParams(-1, -2).apply { topMargin = dp(4) })
        layer.addView(video, FrameLayout.LayoutParams(-1, -1))
        layer.addView(videoStatus, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.CENTER))
        host.addView(layer)
        host.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        wireFocus()
        fullscreen.isEnabled = false
        channelSources.isEnabled = false
        favourite.isEnabled = false
        hideChannel.isEnabled = false
        jobs.launch {
            repository.fileSyncProgress.combine(repository.xtreamSyncProgress) { files, xtream -> files to xtream }
                .collect { (files, xtream) -> showSync(files, xtream) }
        }
        jobs.launch {
            try {
                repository.load()
                installed = withContext(Dispatchers.IO) {
                    LiveChannels.playable(LiveChannels.installed(manager, includeDynamic = false))
                }
                refresh(false)
                launch {
                    while (isActive) {
                        delay(60_000)
                        showInfo()
                        refresh(false)
                    }
                }
                launch {
                    repository.catalogueRevision.collectLatest {
                        if (repository.state.value.lists.any { list -> list.xtreamCacheKey.isNotEmpty() }) delay(150)
                        refreshIndexedGroups()
                        updateCategories()
                        readIndexedChannels()
                    }
                }
                repository.state.collectLatest { state ->
                    if (state.lists != previousLists) {
                        val cached = withContext(Dispatchers.Default) {
                            val channels = mutableListOf<LiveChannel>()
                            val guide = mutableMapOf<String, IptvGuide>()
                            val time = System.currentTimeMillis()
                            val job = currentCoroutineContext()
                            state.lists.filter { it.enabled && !it.indexed }.forEach { input ->
                                val origin = input.xtream?.let { XtreamIptv.server(input.address) }
                                val rows = UserIptvParser.playlist(input.playlist, input.id, input.name, xtreamServer = origin, forcedKind = input.importKind) {
                                    job.ensureActive()
                                }.channels
                                channels += if (input.publicOnly) rows.map {
                                    it.copy(publicOnly = true, xtreamOrigin = origin?.toString().orEmpty())
                                } else rows
                                val epg = try {
                                    UserIptvParser.guide(input.guideXml, rows.map { it.tvgId }.filter(String::isNotBlank).toSet(), time) { job.ensureActive() }
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { emptyMap() }
                                rows.forEach { row -> epg[row.tvgId]?.let { guide[row.id] = it } }
                            }
                            channels.toList() to guide
                        }
                        all = installed + cached.first
                        guides = cached.second
                        offsets = state.lists.associate { it.id to it.offsetMinutes }
                        previousLists = state.lists
                        refreshIndexedGroups()
                    }
                    updateRows()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { stateText.setText(R.string.live_list_error) }
        }
    }

    val firstEntry: View get() = searchButton
    private fun showSync(files:Map<String,IptvFileSync>, xtream:Map<String,XtreamSyncProgress>) {
        syncHide?.cancel()
        val file=files.values.lastOrNull { it.running } ?: files.values.lastOrNull()
        val account=xtream.values.lastOrNull { it.running }
        if(file?.running != true && account != null) {
            val name=repository.state.value.lists.firstOrNull { it.id==account.listId }?.name.orEmpty()
            syncTitle.text=activity.getString(R.string.iptv_sync_named,s(R.string.iptv_sync_indexing),name)
            syncDetails.text=activity.getString(R.string.iptv_sync_categories,account.completedCategories,account.totalCategories)
            syncBar.isIndeterminate=account.totalCategories<=0
            if(account.totalCategories>0)syncBar.progress=account.completedCategories*100/account.totalCategories
            syncStrip.visibility=VISIBLE
            return
        }
        if(file==null || !file.running && file.phase!=IptvSyncPhase.FAILED && System.currentTimeMillis()-file.updatedAt>8000) {
            syncStrip.visibility=INVISIBLE;return
        }
        val phase=s(when(file.phase) {
            IptvSyncPhase.READING -> R.string.iptv_sync_reading
            IptvSyncPhase.INDEXING -> R.string.iptv_sync_indexing
            IptvSyncPhase.GUIDE -> R.string.iptv_sync_guide
            IptvSyncPhase.SAVING -> R.string.iptv_sync_saving
            IptvSyncPhase.COMPLETE -> R.string.iptv_sync_complete
            IptvSyncPhase.FAILED -> R.string.iptv_sync_failed
            IptvSyncPhase.CANCELLED -> R.string.iptv_sync_cancelled
        })
        syncTitle.text=activity.getString(R.string.iptv_sync_named,phase,file.name)
        syncDetails.text=activity.getString(R.string.iptv_sync_records,file.records)+(file.percent?.let{" · $it%"}?:"")
        syncBar.isIndeterminate=file.running&&file.percent==null
        if(!syncBar.isIndeterminate)syncBar.progress=file.percent?:0
        syncStrip.contentDescription="${syncTitle.text}; ${syncDetails.text}"
        syncStrip.visibility=VISIBLE
        if(!file.running&&file.phase!=IptvSyncPhase.FAILED)syncHide=jobs.launch { delay(8000);syncStrip.visibility=INVISIBLE }
    }
    private suspend fun refreshIndexedGroups(){
        val kind=mediaKind
        val groups=repository.indexedGroups(kind)
        if(kind==mediaKind)indexedGroups=groups
    }
    internal fun dialogForTest() = dialog
    internal fun playingForTest(): LiveChannel? = playing
    internal fun sourceAttemptForTest(): Pair<Int, Int>? =
        channelAttempt?.let { it.index to it.channels.size }
    internal fun isFullscreenForTest(): Boolean = full
    internal fun setFullscreenForTest(value: Boolean) = setFullscreen(value)
    internal fun playFallbackForTest(channels: List<LiveChannel>) {
        val attempt = ChannelAttempt(channels)
        channelAttempt = attempt
        setFullscreen(true)
        stop(clearAttempt = false, preserveFullscreen = true)
        prepareStream(channels.first(), attempt)
    }
    internal fun playMovieForTest(channel:LiveChannel){chosen=channel;play(channel)}
    internal fun movieSourcesForTest(channel:LiveChannel){chosen=channel;chooseChannelSource(channel)}
    fun containsFocus() = hasFocus() || layer.hasFocus()

    private fun wireFocus() {
        for(i in 0 until mediaModes.childCount) {
            mediaModes.getChildAt(i).setOnKeyListener{_,key,event->
                if(event.action!=KeyEvent.ACTION_DOWN)false else when(key){
                    KeyEvent.KEYCODE_DPAD_DOWN->searchButton.requestFocus()
                    KeyEvent.KEYCODE_DPAD_UP->{activity.findViewById<View>(R.id.tv_nav_live_tv)?.requestFocus()?:false}
                    else->false
                }
            }
        }
        searchButton.nextFocusUpId=mediaModes.getChildAt(0).id
        sources.nextFocusUpId=mediaModes.getChildAt(1).id
        settings.nextFocusUpId=mediaModes.getChildAt(2).id
        searchButton.nextFocusRightId = sources.id
        sources.nextFocusLeftId = searchButton.id
        sources.nextFocusRightId = settings.id
        settings.nextFocusLeftId = sources.id
        searchButton.nextFocusDownId = tabs.getChildAt(0).id
        sources.nextFocusDownId = sort.id
        settings.nextFocusDownId = refreshList.id
        sort.nextFocusRightId = refreshList.id
        refreshList.nextFocusLeftId = sort.id
        sort.nextFocusUpId = sources.id
        refreshList.nextFocusUpId = settings.id
        for (action in listOf(sort, refreshList)) {
            action.setOnKeyListener { _, key, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when {
                    key == KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (adapter.itemCount > 0) focusRow() else focusSelectedCategory()
                        true
                    }
                    key == KeyEvent.KEYCODE_DPAD_LEFT && action == sort -> focusSelectedCategory()
                    key == KeyEvent.KEYCODE_DPAD_RIGHT && action == refreshList -> focusPreviewActions()
                    else -> false
                }
            }
        }
        hidden.setOnKeyListener { _, key, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (key) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (!focusCategory(categoryAdapter.itemCount - 1)) tabs.getChildAt(2).requestFocus()
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> focusChannelColumn()
                else -> false
            }
        }
        for (action in listOf(fullscreen, channelSources, favourite, hideChannel)) {
            action.nextFocusUpId = refreshList.id
            action.setOnKeyListener { _, key, event ->
                if (event.action != KeyEvent.ACTION_DOWN || key != KeyEvent.KEYCODE_DPAD_LEFT) return@setOnKeyListener false
                if (action == fullscreen || action == channelSources && !channelSources.isEnabled) focusChannelColumn() else false
            }
        }
    }

    private fun focusChannelColumn(): Boolean {
        if (adapter.itemCount > 0) focusRow() else sort.requestFocus()
        return true
    }

    private fun focusPreviewActions(): Boolean {
        return (if (fullscreen.isEnabled) fullscreen else if (channelSources.isEnabled) channelSources else favourite).requestFocus()
    }

    private fun focusCategory(position: Int): Boolean {
        val target = categoryAdapter.currentList.getOrNull(position) ?: return false
        lastCategoryFocus = target.name
        val view = categoryList.findViewHolderForAdapterPosition(position)?.itemView
        if (view != null) return view.requestFocus()
        categoryList.scrollToPosition(position)
        categoryList.post {
            val row = categoryAdapter.currentList.indexOfFirst { it.name == target.name }
            if (row >= 0 && lastCategoryFocus == target.name)
                categoryList.findViewHolderForAdapterPosition(row)?.itemView?.requestFocus()
        }
        return true
    }

    private fun focusSelectedCategory(): Boolean {
        if (tab == 3) return hidden.requestFocus()
        val selected = categoryAdapter.currentList.indexOfFirst { it.selected }
        return if (tab == 0 && selected >= 0) focusCategory(selected) else tabs.getChildAt(tab).requestFocus()
    }

    private fun selectSection(section: Int, name: String? = null) {
        if (tab == section && group == name) return
        tab = section
        group = name
        wantListFocus = false
        updateRows()
        loadSelectedCategory()
    }

    private fun categoryNames(): List<String> =
        (all.filter { it.mediaKind == mediaKind && (source == null || it.source == source) }.map { it.group } +
            indexedGroups.filter { source == null || it.second == source }.map { it.first })
            .filter(String::isNotBlank).distinct().sortedWith(java.text.Collator.getInstance())

    private fun updateCategories() {
        for (i in 0..2) tabs.getChildAt(i).isSelected = tab == i && group == null
        hidden.isSelected = tab == 3
        val entries = categoryNames().map { CategoryRow(it, tab == 0 && it == group) }
        if (entries == categoryAdapter.currentList) return
        val hadFocus = categoryList.hasFocus()
        categoryAdapter.submitList(entries) {
            if (hadFocus && !categoryList.hasFocus() && (findFocus() == null || findFocus() == categoryList)) {
                val previous = entries.indexOfFirst { it.name == lastCategoryFocus }
                if (!focusCategory(previous)) focusSelectedCategory()
            }
        }
    }

    private fun chooseSource() {
        val values = all.map { it.source } + indexedGroups.map { it.second }
        val options = listOf<String?>(null) + values.filter(String::isNotBlank).distinct().sorted()
        dialog = ClassicDialog.Builder(activity).setTitle(R.string.live_source)
            .setSingleChoiceItems(options.map { it ?: s(R.string.live_all_sources) }.toTypedArray(),
                options.indexOf(source).coerceAtLeast(0)) { window, index ->
                window.dismiss()
                source = options[index]
                if (group != null && group !in categoryNames()) group = null
                updateRows()
                loadSelectedCategory()
            }.setNegativeButton(R.string.tv_cancel, null).show()
    }

    private var movieRequest:Job?=null
    private fun withMovieSources(channel:LiveChannel,includeHidden:Boolean=tab==3,ready:(LiveChannel)->Unit) {
        movieRequest?.cancel();dialog?.dismiss()
        val selectedSource=source
        val window=ClassicDialog.Builder(activity).setTitle(R.string.live_source).setMessage(R.string.tv_loading)
            .setNegativeButton(R.string.tv_cancel,null).show()
        dialog=window
        movieRequest=jobs.launch {
            try {
                val sources=repository.movieSources(channel,selectedSource,includeHidden)
                if(!active||!window.isShowing)return@launch
                window.dismiss()
                if(sources.isEmpty())stateText.setText(R.string.live_no_results)
                else ready(channel.copy(movieGroup=false,variants=sources,sourceCount=sources.size))
            }catch(e:CancellationException){throw e}
            catch(_:Exception){if(window.isShowing){window.dismiss();stateText.setText(R.string.live_list_error)}}
        }
        window.setOnCancelListener{movieRequest?.cancel()}
    }

    private fun choosePlayingSource(origin: View) {
        val current = playing ?: return
        val candidates = channelAttempt?.sourceChoices.orEmpty()
        if (candidates.size < 2) return
        val player = engine ?: return
        val timeout = video.controllerShowTimeoutMs
        video.controllerShowTimeoutMs = 0
        chooseChannelSource(current.copy(variants = candidates, sourceCount = candidates.size))
        dialog?.onClosed {
            video.controllerShowTimeoutMs = timeout
            if (full && engine === player) {
                video.showController()
                origin.requestFocus()
            }
        }
    }

    private fun chooseChannelSource(channel: LiveChannel) {
        if(channel.movieGroup){withMovieSources(channel){chooseChannelSource(it)};return}
        val members = LiveChannels.channelMembers(channel)
        if (members.size < 2) {
            play(channel)
            return
        }
        val labels = members.mapIndexed { index, member ->
            val label=listOf(member.source, member.name, member.group).filter(String::isNotBlank).joinToString(" · ")
            if(channel.movieKey.isNotEmpty())"${index+1}. $label"else label
        }
        val current = members.firstOrNull { LiveChannels.sameSource(it, playing) } ?: preferredSource(channel)
        dialog = ClassicDialog.Builder(activity).setTitle(R.string.live_source)
            .setSingleChoiceItems(labels.toTypedArray(), members.indexOf(current).coerceAtLeast(0)) { window, index ->
                window.dismiss()
                play(channel, members[index])
            }.setNegativeButton(R.string.tv_cancel, null).show()
    }

    private fun chooseOrder() {
        val orders = arrayOf(s(R.string.live_sort_default), s(R.string.live_sort_alphabetical))
        dialog = ClassicDialog.Builder(activity).setTitle(R.string.live_sort)
            .setSingleChoiceItems(orders, if (alphabetical) 1 else 0) { window, index ->
                window.dismiss()
                alphabetical = index == 1
                sort.isSelected = alphabetical
                sort.contentDescription = s(R.string.live_sort) + " · " + orders[index]
                updateRows()
            }.setNegativeButton(R.string.tv_cancel, null).show()
    }

    private fun editSearch() {
        val edit = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSingleLine()
            setText(query)
            setSelection(text.length)
            setTextColor(ClassicUi.foreground)
            hint = s(R.string.live_search)
        }
        val window = ClassicDialog.Builder(activity).touchFriendly().setTitle(R.string.live_search).setView(edit)
            .setPositiveButton(R.string.live_apply, null).create()
        val ime = activity.getSystemService(InputMethodManager::class.java)
        edit.setOnEditorActionListener { _, action, event ->
            if (action == EditorInfo.IME_ACTION_DONE || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                window.dismiss()
                true
            } else false
        }
        var keyboardWasVisible = false
        val keyboard = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            val current = ViewCompat.getRootWindowInsets(edit)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            if (current) keyboardWasVisible = true
            else if (keyboardWasVisible && window.isShowing) window.dismiss()
        }
        window.setOnDismissListener {
            if (edit.viewTreeObserver.isAlive) edit.viewTreeObserver.removeOnGlobalLayoutListener(keyboard)
            ime.hideSoftInputFromWindow(edit.windowToken, 0)
            query = edit.text.toString().take(100)
            searchButton.text = query.ifBlank { s(R.string.live_search) }
            updateRows()
            searchButton.requestFocusFromTouch()
        }
        dialog = window
        window.show()
        edit.viewTreeObserver.addOnGlobalLayoutListener(keyboard)
        window.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        edit.requestFocus()
        edit.post { if (window.isShowing) ime.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun loadSelectedCategory() {
        groupRequest?.cancel()
        val selected = group ?: return
        val account = source
        if (indexedGroups.none { it.first == selected && (account == null || account == it.second) }) return
        groupRequest = jobs.launch {
            stateText.setText(R.string.live_loading)
            try {
                val loaded = repository.loadXtreamGroup(selected, account, false,mediaKind)
                groupRequest = null
                if (loaded) updateRows() else stateText.setText(R.string.live_refresh_failed)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                groupRequest = null
                stateText.setText(R.string.live_refresh_failed)
            }
        }
    }

    private data class IndexedQuery(val group: String?, val source: String?, val query: String, val tab: Int, val alphabetical: Boolean,val kind:IptvMediaKind,
        val accounts: List<String>, val allowed: Set<String>?, val hidden: Set<String>,
        val allowedChannels: Map<String, Boolean>, val hiddenChannels: Map<String, Boolean>, val revision: Long,val favourites:Set<String>)

    private fun readIndexedChannels() {
        val state = repository.state.value
        val accounts = state.lists.filter { it.enabled && it.indexed }
        val request = IndexedQuery(group, source, query, tab, alphabetical,mediaKind,
            accounts.map { "${it.xtreamCacheKey}/${it.playlistCacheKey}/${it.name}/${it.xtream?.transportStream}" },
            when (tab) { 2 -> state.favourites; 3 -> state.hidden; else -> null },
            if (tab == 3) emptySet() else state.hidden,
            when (tab) { 2 -> state.channelFavourites; 3 -> state.channelHidden; else -> emptyMap() },
            if (tab == 3) emptyMap() else state.channelHidden, repository.catalogueRevision.value,state.favourites)
        val previous = lastIndexedQuery
        if (previous == null || previous.copy(revision = request.revision) != request) indexedLimit = 200
        if (request == previous && indexedReadLimit == indexedLimit) return
        lastIndexedQuery = request
        indexedReadLimit = indexedLimit
        indexedJob?.cancel()
        if (accounts.isEmpty()) {
            indexedRows = emptyList()
            indexedGuides = emptyMap()
            moreIndexed = false
            return
        }
        val limit = indexedLimit
        indexedJob = jobs.launch {
            try {
                val terms = request.query.trim().split(Regex("\\s+")).filter(String::isNotBlank)
                val rows = repository.indexedChannels(request.group, request.source, terms, request.allowed,
                    request.hidden, limit + 1, request.alphabetical, request.allowedChannels, request.hiddenChannels, tab == 1,request.kind,groupMovies=true,favourites=request.favourites)
                val guides = withContext(Dispatchers.Default) {
                    val now = System.currentTimeMillis()
                    val job = currentCoroutineContext()
                    buildMap {
                        for (account in accounts.filter { it.guideXml.isNotBlank() }) {
                            val channels = rows.take(limit).filter { it.listId == account.id && it.tvgId.isNotBlank() }
                            val guide = UserIptvParser.guide(account.guideXml, channels.mapTo(HashSet()) { it.tvgId }, now) {
                                job.ensureActive()
                            }
                            channels.forEach { channel -> guide[channel.tvgId]?.let { put(channel.id, it) } }
                        }
                    }
                }
                if (request != lastIndexedQuery) return@launch
                val page = rows.take(limit)
                if (page == indexedRows && guides == indexedGuides && (rows.size > limit) == moreIndexed) return@launch
                indexedRows = page
                indexedGuides = guides
                moreIndexed = rows.size > limit
                updateRows(readIndexed = false)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                indexedReadLimit = 0
                stateText.setText(R.string.live_list_error)
            }
        }
    }

    private fun updateRows(readIndexed: Boolean = true) {
        val requestedKind=mediaKind
        if (readIndexed) readIndexedChannels()
        val state = repository.state.value
        val available = all.filter{it.mediaKind==mediaKind} + indexedRows
        val grouped = LiveChannels.groupChannels(available)
        groupedChannels = grouped.filterNot(LiveChannel::event).associateBy(LiveChannels::channelKey)
        val terms = app.filmmerkezi.tv.core.TextKey.fold(query).split(' ').filter(String::isNotEmpty)
        val matching = if (tab != 1 && group == null && source == null && terms.isEmpty()) grouped
        else LiveChannels.groupChannels(available.filter { channel ->
            (tab != 1 || channel.event) &&
                (channel.movieGroup || group == null || group == channel.group) && (channel.movieGroup || source == null || source == channel.source) &&
                (channel.movieGroup || terms.isEmpty() || app.filmmerkezi.tv.core.TextKey.fold(channel.name).let { name -> terms.all { it in name } })
        })
        var rows = matching.filter { channel ->
            val preferences = channel.copy(variants = allChannelMembers(channel))
            val hidden = state.isHidden(preferences)
            if (tab == 3) hidden else !hidden && (tab != 2 || state.isFavourite(preferences))
        }
        if (alphabetical) {
            val collation = java.text.Collator.getInstance()
            rows = rows.sortedWith { a, b -> collation.compare(a.name, b.name) }
        }
        updateCategories()
        listTitle.text = group ?: s(when (tab) {
            1 -> R.string.live_matches
            2 -> R.string.live_favourites
            3 -> R.string.live_hidden
            else -> when(mediaKind){IptvMediaKind.LIVE->R.string.live_all_channels;IptvMediaKind.VOD->R.string.iptv_kind_movies;IptvMediaKind.SERIES->R.string.iptv_kind_series}
        })
        sources.text = source ?: s(R.string.live_all_sources)
        empty.visibility = if (rows.isEmpty()) VISIBLE else GONE
        empty.setText(when {
            group == null && all.isEmpty() && indexedGroups.isNotEmpty() -> R.string.iptv_xtream_pick_cached_group
            all.isEmpty() && indexedRows.isEmpty() && indexedGroups.isEmpty() -> R.string.live_empty
            else -> R.string.live_no_results
        })
        if (refreshJob?.isActive != true && groupRequest?.isActive != true) stateText.text =
            activity.getString(if(mediaKind!=IptvMediaKind.LIVE)R.string.iptv_media_result_count else if (moreIndexed) R.string.live_more_result_count else R.string.live_result_count, rows.size)
        val preserve = list.hasFocus()
        chosen = rows.firstOrNull { it.id == chosen?.id } ?: rows.firstOrNull()
        if (preserve && rows.isEmpty()) focusSelectedCategory()
        adapter.submitList(rows.mapIndexed { index, channel ->
            val members = LiveChannels.channelMembers(channel)
            val guide = members.firstNotNullOfOrNull { guides[it.id] ?: indexedGuides[it.id] }
            val logo = channel.logo.ifBlank { members.firstNotNullOfOrNull { it.logo.takeIf(String::isNotBlank) } ?: guide?.logo.orEmpty() }
            Row(channel, state.isFavourite(channel.copy(variants = allChannelMembers(channel))), logo, index + 1)
        }) {
            val missingFocus=findFocus()==null||findFocus()===list
            if (requestedKind==mediaKind && (preserve && missingFocus || wantListFocus) && rows.isNotEmpty()) focusRow()
        }
        showInfo()
    }

    private fun allChannelMembers(channel: LiveChannel): List<LiveChannel> {
        if (channel.event || channel.mediaKind != IptvMediaKind.LIVE) return LiveChannels.channelMembers(channel)
        return groupedChannels[LiveChannels.channelKey(channel)]?.let { it.variants.ifEmpty { listOf(it) } }
            ?: LiveChannels.channelMembers(channel)
    }

    private fun focusRow() {
        val rows = adapter.currentList
        val position = rows.indexOfFirst { it.channel.id == chosen?.id }.coerceAtLeast(0)
        if (rows.isEmpty()) return
        val row = list.findViewHolderForAdapterPosition(position)?.itemView
        if (row?.requestFocus() == true) return
        focusId = rows[position].channel.id
        wantListFocus = true
        list.scrollToPosition(position)
        val requestedId=focusId
        list.post { if(wantListFocus&&focusId==requestedId)list.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus() }
    }

    private fun preference(hidden: Boolean) {
        val channel = chosen ?: return
        val reveal = hidden && tab == 3
        jobs.launch {
            try {
                val members=if(channel.movieGroup)repository.movieSources(channel,includeHidden=true)else allChannelMembers(channel)
                val preferences = channel.copy(variants = members)
                repository.toggleChannelPreference(preferences, hidden, reveal)
            }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { stateText.setText(R.string.live_list_error) }
        }
    }

    private fun showInfo() {
        val channel = chosen
        val members = channel?.let(LiveChannels::channelMembers).orEmpty()
        val guideChannel = members.firstOrNull { LiveChannels.sameSource(it, playing) }
            ?: members.firstOrNull { guides.containsKey(it.id) || indexedGuides.containsKey(it.id) }
            ?: members.firstOrNull()
        loadSiteGuide(guideChannel)
        val isPlaying = channel?.movieKey?.takeIf(String::isNotEmpty)?.let{it==playing?.movieKey}==true || members.any { LiveChannels.sameSource(it, playing) }
        infoTitle.text = channel?.name?.let { if (isPlaying&&channel.mediaKind==IptvMediaKind.LIVE) "$it  ·  ${s(R.string.live_heading)}" else it }
            ?: s(R.string.live_tv)
        favourite.isEnabled = channel != null
        val sourceCount=if(channel?.movieGroup==true)channel.sourceCount else members.size
        channelSources.isEnabled = sourceCount > 1
        channelSources.text = if (sourceCount > 1) "${s(R.string.live_source)} ($sourceCount)" else s(R.string.live_source)
        hideChannel.isEnabled = channel != null
        val hidden = channel?.let { repository.state.value.isHidden(it.copy(variants = allChannelMembers(it))) } == true
        hideChannel.setText(if (hidden) R.string.live_unhide else R.string.live_hide)
        val offset = (guideChannel?.let { offsets[it.listId] } ?: 0) * 60_000L
        val clock = System.currentTimeMillis()
        val programmes = guideChannel?.takeIf{it.mediaKind==IptvMediaKind.LIVE}?.let {
            (guides[it.id] ?: indexedGuides[it.id])?.programmes ?: siteGuides[it.id]?.second
        }.orEmpty()
        val current = programmes.firstOrNull { clock >= it.start + offset && clock < it.end + offset }
        val next = programmes.firstOrNull {
            it.start + offset in (current?.end?.plus(offset) ?: clock)..(clock + 12 * 60 * 60_000L)
        }
        guideProgress.visibility = if (current == null) GONE else VISIBLE
        if (current != null) guideProgress.progress =
            ((clock - current.start - offset) * 1000 / (current.end - current.start)).toInt().coerceIn(0, 1000)
        val time = DateFormat.getTimeInstance(DateFormat.SHORT)
        fun line(programme: IptvProgram, label: Int) =
            activity.getString(label, time.format(Date(programme.start + offset)), time.format(Date(programme.end + offset)), programme.title)
        info.text = if (channel == null) "" else buildList {
            val sourceNames = members.map(LiveChannel::source).filter(String::isNotBlank).distinct()
            add(listOf(
                if (members.size > 1) listOf(activity.getString(R.string.live_channel_sources_count, members.size),
                    sourceNames.joinToString(" / ")).filter(String::isNotBlank).joinToString(" · ")
                else sourceNames.firstOrNull().orEmpty(),
                channel.group
            ).filter(String::isNotBlank).joinToString(" · "))
            if (current != null) {
                add(line(current, R.string.live_now))
                if (current.description.isNotBlank()) add(current.description)
            }
            if (next != null) {
                add(line(next, R.string.live_next))
                if (current == null && next.description.isNotBlank()) add(next.description)
            }
            if (current == null && next == null && channel.mediaKind==IptvMediaKind.LIVE) add(s(R.string.live_no_guide))
        }.joinToString("\n")
    }

    private fun loadSiteGuide(channel: LiveChannel?) {
        if (!active) return
        if (channel?.id != guideChannel) {
            guideJob?.cancel()
            guideJob = null
            guideChannel = channel?.id
        }
        if (channel == null || channel.guidePage.isEmpty() || guideJob?.isActive == true) return
        val clock = android.os.SystemClock.elapsedRealtime()
        if (siteGuides[channel.id]?.let { clock - it.first < 5 * 60_000 } == true) return
        guideJob = jobs.launch {
            delay(250)
            val programmes = try {
                val policy = signedPolicy(channel) ?: return@launch
                val page = UserIptvNetwork.address(channel.guidePage) ?: return@launch
                val (bytes, _) = UserIptvNetwork.fetchBytes(page, 2 * 1024 * 1024, broadcasterPageClient(policy))
                withContext(Dispatchers.Default) { SiteLiveGuide.parse(bytes.toString(Charsets.UTF_8), channel.guideFormat) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { emptyList() }
            if (chosen?.id == channel.id) {
                siteGuides[channel.id] = android.os.SystemClock.elapsedRealtime() to programmes
                showInfo()
            }
        }
    }

    private fun refresh(force: Boolean) {
        if (refreshJob?.isActive == true) return
        val selectedGroup = group.takeIf { force }
        val selectedSource = source.takeIf { force }
        val scoped = selectedGroup != null || selectedSource != null
        val matching = if (scoped) all.filter {
            (selectedGroup == null || it.group == selectedGroup) &&
                (selectedSource == null || it.source == selectedSource)
        } else emptyList()
        val listIds = when {
            selectedGroup != null -> matching.mapNotNull { it.listId.takeIf(String::isNotEmpty) }.toSet()
            selectedSource != null -> repository.state.value.lists.filter { it.name == selectedSource }.map { it.id }.toSet()
            else -> null
        }
        val pluginSources = when {
            selectedGroup != null -> matching.filter { it.listId.isEmpty() }.map { it.source }.toSet()
            selectedSource != null -> if (installed.any { it.source == selectedSource }) setOf(selectedSource) else emptySet()
            else -> null
        }
        val refreshXtreamGroup = selectedGroup != null && indexedGroups.any {
            it.first == selectedGroup && (selectedSource == null || it.second == selectedSource)
        }
        val selectedXtreamAccounts = if (selectedGroup == null && selectedSource != null)
            repository.state.value.lists.filter { it.enabled && it.name == selectedSource && it.xtreamCacheKey.isNotEmpty() }
        else emptyList()
        refreshJob = jobs.launch {
            if (force) stateText.setText(R.string.live_loading)
            try {
                val xtreamOk = !refreshXtreamGroup ||
                    repository.loadXtreamGroup(requireNotNull(selectedGroup), selectedSource, true,mediaKind)
                for (account in selectedXtreamAccounts) repository.refreshList(account.id)
                val listsOk = repository.refresh(force, listIds)
                val fresh = withContext(Dispatchers.IO) {
                    LiveChannels.playable(LiveChannels.installed(manager, sources = pluginSources))
                }
                installed = if (pluginSources == null) fresh else {
                    val bySource = fresh.groupBy { it.source }
                    (installed.groupBy { it.source } + pluginSources.associateWith { bySource[it].orEmpty() })
                        .values.flatten()
                }
                all = installed + all.filter { it.listId.isNotEmpty() }
                refreshJob = null
                updateRows()
                if (!xtreamOk || !listsOk) stateText.setText(R.string.live_refresh_failed)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                refreshJob = null
                stateText.setText(R.string.live_refresh_failed)
            }
        }
    }

    private fun play(channel: LiveChannel, selected: LiveChannel? = null) {
        if(channel.movieGroup){withMovieSources(channel){play(it,selected)};return}
        val first=selected?:preferredSource(channel)
        if(channel.xtreamSeriesId.isNotEmpty()){openXtreamEpisodes(channel);return}
        if (LiveChannels.sameSource(first, playing) && engine != null) {
            setFullscreen(true)
            return
        }
        val keepFullscreen = full
        playing?.let { current ->
            if (LiveChannels.channelKey(current) != LiveChannels.channelKey(channel)) previousChannelKey = LiveChannels.channelKey(current)
        }
        val options = LiveChannels.channelMembers(channel)
        val resume=playing?.takeIf{it.mediaKind==IptvMediaKind.VOD&&LiveChannels.channelKey(it)==LiveChannels.channelKey(channel)}
            ?.let{engine?.currentPosition?.takeIf{it>=0}}
        channelAttempt = ChannelAttempt(
            listOf(first) + options.filterNot { LiveChannels.sameSource(it, first) },
            sourceChoices = options,
            resumePosition = resume
        )
        stop(clearAttempt = false, preserveFullscreen = keepFullscreen)
        prepareStream(first, channelAttempt)
    }
    private fun openXtreamEpisodes(series:LiveChannel) {
        dialog?.dismiss()
        val window=ClassicDialog.Builder(activity).setTitle(series.name).setMessage(R.string.tv_loading)
            .setNegativeButton(R.string.tv_cancel,null).show()
        dialog=window
        val request=jobs.launch {
            try {
                val episodes=repository.xtreamEpisodes(series)
                if(!active||!window.isShowing)return@launch
                window.dismiss()
                dialog=if(episodes.isEmpty())ClassicDialog.Builder(activity).setTitle(series.name).setMessage(R.string.live_no_results)
                    .setNegativeButton(R.string.tv_back,null).show()
                else ClassicDialog.Builder(activity).setTitle(series.name).setItems(episodes.map{it.name}.toTypedArray()){menu,index->
                    menu.dismiss();play(episodes[index])
                }.setNegativeButton(R.string.tv_back,null).show()
            }catch(e:CancellationException){throw e}
            catch(_:Exception){
                if(active&&window.isShowing){window.dismiss();dialog=ClassicDialog.Builder(activity).setTitle(series.name)
                    .setMessage(R.string.live_list_error).setPositiveButton(R.string.tv_retry){_,_->openXtreamEpisodes(series)}
                    .setNegativeButton(R.string.tv_back,null).show()}
            }
        }
        window.setOnCancelListener{request.cancel()}
    }

    private fun preferredSource(channel: LiveChannel): LiveChannel {
        val members = LiveChannels.channelMembers(channel)
        val preferred = if (channel.event) null else repository.preferredLiveSource(LiveChannels.preferenceKey(channel))
        return members.firstOrNull { preferred != null && LiveChannels.sourceFingerprint(it) == preferred }
            ?:members.firstOrNull { member -> member.movieKey.isNotEmpty()&&repository.preferredLiveSource(
                UpdateProtocol.sha(("VOD:"+LiveChannels.sourceKey(member)).toByteArray()))==LiveChannels.sourceFingerprint(member) }
            ?: members.first()
    }

    fun handleRemoteKey(event: KeyEvent): Boolean {
        if (engine == null) return false
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> 1
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> -1
            KeyEvent.KEYCODE_LAST_CHANNEL -> 0
            else -> return false
        }
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val rows = adapter.currentList
        if (rows.isEmpty()) return true
        val selected = if (direction == 0) rows.indexOfFirst { row ->
            LiveChannels.channelMembers(row.channel).any { LiveChannels.channelKey(it) == previousChannelKey }
        } else {
            val current = rows.indexOfFirst { row ->
                row.channel.movieKey.isNotEmpty()&&row.channel.movieKey==playing?.movieKey ||
                    LiveChannels.channelMembers(row.channel).any { LiveChannels.sameSource(it, playing) }
            }
            if (current < 0) {
                if (direction > 0) 0 else rows.lastIndex
            } else Math.floorMod(current + direction, rows.size)
        }
        if (selected >= 0) {
            val row = rows[selected].channel
            chosen = row
            showInfo()
            play(row)
        }
        return true
    }

    internal var lastPlaybackFailure:String?=null
        private set
    private fun playbackFailure(error:Throwable):String {
        val chain=generateSequence(error){it.cause}.take(12).toList()
        val http=chain.filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
            ?:chain.filterIsInstance<app.filmmerkezi.tv.core.DataFailure>().firstOrNull()?.httpCode
        return when {
            http!=null->"HTTP $http"
            chain.any{it is java.net.UnknownHostException}->"DNS"
            chain.any{it is javax.net.ssl.SSLException}->"TLS"
            chain.any{it is java.net.SocketTimeoutException}->"TIMEOUT"
            error is PlaybackException && error.errorCode in 4001..4999->"CODEC: ${error.errorCodeName}"
            error is PlaybackException->error.errorCodeName
            chain.any{it is app.filmmerkezi.tv.core.DataFailure&&it.kind==app.filmmerkezi.tv.core.FailureKind.UNSUPPORTED}->"HTML / RESOLVER_REQUIRED"
            else->"NETWORK / ${error.javaClass.simpleName}"
        }
    }

    private fun prepareStream(channel: LiveChannel, attempt: ChannelAttempt? = channelAttempt) {
        lastPlaybackFailure=null
        val generation = ++sourceGeneration
        resolving?.cancel()
        if(channel.listId.isNotEmpty()&&channel.xtreamOrigin.isEmpty()) {
            stateText.setText(R.string.live_loading)
            resolving=jobs.launch {
                try {
                    val source=IptvEmbeddedSources.resolve(activity,channel.url)
                    val inspected=if(source==null)UserIptvMedia.inspect(channel,UserIptvNetwork.userMediaAddress(channel.url)?.let{mediaClientForTests?.invoke(it)})else null
                    if(generation!=sourceGeneration)return@launch
                    if(source==null)startPlayer(channel,inspected?.url?:channel.url,sniffedMime=inspected?.format?.mime)
                    else startPlayer(channel,source.url,source.referer,source)
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    if(generation==sourceGeneration) {
                        lastPlaybackFailure=playbackFailure(e)
                        val code=(e as? app.filmmerkezi.tv.core.DataFailure)?.httpCode
                        advanceSource(attempt,if(code!=null)activity.getString(R.string.iptv_source_http,code)
                            else if((e as? app.filmmerkezi.tv.core.DataFailure)?.kind==app.filmmerkezi.tv.core.FailureKind.UNSUPPORTED)
                                s(R.string.iptv_source_web_page) else s(R.string.iptv_source_prepare_failed))
                    }
                }
            }
            return
        }
        if (channel.liveSiteId.isNotEmpty() || channel.playlistPage.isNotEmpty()) {
            val policy = signedPolicy(channel)
            if (policy == null) {
                advanceSource(attempt)
                return
            }
            stateText.setText(R.string.live_loading)
            resolving = jobs.launch {
                try {
                    if (channel.liveSiteId.isNotEmpty()) {
                        val invoke = requireNotNull(app.filmmerkezi.tv.core.PluginGateway.remote)
                        val result = invoke(channel.liveSiteId, "site", "liveResolve",
                            org.json.JSONObject().put("url", channel.url))
                        if (generation != sourceGeneration) return@launch
                        val referer = result.optString("referer")
                        require(referer.isEmpty() || policy.allows(referer, CommonNetworkPolicy.Use.SITE))
                        startPlayer(channel, result.getString("url"), referer)
                    } else {
                        val page = requireNotNull(UserIptvNetwork.address(channel.playlistPage))
                        val target = requireNotNull(UserIptvNetwork.address(channel.url))
                        val (bytes, _) = UserIptvNetwork.fetchBytes(page, 512 * 1024, broadcasterPageClient(policy))
                        val media = withContext(Dispatchers.Default) {
                            LiveChannels.advertisedPlaylist(bytes.toString(Charsets.UTF_8), target)
                        } ?: throw IOException("Live playlist unavailable")
                        if (generation != sourceGeneration) return@launch
                        startPlayer(channel, media)
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    if (generation == sourceGeneration) advanceSource(attempt)
                }
            }
        } else {
            try {
                if (generation == sourceGeneration) startPlayer(channel, channel.url)
            }
            catch (_: Exception) { if (generation == sourceGeneration) advanceSource(attempt) }
        }
    }

    private fun advanceSource(attempt: ChannelAttempt?, problem:String?=null) {
        if (attempt == null || channelAttempt !== attempt) {
            stateText.text=problem?:s(R.string.live_failed)
            if (full) Toast.makeText(activity, R.string.live_failed, Toast.LENGTH_SHORT).show()
            return
        }
        if (attempt.index + 1 >= attempt.channels.size) {
            channelAttempt = null
            stop(clearAttempt = false, preserveFullscreen = true)
            stateText.text=problem?:s(R.string.live_failed)
            if (full) Toast.makeText(activity, R.string.live_failed, Toast.LENGTH_SHORT).show()
            return
        }
        if(playing?.mediaKind==IptvMediaKind.VOD)engine?.currentPosition?.takeIf{it>0}?.let{attempt.resumePosition=it}
        stop(clearAttempt = false, preserveFullscreen = true)
        attempt.index++
        prepareStream(attempt.channels[attempt.index], attempt)
        if (channelAttempt === attempt && engine == null) showSourceProgress(attempt)
    }

    private fun showSourceProgress(attempt: ChannelAttempt) {
        val message = activity.getString(R.string.iptv_trying_next_source, attempt.index + 1, attempt.channels.size)
        stateText.text = message
        videoStatus.text = message
        videoStatus.visibility = VISIBLE
        layer.visibility = VISIBLE
        positionVideo()
    }

    private var resolving: Job? = null
    private var bufferingTimeout: Job? = null

    private fun broadcasterPageClient(policy: CommonNetworkPolicy): okhttp3.OkHttpClient {
        val browserClient = UserIptvNetwork.client.newBuilder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", "Mozilla/5.0").build())
        }.build()
        return NetworkPermissionGate.client(browserClient, "site") { policy.allows(it, CommonNetworkPolicy.Use.SITE) }
    }

    private fun startPlayer(channel: LiveChannel, address: String, referer: String = "",source:app.filmmerkezi.tv.core.ResolvedSource?=null,sniffedMime:String?=null) {
        val origin = XtreamIptv.server(channel.xtreamOrigin)
        val mediaUrl = (if (origin != null) UserIptvNetwork.xtreamAddress(address)?.takeIf {
            UserIptvNetwork.sameOrigin(it, origin)
        } else if(channel.listId.isNotEmpty())UserIptvNetwork.userMediaAddress(address)else UserIptvNetwork.address(address)) ?: throw IOException("Live media URL unavailable")
        val baseClient = if (channel.listId.isNotEmpty()) {
            when {
                origin != null -> UserIptvNetwork.xtreamClient(origin, media = true)
                else -> UserIptvNetwork.userMediaClient(mediaUrl)
            }
        } else {
            val policy = signedPolicy(channel)
            if (policy == null || !LiveChannels.mediaAllowed(policy, address)) {
                throw IOException("Live media source is not allowed")
            }
            if (policy.publicLiveMedia) UserIptvNetwork.publicClient
            else NetworkPermissionGate.client(UserIptvNetwork.client, "media") { policy.allows(it, CommonNetworkPolicy.Use.MEDIA) }
        }
        val transport=mediaClientForTests?.invoke(mediaUrl)?:baseClient
        val cookieClient=if(source?.sessionCookies?.isNotEmpty()==true)transport.newBuilder().cookieJar(
            app.filmmerkezi.tv.SessionCookies(app.filmmerkezi.tv.core.Contracts.source(source))).build()else transport
        val client=source?.let{app.filmmerkezi.tv.PlaybackRequestSessions.client(app.filmmerkezi.tv.core.Contracts.source(it),cookieClient)}?:cookieClient
        val item = MediaItem.Builder().setMediaId(channel.id).setUri(mediaUrl.toString())
        (sniffedMime?:UserIptvParser.mediaMime(mediaUrl))?.let(item::setMimeType)
        if(source?.type==app.filmmerkezi.tv.core.StreamType.HLS)item.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
        if(source?.type==app.filmmerkezi.tv.core.StreamType.DASH)item.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_MPD)
        item.setSubtitleConfigurations(source?.subtitles.orEmpty().filter{UserIptvNetwork.publicAddress(it.url)!=null}.map{subtitle->
            MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(subtitle.url))
                .setLanguage(subtitle.language).setLabel(subtitle.label)
                .setMimeType(if(subtitle.format.equals("srt",true))androidx.media3.common.MimeTypes.APPLICATION_SUBRIP else androidx.media3.common.MimeTypes.TEXT_VTT).build()
        })
        val upstream = OkHttpDataSource.Factory(client)
        upstream.setDefaultRequestProperties(IptvRequestHeaders.build(channel,source,referer))
        val factory = DefaultMediaSourceFactory(DataSource.Factory {
            val dataSource = upstream.createDataSource()
            object : DataSource by dataSource {
                override fun open(dataSpec: DataSpec): Long = privateIo { dataSource.open(dataSpec) }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    privateIo { dataSource.read(buffer, offset, length) }
                override fun close() = privateIo { dataSource.close() }
            }
        })
        val attempt = channelAttempt
        val hasAlternative = attempt != null && attempt.index + 1 < attempt.channels.size
        if (hasAlternative) factory.setLoadErrorHandlingPolicy(app.filmmerkezi.tv.PlaybackLoadPolicy())
        pluginPlaybackSession.activate(source?.let(app.filmmerkezi.tv.core.Contracts::source))
        if (LiveChannels.sameSource(channel, playing)) engine?.let {
            it.setMediaSource(factory.createMediaSource(item.build()))
            it.prepare();it.play();return
        }
        val preferences=app.filmmerkezi.tv.settings.SettingsRepository.get(activity).value.player
        val buffer=preferences.buffer
        val load=androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(buffer.minMs,buffer.maxMs,buffer.startMs,buffer.restartMs)
            .setTargetBufferBytes(buffer.targetBytes(Runtime.getRuntime().maxMemory()))
            .setBackBuffer(0,false).setPrioritizeTimeOverSizeThresholds(false).build()
        val player = ExoPlayer.Builder(activity).setMediaSourceFactory(factory).setLoadControl(load)
            .setSeekBackIncrementMs(preferences.seekSeconds*1000L).setSeekForwardIncrementMs(preferences.seekSeconds*1000L).build()
        engine = player
        manualText=false
        player.trackSelectionParameters=LivePlaybackPreferences.defaults(player.trackSelectionParameters,preferences)
        playing = channel
        showInfo()
        controls.show(full, chosen?.name ?: channel.name,channel.mediaKind==IptvMediaKind.LIVE, channelAttempt?.channels?.size ?: 0)
        fullscreen.isEnabled = true
        layer.visibility = VISIBLE
        video.player = player
        positionVideo()
        videoStatus.visibility = VISIBLE
        if (attempt != null && attempt.index > 0) showSourceProgress(attempt)
        else videoStatus.setText(R.string.live_loading)
        player.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks:androidx.media3.common.Tracks){
                if(engine===player&&!manualText){
                    val selected=LivePlaybackPreferences.automaticText(player.trackSelectionParameters,tracks,preferences)
                    if(selected!=player.trackSelectionParameters)player.trackSelectionParameters=selected
                }
            }
            override fun onRenderedFirstFrame() {
                if (engine === player && !channel.event) {
                    repository.rememberLiveSource(LiveChannels.preferenceKey(channel), LiveChannels.sourceFingerprint(channel))
                }
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (engine === player && (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
                        events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED))) {
                    val waiting = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING
                    if (!waiting) {
                        bufferingTimeout?.cancel()
                        bufferingTimeout = null
                    } else if (hasAlternative && bufferingTimeout?.isActive != true) {
                        bufferingTimeout = jobs.launch {
                            delay(20_000)
                            if (engine === player && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING)
                                advanceSource(attempt)
                        }
                    }
                }
                if (engine === player && (events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                        events.contains(Player.EVENT_AVAILABLE_COMMANDS_CHANGED))) controls.updateTimeline()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (engine === player && state == Player.STATE_READY) {
                    videoStatus.visibility = GONE
                    stateText.text = activity.getString(if(channel.mediaKind==IptvMediaKind.LIVE)R.string.live_result_count else R.string.iptv_media_result_count, adapter.itemCount)
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (engine !== player) return
                lastPlaybackFailure=playbackFailure(error)
                val message=when {
                    lastPlaybackFailure!!.startsWith("HTTP ")->activity.getString(R.string.iptv_source_http,lastPlaybackFailure!!.substringAfter("HTTP ").toInt())
                    lastPlaybackFailure!!.startsWith("CODEC")->activity.getString(R.string.iptv_source_codec)
                    else->s(R.string.iptv_source_prepare_failed)
                }
                advanceSource(channelAttempt,message)
            }
        })
        player.setMediaItem(item.build(),if(channel.mediaKind==IptvMediaKind.VOD)channelAttempt?.resumePosition?:0L else 0L)
        player.prepare()
        player.play()
    }

    private inline fun <T> privateIo(action: () -> T): T = try { action() }
    catch (e: IOException) { throw IOException("IPTV media request failed",e) }

    private fun signedPolicy(channel: LiveChannel) = runCatching {
        val state = manager.store.snapshot()
        if (channel.sitePackage) CommonPolicyRuntime.siteLivePolicy(state, channel.repository)
        else CommonPolicyRuntime.iptvPolicy(state, channel.repository)
    }.getOrNull()

    private fun positionVideo() {
        if (engine == null && layer.visibility != VISIBLE) return
        val params = if (full) FrameLayout.LayoutParams(-1, -1) else {
            if (preview.width == 0 || preview.height == 0) return
            val anchor = IntArray(2)
            val parent = IntArray(2)
            preview.getLocationInWindow(anchor)
            host.getLocationInWindow(parent)
            FrameLayout.LayoutParams(preview.width, preview.height).apply {
                leftMargin = anchor[0] - parent[0]
                topMargin = anchor[1] - parent[1]
            }
        }
        val before = layer.layoutParams as? FrameLayout.LayoutParams
        if (before == null || before.width != params.width || before.height != params.height ||
            before.leftMargin != params.leftMargin || before.topMargin != params.topMargin) layer.layoutParams = params
    }

    private fun setFullscreen(value: Boolean) {
        full = value
        fullScreenChanged(value)
        positionVideo()
        controls.show(value, playing?.name.orEmpty(),playing?.mediaKind==IptvMediaKind.LIVE, channelAttempt?.channels?.size ?: 0)
        if (!value) focusRow()
    }

    fun revealControls(event: KeyEvent) = controls.revealForRemote(event)

    fun handleBack(): Boolean {
        if (dialog?.isShowing == true) {
            dialog?.dismiss()
            return true
        }
        if (controls.closePanel()) return true
        if (full) { setFullscreen(false); return true }
        if (resolving?.isActive == true) {
            stop()
            focusRow()
            return true
        }
        if (engine == null) return false
        stop()
        focusRow()
        return true
    }

    fun stop(clearAttempt: Boolean = true, preserveFullscreen: Boolean = false) {
        pluginPlaybackSession.activate(null)
        sourceGeneration++
        if (clearAttempt) channelAttempt = null
        resolving?.cancel()
        resolving = null
        bufferingTimeout?.cancel()
        bufferingTimeout = null
        if (full && !preserveFullscreen) setFullscreen(false)
        video.player = null
        engine?.release()
        engine = null
        playing = null
        layer.visibility = GONE
        fullscreen.isEnabled = false
        showInfo()
    }

    fun suspendScreen() {
        refreshJob?.cancel()
        stop()
        guideJob?.cancel()
    }

    fun dispose() {
        if (!active) return
        active = false
        dialog?.dismiss()
        jobs.cancel()
        stop()
        if (host.viewTreeObserver.isAlive) host.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
        host.removeView(layer)
    }

    private data class CategoryRow(val name: String, val selected: Boolean)

    private class CategoryHolder(val button: Button) : RecyclerView.ViewHolder(button)

    private inner class Categories : ListAdapter<CategoryRow, CategoryHolder>(object : DiffUtil.ItemCallback<CategoryRow>() {
        override fun areItemsTheSame(old: CategoryRow, new: CategoryRow) = old.name == new.name
        override fun areContentsTheSame(old: CategoryRow, new: CategoryRow) = old == new
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = CategoryHolder(categoryButton("") {}.apply {
            tag = "live:category"
            layoutParams = RecyclerView.LayoutParams(-1, dp(27)).apply { bottomMargin = dp(2) }
        })

        override fun onBindViewHolder(holder: CategoryHolder, position: Int) {
            val row = getItem(position)
            holder.button.apply {
                text = row.name
                isSelected = row.selected
                setOnClickListener { selectSection(0, row.name) }
                setOnFocusChangeListener { _, focused -> if (focused) lastCategoryFocus = row.name }
                setOnKeyListener { _, key, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when {
                        key == KeyEvent.KEYCODE_DPAD_RIGHT -> focusChannelColumn()
                        key == KeyEvent.KEYCODE_DPAD_UP && holder.bindingAdapterPosition == 0 -> {
                            tabs.getChildAt(2).requestFocus()
                            true
                        }
                        key == KeyEvent.KEYCODE_DPAD_DOWN && holder.bindingAdapterPosition == itemCount - 1 -> {
                            hidden.requestFocus()
                            true
                        }
                        else -> false
                    }
                }
            }
        }
    }

    private data class Row(val channel: LiveChannel, val favourite: Boolean, val logo: String, val number: Int)
    private inner class ChannelRow : RecyclerView.ViewHolder(LinearLayout(activity)) {
        val container = itemView as LinearLayout
        val image = ImageView(activity)
        val number = ClassicUi.text(activity, "", 10f, ClassicUi.muted)
        val title = ClassicUi.text(activity, "", 13f, bold = true)
        val detail = ClassicUi.text(activity, "", 10f, ClassicUi.muted)
        val star = ClassicUi.text(activity, "", 14f, ClassicUi.gold)
        var imageJob: Job? = null
        init {
            itemView.layoutParams = RecyclerView.LayoutParams(-1, dp(37))
            container.background = liveFocus()
            container.isFocusable = true
            container.isFocusableInTouchMode = false
            container.isClickable = true
            container.gravity = android.view.Gravity.CENTER_VERTICAL
            container.setPadding(dp(9), 0, dp(6), 0)
            image.scaleType = ImageView.ScaleType.FIT_CENTER
            for (line in listOf(title, detail)) {
                line.setSingleLine()
                line.ellipsize = TextUtils.TruncateAt.END
            }
            container.addView(number, LayoutParams(dp(24), -2))
            container.addView(image, LayoutParams(dp(43), dp(29)).apply { marginEnd = dp(7) })
            container.addView(LinearLayout(activity).apply {
                orientation = VERTICAL
                addView(title)
                addView(detail)
            }, LayoutParams(0, -2, 1f))
            container.addView(star, LayoutParams(dp(22), -2))
        }
    }

    private inner class Channels : ListAdapter<Row, ChannelRow>(object : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(old: Row, new: Row) = old.channel.id == new.channel.id
        override fun areContentsTheSame(old: Row, new: Row) = old == new
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ChannelRow()
        override fun onViewRecycled(holder: ChannelRow) { holder.imageJob?.cancel() }
        override fun onBindViewHolder(holder: ChannelRow, position: Int) {
            val row = getItem(position)
            val channel = row.channel
            val members = LiveChannels.channelMembers(channel)
            holder.number.text = row.number.toString().padStart(2, '0')
            holder.title.text = channel.name
            val sources = members.map(LiveChannel::source).filter(String::isNotBlank).distinct()
            val sourceCount=if(channel.movieGroup)channel.sourceCount else members.size
            holder.detail.text = listOf(
                if (sourceCount > 1) listOf(activity.getString(R.string.live_channel_sources_count, sourceCount),
                    sources.joinToString(" / ")).filter(String::isNotBlank).joinToString(" · ")
                else sources.firstOrNull().orEmpty(),
                channel.group
            ).filter(String::isNotBlank).joinToString(" · ")
            holder.star.text = if (row.favourite) "★" else "☆"
            holder.itemView.contentDescription = holder.title.text
            holder.itemView.tag = "live:channel"
            holder.itemView.setOnFocusChangeListener { _, focused ->
                if (focused) {
                    chosen = channel
                    wantListFocus = false
                    showInfo()
                }
            }
            holder.itemView.setOnClickListener {
                chosen = channel
                showInfo()
                val playingMember = LiveChannels.channelMembers(channel).firstOrNull { LiveChannels.sameSource(it, playing) }
                if (playingMember != null && engine != null) setFullscreen(true)
                else play(channel)
            }
            holder.itemView.setOnLongClickListener { chosen = channel; preference(false); true }
            holder.itemView.setOnKeyListener { _, key, event ->
                when {
                    event.action != KeyEvent.ACTION_DOWN -> false
                    key == KeyEvent.KEYCODE_DPAD_UP && holder.bindingAdapterPosition == 0 -> { sort.requestFocus(); true }
                    key == KeyEvent.KEYCODE_DPAD_LEFT -> focusSelectedCategory()
                    key == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        focusPreviewActions()
                        true
                    }
                    else -> false
                }
            }
            if (wantListFocus && focusId == channel.id) holder.itemView.post {
                if (wantListFocus && focusId == channel.id && holder.bindingAdapterPosition != RecyclerView.NO_POSITION)
                    holder.itemView.requestFocus()
            }
            holder.imageJob?.cancel()
            holder.image.setImageResource(R.drawable.classic_logo)
            if (row.logo.isNotEmpty()) {
                logos.get(row.logo)?.let { holder.image.setImageBitmap(it); return }
                holder.imageJob = jobs.launch {
                    logoJobs.acquire()
                    try {
                        val url = UserIptvNetwork.address(row.logo) ?: return@launch
                        val client = if (channel.listId.isNotEmpty()) {
                            if (channel.publicOnly) UserIptvNetwork.publicClient else UserIptvNetwork.client
                        } else {
                            val policy = signedPolicy(channel) ?: return@launch
                            if (!policy.allows(row.logo, CommonNetworkPolicy.Use.IMAGE)) return@launch
                            NetworkPermissionGate.client(UserIptvNetwork.client, "image") { policy.allows(it, CommonNetworkPolicy.Use.IMAGE) }
                        }
                        val (bytes, _) = UserIptvNetwork.fetchBytes(url, 96 * 1024, client, 7)
                        val bitmap = withContext(Dispatchers.Default) {
                                if (url.encodedPath.endsWith(".svg", ignoreCase = true))
                                    return@withContext LiveLogos.vectorLogo(bytes)
                                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                                if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) return@withContext null
                                val opts = BitmapFactory.Options().apply {
                                    inSampleSize = Integer.highestOneBit(maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 96))
                                }
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                        }
                        if (bitmap != null) {
                            logos.put(row.logo, bitmap)
                            holder.image.setImageBitmap(bitmap)
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Keep the application logo. */ }
                    finally { logoJobs.release() }
                }
            }
        }
    }

    }
