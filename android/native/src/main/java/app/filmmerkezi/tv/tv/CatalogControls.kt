package app.filmmerkezi.tv.tv

import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*

/** Catalog toolbar: sort labels, quick filters, filter/recommendation dialogs and refresh. */
internal class CatalogControls(private val a: TvActivity) {

    private data class QuickFilterDef(val id: String, val label: Int, val genre: String = "", val origin: CatalogOrigin? = null, val language: String = "")

    private fun sortLabels(): Array<String> {
        val defaultLabel = when (a.current.screen) {
            TvScreen.MOVIES, TvScreen.SERIES, TvScreen.ANIMATION, TvScreen.DRAMA_SHORT, TvScreen.SEARCH -> R.string.classic_recent_order
            else -> R.string.classic_default_order
        }
        return arrayOf(a.getString(defaultLabel), a.getString(R.string.classic_newest_order),
            a.getString(R.string.classic_rating_order), a.getString(R.string.classic_title_order))
    }

    private fun quickFilterDefs() = listOf(
        QuickFilterDef("local", R.string.classic_filter_local, origin = CatalogOrigin.LOCAL),
        QuickFilterDef("foreign", R.string.classic_filter_foreign, origin = CatalogOrigin.FOREIGN),
        QuickFilterDef("dubbed", R.string.classic_filter_dubbed, language = "dublaj"),
        QuickFilterDef("action", R.string.classic_filter_action, genre = "Aksiyon"),
        QuickFilterDef("comedy", R.string.classic_filter_comedy, genre = "Komedi"),
        QuickFilterDef("science-fiction", R.string.classic_filter_scifi, genre = "Bilim Kurgu"),
        QuickFilterDef("romance", R.string.classic_filter_romance, genre = "Romantik")
    )

    private fun quickFilterActive(id: String): Boolean {
        val def = quickFilterDefs().first { it.id == id }
        return when {
            def.origin != null -> a.classicFilter.origin == def.origin
            def.language.isNotBlank() -> a.classicFilter.language == def.language
            else -> a.classicFilter.genre.isNotBlank() && GenreKey.key(a.classicFilter.genre) == GenreKey.key(def.genre)
        }
    }

    private fun toggleQuickFilter(id: String) {
        val def = quickFilterDefs().first { it.id == id }
        val active = quickFilterActive(id)
        a.classicFilter = if (active) a.classicFilter.copy(genre = "", origin = null, language = "")
            else if (def.origin != null) a.classicFilter.copy(genre = "", origin = def.origin, language = "")
            else if (def.language.isNotBlank()) a.classicFilter.copy(genre = "", origin = null, language = def.language)
            else a.classicFilter.copy(genre = def.genre, origin = null, language = "")
        reloadFiltered()
    }

    private fun syncQuickFilters() { a.quickFilterButtons.forEach { (id, b) -> val on = quickFilterActive(id); b.isSelected = on; b.setTextColor(if (on) ClassicUi.gold else ClassicUi.foreground) } }

    fun addQuickFilterBar() {
        val tabs = LinearLayout(a).apply { setPadding(0, a.dp(2), 0, 0); gravity = Gravity.CENTER_VERTICAL }
        a.quickFilterButtons.clear()
        quickFilterDefs().forEach { def ->
            val b = a.button(a.getString(def.label)) { toggleQuickFilter(def.id) }.apply { tag = "catalog-filter:${def.id}" }
            a.quickFilterButtons[def.id] = b
            tabs.addView(b, LinearLayout.LayoutParams(-2, a.dp(28)).apply { marginEnd = a.dp(6) })
        }
        if (a.current.screen == TvScreen.SERIES) tabs.addView(a.button(a.getString(R.string.catalog_drama_short)) { a.navigate(TvNav(TvScreen.DRAMA_SHORT)) }.apply { tag = "catalog:drama-short" }, LinearLayout.LayoutParams(-2, a.dp(28)).apply { marginStart = a.dp(2); marginEnd = a.dp(6) })
        val sortId = if (a.current.screen == TvScreen.SEARCH) View.generateViewId() else R.id.classic_sort
        tabs.addView(a.button(a.getString(R.string.classic_sort, sortLabels()[a.classicSort.ordinal]), sortId) { chooseSort() }.apply { tag = "catalog:sort" }, LinearLayout.LayoutParams(a.dp(190), a.dp(28)))
        a.body.addView(tabs, LinearLayout.LayoutParams(-1, a.dp(45)))
        if (a.current.screen != TvScreen.SEARCH) a.firstContent = a.quickFilterButtons.values.firstOrNull()
        syncQuickFilters()
    }

    fun classicHeading(title: String, filters: Boolean = true) {
        a.homeStatus?.findViewWithTag<TextView>("catalog:title")?.apply { text = title; visibility = View.VISIBLE }
        if (filters && a.current.screen == TvScreen.SEARCH) {
            val tabs = LinearLayout(a).apply { setPadding(0, a.dp(2), 0, 0) }
            SearchType.entries.forEach { type ->
                val b = a.button("") { a.current = a.current.copy(searchType = type, searchPage = 0); a.grid?.resetSelection(); (a.liveFeeds[TvScreen.SEARCH] ?: a.feeds[TvScreen.SEARCH])?.let { a.showFeed(it) } }
                b.tag = "search-type:$type"; a.searchTabs[type] = b; tabs.addView(b, LinearLayout.LayoutParams(-2, a.dp(29)).apply { marginEnd = a.dp(8) })
            }
            if (a.current.screen != TvScreen.DISCOVER) tabs.addView(a.button(a.getString(R.string.classic_sort, sortLabels()[a.classicSort.ordinal]), R.id.classic_sort) { chooseSort() }, LinearLayout.LayoutParams(a.dp(190), a.dp(29)))
            a.body.addView(tabs, LinearLayout.LayoutParams(-1, a.dp(45))); updateSearchTabs(emptyList())
        }
        if (filters && a.current.screen != TvScreen.DISCOVER) {
            addQuickFilterBar()
        } else if (filters && a.current.screen == TvScreen.DISCOVER) {
            // Discover has no quick filter/origin chips in Tizen-style catalog toolbar.
        }
    }

    fun updateSearchTabs(items: List<UnifiedItem>) {
        val labels = listOf(R.string.ux_all_count, R.string.ux_movies_count, R.string.ux_series_count, R.string.ux_collections_count)
        SearchType.entries.forEachIndexed { i, t -> a.searchTabs[t]?.apply { text = a.getString(labels[i], items.count { t.accepts(it) }); isSelected = t == a.current.searchType; setTextColor(if (isSelected) ClassicUi.gold else ClassicUi.foreground) } }
    }

    private fun reloadFiltered() {
        val screens = listOf(TvScreen.MOVIES, TvScreen.SERIES, TvScreen.DISCOVER, TvScreen.ANIMATION, TvScreen.DRAMA_SHORT)
        screens.forEach { a.clearCatalogScreen(it) }
        a.renderedCatalog = emptyList()
        a.firstPages.prioritize(a.catalogQueries.visibleCatalogKeys())
        a.render(a.current)
    }

    fun refreshCatalogScreen() {
        val keys = a.catalogQueries.visibleCatalogKeys().keys
        a.firstPages.refresh(keys)
        val seen = TvScreen.entries.filter { it != TvScreen.HOME && it != TvScreen.SEARCH &&
            a.catalogQueries.feedKey(it, a.catalogPreferences.siteId, a.catalogQueries.screenQuery(it)) in keys }
            .filter { it in setOf(TvScreen.MOVIES, TvScreen.SERIES, TvScreen.DISCOVER, TvScreen.ANIMATION, TvScreen.DRAMA_SHORT) }
        (seen + a.current.screen).distinct().forEach { a.clearCatalogScreen(it) }
        if (a.current.screen != TvScreen.HOME && keys.any { it in a.catalogQueries.homeKeys() }) a.clearCatalogScreen(TvScreen.HOME)
        a.data.invalidateCatalog(); a.render(a.current)
    }

    private fun chooseSort() { a.dialog = ClassicDialog.Builder(a).setTitle(R.string.classic_sort_title).setSingleChoiceItems(sortLabels(), a.classicSort.ordinal) { d, i ->
        a.classicSort = ClassicSort.entries[i]; d.dismiss(); reloadFiltered()
    }.setNegativeButton(R.string.tv_cancel, null).create().also { it.show() } }
}
