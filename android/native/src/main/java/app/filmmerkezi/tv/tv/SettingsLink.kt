package app.filmmerkezi.tv.tv

import android.view.View
import android.widget.Toast
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.ContentKind
import kotlinx.coroutines.launch

internal class SettingsLink(private val a: TvActivity) {

    fun showSettings(category: String = "general") {
        a.settingsScreen?.let { it.openCategory(category); return }
        a.catalogVisits.values.forEach { it.visible = false }
        a.liveTv?.suspendScreen()
        a.dialog?.dismiss(); a.classicOverlay?.close(); a.cancelWork()
        val before = a.settings.value
        val revision = app.filmmerkezi.tv.core.Sites.revision
        val savedFocus = a.focuses[a.current.screen]
        val wasPlaying = a.playback.player?.playWhenReady == true
        if (a.playback.active) { a.playback.setPlaying(false); a.mediaButtons.controlsEnabled(false) }
        a.ui.visibility = View.GONE
        lateinit var screen: SettingsScreen
        screen = SettingsScreen(a, a.scope, a.settings, {
            a.host.removeView(screen); a.settingsScreen = null; a.ui.visibility = View.VISIBLE
            if (before.catalog() != a.settings.value.catalog() || before.siteAddresses != a.settings.value.siteAddresses || revision != app.filmmerkezi.tv.core.Sites.revision) {
                a.catalogScope = null; a.cancelCatalogLoads()
            }
            if (a.playback.active) {
                a.ui.visibility = View.GONE; a.mediaButtons.controlsEnabled(true); a.applyPlayerSettings()
                if (a.adultBlocked) a.blockAdultPlayback()
                else { a.playback.setPlaying(wasPlaying); a.playerControls?.show() }
            } else {
                a.render(a.current)
                savedFocus?.let { (row, key) -> a.body.post { a.rows?.restore(row, key); a.grid?.restore(key) } }
                a.findViewById<View>(R.id.tv_nav_about)?.requestFocus()
            }
        }, SettingsMaintenance(a, a.data, a.services.network.client,
            { a.playback.active || a.pendingCheckpoint != null || a.entryBusy }, { a.localPlaybackLog() },
            TvActivity.siteCheckTransportForTests ?: a.services.network), { a.sleepMinutes }, { a.setSleep(it) }, category)
        a.settingsScreen = screen
        a.host.addView(screen, android.widget.FrameLayout.LayoutParams(-1, -1))
    }

    fun chooseSite() {
        val enabled = a.settings.value.catalog().sites
        val installed = a.settings.value.installedSites().map { it.id }
        val window = a.overlay(a.getString(R.string.tv_sites), origin = a.findViewById(R.id.tv_site_picker))
        val rows = listOf(ClassicRow("site:", a.getString(R.string.tv_all_sites), selected = a.catalogPreferences.siteId.isEmpty())) +
            installed.map { id ->
                ClassicRow("site:$id", catalogPluginCode(id), if (id in enabled) "" else a.getString(R.string.catalog_site_disabled),
                    selected = id == a.catalogPreferences.siteId, enabled = id in enabled)
            }
        window.update(rows, message = a.getString(R.string.catalog_site_selection, installed.size, enabled.size)) { key ->
            window.close(); selectSite(key.removePrefix("site:"))
        }
    }

    fun selectSite(id: String) {
        if (a.catalogPreferences.siteId == id) return
        a.scope.launch {
            try {
                a.catalogPreferences.select(id); a.focuses.clear(); a.stack.clear()
                a.detailValue = null; a.episodeValues = emptyList(); a.navigate(TvNav())
            } catch (_: Exception) {
                Toast.makeText(a, R.string.settings_saved_error, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun eligibleSites(screen: TvScreen): List<String> = a.settings.value.catalog().sites.filter { id ->
        (a.catalogPreferences.siteId.isBlank() || a.catalogPreferences.siteId == id) && when (screen) {
            TvScreen.MOVIES, TvScreen.DISCOVER -> app.filmmerkezi.tv.core.Sites.get(id).supports(ContentKind.MOVIE)
            TvScreen.SERIES -> app.filmmerkezi.tv.core.Sites.get(id).supports(ContentKind.SERIES)
            TvScreen.SEARCH -> a.current.query.isNotBlank()
            else -> screen.section?.routes(id)?.isNotEmpty() == true
        }
    }

    fun catalogResponses(screen: TvScreen): CatalogResponses {
        val screens = if (screen == TvScreen.HOME) a.homeScreens else listOf(screen)
        val installed = a.settings.value.installedSites().map { it.id }
        val eligible = linkedMapOf<String, MutableList<TvScreen>>()
        screens.forEach { tab -> eligibleSites(tab).forEach { id -> eligible.getOrPut(id) { mutableListOf() }.add(tab) } }
        val pages = if (screen == TvScreen.HOME) a.homePages
        else (a.liveFeeds[screen] ?: a.feeds[screen])?.let { mapOf(screen to it) }.orEmpty()
        return CatalogResponses(installed, eligible, pages)
    }
}