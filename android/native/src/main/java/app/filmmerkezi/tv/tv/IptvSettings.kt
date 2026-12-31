package app.filmmerkezi.tv.tv

import android.app.Activity
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.widget.Button
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.updates.IptvList
import app.filmmerkezi.tv.updates.GitHubIptvSearch
import app.filmmerkezi.tv.updates.GitHubIptvResult
import app.filmmerkezi.tv.updates.GitHubIptvResults
import app.filmmerkezi.tv.updates.XtreamAccount
import app.filmmerkezi.tv.updates.XtreamIptv
import app.filmmerkezi.tv.updates.UserIptv
import app.filmmerkezi.tv.updates.UserIptvNetwork
import app.filmmerkezi.tv.updates.UserIptvParser
import app.filmmerkezi.tv.updates.PlaylistImportLimit
import app.filmmerkezi.tv.updates.IptvMediaKind
import app.filmmerkezi.tv.updates.IptvSyncPhase
import java.io.IOException
import java.io.File
import kotlinx.coroutines.*

internal class IptvSettings(private val activity: Activity, private val scope: CoroutineScope) {
    private val store = UserIptv.get(activity)
    private val github = GitHubIptvSearch()
    private var dialog: ClassicDialog? = null
    private var operation: Job? = null
    private var pendingFileRequest: FileRequest? = null
    private var pendingDownloads: FileRequest? = null
    private var searchJob: Job? = null
    private var search: Search? = null
    private val refreshing = mutableSetOf<String>()
    private val refreshFailed = mutableSetOf<String>()
    private val channelCounts = mutableMapOf<String, Pair<Long, Int>>()
    private var activeXtreamSyncId: String? = null

    private class Search(var query: String = "", var results: GitHubIptvResults? = null,
        var noNewLists: Boolean = false)

    private data class FileRequest(val directory: Boolean, val entry: IptvList?, val returnTo: () -> Unit)
    private enum class LocalFiles { APP, STORAGE }
    private data class Document(val id: String, val name: String, val directory: Boolean)
    private data class ImportedFile(val name: String, val uri: Uri, val bytes: Long? = null)
    private var active = true

    fun open() = work { store.load(); lists() }
    fun openXtream() = work { store.load(); xtreamAccounts() }

    private fun lists(focusId: String? = null) = manageLists(xtream = false, focusId)
    private fun xtreamAccounts(focusId: String? = null) = manageLists(xtream = true, focusId)

    private fun manageLists(xtream: Boolean, focusId: String?) {
        val title = if (xtream) R.string.iptv_xtream_accounts else R.string.iptv_my_lists
        val add = button(if (xtream) R.string.iptv_xtream else R.string.iptv_add_list) {
            dialog?.dismiss()
            if (xtream) editXtream(store.newList("")) else {
                search = null
                githubScreen()
            }
        }
        fun entries() = store.state.value.lists.filter { (it.xtream != null) == xtream }
        fun labels(rows: List<IptvList>) = rows.map { list ->
            val count = channelCounts[list.id]?.takeIf { it.first == list.updated }?.second
            val type = when {
                xtream -> list.xtream?.category.orEmpty().ifBlank { s(R.string.iptv_xtream_all_channels) }
                list.document.isNotEmpty() -> s(R.string.iptv_file_source)
                else -> s(R.string.iptv_address_source)
            }
            val status = when (list.id) {
                in refreshing -> s(R.string.iptv_refreshing)
                in refreshFailed -> s(R.string.live_refresh_failed)
                else -> s(if (list.enabled) R.string.settings_on else R.string.settings_off)
            }
            val sync = store.xtreamSyncProgress.value[list.id]
            val syncStatus = when {
                sync?.running == true -> activity.getString(R.string.iptv_xtream_sync_running_label,
                    sync.completedCategories, sync.totalCategories)
                sync?.paused == true -> s(R.string.iptv_xtream_sync_resume)
                else -> null
            }
            list.name + "\n" + listOfNotNull(type, count?.let { activity.getString(R.string.live_result_count, it) },
                syncStatus, status)
                .joinToString(" · ")
        }
        val rows = entries()
        val focused = rows.indexOfFirst { it.id == focusId }
        val phone=button(R.string.iptv_phone_add) {
            dialog?.dismiss()
            dialog=PhoneIptvPairingDialog(activity,scope,store).open {
                activity.window.decorView.post { if(active&&activity.hasWindowFocus())lists() }
            }
        }
        val window = menu().setTitle(title).header(if(xtream)actions(add)else actions(add,phone), add.takeIf { focused < 0 })
            .itemMaxLines(3).onInlineChoice { _, _ -> false }
            .setMessage(if (rows.isEmpty()) s(if (xtream) R.string.iptv_no_accounts else R.string.iptv_no_lists) else "")
            .setItems(labels(rows).toTypedArray()) { _, index -> entries().getOrNull(index)?.let(::options) }
            .apply { if (focused >= 0) focusItem(focused) }.create()
        dialog = window
        window.show()
        fun render() {
            val updated = entries()
            if (active && dialog === window && window.isShowing)
                window.updateItems(labels(updated), if (updated.isEmpty()) s(if (xtream) R.string.iptv_no_accounts else R.string.iptv_no_lists) else "")
        }
        refreshLabels = ::render
        val observation = scope.launch {
            store.state.collect {
                render()
                loadCounts(entries(), ::render)
            }
        }
        val syncObservation = scope.launch {
            store.xtreamSyncProgress.collect { render() }
        }
        window.onClosed {
            observation.cancel()
            syncObservation.cancel()
            if (dialog === window) refreshLabels = null
        }
    }

    private var refreshLabels: (() -> Unit)? = null
    private var countJob: Job? = null

    private fun loadCounts(rows: List<IptvList>, render: () -> Unit) {
        val missing = rows.filter { (it.playlist.isNotEmpty() || it.playlistCacheKey.isNotEmpty()) && channelCounts[it.id]?.first != it.updated }
        if (missing.isEmpty()) return
        countJob?.cancel()
        countJob = scope.launch {
            val counts = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                missing.associate { list -> list.id to (list.updated to
                    if (list.playlistCacheKey.isNotEmpty()) store.indexedPlaylistCount(list) else list.playlist.lineSequence().count {
                        job.ensureActive()
                        it.startsWith("#EXTINF:")
                    }) }
            }
            channelCounts.putAll(counts)
            render()
        }
    }

    private fun githubScreen(focusAddress: String? = null, focusTab: Int = 0) {
        val session = search ?: Search().also { search = it }
        var loading = session.results == null
        val githubTab = button(R.string.iptv_github_tab) {}.apply {
            isSelected = true
            setTextColor(ClassicUi.gold)
        }
        val addressTab = button(R.string.iptv_add_address) {
            searchJob?.cancel()
            dialog?.dismiss()
            edit(store.newList("")) { githubScreen(focusTab = 1) }
        }
        val fileTab = button(R.string.iptv_add_file) {
            searchJob?.cancel()
            dialog?.dismiss()
            folders(null, { githubScreen(focusTab = 2) })
        }
        val tabs = listOf(githubTab, addressTab, fileTab)
        val saved = store.state.value.lists.filter { it.xtream == null }.associateBy { it.address }
        val toolbar = listOf(s(R.string.live_refresh))
        fun rows() = session.results?.rows.orEmpty()
        fun summary(): String {
            val results = session.results
            val title = session.query.ifBlank { s(R.string.iptv_github_general) }
            val status = when {
                results == null -> s(R.string.live_loading)
                results.partial -> s(if (rows().isEmpty()) R.string.iptv_github_failed else R.string.iptv_github_partial)
                rows().isEmpty() -> s(R.string.iptv_github_empty)
                session.noNewLists -> s(R.string.iptv_github_no_new)
                else -> ""
            }
            return listOf(activity.getString(R.string.iptv_github_summary, title, rows().size), status)
                .filter(String::isNotBlank).joinToString("\n")
        }
        fun labels() = toolbar + rows().map { row ->
            val count = activity.getString(R.string.live_result_count, row.channelCount)
            val details = listOfNotNull(count, row.matches.joinToString(", ").takeIf(String::isNotBlank),
                saved[row.address.toString()]?.let { s(R.string.iptv_github_saved) })
            "${row.path} · ${row.repository}\n${details.joinToString(" · ")}"
        } + listOfNotNull(session.results?.nextPage?.let {
            s(if (loading) R.string.live_loading else R.string.iptv_github_more)
        })

        lateinit var window: ClassicDialog
        fun discover(page: Int? = null, force: Boolean = false) {
            searchJob?.cancel()
            val query = session.query
            loading = true
            val message = if (page == null && session.results != null) summary() + "\n" + s(R.string.live_loading) else summary()
            window.updateItems(labels(), message)
            searchJob = scope.launch {
                val result = try {
                    withContext(Dispatchers.IO) { github.discover(query, force, page ?: 1) }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { GitHubIptvResults(emptyList(), partial = true, nextPage = page) }
                if (!active || dialog !== window || !window.isShowing) return@launch
                val previous = session.results
                val existing = previous?.rows.orEmpty()
                val combined = if (page == null && !result.partial) result.rows
                    else (existing + result.rows).distinctBy { it.address }
                session.noNewLists = page != null && !result.partial && combined.size == existing.size
                session.results = result.copy(rows = combined, nextPage = if (result.partial && result.rows.isEmpty())
                    page ?: previous?.nextPage else result.nextPage)
                loading = false
                val footer = toolbar.size + existing.size
                val focusedIndex = window.currentFocus?.tag?.toString()?.substringAfter("classic-dialog-row:", "")?.toIntOrNull()
                val focusedResult = focusedIndex?.let { existing.getOrNull(it - toolbar.size) }
                val restoredIndex = focusedResult?.let { row -> combined.indexOfFirst { it.address == row.address } } ?: -1
                val restore = when {
                    page != null && focusedIndex == footer -> footer.coerceAtMost(labels().lastIndex)
                    page == null && restoredIndex >= 0 && focusedIndex != toolbar.size + restoredIndex -> toolbar.size + restoredIndex
                    page == null && focusedIndex != null && focusedIndex >= labels().size -> labels().lastIndex
                    else -> null
                }
                window.updateItems(labels(), summary(), restore)
            }
        }
        val keyboard = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
            as android.view.inputmethod.InputMethodManager
        val input = EditText(activity).apply {
            id = View.generateViewId()
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            background = ClassicUi.focus(activity)
            setTextColor(ClassicUi.foreground)
            setHintTextColor(ClassicUi.muted)
            hint = s(R.string.iptv_github_hint)
            filters = arrayOf(android.text.InputFilter.LengthFilter(80))
            val inset = ClassicUi.u(activity, 11f)
            setPadding(inset, 0, inset, 0)
            setText(session.query)
            setSelection(text.length)
            setOnClickListener { keyboard.showSoftInput(this, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }
        }
        fun submitQuery() {
            val value = input.text.toString().trim().takeIf { it.any(Char::isLetterOrDigit) }.orEmpty()
            keyboard.hideSoftInputFromWindow(input.windowToken, 0)
            if (value != session.query) {
                session.query = value
                session.results = null
                session.noNewLists = false
            }
            discover(force = session.results != null)
        }
        val submit = button(R.string.iptv_github_submit, ::submitQuery)
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, submit.textSize)
        input.setOnEditorActionListener { _, action, _ ->
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) false
            else { submitQuery(); true }
        }
        val searchRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            val height = ClassicUi.u(activity, 36f)
            addView(input, LinearLayout.LayoutParams(0, height, 1f))
            addView(submit, LinearLayout.LayoutParams(ClassicUi.u(activity, 82f), height).apply {
                marginStart = ClassicUi.u(activity, 6f)
            })
        }
        val rowFocus = rows().indexOfFirst { it.address.toString() == focusAddress }
        window = menu().setTitle(R.string.iptv_add_list).setMessage(summary()).itemMaxLines(2)
            .header(actions(*tabs.toTypedArray()), tabs[focusTab].takeIf { rowFocus < 0 })
            .searchRow(searchRow)
            .apply { if (rowFocus >= 0) focusItem(toolbar.size + rowFocus) }
            .onInlineChoice { _, index ->
                val page = session.results?.nextPage
                if (index == 0) discover(force = true)
                else if (index == toolbar.size + rows().size && page != null && !loading) discover(page)
                index == 0 || index >= toolbar.size + rows().size
            }
            .setItems(labels().toTypedArray()) { _, index ->
                searchJob?.cancel()
                val row = rows()[index - toolbar.size]
                val entry = saved[row.address.toString()] ?: store.newList(row.path.substringAfterLast('/').take(100))
                    .copy(address = row.address.toString())
                edit(entry) { githubScreen(row.address.toString()) }
            }.create()
        dialog = window
        window.setOnCancelListener { searchJob?.cancel(); lists() }
        window.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window.show()
        if (session.results == null) discover()
    }

    private fun folders(entry: IptvList?, returnTo: () -> Unit, tree: Uri? = null,
        parents: List<Document> = emptyList(), localFiles: LocalFiles? = null, notice: Int? = null) {
        val current = parents.lastOrNull()
        val location = button(R.string.iptv_select_folder) {
            dialog?.dismiss()
            launchPicker(FileRequest(true, entry, returnTo))
        }
        val single = button(R.string.iptv_select_file) {
            dialog?.dismiss()
            launchPicker(FileRequest(false, entry, returnTo))
        }
        val local = button(R.string.iptv_app_files) {
            operation?.cancel()
            dialog?.dismiss()
            folders(entry, returnTo, localFiles = LocalFiles.APP)
        }
        fun back() {
            operation?.cancel()
            when {
                parents.isNotEmpty() -> folders(entry, returnTo, tree, parents.dropLast(1), localFiles)
                localFiles != null || tree != null -> folders(entry, returnTo)
                else -> returnTo()
            }
        }
        var documents = emptyList<Document>()
        val browsing = tree != null || localFiles != null
        val title = when (localFiles) {
            LocalFiles.APP -> R.string.iptv_app_files
            LocalFiles.STORAGE -> R.string.iptv_device_storage
            null -> R.string.iptv_add_file
        }
        val window = menu().setTitle(current?.name ?: s(title))
            .setMessage(if (browsing) R.string.live_loading else R.string.iptv_select_location_hint)
            .header(actions(location, single, local), if (localFiles == LocalFiles.APP) local else location)
            .onInlineChoice { _, _ -> false }
            .setItems(emptyArray()) { _, index ->
                val document = documents.getOrNull(index) ?: return@setItems
                if (document.directory) folders(entry, returnTo, tree, parents + document, localFiles)
                else {
                    val uri = if (localFiles != null) Uri.fromFile(File(document.id))
                        else DocumentsContract.buildDocumentUriUsingTree(requireNotNull(tree), document.id)
                    importDocument(uri, document.name, entry) { folders(entry, returnTo, tree, parents, localFiles) }
                }
            }.create()
        dialog = window
        window.setOnCancelListener { back() }
        window.show()
        if (!browsing) return
        operation = scope.launch {
            try {
                val (rows, locationPath) = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    if (localFiles != null) localDocuments(localFiles, current) { job.ensureActive() }
                    else children(requireNotNull(tree), current?.id) { job.ensureActive() } to null
                }
                documents = rows
                val status = listOfNotNull(notice?.let(::s), locationPath?.let{activity.getString(R.string.iptv_folder_location,it)}, if (documents.isNotEmpty()) null
                    else if (locationPath != null) activity.getString(R.string.iptv_empty_local_folder, locationPath)
                    else s(R.string.iptv_empty_folder)).joinToString("\n")
                if (active && dialog === window && window.isShowing)
                    window.updateItems(documents.map { if (it.directory) "›  ${it.name}" else it.name }, status)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (active && dialog === window && window.isShowing) {
                    if (localFiles == LocalFiles.APP) window.updateItems(emptyList(), s(R.string.iptv_file_unavailable))
                    else {
                        window.dismiss()
                        folders(entry, returnTo, localFiles = LocalFiles.APP, notice = R.string.iptv_folder_unavailable)
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun localDocuments(location: LocalFiles, current: Document?, check: () -> Unit): Pair<List<Document>, String?> {
        val roots = when (location) {
            LocalFiles.APP -> {
                val external = runCatching { activity.getExternalFilesDirs(Environment.DIRECTORY_DOWNLOADS) }
                    .getOrDefault(emptyArray()).filterNotNull().mapNotNull { file ->
                        runCatching { file.canonicalFile.takeIf { it.isDirectory && it.canRead() } }.getOrNull()
                    }
                external.distinct().ifEmpty { listOf(File(activity.filesDir, "iptv-import").apply { mkdirs() }.canonicalFile) }
            }
            LocalFiles.STORAGE -> {
                val primary=Environment.getExternalStorageDirectory().canonicalFile
                val removable=runCatching{activity.getExternalFilesDirs(null)}.getOrDefault(emptyArray()).filterNotNull().mapNotNull { files ->
                    val data=files.parentFile?.parentFile
                    data?.takeIf{it.name=="data"&&it.parentFile?.name=="Android"}?.parentFile?.parentFile
                }
                (listOf(primary)+removable).map{it.canonicalFile}.filter{it.isDirectory&&it.canRead()}.distinct()
                    .ifEmpty{throw IOException("IPTV storage unavailable")}
            }
        }
        val parent = current?.let { File(it.id).canonicalFile } ?: roots.singleOrNull()
        if (parent == null) return roots.mapIndexed { index, file ->
            Document(file.path, if(location==LocalFiles.APP)activity.getString(R.string.iptv_app_volume,index+1)
                else file.path, true)
        } to null
        require(roots.any { parent == it || parent.path.startsWith(it.path + File.separator) })
        if (!parent.exists()) return emptyList<Document>() to parent.path
        val files = parent.listFiles() ?: throw IOException("IPTV folder unavailable")
        return files.mapNotNull { file ->
            check()
            val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return@mapNotNull null
            if (canonical.parentFile != parent || !file.isDirectory && (!file.isFile || !supportedFile(file.name))) null
            else Document(canonical.path, file.name, file.isDirectory)
        }.sortedWith(documentOrder) to parent.path
    }

    private fun children(tree: Uri, parentId: String?, check: () -> Unit): List<Document> {
        val root = parentId ?: DocumentsContract.getTreeDocumentId(tree)
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        return activity.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    check()
                    val name = cursor.getString(1) ?: continue
                    val directory = cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                    if (directory || supportedFile(name)) add(Document(cursor.getString(0), name, directory))
                }
            }.sortedWith(documentOrder)
        } ?: throw IOException("IPTV folder unavailable")
    }

    private fun launchPicker(request: FileRequest) {
        val singleActions = listOf(Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_GET_CONTENT)
        val actions = if (request.directory) listOf(Intent.ACTION_OPEN_DOCUMENT_TREE) + singleActions else singleActions
        for (action in actions) {
            val directory = action == Intent.ACTION_OPEN_DOCUMENT_TREE
            val intent = Intent(action).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (!directory) intent.addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            if (action == Intent.ACTION_GET_CONTENT) intent.putExtra(Intent.EXTRA_MIME_TYPES,
                arrayOf("audio/x-mpegurl", "audio/mpegurl", "application/vnd.apple.mpegurl", "application/x-mpegurl"))
            val pickers = activity.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                .filterNot {
                    val target = it.activityInfo
                    // The TV photo picker forwards non-photo requests to the same Documents stub.
                    target.packageName == "com.android.tv.frameworkpackagestubs" ||
                        ".photopicker." in target.name
                }
            for (picker in pickers) {
                val target = picker.activityInfo
                try {
                    pendingFileRequest = request.copy(directory = directory)
                    activity.startActivityForResult(Intent(intent).setClassName(target.packageName, target.name), PICK)
                    return
                } catch (_: ActivityNotFoundException) {
                    pendingFileRequest = null
                } catch (_: SecurityException) {
                    pendingFileRequest = null
                }
            }
        }
        if (Build.VERSION.SDK_INT > 28) {
            folders(request.entry, request.returnTo, localFiles = LocalFiles.APP, notice = R.string.iptv_system_picker_missing)
        } else if (activity.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
            folders(request.entry, request.returnTo, localFiles = LocalFiles.STORAGE)
        } else {
            pendingDownloads = request
            activity.requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), DOWNLOAD_PERMISSION)
        }
    }

    fun permissionResult(request: Int, granted: Boolean) {
        if (request != DOWNLOAD_PERMISSION) return
        val pending = pendingDownloads ?: return
        pendingDownloads = null
        if (!active) return
        if (granted) folders(pending.entry, pending.returnTo, localFiles = LocalFiles.STORAGE)
        else folders(pending.entry, pending.returnTo, localFiles = LocalFiles.APP, notice = R.string.iptv_downloads_denied)
    }

    fun result(request: Int, code: Int, data: Intent?): Boolean {
        if (request != PICK) return false
        val pending = pendingFileRequest ?: return false
        pendingFileRequest = null
        val uri = data?.data
        if (code != Activity.RESULT_OK || uri == null || uri.scheme != "content") {
            folders(pending.entry, pending.returnTo)
        } else if (pending.directory) {
            folders(pending.entry, pending.returnTo, uri)
        } else {
            importDocument(uri, null, pending.entry) { folders(pending.entry, pending.returnTo) }
        }
        return true
    }

    private fun importDocument(uri: Uri, displayName: String?, existing: IptvList?, returnTo: () -> Unit) {
        var parsed: ImportedFile? = null
        progress(returnTo = { parsed?.let { file ->
            val draft = existing ?: store.newList(file.name)
            edit(draft, returnTo, file) { lists(draft.id) }
        } ?: returnTo() }, onError = returnTo, failure = R.string.iptv_file_invalid) {
            parsed = withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                val name = displayName ?: activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
                    null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                require(name != null && supportedFile(name))
                // Do not read large lists into a String before showing the form. Parse on save, on the IO dispatcher.
                activity.contentResolver.openInputStream(uri)?.use { stream ->
                    val prefix = ByteArray(16)
                    var n = 0
                    while (n < prefix.size) {
                        val read = stream.read(prefix, n, prefix.size - n)
                        if (read < 0) break
                        n += read
                    }
                    require(n > 0 && prefix.copyOf(n).toString(Charsets.UTF_8).removePrefix("\uFEFF").startsWith("#EXTM3U"))
                } ?: throw IOException("IPTV document unavailable")
                job.ensureActive()
                val title = name.substringBeforeLast('.').take(100).ifBlank { name.take(100) }
                val size = runCatching { activity.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { n -> n > 0 } } }.getOrNull()
                ImportedFile(title, uri, size)
            }
        }
    }

    private fun supportedFile(name: String) = name.endsWith(".m3u", true) || name.endsWith(".m3u8", true)
    private val documentOrder = compareBy<Document> { !it.directory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }

    private fun options(list: IptvList) {
        val returnTo = { if (list.xtream == null) lists(list.id) else xtreamAccounts(list.id) }
        val labels = listOf(R.string.iptv_edit, if (list.enabled) R.string.iptv_disable else R.string.iptv_enable,
            if (list.id in refreshFailed) R.string.iptv_retry_refresh else R.string.live_refresh, R.string.iptv_remove) +
            when {
                list.xtream != null && list.enabled -> listOf(R.string.iptv_xtream_sync)
                list.document.isNotEmpty() -> listOf(R.string.iptv_replace_file)
                else -> emptyList()
            }
        show(menu().touchFriendly().setTitle(list.name).setItems(labels.map(::s).toTypedArray()) { _, i ->
            when (i) {
                0 -> if (list.xtream == null) edit(list) else editXtream(list)
                1 -> progress(returnTo = returnTo) { store.enabled(list.id, !list.enabled) }
                2 -> refresh(list, returnTo)
                3 -> show(menu().touchFriendly().setTitle(R.string.iptv_remove)
                    .setMessage(R.string.iptv_remove_confirm)
                    .setPositiveButton(R.string.iptv_remove) { _, _ ->
                        progress(returnTo = returnTo) {
                            store.remove(list.id)
                            release(list.document)
                        }
                    }.setNegativeButton(R.string.tv_cancel) { _, _ -> options(list) })
                4 -> if (list.document.isNotEmpty()) folders(list, returnTo)
                else if (store.xtreamSyncProgress.value[list.id]?.running == true) {
                    showXtreamSync(list, returnTo)
                } else if (list.xtreamCacheKey.isNotEmpty()) {
                    scope.launch {
                        try {
                            store.startXtreamSync(list.id)
                            showXtreamSync(list, returnTo)
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) {
                            message(R.string.iptv_xtream_failed)
                            returnTo()
                        }
                    }
                } else progress(returnTo = { showXtreamSync(list, returnTo) },
                    failure = R.string.iptv_xtream_failed) {
                    val base = requireNotNull(XtreamIptv.server(list.address))
                    val account = requireNotNull(list.xtream)
                    val session = XtreamIptv.login(base, account)
                    val indexed = list.copy(xtream = XtreamAccount(account.username, account.password,
                        transportStream = session.transportStream))
                    store.saveIndexed(indexed, session.categories)
                    store.startXtreamSync(list.id)
                }
            }
        })
        dialog?.setOnCancelListener { returnTo() }
    }

    private fun showXtreamSync(list: IptvList, returnTo: () -> Unit) {
        val text = ClassicUi.text(activity, "")
        val window = menu().setTitle(list.name).setView(text)
            .setNegativeButton(R.string.iptv_xtream_sync_pause) { _, _ ->
                scope.launch {
                    store.pauseXtreamSync(list.id)
                    if (active) returnTo()
                }
            }.create()
        dialog = window
        activeXtreamSyncId = list.id
        val observer = scope.launch {
            store.xtreamSyncProgress.collect { progress ->
                val value = progress[list.id] ?: return@collect
                if (!active || dialog !== window) return@collect
                text.text = when {
                    value.running -> activity.getString(R.string.iptv_xtream_sync_progress,
                        value.completedCategories, value.totalCategories, value.failedCategories) +
                        if (value.currentCategory.isBlank()) "" else "\n" +
                            activity.getString(R.string.iptv_xtream_sync_current, value.currentCategory)
                    value.paused -> activity.getString(R.string.iptv_xtream_sync_paused,
                        value.completedCategories, value.totalCategories, value.failedCategories)
                    value.totalCategories == 0 -> s(R.string.iptv_xtream_sync_up_to_date)
                    else -> activity.getString(R.string.iptv_xtream_sync_complete,
                        value.completedCategories, value.failedCategories)
                }
                window.getButton(DialogInterface.BUTTON_NEGATIVE).text =
                    activity.getString(if (value.running) R.string.iptv_xtream_sync_pause else R.string.iptv_xtream_sync_close)
            }
        }
        window.onClosed {
            observer.cancel()
            if (activeXtreamSyncId == list.id) activeXtreamSyncId = null
        }
        window.setOnCancelListener {
            if (store.xtreamSyncProgress.value[list.id]?.running == true)
                scope.launch { store.pauseXtreamSync(list.id) }
            if (active) returnTo()
        }
        window.show()
    }

    private fun refresh(list: IptvList, returnTo: () -> Unit) {
        val id = list.id
        if (!refreshing.add(id)) { returnTo(); return }
        refreshFailed.remove(id)
        returnTo()
        scope.launch {
            try { store.refreshList(id) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { refreshFailed.add(id) }
            finally {
                refreshing.remove(id)
                if (active) refreshLabels?.invoke()
            }
        }
    }

    private fun edit(list: IptvList, returnTo: () -> Unit = { lists(list.id) }) = edit(list, returnTo, null)

    private fun edit(list: IptvList, returnTo: () -> Unit, file: ImportedFile?, onSaved: () -> Unit = returnTo) {
        val form = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        fun field(label: Int, value: String, kind: Int): EditText {
            form.addView(ClassicUi.text(activity, s(label)))
            return EditText(activity).apply {
                setSingleLine()
                setTextColor(ClassicUi.foreground)
                setText(value)
                inputType = kind
                contentDescription = s(label)
                form.addView(this)
            }
        }
        val text = InputType.TYPE_CLASS_TEXT
        val url = text or InputType.TYPE_TEXT_VARIATION_URI
        val name = field(R.string.iptv_name, list.name, text)
        val address = if (file == null && list.document.isEmpty()) field(R.string.iptv_address, list.address, url) else null
        val guide = field(R.string.iptv_guide, list.guideAddress, url)
        val offset = field(R.string.iptv_offset, list.offsetMinutes.toString(), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED)
        var selectedKind = list.importKind
        val kinds = listOf(null, IptvMediaKind.LIVE, IptvMediaKind.VOD, IptvMediaKind.SERIES)
        fun kindLabel(kind: IptvMediaKind?) = s(when(kind) {
            null -> R.string.iptv_import_auto
            IptvMediaKind.LIVE -> R.string.iptv_kind_live
            IptvMediaKind.VOD -> R.string.iptv_kind_movies
            IptvMediaKind.SERIES -> R.string.iptv_kind_series
        })
        form.addView(ClassicUi.text(activity, s(R.string.iptv_import_kind)), 2)
        val kindButton = ClassicUi.button(activity, kindLabel(selectedKind)) {}.apply { tag = "iptv:import-kind" }
        kindButton.setOnClickListener {
            val parent = dialog
            val choose = menu().setTitle(R.string.iptv_import_kind)
                .setItems(kinds.map(::kindLabel).toTypedArray()) { _, index ->
                    selectedKind = kinds[index]; kindButton.text = kindLabel(selectedKind); dialog = parent
                }.create()
            choose.setOnCancelListener { dialog = parent }
            dialog = choose
            choose.show()
        }
        form.addView(kindButton, 3, LinearLayout.LayoutParams(-1, ClassicUi.u(activity, 40f)).apply {
            topMargin=ClassicUi.u(activity, 3f);bottomMargin=ClassicUi.u(activity, 4f)
        })
        form.addView(ClassicUi.text(activity, s(R.string.iptv_import_kind_hint), 11f, ClassicUi.muted), 4)
        var submitted = false
        val window = menu().touchFriendly().setTitle(R.string.iptv_edit).setView(form)
            .setPositiveButton(R.string.live_apply) { _, _ ->
                submitted = true
                val minutes = offset.text.toString().trim().toIntOrNull()
                if (minutes == null || minutes !in -840..840) {
                    message(R.string.live_list_error)
                    edit(list.copy(name = name.text.toString(), address = address?.text?.toString().orEmpty(),
                        guideAddress = guide.text.toString(), importKind = selectedKind), returnTo, file, onSaved)
                } else progress(returnTo = onSaved, onCancel = returnTo, onError = { edit(list.copy(name = name.text.toString(),
                    address = address?.text?.toString().orEmpty(), guideAddress = guide.text.toString(), offsetMinutes = minutes, importKind = selectedKind), returnTo, file, onSaved) },
                    background = true, cancelWork = { store.cancelFileImport(list.id) },
                    failure = if (file == null) R.string.live_list_error else R.string.iptv_file_invalid) {
                    val draft = list.copy(name = name.text.toString(), address = address?.text?.toString().orEmpty(),
                        guideAddress = guide.text.toString(), offsetMinutes = minutes, importKind = selectedKind)
                    val importing = dialog
                    val observation = scope.launch {
                        store.fileSyncProgress.collect { values -> values[list.id]?.let { value ->
                            if (active && dialog === importing && importing?.isShowing == true)
                                importing.updateItems(emptyList(), activity.getString(R.string.iptv_import_progress, value.records) +
                                    (value.percent?.let { " · $it%" } ?: ""))
                        } }
                    }
                    try {
                    if (file == null) store.beginListSync(draft).await() else {
                        val resolver = activity.applicationContext.contentResolver
                        store.beginFileImport(draft, file.bytes) {
                            resolver.openInputStream(file.uri) ?: throw IOException("IPTV document unavailable")
                        }.await()
                        release(list.document)
                    }
                    } finally { observation.cancel() }
                }
            }.create()
        dialog = window
        window.setOnCancelListener { if (!submitted) { release(list.document); returnTo() } }
        window.show()
        window.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun editXtream(list: IptvList) {
        val form = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        fun field(label: Int, value: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText {
            form.addView(ClassicUi.text(activity, s(label)))
            return EditText(activity).apply {
                setSingleLine()
                inputType = type
                setTextColor(ClassicUi.foreground)
                setText(value)
                contentDescription = s(label)
                form.addView(this)
            }
        }
        val previous = XtreamIptv.server(list.address)
        val address = previous?.newBuilder()?.port(if (previous.isHttps) 443 else 80)?.build()?.toString() ?: list.address
        val host = field(R.string.iptv_xtream_server, address, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val port = field(R.string.iptv_xtream_port, previous?.port?.toString().orEmpty(), InputType.TYPE_CLASS_NUMBER)
        val user = field(R.string.iptv_xtream_username, list.xtream?.username.orEmpty())
        val password = field(R.string.iptv_xtream_password, list.xtream?.password.orEmpty(),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val window = menu().setTitle(R.string.iptv_xtream)
            .setView(form).setPositiveButton(R.string.live_apply) { _, _ ->
                val entered = list.copy(address = host.text.toString().trim())
                val account = runCatching {
                    XtreamAccount(user.text.toString().trim(), password.text.toString())
                }.getOrNull()
                val parsed = XtreamIptv.server(entered.address)
                val typedPort = port.text.toString().trim()
                val server = if (typedPort.isEmpty()) parsed
                    else typedPort.toIntOrNull()?.takeIf { it in 1..65535 }?.let { parsed?.newBuilder()?.port(it)?.build() }
                if (account == null || server == null) {
                    message(if (server == null) R.string.iptv_xtream_invalid else R.string.iptv_xtream_login_fields)
                    editXtream(entered.copy(address = server?.toString() ?: entered.address, xtream = account ?: list.xtream))
                } else {
                    val saved = entered.copy(name = list.name.ifBlank { server.host }, address = server.toString(), xtream = account)
                    if (server.isHttps) authenticateXtream(saved, server, account) else confirmXtreamHttp(saved, server, account)
                }
            }.setNegativeButton(R.string.tv_back) { _, _ -> xtreamAccounts() }.create()
        dialog = window
        window.setOnCancelListener { xtreamAccounts() }
        window.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.show()
        window.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun confirmXtreamHttp(list: IptvList, server: okhttp3.HttpUrl, account: XtreamAccount,
        afterHttpsFailure: Boolean = false) {
        val warning = s(R.string.iptv_xtream_http_warning)
        val message = if (afterHttpsFailure) s(R.string.iptv_xtream_https_failed) + "\n\n" + warning else warning
        show(menu().setTitle(R.string.iptv_xtream_http)
            .setMessage(message)
            .setNegativeButton(R.string.tv_cancel) { _, _ -> editXtream(list) }
            .setPositiveButton(R.string.iptv_xtream_http) { _, _ ->
                authenticateXtream(list.copy(address = server.toString()), server, account)
            })
        dialog?.setOnCancelListener { editXtream(list) }
        dialog?.getButton(android.content.DialogInterface.BUTTON_NEGATIVE)?.requestFocus()
    }

    private fun authenticateXtream(list: IptvList, server: okhttp3.HttpUrl, account: XtreamAccount) {
        fun cancel() { operation?.cancel(); editXtream(list) }
        val window = menu().setTitle(R.string.iptv_xtream_accounts)
            .setMessage(R.string.live_loading).setNegativeButton(R.string.tv_cancel) { _, _ -> cancel() }.create()
        dialog = window
        window.setOnCancelListener { cancel() }
        window.show()
        operation = scope.launch {
            try {
                val session = XtreamIptv.login(server, account)
                if (!active || dialog !== window) return@launch
                window.dismiss()
                xtreamCategories(list, account, session)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (!active || dialog !== window) return@launch
                window.dismiss()
                if (e is XtreamIptv.Rejected) {
                    message(R.string.iptv_xtream_rejected)
                    editXtream(list)
                } else if (server.isHttps) {
                    val fallback = server.newBuilder().scheme("http").port(if (server.port == 443) 80 else server.port).build()
                    confirmXtreamHttp(list, fallback, account, afterHttpsFailure = true)
                } else {
                    message(R.string.iptv_xtream_connection_failed)
                    editXtream(list)
                }
            }
        }
    }

    private fun xtreamCategories(list: IptvList, account: XtreamAccount, session: XtreamIptv.Login, filter: String = "") {
        fun save(category: XtreamIptv.Category?) {
            val value = list.copy(xtream = XtreamAccount(account.username, account.password,
                category?.name.orEmpty(), session.transportStream, category?.id.orEmpty()))
            progress(onError = {
                if (session.categories.isEmpty()) editXtream(list.copy(xtream = account))
                else xtreamCategories(list, account, session, filter)
            }, returnTo = { xtreamAccounts() },
                failure = R.string.iptv_xtream_failed) {
                if (session.categories.isEmpty()) {
                    require(list.xtreamCacheKey.isEmpty())
                    store.save(value)
                } else {
                    store.saveIndexed(value, session.categories)
                    if (category != null && !store.loadXtreamGroup(category.name, value.name, false,XtreamIptv.categoryKind(category.id)))
                        message(R.string.live_refresh_failed)
                }
            }
        }
        if (session.categories.isEmpty()) { save(null); return }
        val categories = session.categories.filter { it.name.contains(filter, ignoreCase = true) }
        val labels = listOf(s(R.string.iptv_xtream_find_category), s(R.string.iptv_xtream_all_channels)) + categories.map { it.name }
        val menu = menu().setTitle(R.string.iptv_xtream_category)
            .setItems(labels.toTypedArray()) { _, index ->
                when (index) {
                    0 -> {
                        val input = EditText(activity).apply {
                            setSingleLine(); setTextColor(ClassicUi.foreground); setText(filter)
                            hint = s(R.string.iptv_xtream_find_category)
                        }
                        show(menu().setTitle(R.string.iptv_xtream_find_category).setView(input)
                            .setPositiveButton(R.string.iptv_github_submit) { _, _ ->
                                xtreamCategories(list, account, session, input.text.toString().trim())
                            }.setNegativeButton(R.string.tv_back) { _, _ -> xtreamCategories(list, account, session, filter) })
                        dialog?.setOnCancelListener { xtreamCategories(list, account, session, filter) }
                    }
                    1 -> save(null)
                    else -> save(categories[index - 2])
                }
            }.setNegativeButton(R.string.tv_back) { _, _ -> xtreamAccounts() }.create()
        dialog = menu
        menu.setOnCancelListener { xtreamAccounts() }
        menu.show()
    }

    private fun release(document: String) {
        if (document.isNotBlank() && store.state.value.lists.none { it.document == document }) {
            runCatching { activity.contentResolver.releasePersistableUriPermission(Uri.parse(document), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    private fun progress(onError: (() -> Unit)? = null, failure: Int = R.string.live_list_error,
        returnTo: () -> Unit = { lists() }, onCancel: () -> Unit = returnTo,
        background: Boolean = false, cancelWork: () -> Unit = {}, block: suspend () -> Unit) {
        val window = menu().touchFriendly().setTitle(R.string.iptv_lists).setMessage(R.string.live_loading)
            .onInlineChoice { _, _ -> false }
            .apply { if(background) setPositiveButton(R.string.iptv_sync_background) { _, _ -> operation?.cancel(); returnTo() } }
            .setNegativeButton(R.string.tv_cancel) { _, _ -> cancelWork(); operation?.cancel(); onCancel() }.create()
        dialog = window
        window.setOnCancelListener { cancelWork(); operation?.cancel(); onCancel() }
        window.show()
        operation = scope.launch {
            try {
                block()
                if (active && dialog === window) { window.dismiss(); returnTo() }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (active && dialog === window) {
                    window.dismiss()
                    message(if (e is PlaylistImportLimit) when (e.kind) {
                        PlaylistImportLimit.Kind.BYTES -> R.string.iptv_file_bytes_limit
                        PlaylistImportLimit.Kind.RECORDS -> R.string.iptv_file_records_limit
                        PlaylistImportLimit.Kind.LINE -> R.string.iptv_file_line_limit
                    } else failure)
                    (onError ?: returnTo)()
                }
            }
        }
    }

    private fun work(block: suspend () -> Unit) {
        operation = scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (active) message(R.string.live_list_error) }
        }
    }

    private fun menu() = ClassicDialog.Builder(activity).largeBack()
    private fun button(label: Int, action: () -> Unit): Button = ClassicUi.button(activity, s(label), action = action)
        .apply { setSingleLine(false); maxLines = 2 }
    private fun actions(vararg buttons: Button) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        buttons.forEachIndexed { index, button ->
            addView(button, LinearLayout.LayoutParams(0, ClassicUi.u(activity, 40f), 1f).apply {
                if (index < buttons.lastIndex) marginEnd = ClassicUi.u(activity, 6f)
            })
        }
    }

    private fun show(builder: ClassicDialog.Builder) { dialog = builder.show() }
    private fun s(id: Int) = activity.getString(id)
    private fun message(id: Int) = Toast.makeText(activity, id, Toast.LENGTH_LONG).show()

    fun back(): Boolean {
        val visible = dialog?.takeIf { it.isShowing } ?: return false
        visible.cancel()
        return true
    }

    fun dispose() {
        active = false
        activeXtreamSyncId?.takeIf { store.xtreamSyncProgress.value[it]?.running == true }?.let { id ->
            scope.launch { store.pauseXtreamSync(id) }
        }
        operation?.cancel()
        searchJob?.cancel()
        countJob?.cancel()
        dialog?.dismiss()
    }

    companion object {
        private const val PICK = 0x4931
        private const val DOWNLOAD_PERMISSION = 0x4932
    }
}
