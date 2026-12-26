package app.filmmerkezi.tv.tv

import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.launch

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

    private fun refreshClassicResults() {
        val sortText = a.getString(R.string.classic_sort, sortLabels()[a.classicSort.ordinal])
        a.findViewById<Button>(R.id.classic_sort)?.text = sortText
        a.body.findViewWithTag<Button>("catalog:sort")?.text = sortText
        if (a.current.screen == TvScreen.HOME) a.render(a.current)
        else a.feeds[a.current.screen]?.let { a.showFeed(it) } ?: if (a.current.screen == TvScreen.LIBRARY || a.current.screen == TvScreen.HISTORY) a.showLibrary() else a.render(a.current)
    }

    private fun chooseSort() { a.dialog = ClassicDialog.Builder(a).setTitle(R.string.classic_sort_title).setSingleChoiceItems(sortLabels(), a.classicSort.ordinal) { d, i ->
        a.classicSort = ClassicSort.entries[i]; d.dismiss(); reloadFiltered()
    }.setNegativeButton(R.string.tv_cancel, null).create().also { it.show() } }

    private fun showFilters(after: (() -> Unit)? = null) {
        val form = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(20), a.dp(12), a.dp(20), a.dp(10)) }
        form.addView(ClassicUi.text(a, if (a.current.screen == TvScreen.SEARCH) a.getString(R.string.classic_filter_scope) else a.getString(R.string.fm_filter_scope), 11f, ClassicUi.muted))
        fun field(title: String, values: Array<String>, selected: Int): ClassicChoice {
            form.addView(ClassicUi.text(a, title, 12f, ClassicUi.gold).apply { setPadding(0, a.dp(10), 0, a.dp(4)) })
            return ClassicChoice(a).apply { contentDescription = title; setOptions(values.toList()); setSelection(selected.coerceAtLeast(0)); form.addView(this, LinearLayout.LayoutParams(-1, a.dp(31))) }
        }
        val years = listOf(0) + (java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) downTo 1920).toList(); val ratings = listOf(0.0, 6.0, 7.0, 8.0); val languages = listOf("", "dublaj", "altyazi")
        val year = field(a.getString(R.string.classic_filter_year, ""), years.map { if (it == 0) a.getString(R.string.classic_any) else "$it" }.toTypedArray(), years.indexOf(a.classicFilter.yearFrom))
        val rating = field(a.getString(R.string.classic_filter_rating, ""), ratings.map { if (it == 0.0) a.getString(R.string.classic_any) else it.toString() }.toTypedArray(), ratings.indexOf(a.classicFilter.minimumRating))
        val language = field(a.getString(R.string.classic_filter_language, ""), arrayOf(a.getString(R.string.classic_any), a.getString(R.string.classic_dubbed), a.getString(R.string.classic_subtitled)), languages.indexOf(a.classicFilter.language))
        val genreNames = mutableListOf(a.getString(R.string.classic_any))
        val genre = field(a.getString(R.string.fm_genre), genreNames.toTypedArray(), 0)
        a.scope.launch { val options = a.data.filterOptions(a.catalogPreferences.siteId); genreNames.addAll(options.values["genre"].orEmpty().map { it.label }.distinctBy { GenreKey.key(it) }.sorted()); if (genre.isAttachedToWindow) { genre.setOptions(genreNames); genre.setSelection(genreNames.indexOf(a.classicFilter.genre).coerceAtLeast(0)) } }
        a.dialog = ClassicDialog.Builder(a).setTitle(R.string.classic_filters).setView(form).setPositiveButton(R.string.classic_filter_apply) { _, _ ->
            val genreName = genreNames.getOrNull(genre.selectedItemPosition)?.takeUnless { genre.selectedItemPosition == 0 }.orEmpty()
            val origin = a.classicFilter.origin?.takeIf { genreName.isBlank() }
            a.classicFilter = ClassicFilter(years[year.selectedItemPosition], ratings[rating.selectedItemPosition], languages[language.selectedItemPosition], genreName, origin); if (after != null) after() else reloadFiltered()
        }.setNeutralButton(R.string.classic_filter_clear) { _, _ -> a.classicFilter = ClassicFilter(); if (after != null) after() else reloadFiltered() }
            .setNegativeButton(R.string.tv_cancel, null).create().also { it.show() }
    }
}