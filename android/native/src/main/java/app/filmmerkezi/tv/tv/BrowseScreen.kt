package app.filmmerkezi.tv.tv

import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch

/** Browse/catalog/search/following/library screen logic. */
internal class BrowseScreen(private val a: TvActivity) {

    internal fun search() {
        a.classicHeading(if (a.current.query.isBlank()) a.getString(R.string.tv_search) else a.getString(R.string.ux_search_title, a.current.query))
        a.gridContainer(); a.addFeedAction()
        if (a.current.query.isNotBlank()) {
            (a.liveFeeds[TvScreen.SEARCH] ?: a.feeds[TvScreen.SEARCH])?.let(a::showFeed)
                ?: a.status.setText(R.string.tv_loading)
            if (a.feeds[TvScreen.SEARCH] == null) a.loadFeed(false)
        } else {
            a.status.setText(R.string.tv_search_prompt)
            a.grid?.show(listOf(a.statusTile(R.string.tv_search_prompt, "search:focus")))
            a.launchScreen { t -> val history = a.data.searches(); if (a.active(t) && history.isNotEmpty()) a.grid?.show(history.take(20).map { TvTile("query:$it", it, action = "query:$it") }) }
        }
    }

    internal fun catalogFlow(
        state: TvNav,
        site: String,
        cursors: Map<String, PageCursor> = emptyMap(),
        query: CatalogQuery = a.screenQuery(state.screen),
    ) = when {
        state.screen == TvScreen.SEARCH -> a.data.searchSite(site, state.query, cursors)
        state.screen.section != null -> a.data.section(site, checkNotNull(state.screen.section), cursors)
        query == CatalogQuery(query.kind) -> a.data.browseSite(site, query.kind, cursors)
        else -> a.data.filteredBrowse(site, query, cursors)
    }

    internal fun retryCatalogSite(id: String) {
        if (a.feedBusy) return
        a.data.retrySite(id)
        val state = a.current
        a.status.setText(R.string.tv_loading)
        fun update(old: UnifiedPage?, page: UnifiedPage): UnifiedPage {
            if (old == null) return page
            val refreshed = id in page.siteCounts
            val remaining = old.items.flatMap { it.alternatives }.filter { !refreshed || it.ref.siteId != id }
            val cards = remaining + page.items.flatMap { it.alternatives }
            return old.copy(
                items = a.shown(ContentIdentity.merge(cards)),
                failures = old.failures.filter { it.siteId != id } + page.failures,
                next = (if (refreshed) old.next - id else old.next) + page.next,
                siteCounts = old.siteCounts + page.siteCounts,
                coverage = old.coverage.filter { it.siteId != id } + page.coverage,
            )
        }
        a.launchScreen { token ->
            if (state.screen == TvScreen.HOME) {
                for (screen in a.homeScreens.filter { id in a.eligibleSites(it) }) {
                    val query = CatalogQuery(if (screen == TvScreen.SERIES) ContentKind.SERIES else ContentKind.MOVIE)
                    val page = catalogFlow(TvNav(screen), id, query = query).last()
                    if (a.active(token)) a.homePages[screen] = update(a.homePages[screen], page)
                }
                if (a.active(token)) a.showHomeRows()
            } else {
                val result = catalogFlow(state, id).last()
                if (a.active(token)) update(a.liveFeeds[state.screen] ?: a.feeds[state.screen], result).let {
                    a.feeds[state.screen] = it; a.liveFeeds[state.screen] = it; a.showFeed(it)
                }
            }
        }
    }

    internal fun showSuggestions() {
        val input = a.queryView ?: return
        val preferences = a.settings.value
        val site = preferences.suggestionSite
        val query = TextKey.clean(input.text.toString()).take(100)
        if (!preferences.searchSuggestions || site.isBlank() || query.length < 2 || !input.hasFocus() ||
            a.setupShowing || a.settingsScreen != null || a.playback.active
        ) return
        a.suggestionJob?.cancel()
        a.suggestionJob = a.scope.launch {
            val titles = try {
                a.data.suggestions(site, query).map(ContentIdentity::displayTitle).filter { it.isNotBlank() }.distinct()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            if (titles.isEmpty() || a.queryView !== input || !input.hasFocus() || a.keyboardVisible ||
                TextKey.clean(a.queryView!!.text.toString()).take(100) != query || a.settingsScreen != null || a.playback.active
            ) return@launch
            val panel = a.overlay(a.getString(R.string.setup_search_suggestions))
            panel.update(titles.mapIndexed { i, title -> ClassicRow(i.toString(), title) }) { key ->
                panel.close(); submitSearch(titles[key.toInt()])
            }
        }
    }

    internal fun submitSearch(query: String) {
        a.suggestionJob?.cancel()
        a.keyboardVisible = false
        val q = TextKey.clean(query).take(100)
        if (q.isBlank()) { a.queryView?.requestFocus(); return }
        (a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(a.queryView?.windowToken, 0)
        if (a.current.screen != TvScreen.SEARCH) a.navigate(TvNav(TvScreen.SEARCH, query = q))
        else if (a.current.query != q) a.render(a.current.copy(query = q, searchType = SearchType.ALL, searchPage = 0))
        a.launchScreen { a.data.remember(q) }
    }

    internal fun openFollowing() {
        if (a.playback.active) return
        a.settingsScreen?.let { it.dispose(); a.host.removeView(it) }; a.settingsScreen = null
        a.navigate(TvNav(TvScreen.FOLLOWING))
    }

    internal fun showFollowing() {
        a.classicHeading(a.getString(R.string.fm_following), false)
        a.libraryEditor.heading("following")
        val refresh = a.button(a.getString(R.string.catalog_check_followed)) {
            a.launchScreen { token -> val followed = a.data.refreshFollowing(true); if (a.active(token)) showFollowedCards(followed) }
        }
        a.body.addView(refresh, android.widget.LinearLayout.LayoutParams(a.dp(140), a.dp(32)))
        a.firstContent = a.body.findViewWithTag<View>("library:heading-edit") ?: refresh
        a.gridContainer()
        a.launchScreen { token -> val followed = a.data.followed(); if (a.active(token)) showFollowedCards(followed) }
        refresh.requestFocus()
    }

    internal fun showFollowedCards(values: List<SeriesTracking>) {
        a.grid?.show(values.take(TvPolicy.GRID_CARDS).map { record ->
            val card = record.card
            val item = UnifiedItem(ContentIdentity.key(card), card, listOf(card))
            TvTile(item.identity, ContentIdentity.displayTitle(card) + if (record.pending.isEmpty()) "" else "  ·  " + a.getString(R.string.fm_new_episodes, record.pending.size), item)
        }.ifEmpty { listOf(a.statusTile(R.string.catalog_follow_no_results, "following:empty")) })
    }

    internal fun library() {
        a.classicHeading(a.getString(if (a.current.history) R.string.tv_history else R.string.tv_my_list), false)
        if (a.current.history) a.libraryEditor.heading("history")
        a.gridContainer(); showLibrary()
    }

    internal fun showLibrary() {
        a.body.findViewWithTag<View>("tab:list")?.isSelected = !a.current.history
        a.body.findViewWithTag<View>("tab:history")?.isSelected = a.current.history
        val state = a.current
        a.launchScreen { token ->
            val records = a.data.recordsPage(!state.history, state.libraryPage * 60, 61)
            if (a.active(token) && a.current.history == state.history && a.current.libraryPage == state.libraryPage) {
                val visible = records.take(60)
                val ordered = when (a.classicSort) {
                    ClassicSort.DEFAULT -> visible
                    ClassicSort.NEWEST -> visible.sortedByDescending { it.card.year ?: 0 }
                    ClassicSort.RATING -> visible.sortedByDescending { it.card.imdb ?: 0.0 }
                    ClassicSort.TITLE -> visible.sortedBy { TextKey.fold(it.card.title) }
                }
                val tiles = buildList {
                    if (state.libraryPage > 0) add(TvTile("library:previous", a.getString(R.string.tv_previous), action = "library:previous"))
                    addAll(ordered.map(a::libraryTile))
                    if (records.size > 60) add(TvTile("library:next", a.getString(R.string.tv_more), action = "library:next"))
                }
                a.grid?.show(tiles.ifEmpty { listOf(a.statusTile(R.string.tv_empty_library, "movies")) })
                a.homeStatus?.findViewWithTag<TextView>("catalog:count")?.text = a.getString(R.string.catalog_content_count, ordered.size)
            }
        }
        a.status.text = a.getString(if (a.current.history) R.string.tv_history else R.string.tv_my_list)
    }
}
