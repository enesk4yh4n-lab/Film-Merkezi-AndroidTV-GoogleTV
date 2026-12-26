package app.filmmerkezi.tv.tv

import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.FailureKind

internal class SiteStatus(private val a: TvActivity) {
    fun show() {
        val screen = a.current.screen
        if (screen !in a.homeScreens && screen !in setOf(TvScreen.HOME, TvScreen.DISCOVER, TvScreen.SEARCH)) return
        val window = a.overlay(a.getString(R.string.tv_sites_status))
        fun update() {
            if (!window.showing || a.current.screen != screen) return
            val responses = a.catalogResponses(screen)
            val enabled = a.settings.value.catalog().sites.toSet()
            val rows = responses.installed.map { id ->
                val answer = responses.answer(id)
                val description = when {
                    id !in enabled -> a.getString(R.string.catalog_site_disabled)
                    a.catalogPreferences.siteId.isNotBlank() && a.catalogPreferences.siteId != id -> a.getString(R.string.catalog_site_outside_selection)
                    screen == TvScreen.SEARCH && a.current.query.isBlank() -> a.getString(R.string.tv_search_prompt)
                    id !in responses.eligible -> a.getString(R.string.catalog_site_unsupported)
                    else -> buildList {
                        answer.counts?.let { count ->
                            if (count > 0) add(a.getString(R.string.tv_result_count, count))
                            else if (answer.complete && answer.failure == null) add(a.getString(R.string.tv_site_no_results))
                        }
                        if (a.data.pausedFor(id) > 0) add(a.getString(R.string.catalog_site_paused))
                        else answer.failure?.let { failure ->
                            add(
                                when {
                                    failure.code != null -> a.getString(R.string.catalog_site_http, failure.code)
                                    failure.kind == FailureKind.TIMEOUT -> a.getString(R.string.catalog_site_timeout)
                                    else -> a.getString(R.string.catalog_site_failed)
                                }
                            )
                        }
                        if (answer.partial) add(a.getString(R.string.catalog_site_partial))
                        if (!answer.complete) add(a.getString(R.string.tv_site_loading))
                    }.joinToString("  ·  ")
                }
                ClassicRow(id, catalogPluginCode(id), description)
            }
            window.update(
                rows,
                actions = listOf(
                    ClassicAction(
                        "refresh",
                        a.getString(R.string.hub_refresh),
                        !a.feedBusy && responses.eligible.isNotEmpty()
                    ) {
                        window.close()
                        a.refreshCatalogScreen()
                    }
                ),
                message = a.responseSummary(responses)
            ) { id ->
                if (id in enabled) {
                    window.close()
                    if (a.data.pausedFor(id) > 0 && id in responses.eligible) a.retryCatalogSite(id) else a.selectSite(id)
                }
            }
        }
        a.refreshSiteStatus = ::update
        val onClosed = window.onClosed
        window.onClosed = { if (a.classicOverlay === window) a.refreshSiteStatus = null; onClosed?.invoke() }
        update()
    }
}