package app.filmmerkezi.tv.tv

import app.filmmerkezi.tv.core.*

/** Catalog query, feed key and visible-key computations. */
internal class CatalogQueries(private val a: TvActivity) {

    fun catalogQuery(kind: ContentKind = ContentKind.MOVIE) = CatalogQuery(kind, a.classicFilter.genre, a.classicFilter.yearFrom.takeIf { it > 0 }, a.classicFilter.language, a.classicFilter.minimumRating, CatalogOrder.entries[a.classicSort.ordinal], a.classicFilter.origin)

    fun screenQuery(screen: TvScreen) = catalogQuery(if (screen == TvScreen.SERIES) ContentKind.SERIES else ContentKind.MOVIE)

    fun browseKey(site: String, query: CatalogQuery) = "$site:${query.signature}"

    fun feedKey(screen: TvScreen, site: String, query: CatalogQuery) = screen.section?.let { "$site:$it" } ?: browseKey(site, query)

    fun homeKeys() = a.homeScreens.map { feedKey(it, a.catalogPreferences.siteId, CatalogQuery(if (it == TvScreen.SERIES) ContentKind.SERIES else ContentKind.MOVIE)) }.toSet()

    fun visibleCatalogKeys() = when (a.current.screen) {
        TvScreen.HOME -> {
            val preferences = a.settings.value
            val lead = a.homeScreens.mapNotNull { screen ->
                val row = when (screen) {
                    TvScreen.MOVIES -> "movies"
                    TvScreen.SERIES, TvScreen.DRAMA_SHORT -> "series"
                    TvScreen.ANIMATION -> "animation"
                    else -> "series"
                }
                (screen to preferences.rowOrder.indexOf(row)).takeIf { row !in preferences.hiddenRows && a.eligibleSites(screen).isNotEmpty() }
            }.minByOrNull { it.second }?.first
            val giveLead = lead != null && lead !in a.homeLoaded &&
                a.homePages.values.none { it.items.isNotEmpty() } && (a.homePages[lead]?.completedSites ?: 0) < 2
            val keys = homeKeys().associateWith { 1 }
            if (!giveLead || lead == null) keys else {
                val kind = if (lead == TvScreen.SERIES) ContentKind.SERIES else ContentKind.MOVIE
                keys + (feedKey(lead, a.catalogPreferences.siteId, CatalogQuery(kind)) to 2)
            }
        }
        TvScreen.MOVIES, TvScreen.SERIES, TvScreen.DISCOVER, TvScreen.ANIMATION, TvScreen.DRAMA_SHORT -> mapOf(feedKey(a.current.screen, a.catalogPreferences.siteId, screenQuery(a.current.screen)) to 5)
        else -> emptyMap()
    }

    fun feedLimit() = a.feedLimits[a.current.screen to a.current.searchType] ?: TvPolicy.CATALOG_BATCH

    fun selectedFeed(page: UnifiedPage) = ClassicCatalogPolicy.apply(a.shown(page.items),
        if (a.current.screen == TvScreen.SEARCH) a.classicFilter else ClassicFilter(), a.classicSort)
        .filter { a.current.screen != TvScreen.SEARCH || a.current.searchType.accepts(it) }
}