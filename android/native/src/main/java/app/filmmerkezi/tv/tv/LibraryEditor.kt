package app.filmmerkezi.tv.tv

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Native equivalent of Tizen's non-destructive library-edit module. */
internal class LibraryEditor(private val a: TvActivity) {
    var visibility = LibraryVisibility()
        private set
    private var undo: (suspend () -> Unit)? = null
    private var undoTarget: Pair<Long,String>? = null
    private var busy = false

    suspend fun reload() { visibility = a.data.libraryVisibility() }
    fun heading(kind: String) {
        val title = a.homeStatus?.findViewWithTag<TextView>("catalog:title") ?: return
        val row = title.parent as? LinearLayout ?: return
        row.findViewWithTag<View>("library:heading-edit")?.let(row::removeView)
        val edit=a.button(a.getString(R.string.library_edit)) { open(kind) }.apply {
            tag = "library:heading-edit"
        }
        row.addView(edit, 1, LinearLayout.LayoutParams(a.dp(86), a.dp(27)).apply { marginStart = a.dp(12) })
        a.firstContent=edit
    }
    fun action(kind: String) = TvTile("library:edit:$kind", a.getString(R.string.library_edit), action = "library:edit:$kind")
    fun undoNotice() {
        val title = a.homeStatus?.findViewWithTag<TextView>("catalog:title") ?: return
        val row = title.parent as? LinearLayout ?: return
        val previous = row.findViewWithTag<View>("library:undo-notice")
        if (undo == null) { previous?.let(row::removeView); return }
        if (previous == null) row.addView(a.button(a.getString(R.string.library_undo)) {
            if(!busy) a.scope.launch {
                busy=true
                try {
                    val target=undoTarget
                    undo?.invoke();undo=null;undoTarget=null;reload()
                    a.library=a.data.records();a.following=a.data.followed()
                    if(a.current.screen==TvScreen.HOME)a.refreshHomeView?.invoke()
                    if(target!=null&&a.current.screen==TvScreen.HOME) {
                        a.rows?.restore(target.first,target.second)
                        a.ui.post { if(a.current.screen==TvScreen.HOME)a.rows?.focusContent() }
                    }else if(a.currentFocus==null)a.focusContent()
                }catch(e:CancellationException){throw e}
                catch(_:Exception){a.status.setText(R.string.library_edit_error)}
                finally{busy=false}
            }
        }.apply { tag = "library:undo-notice" }, 1,
            LinearLayout.LayoutParams(a.dp(86), a.dp(27)).apply { marginStart = a.dp(12) })
    }
    fun open(kind: String) {
        if (busy) return
        val view = if (kind == "history") LibraryView.HISTORY else LibraryView.CONTINUE
        val origin=a.currentFocus
        val screen=a.current
        val panel = a.overlay(a.getString(when (kind) {
            "following" -> R.string.fm_following
            "history" -> R.string.tv_history
            else -> R.string.tv_continue
        }), side = true)
        val closed=panel.onClosed
        panel.onClosed={
            closed?.invoke()
            a.ui.post {
                if(!a.isFinishing&&a.current==screen&&origin?.isShown!=true) {
                    a.homeStatus?.findViewWithTag<View>("library:undo-notice")?.takeIf{it.isShown}?.requestFocus()
                        ?:a.focusContent()
                }
            }
        }
        var records = emptyMap<String, LibraryRecord>()
        var historyMembers = emptyMap<String,List<LibraryRecord>>()
        var followed = emptyMap<String, SeriesTracking>()
        var error = ""
        fun redraw() {
            if (!panel.showing) return
            panel.canDismiss = { !busy }
            a.scope.launch {
                try {
                    reload()
                    if (kind == "following") followed = a.data.followed().associateBy { ContentIdentity.key(it.card) }
                    else {
                        val stored = a.data.records()
                        val rows = if (view == LibraryView.CONTINUE) TvPolicy.continuing(stored) else stored.filter { it.positionMs > 0 }
                        val visible=rows.filter { visibility.visible(it, view) }
                        if(view==LibraryView.HISTORY) {
                            val groups=LibraryHistory.groups(visible)
                            records=groups.associate{it.recent.identity to it.recent}
                            historyMembers=groups.associate{it.recent.identity to it.members}
                        }else records=visible.associateBy{it.identity}
                    }
                    if (!panel.showing) return@launch
                    val cards = if (kind == "following") followed.mapValues { it.value.card } else records.mapValues { it.value.card }
                    panel.update(buildList {
                        if (undo != null) add(ClassicRow("undo", a.getString(R.string.library_undo)))
                        addAll(cards.map { (key, card) -> ClassicRow(key, ContentIdentity.displayTitle(card),
                            a.getString(if (kind == "following") R.string.library_unfollow else R.string.library_remove_here)) })
                        if (cards.isEmpty()) add(ClassicRow("empty", a.getString(R.string.catalog_follow_no_results), enabled = false))
                    }, message = error) { key ->
                        if (busy) return@update
                        busy = true
                        panel.update(listOf(ClassicRow("writing", a.getString(R.string.tv_loading), enabled = false))) {}
                        a.scope.launch {
                            try {
                                error = ""
                                if (key == "undo") { undo?.invoke(); undo = null;undoTarget=null }
                                else if (kind == "following") {
                                    val previous = followed.getValue(key)
                                    a.data.follow(previous.card, emptyList(), false)
                                    undo = { a.data.restoreFollowing(previous) }
                                    undoTarget=6L to ContentIdentity.key(previous.card)
                                } else {
                                    val record = records.getValue(key)
                                    val members=historyMembers[key]?:listOf(record)
                                    val cards=members.flatMap{member->a.data.work(member.card).alternatives+member.card}.distinct()
                                    val removal = a.data.hideLibrary(view, cards, members.maxOf{it.playbackUpdatedAt})
                                    undo = { a.data.undoLibrary(removal) }
                                    undoTarget=if(view==LibraryView.CONTINUE)1L to ContentIdentity.key(record.card)else null
                                }
                                reload()
                                a.library = a.data.records()
                                a.following = a.data.followed()
                                if (a.current.screen == TvScreen.HOME) a.refreshHomeView?.invoke()
                                else if (a.current.screen == TvScreen.HISTORY || a.current.screen == TvScreen.LIBRARY && a.current.history)
                                    a.showLibrary()
                                else if (a.current.screen == TvScreen.FOLLOWING) a.showFollowedCards(a.following)
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) {
                                error = a.getString(R.string.library_edit_error)
                            } finally { busy = false; redraw() }
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    if (panel.showing) panel.update(listOf(ClassicRow("retry", a.getString(R.string.tv_retry))),
                        message = a.getString(R.string.library_edit_error)) { redraw() }
                }
            }
        }
        panel.update(listOf(ClassicRow("loading", a.getString(R.string.tv_loading), enabled = false))) {}
        redraw()
    }
}
