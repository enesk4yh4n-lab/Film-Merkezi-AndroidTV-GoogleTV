package app.filmmerkezi.tv.tv

import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.CatalogPresentation
import app.filmmerkezi.tv.core.CatalogQuery
import app.filmmerkezi.tv.core.ContentIdentity
import app.filmmerkezi.tv.core.ContentKind
import app.filmmerkezi.tv.core.FailureKind
import app.filmmerkezi.tv.core.SeriesTracking
import app.filmmerkezi.tv.core.SiteFailure
import app.filmmerkezi.tv.core.UnifiedItem
import app.filmmerkezi.tv.core.UnifiedPage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

internal class HomeScreen(private val a: TvActivity) {

    fun home() {
        a.addQuickFilterBar()
        a.rowsContainer()
        fun update() { showHomeRows() }
        a.refreshHomeView = ::update
        update(); a.launchScreen { t ->
            a.library = a.data.records(); a.libraryEditor.reload(); a.following = a.data.followed(); a.homeCollections = a.data.collections()
            if (a.active(t)) update()
            val now = android.os.SystemClock.elapsedRealtime()
            if (a.following.isNotEmpty() && !a.playback.active && a.lastHomeFollowScan?.let { now - it < 1800000 } != true) {
                a.lastHomeFollowScan = now; a.following = a.data.refreshFollowing(); if (a.active(t)) update()
            }
        }
        a.homeScreens.filter {
            a.firstPages.expired(a.feedKey(it, a.catalogPreferences.siteId,
                CatalogQuery(if (it == TvScreen.SERIES) ContentKind.SERIES else ContentKind.MOVIE)))
        }.forEach { a.homeLoaded.remove(it) }
        val pending = a.homeScreens.filter { it !in a.homeLoaded && a.eligibleSites(it).isNotEmpty() }
        val site = a.catalogPreferences.siteId
        if (pending.isNotEmpty()) a.launchCatalogLoad(TvScreen.HOME) {
            kotlinx.coroutines.coroutineScope {
                pending.forEach { screen ->
                    launch {
                    try {
                        val query = CatalogQuery(if (screen == TvScreen.SERIES) ContentKind.SERIES else ContentKind.MOVIE)
                        a.firstPages.observe(a.feedKey(screen, site, query)) { a.catalogFlow(TvNav(screen), site, query = query) }
                            .distinctUntilChanged().collect { page ->
                                a.homePages[screen] = page
                                if (a.current.screen == TvScreen.HOME) a.firstPages.prioritize(a.visibleCatalogKeys())
                                a.scheduleHomeDraw()
                            }
                        a.homeLoaded.add(screen)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        val failed = a.eligibleSites(screen).map { SiteFailure(it, FailureKind.NETWORK, "") }
                        a.homePages[screen] = a.homePages[screen]?.copy(failures = failed)
                            ?: UnifiedPage(emptyList(), emptyMap(), failed)
                        a.homeLoaded.add(screen)
                    }
                    if (a.current.screen == TvScreen.HOME) a.firstPages.prioritize(a.visibleCatalogKeys())
                    a.scheduleHomeDraw()
                } }
            }
        }
    }

    internal fun scheduleHomeDraw() {
        if (!a.catalogVisible(TvScreen.HOME) || a.homeDraw?.isActive == true) return
        a.homeDraw = a.scope.launch {
            // Coalesce later provider replies, but do not delay the first saved content.
            if (a.heroCard != null) kotlinx.coroutines.delay(100)
            if (a.catalogVisible(TvScreen.HOME)) a.refreshHomeView?.invoke()
        }
    }

    fun homeFeatured() = a.homePages[TvScreen.MOVIES]?.items.orEmpty() + a.homePages[TvScreen.SERIES]?.items.orEmpty()

    fun showHomeRows() {
        a.libraryEditor.undoNotice()
        if (a.settings.value.catalog().sites.isEmpty()) {
            a.rows?.show(listOf(TvSection(0, a.getString(R.string.settings_catalog),
                listOf(a.statusTile(R.string.settings_disabled_sites, "settings")))))
            a.status.setText(R.string.settings_disabled_sites); return
        }
        fun shelf(values: List<TvTile>, more: String, screen: TvScreen? = null): List<TvTile> {
            if (values.isNotEmpty()) return values.take(TvPolicy.ROW_CARDS) + TvTile("more:$more", a.getString(R.string.tv_more), action = more)
            if (screen != null && a.eligibleSites(screen).isEmpty()) return listOf(a.statusTile(R.string.catalog_section_unavailable, more))
            if (screen !in a.homeLoaded) return listOf(a.statusTile(R.string.tv_loading, "feed:wait"))
            val page = a.homePages[screen]
            return listOf(if (page?.failures.isNullOrEmpty() && page?.coverage.orEmpty().none { it.partial })
                a.statusTile(R.string.tv_no_results, more) else a.statusTile(R.string.catalog_section_failed, more))
        }
        fun items(screen: TvScreen) = a.shown(a.homePages[screen]?.items.orEmpty())
        fun visibleTiles(items: List<UnifiedItem>) = a.tiles(items.take(TvPolicy.ROW_CARDS))
        val sections = buildList {
            if (a.supports(ContentKind.MOVIE)) add(TvSection(2, a.getString(R.string.classic_new_movies),
                shelf(visibleTiles(ClassicCatalogPolicy.apply(items(TvScreen.MOVIES), a.classicFilter, a.classicSort)), "movies", TvScreen.MOVIES)))
            val continuing = TvPolicy.continuing(a.library).filter { a.libraryEditor.visibility.visible(it, app.filmmerkezi.tv.core.LibraryView.CONTINUE) }
                .take(TvPolicy.ROW_CARDS).map { a.libraryTile(it) }
            if (continuing.isNotEmpty()) add(TvSection(1, a.getString(R.string.tv_continue), shelf(continuing, "library"),
                listOf(a.libraryEditor.action("continue"))))
            if (a.supports(ContentKind.SERIES)) add(TvSection(4, a.getString(R.string.classic_new_series),
                shelf(visibleTiles((items(TvScreen.SERIES) + items(TvScreen.DRAMA_SHORT)).distinctBy { it.identity }), "series", TvScreen.SERIES)))
            add(TvSection(7, a.getString(R.string.catalog_animation), shelf(visibleTiles(items(TvScreen.ANIMATION)), "animation", TvScreen.ANIMATION)))
            if (a.homeCollections.isNotEmpty()) add(TvSection(8, a.getString(R.string.fm_collections), shelf(a.homeCollections.take(TvPolicy.ROW_CARDS).map { c ->
                val item = UnifiedItem(ContentIdentity.key(c), c, listOf(c)); TvTile(item.identity, ContentIdentity.displayTitle(c), item)
            }, "collections")))
            if (a.following.isNotEmpty()) add(TvSection(6, a.getString(R.string.fm_following), a.following.take(TvPolicy.ROW_CARDS).map { r ->
                val item = UnifiedItem(ContentIdentity.key(r.card), r.card, listOf(r.card))
                TvTile(item.identity, ContentIdentity.displayTitle(r.card) + if (r.pending.isNotEmpty()) "  ·  " + a.getString(R.string.fm_new_episodes, r.pending.size) else "", item)
            }, listOf(a.libraryEditor.action("following"))))
            val saved = a.library.filter { it.listed }.take(TvPolicy.ROW_CARDS).map { a.libraryTile(it) }
            if (saved.isNotEmpty()) add(TvSection(5, a.getString(R.string.tv_my_list), shelf(saved, "library")))
        }
        val keys = mapOf(1L to "continue", 2L to "movies", 4L to "series", 5L to "library", 6L to "following", 7L to "animation", 8L to "collections")
        a.rows?.show(sections.filter { keys[it.id] !in a.settings.value.hiddenRows }.sortedBy { a.settings.value.rowOrder.indexOf(keys[it.id]) })
        a.qaCatalogFrame.observe(a.body, a.homePages.values.any { it.items.isNotEmpty() })
        a.status.text = a.responseSummary(a.catalogResponses(TvScreen.HOME))
        a.homeStatus?.findViewWithTag<TextView>("catalog:count")?.text = a.getString(
            R.string.catalog_content_count, a.homePages.values.flatMap { a.shown(it.items) }.distinctBy { it.identity }.size
        )
        a.homeStatus?.findViewWithTag<Button>("catalog:refresh")?.text =
            a.getString(if (a.feedBusy) R.string.catalog_refresh_busy else R.string.catalog_refresh_label)
        a.refreshSiteStatus?.invoke()
    }

    internal fun loadFeed(more:Boolean) {
        val state=a.current; val previous=a.liveFeeds[state.screen] ?: a.feeds[state.screen]
        if (a.settings.value.catalog().sites.isEmpty()) { if (!a.feedBusy) a.showFeed(UnifiedPage(emptyList(), emptyMap(), emptyList())); return }
        val key = state.screen to state.searchType
        if (more) {
            val page = previous ?: return
            val limit = a.feedLimit()
            val count = a.selectedFeed(page).size
            val target = minOf(limit, count) + TvPolicy.CATALOG_BATCH
            if (count > limit) {
                a.feedLimits[key] = target
                a.showFeed(page)
                return
            }
            if (a.feedBusy || page.next.isEmpty()) return
            a.feedLimits[key] = maxOf(TvPolicy.CATALOG_BATCH, target)
        }
        if (a.feedBusy) return
        val cursors = if (more) previous!!.next else emptyMap()
        val old = if (more) previous!!.items else emptyList()
        a.status.setText(R.string.tv_loading)
        val site = a.catalogPreferences.siteId
        val query = a.screenQuery(state.screen)
        val flow = if (more || state.screen == TvScreen.SEARCH) a.catalogFlow(state, site, cursors)
        else a.firstPages.observe(a.feedKey(state.screen, site, query)) { a.catalogFlow(state, site, query = query) }
        a.launchCatalogLoad(state.screen) {
            var completed: UnifiedPage? = null
            flow.distinctUntilChanged().collect { page ->
                val combined = if (!more) page else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    val options = a.settings.value.catalog()
                    val base = checkNotNull(previous)
                    val cards = old + page.items
                    val seen = page.siteCounts.keys + page.failures.map { it.siteId }
                    page.copy(
                        items = if (options.merge) CatalogPresentation.project(ContentIdentity.merge(cards.flatMap { it.alternatives }), options)
                        else cards.distinctBy { it.displayKey.ifBlank { it.card.ref.id } },
                        next = cursors.filterKeys { it !in page.siteCounts } + page.next.filter { (id, next) -> next != cursors[id] },
                        siteCounts = base.siteCounts + page.siteCounts.mapValues { (id, count) -> count + (base.siteCounts[id] ?: 0) },
                        failures = base.failures.filter { it.siteId !in seen } + page.failures,
                        coverage = base.coverage.filter { it.siteId !in seen } + page.coverage
                    )
                }
                val previousItems = a.liveFeeds[state.screen]?.items ?: previous?.items.orEmpty()
                val result = combined.copy(items = stableContentOrder(previousItems, combined.items))
                completed = result
                a.liveFeeds[state.screen] = result
                if (a.catalogVisible(state.screen)) a.showFeed(result)
            }
            completed?.let { a.feeds[state.screen] = it }
        }
    }

    fun showFeed(page: UnifiedPage) {
        if (a.settings.value.catalog().sites.isEmpty()) {
            a.grid?.show(emptyList()); a.status.setText(R.string.settings_disabled_sites)
            a.setFeedAction(R.string.settings_catalog) { a.showSettings() }; return
        }
        val ordered = ClassicCatalogPolicy.apply(a.shown(page.items),
            if (a.current.screen == TvScreen.SEARCH) a.classicFilter else ClassicFilter(), a.classicSort)
        val all = stableContentOrder(a.renderedCatalog, ordered)
        a.renderedCatalog = all
        if (a.current.screen == TvScreen.SEARCH) a.updateSearchTabs(all)
        val selected = if (a.current.screen == TvScreen.SEARCH) all.filter { a.current.searchType.accepts(it) } else all
        val values = a.tiles(selected.take(a.feedLimit()))
        a.qaCatalogFrame.observe(a.body, values.any { it.item != null })
        val localMore = selected.size > values.size
        val more = localMore || page.next.isNotEmpty()
        val section = a.current.screen.section != null
        val sectionFailed = section && page.coverage.any { "section" in it.local }
        a.grid?.show(values)
        val message = when {
            a.feedBusy && values.isEmpty() && !page.cached -> a.getString(R.string.tv_loading)
            !a.feedBusy && values.isEmpty() && section && page.requestedSites == 0 -> a.getString(R.string.catalog_section_unavailable)
            !a.feedBusy && values.isEmpty() && section && (sectionFailed || page.failures.isNotEmpty()) -> a.getString(R.string.catalog_section_failed)
            !a.feedBusy && values.isEmpty() && page.failures.isEmpty() -> a.getString(if (section) R.string.catalog_section_empty else R.string.tv_no_results)
            else -> a.pageStatus(page, values.size)
        }
        val responses = a.catalogResponses(a.current.screen)
        val summary = a.responseSummary(responses)
        a.status.text = if (values.isEmpty() && !a.feedBusy && section) message else
            summary + (message.takeIf { it.isNotBlank() && it != summary && !message.startsWith("Site ") }?.let { " · $it" }.orEmpty()) +
                if (page.coverage.any { it.partial }) " · " + a.getString(R.string.fm_partial_scope, page.coverage.count { it.partial }) else ""
        a.homeStatus?.findViewWithTag<TextView>("catalog:count")?.apply {
            text = a.getString(R.string.catalog_content_count, values.size)
            visibility = if (a.current.screen == TvScreen.DETAIL) View.GONE else View.VISIBLE
        }
        a.homeStatus?.findViewWithTag<Button>("catalog:refresh")?.apply {
            text = a.getString(if (a.feedBusy) R.string.catalog_refresh_busy else R.string.catalog_refresh_label)
            visibility = if (a.current.screen in a.refreshScreens) View.VISIBLE else View.GONE
        }
        a.refreshSiteStatus?.invoke()
        when {
            localMore || !a.feedBusy && more -> a.setFeedAction(R.string.tv_more) { a.loadFeed(true) }
            a.feedBusy && a.feedAction?.hasFocus() == true -> a.setFeedAction(R.string.tv_more) {}
            !a.feedBusy && (page.failures.isNotEmpty() || sectionFailed) -> a.setFeedAction(R.string.tv_retry) { a.refreshCatalogScreen() }
            else -> a.setFeedAction(0) {}
        }
    }
}
