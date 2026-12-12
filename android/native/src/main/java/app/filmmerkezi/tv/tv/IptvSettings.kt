package app.filmmerkezi.tv.tv

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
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
import kotlinx.coroutines.*

internal class IptvSettings(private val activity: Activity, private val scope: CoroutineScope) {
    private val store = UserIptv.get(activity)
    private val github = GitHubIptvSearch()
    private var dialog: ClassicDialog? = null
    private var operation: Job? = null
    private var pendingDocument = false
    private var active = true

    fun open() = work { store.load(); lists() }
    fun openXtream() = work { store.load(); xtreamAccounts() }

    private fun lists() {
        val rows = store.state.value.lists.filter { it.xtream == null }
        val labels = listOf(s(R.string.iptv_add_address), s(R.string.iptv_add_file), s(R.string.iptv_github_search)) +
            rows.map { it.name + " · " + s(if (it.enabled) R.string.settings_on else R.string.settings_off) }
        show(ClassicDialog.Builder(activity).touchFriendly().setTitle(R.string.iptv_lists)
            .setItems(labels.toTypedArray()) { _, i ->
                when (i) {
                    0 -> edit(store.newList(""))
                    1 -> pick()
                    2 -> githubResults("")
                    else -> options(rows[i - 3])
                }
            })
    }

    private fun xtreamAccounts() {
        val accounts = store.state.value.lists.filter { it.xtream != null }
        val labels = listOf(s(R.string.iptv_xtream)) + accounts.map {
            listOf(it.name, it.xtream?.category.orEmpty(), s(if (it.enabled) R.string.settings_on else R.string.settings_off))
                .filter(String::isNotBlank).joinToString(" · ")
        }
        show(ClassicDialog.Builder(activity).setTitle(R.string.iptv_xtream_accounts).setItems(labels.toTypedArray()) { _, index ->
            if (index == 0) editXtream(store.newList("")) else options(accounts[index - 1])
        })
    }

    private fun githubQuery(previous: String, back: () -> Unit) {
        val input = EditText(activity).apply {
            setSingleLine()
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setTextColor(ClassicUi.foreground)
            hint = s(R.string.iptv_github_hint)
            contentDescription = hint
            setText(previous)
            setSelection(text.length)
            filters = arrayOf(android.text.InputFilter.LengthFilter(80))
        }
        val builder = ClassicDialog.Builder(activity).setTitle(R.string.iptv_github_search)
            .setView(input).setPositiveButton(R.string.iptv_github_submit) { _, _ ->
                val query = input.text.toString().trim()
                githubResults(query.takeIf { it.any(Char::isLetterOrDigit) }.orEmpty(),
                    onCancel = { githubQuery(previous, back) })
            }.setNegativeButton(R.string.tv_back) { _, _ -> back() }
        val window = builder.create()
        dialog = window
        window.setOnCancelListener { back() }
        window.show()
        window.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        input.setOnEditorActionListener { _, action, _ ->
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) false
            else window.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        }
        input.requestFocus()
    }

    private fun githubResults(
        query: String,
        force: Boolean = false,
        onCancel: () -> Unit = ::lists
    ) {
        fun cancelSearch() {
            operation?.cancel()
            onCancel()
        }
        val window = ClassicDialog.Builder(activity).touchFriendly().setTitle(R.string.iptv_github_search)
            .setMessage(R.string.live_loading)
            .setNegativeButton(R.string.tv_cancel) { _, _ -> cancelSearch() }.create()
        dialog = window
        window.setOnCancelListener { cancelSearch() }
        window.show()
        operation = scope.launch {
            try {
                val results = withContext(Dispatchers.Default) { github.discover(query, force) }
                if (!active || dialog !== window) return@launch
                window.dismiss()
                showGitHubResults(query, results)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (active && dialog === window) {
                    window.dismiss()
                    showGitHubResults(query, GitHubIptvResults(emptyList(), partial = true))
                }
            }
        }
    }

    private fun showGitHubResults(query: String, initial: GitHubIptvResults, focusAddress: String? = null) {
        val saved = store.state.value.lists.filter { it.xtream == null }.associateBy { it.address }
        var results = initial
        var loadingMore = false
        var noNewLists = false
        val queryLabel = query.ifBlank { s(R.string.iptv_github_general) }
        fun summary(): String {
            val count = activity.getString(R.string.iptv_github_summary, queryLabel, results.rows.size)
            val status = when {
                results.partial -> s(if (results.rows.isEmpty()) R.string.iptv_github_failed else R.string.iptv_github_partial)
                results.rows.isEmpty() -> s(R.string.iptv_github_empty)
                else -> ""
            }
            val pageStatus = if (noNewLists) s(R.string.iptv_github_no_new) else ""
            return listOf(count, status, pageStatus).filter(String::isNotBlank).joinToString("\n")
        }
        val actions = listOf(s(R.string.iptv_github_edit_query), s(R.string.live_refresh))
        fun rowLabel(row: GitHubIptvResult): String {
            val count = activity.getString(R.string.live_result_count, row.channelCount)
            val details = listOf(count, row.matches.joinToString(", "),
                if (row.address.toString() in saved) s(R.string.iptv_github_saved) else "")
            return "${row.path} · ${row.repository}\n${details.filter(String::isNotBlank).joinToString(" · ")}"
        }
        fun labels() = actions + results.rows.map(::rowLabel) +
            listOfNotNull(results.nextPage?.let { s(if (loadingMore) R.string.live_loading else R.string.iptv_github_more) })

        val builder = ClassicDialog.Builder(activity).setTitle(R.string.iptv_github_search)
            .setMessage(summary())
            .itemMaxLines(2)
        val focusedRow = results.rows.indexOfFirst { it.address.toString() == focusAddress }
        if (focusedRow >= 0) builder.focusItem(actions.size + focusedRow)
        builder.onInlineChoice { window, index ->
            val page = results.nextPage
            if (index != actions.size + results.rows.size || page == null) return@onInlineChoice false
            if (loadingMore) return@onInlineChoice true
            loadingMore = true
            noNewLists = false
            window.updateItems(labels(), summary())
            operation = scope.launch {
                try {
                    val next = withContext(Dispatchers.Default) { github.discover(query, page = page) }
                    if (!active || dialog !== window || !window.isShowing) return@launch
                    val combined = (results.rows + next.rows).distinctBy { it.address }
                    noNewLists = !next.partial && combined.size == results.rows.size
                    results = next.copy(rows = combined,
                        partial = results.partial && results.rows.isNotEmpty() || next.partial)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { results = results.copy(partial = true) }
                if (!active || dialog !== window || !window.isShowing) return@launch
                loadingMore = false
                val footerFocused = window.currentFocus?.tag == "classic-dialog-row:$index"
                val items = labels()
                window.updateItems(items, summary(),
                    if (footerFocused) index.coerceAtMost(items.lastIndex) else null)
            }
            true
        }
        builder.setItems(labels().toTypedArray()) { _, index ->
            if (loadingMore) operation?.cancel()
            val restore = { showGitHubResults(query, results) }
            when {
                index == 0 -> githubQuery(query, restore)
                index == 1 -> githubResults(query, force = true, onCancel = restore)
                else -> {
                    val row = results.rows[index - actions.size]
                    val entry = saved[row.address.toString()] ?: store.newList(row.path.substringAfterLast('/').take(100))
                        .copy(address = row.address.toString())
                    edit(entry) { showGitHubResults(query, results, row.address.toString()) }
                }
            }
        }
        val window = builder.create()
        dialog = window
        window.setOnCancelListener {
            if (loadingMore) operation?.cancel()
            lists()
        }
        window.show()
    }

    private fun pick() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            pendingDocument = true
            activity.startActivityForResult(intent, PICK)
        } catch (_: ActivityNotFoundException) {
            pendingDocument = false
            message(R.string.iptv_file_unavailable)
            lists()
        }
    }

    fun result(request: Int, code: Int, data: Intent?): Boolean {
        if (request != PICK || !pendingDocument) return false
        pendingDocument = false
        val uri = data?.data
        if (code != Activity.RESULT_OK || uri == null || uri.scheme != "content") {
            lists()
            return true
        }
        try {
            activity.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            message(R.string.iptv_file_unavailable)
            lists()
            return true
        }
        work {
            val title = withContext(Dispatchers.IO) {
                runCatching {
                    activity.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull().orEmpty().take(100)
            }
            if (active) edit(store.newList(title, uri.toString()))
        }
        return true
    }

    private fun options(list: IptvList) {
        val returnTo = if (list.xtream == null) ::lists else ::xtreamAccounts
        val labels = listOf(R.string.iptv_edit, if (list.enabled) R.string.iptv_disable else R.string.iptv_enable,
            R.string.live_refresh, R.string.iptv_remove) +
            if (list.xtream != null && list.enabled) listOf(R.string.iptv_xtream_sync) else emptyList()
        show(ClassicDialog.Builder(activity).touchFriendly().setTitle(list.name).setItems(labels.map(::s).toTypedArray()) { _, i ->
            when (i) {
                0 -> if (list.xtream == null) edit(list) else editXtream(list)
                1 -> progress(returnTo = returnTo) { store.enabled(list.id, !list.enabled) }
                2 -> progress(returnTo = returnTo) { store.refreshList(list.id) }
                3 -> show(ClassicDialog.Builder(activity).touchFriendly().setTitle(R.string.iptv_remove)
                    .setMessage(R.string.iptv_remove_confirm)
                    .setPositiveButton(R.string.iptv_remove) { _, _ ->
                        progress(returnTo = returnTo) {
                            store.remove(list.id)
                            release(list.document)
                        }
                    }.setNegativeButton(R.string.tv_cancel) { _, _ -> options(list) })
                4 -> progress(returnTo = returnTo, failure = R.string.iptv_xtream_failed) {
                    if (list.xtreamCacheKey.isEmpty()) {
                        val base = requireNotNull(XtreamIptv.server(list.address))
                        val account = requireNotNull(list.xtream)
                        val session = XtreamIptv.login(base, account)
                        val indexed = list.copy(xtream = XtreamAccount(account.username, account.password,
                            transportStream = session.transportStream))
                        store.saveIndexed(indexed, session.categories)
                    }
                    store.startXtreamSync(list.id)
                    message(R.string.iptv_xtream_sync_started)
                }
            }
        })
    }

    private fun edit(list: IptvList, returnTo: () -> Unit = ::lists) {
        val form = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val back = ClassicUi.button(activity, s(R.string.tv_back)) { release(list.document); dialog?.dismiss(); returnTo() }.apply { isFocusableInTouchMode = false }
        form.addView(back)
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
        val address = if (list.document.isEmpty()) field(R.string.iptv_address, list.address, url) else null
        val guide = field(R.string.iptv_guide, list.guideAddress, url)
        val offset = field(R.string.iptv_offset, list.offsetMinutes.toString(), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED)
        var submitted = false
        val window = ClassicDialog.Builder(activity).touchFriendly().setTitle(R.string.iptv_edit).setView(form)
            .setPositiveButton(R.string.live_apply) { _, _ ->
                submitted = true
                val minutes = offset.text.toString().trim().toIntOrNull()
                if (minutes == null || minutes !in -840..840) {
                    message(R.string.live_list_error)
                    edit(list.copy(name = name.text.toString(), address = address?.text?.toString().orEmpty(),
                        guideAddress = guide.text.toString()), returnTo)
                } else progress(returnTo = returnTo, onError = { edit(list.copy(name = name.text.toString(),
                    address = address?.text?.toString().orEmpty(), guideAddress = guide.text.toString(), offsetMinutes = minutes), returnTo) }) {
                    store.save(list.copy(name = name.text.toString(), address = address?.text?.toString().orEmpty(),
                        guideAddress = guide.text.toString(), offsetMinutes = minutes))
                }
            }.create()
        dialog = window
        window.setOnCancelListener { if (!submitted) { release(list.document); returnTo() } }
        window.show()
        window.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        back.requestFocus()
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
        val window = ClassicDialog.Builder(activity).setTitle(R.string.iptv_xtream)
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
        show(ClassicDialog.Builder(activity).setTitle(R.string.iptv_xtream_http)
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
        val window = ClassicDialog.Builder(activity).setTitle(R.string.iptv_xtream_accounts)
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
            }, returnTo = ::xtreamAccounts,
                failure = R.string.iptv_xtream_failed) {
                if (session.categories.isEmpty()) {
                    require(list.xtreamCacheKey.isEmpty())
                    store.save(value)
                } else {
                    store.saveIndexed(value, session.categories)
                    if (category != null && !store.loadXtreamGroup(category.name, value.name, false))
                        message(R.string.live_refresh_failed)
                }
            }
        }
        if (session.categories.isEmpty()) { save(null); return }
        val categories = session.categories.filter { it.name.contains(filter, ignoreCase = true) }
        val labels = listOf(s(R.string.iptv_xtream_find_category), s(R.string.iptv_xtream_all_channels)) + categories.map { it.name }
        val menu = ClassicDialog.Builder(activity).setTitle(R.string.iptv_xtream_category)
            .setItems(labels.toTypedArray()) { _, index ->
                when (index) {
                    0 -> {
                        val input = EditText(activity).apply {
                            setSingleLine(); setTextColor(ClassicUi.foreground); setText(filter)
                            hint = s(R.string.iptv_xtream_find_category)
                        }
                        show(ClassicDialog.Builder(activity).setTitle(R.string.iptv_xtream_find_category).setView(input)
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
        returnTo: () -> Unit = ::lists, block: suspend () -> Unit) {
        val window = ClassicDialog.Builder(activity).touchFriendly().setTitle(R.string.iptv_lists).setMessage(R.string.live_loading)
            .setNegativeButton(R.string.tv_cancel) { _, _ -> operation?.cancel(); returnTo() }.create()
        dialog = window
        window.setOnCancelListener { operation?.cancel(); returnTo() }
        window.show()
        operation = scope.launch {
            try {
                block()
                if (active && dialog === window) { window.dismiss(); returnTo() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (active && dialog === window) {
                    window.dismiss()
                    message(failure)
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
        operation?.cancel()
        dialog?.dismiss()
    }

    companion object { private const val PICK = 0x4931 }
}
