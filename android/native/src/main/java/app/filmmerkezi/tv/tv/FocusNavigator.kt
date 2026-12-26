package app.filmmerkezi.tv.tv

import android.view.KeyEvent
import android.view.View
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*

/** Explicit TV focus-direction routing for catalog screens. */
internal class FocusNavigator(private val a: TvActivity) {

    fun direction(key: Int): Boolean {
        if (a.setupShowing) return false
        val focus = a.currentFocus ?: return false
        val nav = a.navigation.values.toList()
        val chips = a.searchTabs.values.toList()
        val query = a.queryView ?: return false
        val header = listOfNotNull(
            query,
            a.findViewById<View>(R.id.tv_search_submit),
            a.findViewById(R.id.classic_search_clear),
            a.findViewById(R.id.classic_search_recent),
            a.findViewById(R.id.tv_support),
            a.findViewById(R.id.tv_nav_about),
        ).filter { it.isShown && it.isEnabled && it.isFocusable }
        val sites = a.findViewById<View>(R.id.tv_site_picker)
        val responses = a.body.findViewWithTag<View>("catalog:responses")?.takeIf { it.isShown }
        val refresh = a.body.findViewWithTag<View>("catalog:refresh")?.takeIf { it.isShown && it.isFocusable }
        val filters = a.findViewById<View>(R.id.classic_filter)?.takeIf { it.isShown }
        val sort = a.findViewById<View>(R.id.classic_sort)?.takeIf { it.isShown }
        val quickSort = a.body.findViewWithTag<View>("catalog:sort")?.takeIf { it.isShown && it.isFocusable }
        val quickRow = buildList {
            a.quickFilterButtons.values.filterTo(this) { it.isShown && it.isFocusable }
            a.body.findViewWithTag<View>("catalog:drama-short")?.takeIf { it.isShown && it.isFocusable }?.let(::add)
            quickSort?.let(::add)
        }
        val added = a.body.findViewWithTag<View>("catalog:new")
        val collections = a.findViewById<View>(R.id.fm_collections)
        fun go(target: View?): Boolean {
            target?.takeIf { it.isShown && it.isEnabled && it.isFocusable }?.requestFocus()
            return true
        }
        // Both header rows are laid out in the same Classic shell.
        fun nearestInRow(row: List<View>): View? = row.minByOrNull { kotlin.math.abs(it.left + it.right - focus.left - focus.right) }
        fun down(): Boolean { if (focus !== a.firstContent) a.contentReturn = focus; a.focusAboveContent(); return true }
        fun cards(): Boolean {
            a.cardEntry = focus
            if (a.rows != null) a.rows?.focusContent()
            else if (a.grid?.focusContent() != true) {
                if (a.feedAction?.isShown == true) a.feedAction?.requestFocus() else if (a.grid == null) a.focusContent()
            }
            return true
        }
        if (focus.tag == "library:heading-edit" || focus.tag == "library:undo-notice") return when(key) {
            KeyEvent.KEYCODE_DPAD_DOWN -> cards()
            KeyEvent.KEYCODE_DPAD_UP -> go(a.navigation[a.current.screen] ?: a.navigation[TvScreen.HOME])
            else -> false
        }
        // Sort now shares the filter row on every screen; follow the current on-screen
        // positions of these controls instead of imposing a hard-coded order.
        if ((focus === sites || focus === sort || focus === responses || focus === refresh) &&
            (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN)
        ) {
            val location = IntArray(2)
            val column = if (focus === refresh) listOfNotNull(sites, refresh, quickSort ?: sort)
            else listOfNotNull(sites, sort, responses)
            val ordered = column.filter { it.isShown && it.isFocusable }.sortedBy { it.getLocationOnScreen(location); location[1] }
            val tool = ordered.indexOf(focus)
            if (tool >= 0) return if (key == KeyEvent.KEYCODE_DPAD_UP) go(ordered.getOrNull(tool - 1) ?: header.lastOrNull())
                else if (tool < ordered.lastIndex) go(ordered[tool + 1])
                else if (focus === sort && quickSort != null && quickSort !== sort) go(quickSort)
                else if (focus === sort) cards()
                else down()
        }
        if (focus === query) {
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) return go(a.navigation[a.current.screen] ?: a.navigation[TvScreen.HOME] ?: nav.firstOrNull())
            if (key == KeyEvent.KEYCODE_DPAD_UP) return true
            if (key == KeyEvent.KEYCODE_DPAD_LEFT && query.selectionStart == 0 && query.selectionEnd == 0) return true
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT && query.selectionStart == query.text.length && query.selectionEnd == query.text.length) return go(header.getOrNull(1))
            return false
        }
        val h = header.indexOf(focus)
        if (h >= 0) return when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT -> go(header.getOrNull(h - 1))
            KeyEvent.KEYCODE_DPAD_RIGHT -> go(header.getOrNull(h + 1))
            KeyEvent.KEYCODE_DPAD_DOWN -> go(if (focus.id == R.id.tv_nav_about) sites else nearestInRow(nav))
            KeyEvent.KEYCODE_DPAD_UP -> true
            else -> false
        }
        val n = nav.indexOf(focus)
        if (n >= 0) return when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT -> go(nav.getOrNull(n - 1))
            KeyEvent.KEYCODE_DPAD_RIGHT -> go(nav.getOrNull(n + 1) ?: sites)
            KeyEvent.KEYCODE_DPAD_UP -> go(nearestInRow(header))
            KeyEvent.KEYCODE_DPAD_DOWN -> down()
            else -> false
        }
        if (focus === sites) return when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT -> go(nav.lastOrNull())
            KeyEvent.KEYCODE_DPAD_RIGHT -> true
            else -> false
        }
        if (focus === responses) return when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT -> go(chips.lastOrNull() ?: filters ?: nav.lastOrNull())
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (refresh != null) go(refresh) else true
            else -> false
        }
        if (focus === refresh) return when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT -> go(responses ?: chips.lastOrNull() ?: nav.lastOrNull())
            KeyEvent.KEYCODE_DPAD_RIGHT -> true
            else -> false
        }
        val q = quickRow.indexOf(focus)
        if (q >= 0) return when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> if (a.current.screen == TvScreen.SEARCH) go(if (focus === quickSort) sort else a.searchTabs[a.current.searchType] ?: nearestInRow(chips))
            else go(nearestInRow(nav))
            KeyEvent.KEYCODE_DPAD_DOWN -> cards()
            KeyEvent.KEYCODE_DPAD_LEFT -> go(quickRow.getOrNull(q - 1))
            KeyEvent.KEYCODE_DPAD_RIGHT -> go(quickRow.getOrNull(q + 1))
            else -> false
        }
        if (focus === filters || focus === sort) return when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> go(a.navigation[a.current.screen] ?: a.navigation[TvScreen.HOME] ?: nav.firstOrNull())
            KeyEvent.KEYCODE_DPAD_DOWN -> if (focus === sort && quickSort != null && quickSort !== sort) go(quickSort) else cards()
            KeyEvent.KEYCODE_DPAD_LEFT -> go(if (focus === sort) filters ?: chips.lastOrNull() ?: collections ?: added
            else chips.lastOrNull() ?: collections ?: added)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (focus === filters) go(sort) else true
            else -> false
        }
        val chip = chips.indexOf(focus)
        if (chip >= 0) return when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> go(a.contentReturn?.takeIf { it in nav } ?: a.navigation[TvScreen.HOME] ?: nav.firstOrNull())
            KeyEvent.KEYCODE_DPAD_DOWN -> cards()
            KeyEvent.KEYCODE_DPAD_LEFT -> go(chips.getOrNull(chip - 1))
            KeyEvent.KEYCODE_DPAD_RIGHT -> go(chips.getOrNull(chip + 1) ?: filters ?: sort)
            else -> false
        }
        if (focus === added || focus === collections) return when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> go(a.contentReturn?.takeIf { it.isShown } ?: a.navigation[a.current.screen] ?: nav.firstOrNull())
            KeyEvent.KEYCODE_DPAD_DOWN -> cards()
            KeyEvent.KEYCODE_DPAD_LEFT -> go(added)
            KeyEvent.KEYCODE_DPAD_RIGHT -> go(if (focus === added) collections ?: filters ?: sort else filters ?: sort)
            else -> false
        }
        if (a.current.screen == TvScreen.HOME && a.rows != null && (focus === a.heroButton || focus.id == R.id.classic_recommend) && key == KeyEvent.KEYCODE_DPAD_DOWN) {
            a.cardEntry = focus
            a.rows?.focusContent()
            return true
        }
        if (focus === a.feedAction) return when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> { if (a.grid?.focusContent() != true) a.focusAboveContent(true); true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> true
            else -> false
        }
        if (key == KeyEvent.KEYCODE_DPAD_DOWN && a.grid?.atBottom() == true && a.grid?.hasContentFocus() == true && a.feedAction?.isShown == true) return go(a.feedAction)
        if (a.rows?.move(key) == true) return true
        if (key == KeyEvent.KEYCODE_DPAD_UP) {
            val inContent = a.findViewById<View>(R.id.tv_content)?.hasFocus() == true
            if (inContent && a.episodeGrid?.atTop() == true) {
                if (a.findViewById<SeasonButtons>(R.id.tv_season)?.requestFocus() != true)
                    go(a.findViewById<View>(R.id.tv_play_action) ?: a.firstContent)
                return true
            }
            if (inContent && (a.grid?.atTop() == true || a.episodeGrid?.atTop() == true || a.rows?.atTop() == true)) { a.focusAboveContent(true); return true }
            if (a.current.screen == TvScreen.LIVE_TV && focus is android.widget.ListView) {
                if (focus.selectedItemPosition > 0) return false
                return go(a.navigation[TvScreen.LIVE_TV])
            }
            if (a.current.screen != TvScreen.DETAIL && (focus === a.firstContent || a.heroButton?.hasFocus() == true || focus.id == R.id.classic_recommend))
                return go(a.contentReturn?.takeIf { it.isShown } ?: a.navigation[a.current.screen] ?: nav.firstOrNull())
        }
        return a.episodeGrid?.move(key) == true || a.grid?.move(key) == true
    }
}
