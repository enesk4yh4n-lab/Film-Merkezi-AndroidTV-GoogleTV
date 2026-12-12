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
    openSettings: () -> Unit
) : LinearLayout(activity) {
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repository = UserIptv.get(activity)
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
    private var chosen: LiveChannel? = null
    private var playing: LiveChannel? = null
    private var engine: ExoPlayer? = null
    private var full = false
    private var tab = 0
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
    private val controls = LivePlayerControls(activity, video, { playing?.let { prepareStream(it) } }, { handleBack() })
    private val infoTitle = ClassicUi.text(activity, s(R.string.live_tv), 19f, bold = true)
    private val info = ClassicUi.text(activity, "", 12f, ClassicUi.muted)
    private val guideProgress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        progressTintList = android.content.res.ColorStateList.valueOf(0xFF5395EE.toInt())
        isFocusable = false
        visibility = GONE
    }
    private val empty = ClassicUi.text(activity, "")
    private val stateText = ClassicUi.text(activity, s(R.string.live_loading), 11f, ClassicUi.muted)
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
        control(filters, searchButton, if (narrow) 1.9f else 4f)
        if (!narrow) filters.addView(View(activity), LayoutParams(0, 1, 2f))
        control(filters, sources, if (narrow) 1.55f else 1.4f)
        control(filters, settings, 1.3f)
        addView(filters, LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        addView(columns, LayoutParams(-1, 0, 1f))
        columns.addView(catalogue, if (narrow) LayoutParams(-1, 0, 1f) else LayoutParams(0, -1, 51f))
        columns.addView(right, if (narrow) LayoutParams(-1, -2).apply { topMargin = dp(7) }
            else LayoutParams(0, -1, 49f).apply { marginStart = dp(9); topMargin = dp(27) })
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
                        if (i == 0) searchButton.requestFocus() else tabs.getChildAt(i - 1).requestFocus()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (i < 2) tabs.getChildAt(i + 1).requestFocus()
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
        right.addView(programmeCard, LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        preview.background = ClassicUi.shape(activity, 0xFF050B13.toInt(), 7f, 0xFF39516A.toInt())
        preview.addView(ClassicUi.text(activity, s(R.string.live_preview), 14f, ClassicUi.muted).apply {
            gravity = android.view.Gravity.CENTER
        }, FrameLayout.LayoutParams(-1, -1))
        right.addView(preview, LayoutParams(-1, if (narrow) dp(105) else 0, if (narrow) 0f else 1f))
        val actions = LinearLayout(activity)
        control(actions, fullscreen)
        control(actions, favourite)
        control(actions, hideChannel)
        right.addView(actions, LayoutParams(-1, -2).apply { topMargin = dp(4) })
        layer.addView(video, FrameLayout.LayoutParams(-1, -1))
        layer.addView(videoStatus, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.CENTER))
        host.addView(layer)
        host.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        wireFocus()
        fullscreen.isEnabled = false
        favourite.isEnabled = false
        hideChannel.isEnabled = false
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
                        indexedGroups = repository.indexedGroups()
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
                            state.lists.filter { it.enabled && it.xtreamCacheKey.isEmpty() }.forEach { input ->
                                val origin = input.xtream?.let { XtreamIptv.server(input.address) }
                                val rows = UserIptvParser.playlist(input.playlist, input.id, input.name, xtreamServer = origin) {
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
                        indexedGroups = repository.indexedGroups()
                    }
                    updateRows()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { stateText.setText(R.string.live_list_error) }
        }
    }

    val firstEntry: View get() = searchButton
    internal fun dialogForTest() = dialog
    fun containsFocus() = hasFocus() || layer.hasFocus()

    private fun wireFocus() {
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
        for (action in listOf(fullscreen, favourite, hideChannel)) {
            action.nextFocusUpId = refreshList.id
            action.setOnKeyListener { _, key, event ->
                if (event.action != KeyEvent.ACTION_DOWN || key != KeyEvent.KEYCODE_DPAD_LEFT) return@setOnKeyListener false
                if (action == fullscreen || action == favourite && !fullscreen.isEnabled) focusChannelColumn() else false
            }
        }
    }

    private fun focusChannelColumn(): Boolean {
        if (adapter.itemCount > 0) focusRow() else sort.requestFocus()
        return true
    }

    private fun focusPreviewActions(): Boolean {
        return (if (fullscreen.isEnabled) fullscreen else favourite).requestFocus()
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
        (all.filter { source == null || it.source == source }.map { it.group } +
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
                val loaded = repository.loadXtreamGroup(selected, account, false)
                groupRequest = null
                if (loaded) updateRows() else stateText.setText(R.string.live_refresh_failed)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                groupRequest = null
                stateText.setText(R.string.live_refresh_failed)
            }
        }
    }

    private data class IndexedQuery(val group: String?, val source: String?, val query: String, val tab: Int, val alphabetical: Boolean,
        val accounts: List<String>, val allowed: Set<String>?, val hidden: Set<String>, val revision: Long)

    private fun readIndexedChannels() {
        val state = repository.state.value
        val accounts = state.lists.filter { it.enabled && it.xtreamCacheKey.isNotEmpty() }
        val request = IndexedQuery(group, source, query, tab, alphabetical,
            accounts.map { "${it.xtreamCacheKey}/${it.name}/${it.xtream?.transportStream}" },
            when (tab) { 2 -> state.favourites; 3 -> state.hidden; else -> null },
            if (tab == 3) emptySet() else state.hidden, repository.catalogueRevision.value)
        val previous = lastIndexedQuery
        if (previous == null || previous.copy(revision = request.revision) != request) indexedLimit = 200
        if (request == previous && indexedReadLimit == indexedLimit) return
        lastIndexedQuery = request
        indexedReadLimit = indexedLimit
        indexedJob?.cancel()
        if (accounts.isEmpty() || tab == 1) {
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
                    request.hidden, limit + 1, request.alphabetical)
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
        if (readIndexed) readIndexedChannels()
        val state = repository.state.value
        val terms = app.filmmerkezi.tv.core.TextKey.fold(query).split(' ').filter(String::isNotEmpty)
        var rows = (all + indexedRows).filter { channel ->
            (if (tab == 3) channel.id in state.hidden else channel.id !in state.hidden) &&
                (tab != 1 || channel.event) && (tab != 2 || channel.id in state.favourites) &&
                (group == null || group == channel.group) && (source == null || source == channel.source) &&
                (terms.isEmpty() || app.filmmerkezi.tv.core.TextKey.fold(channel.name).let { name -> terms.all { it in name } })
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
            else -> R.string.live_all_channels
        })
        sources.text = source ?: s(R.string.live_all_sources)
        empty.visibility = if (rows.isEmpty()) VISIBLE else GONE
        empty.setText(when {
            group == null && all.isEmpty() && indexedGroups.isNotEmpty() -> R.string.iptv_xtream_pick_cached_group
            all.isEmpty() && indexedRows.isEmpty() && indexedGroups.isEmpty() -> R.string.live_empty
            else -> R.string.live_no_results
        })
        if (refreshJob?.isActive != true && groupRequest?.isActive != true) stateText.text =
            activity.getString(if (moreIndexed) R.string.live_more_result_count else R.string.live_result_count, rows.size)
        val preserve = list.hasFocus()
        chosen = rows.firstOrNull { it.id == chosen?.id } ?: rows.firstOrNull()
        if (preserve && rows.isEmpty()) focusSelectedCategory()
        adapter.submitList(rows.mapIndexed { index, channel -> Row(channel, channel.id in state.favourites,
            channel.logo.ifBlank { (guides[channel.id] ?: indexedGuides[channel.id])?.logo.orEmpty() }, index + 1) }) {
            if ((preserve && !list.hasFocus() || wantListFocus) && rows.isNotEmpty()) focusRow()
        }
        showInfo()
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
        list.post { list.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus() }
    }

    private fun preference(hidden: Boolean) {
        val channel = chosen ?: return
        jobs.launch {
            try { repository.toggle(channel.id, hidden) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { stateText.setText(R.string.live_list_error) }
        }
    }

    private fun showInfo() {
        val channel = chosen
        loadSiteGuide(channel)
        infoTitle.text = channel?.name?.let { if (channel.id == playing?.id) "$it  ·  ${s(R.string.live_heading)}" else it }
            ?: s(R.string.live_tv)
        favourite.isEnabled = channel != null
        hideChannel.isEnabled = channel != null
        hideChannel.setText(if (channel?.id in repository.state.value.hidden) R.string.live_unhide else R.string.live_hide)
        val offset = (channel?.let { offsets[it.listId] } ?: 0) * 60_000L
        val clock = System.currentTimeMillis()
        val programmes = channel?.let { (guides[it.id] ?: indexedGuides[it.id])?.programmes ?: siteGuides[it.id]?.second }.orEmpty()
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
            add(listOf(channel.source, channel.group).filter(String::isNotBlank).joinToString(" · "))
            if (current != null) {
                add(line(current, R.string.live_now))
                if (current.description.isNotBlank()) add(current.description)
            }
            if (next != null) {
                add(line(next, R.string.live_next))
                if (current == null && next.description.isNotBlank()) add(next.description)
            }
            if (current == null && next == null) add(s(R.string.live_no_guide))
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
                    repository.loadXtreamGroup(requireNotNull(selectedGroup), selectedSource, true)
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

    private fun play(channel: LiveChannel) {
        if (playing?.id == channel.id && engine != null) {
            setFullscreen(true)
            return
        }
        stop()
        prepareStream(channel)
    }

    private fun prepareStream(channel: LiveChannel) {
        resolving?.cancel()
        if (channel.liveSiteId.isNotEmpty() || channel.playlistPage.isNotEmpty()) {
            val policy = signedPolicy(channel) ?: return
            stateText.setText(R.string.live_loading)
            resolving = jobs.launch {
                try {
                    if (channel.liveSiteId.isNotEmpty()) {
                        val invoke = requireNotNull(app.filmmerkezi.tv.core.PluginGateway.remote)
                        val result = invoke(channel.liveSiteId, "site", "liveResolve",
                            org.json.JSONObject().put("url", channel.url))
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
                        startPlayer(channel, media)
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    stateText.setText(R.string.live_failed)
                    if (full) Toast.makeText(activity, R.string.live_failed, Toast.LENGTH_SHORT).show()
                }
            }
        } else startPlayer(channel, channel.url)
    }

    private var resolving: Job? = null

    private fun broadcasterPageClient(policy: CommonNetworkPolicy): okhttp3.OkHttpClient {
        val browserClient = UserIptvNetwork.client.newBuilder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", "Mozilla/5.0").build())
        }.build()
        return NetworkPermissionGate.client(browserClient, "site") { policy.allows(it, CommonNetworkPolicy.Use.SITE) }
    }

    private fun startPlayer(channel: LiveChannel, address: String, referer: String = "") {
        val origin = XtreamIptv.server(channel.xtreamOrigin)
        val mediaUrl = (if (origin != null) UserIptvNetwork.xtreamAddress(address)?.takeIf {
            UserIptvNetwork.sameOrigin(it, origin)
        } else UserIptvNetwork.address(address)) ?: return
        val client = if (channel.listId.isNotEmpty()) {
            when {
                origin != null -> UserIptvNetwork.xtreamClient(origin, media = true)
                channel.publicOnly -> UserIptvNetwork.publicClient
                else -> UserIptvNetwork.client
            }
        } else {
            val policy = signedPolicy(channel)
            if (policy == null || !LiveChannels.mediaAllowed(policy, address)) {
                stateText.setText(R.string.live_not_allowed)
                return
            }
            if (policy.publicLiveMedia) UserIptvNetwork.publicClient
            else NetworkPermissionGate.client(UserIptvNetwork.client, "media") { policy.allows(it, CommonNetworkPolicy.Use.MEDIA) }
        }
        val item = MediaItem.Builder().setMediaId(channel.id).setUri(mediaUrl.toString())
        UserIptvParser.mediaMime(mediaUrl)?.let(item::setMimeType)
        if (playing?.id == channel.id) engine?.let {
            it.setMediaItem(item.build())
            it.prepare()
            it.play()
            return
        }
        val upstream = OkHttpDataSource.Factory(client)
        if (referer.isNotEmpty()) upstream.setDefaultRequestProperties(mapOf("Referer" to referer))
        val factory = DefaultMediaSourceFactory(DataSource.Factory {
            val dataSource = upstream.createDataSource()
            object : DataSource by dataSource {
                override fun open(dataSpec: DataSpec): Long = privateIo { dataSource.open(dataSpec) }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    privateIo { dataSource.read(buffer, offset, length) }
                override fun close() = privateIo { dataSource.close() }
            }
        })
        val player = ExoPlayer.Builder(activity).setMediaSourceFactory(factory).build()
        engine = player
        playing = channel
        showInfo()
        fullscreen.isEnabled = true
        layer.visibility = VISIBLE
        video.player = player
        positionVideo()
        videoStatus.visibility = VISIBLE
        videoStatus.setText(R.string.live_loading)
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (engine === player && (events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                        events.contains(Player.EVENT_AVAILABLE_COMMANDS_CHANGED))) controls.updateTimeline()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (engine === player && state == Player.STATE_READY) {
                    videoStatus.visibility = GONE
                    stateText.text = activity.getString(R.string.live_result_count, adapter.itemCount)
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (engine !== player) return
                val wasFull = full
                stop()
                stateText.setText(R.string.live_failed)
                if (wasFull || fullscreen.hasFocus() || !containsFocus()) focusRow()
            }
        })
        player.setMediaItem(item.build())
        player.prepare()
        player.play()
    }

    private inline fun <T> privateIo(action: () -> T): T = try { action() }
    catch (_: IOException) { throw IOException("IPTV media request failed") }

    private fun signedPolicy(channel: LiveChannel) = runCatching {
        val state = manager.store.snapshot()
        if (channel.sitePackage) CommonPolicyRuntime.siteLivePolicy(state, channel.repository)
        else CommonPolicyRuntime.iptvPolicy(state, channel.repository)
    }.getOrNull()

    private fun positionVideo() {
        if (engine == null) return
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
        controls.show(value, playing?.name.orEmpty())
        if (!value) focusRow()
    }

    fun revealControls(event: KeyEvent) = controls.revealForRemote(event)

    fun handleBack(): Boolean {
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

    fun stop() {
        resolving?.cancel()
        resolving = null
        if (full) setFullscreen(false)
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
            holder.number.text = row.number.toString().padStart(2, '0')
            holder.title.text = channel.name
            holder.detail.text = listOf(channel.source, channel.group).filter(String::isNotBlank).joinToString(" · ")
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
            holder.itemView.setOnClickListener { chosen = channel; showInfo(); play(channel) }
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
                                    return@withContext liveVectorLogo(bytes)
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

    // Publisher logos may use simple paths. This parser never loads links, fonts or scripts.
    private fun liveVectorLogo(bytes: ByteArray): android.graphics.Bitmap? {
        if (bytes.size > 24 * 1024) return null
        val svg = org.jsoup.Jsoup.parse(bytes.toString(Charsets.UTF_8), "", org.jsoup.parser.Parser.xmlParser())
            .selectFirst("svg") ?: return null
        val bounds = svg.attr("viewBox").trim().split(Regex("\\s+")).mapNotNull(String::toFloatOrNull)
        if (bounds.size != 4 || bounds.any { !it.isFinite() } || bounds[2] !in 1f..4096f || bounds[3] !in 1f..4096f) return null
        val paths = svg.select("path[d][fill]")
        if (paths.isEmpty() || paths.size > 20) return null
        val scale = 144 / maxOf(bounds[2], bounds[3])
        val bitmap = android.graphics.Bitmap.createBitmap((bounds[2] * scale).toInt().coerceAtLeast(1),
            (bounds[3] * scale).toInt().coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.scale(scale, scale)
        canvas.translate(-bounds[0], -bounds[1])
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        for (path in paths) {
            val commands = path.attr("d")
            val color = path.attr("fill")
            if (!color.matches(Regex("#[a-fA-F0-9]{6}")) || commands.length > 5000) return null
            paint.color = Color.parseColor(color)
            canvas.drawPath(androidx.core.graphics.PathParser.createPathFromPathData(commands) ?: return null, paint)
        }
        return bitmap
    }
}
