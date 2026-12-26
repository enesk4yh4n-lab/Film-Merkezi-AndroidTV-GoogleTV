package app.filmmerkezi.tv.tv

import android.view.View
import android.widget.Button
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.*

internal class MiscUi(private val a: TvActivity) {
    fun recentSearches() {
        a.launchScreen { token ->
            val values = a.data.searches()
            if (a.active(token)) a.dialog = ClassicDialog.Builder(a).setTitle(R.string.tv_search_history)
                .setItems(values.toTypedArray()) { _, i -> a.submitSearch(values[i]) }
                .setNegativeButton(R.string.tv_cancel, null).create().also { it.show() }
        }
    }

    fun updateOptionsBadge(available: Boolean, root: View = a.window.decorView) {
        root.findViewById<Button>(R.id.tv_nav_about)?.apply {
            text = a.getString(if (available) R.string.updates_options_badge else R.string.classic_options)
            contentDescription = a.getString(R.string.classic_options) + (if (available) "  ·  " + a.getString(R.string.updates_new_badge) else "")
            setTextColor(if (available) ClassicUi.gold else ClassicUi.foreground)
        }
    }

    fun showError() {
        if (a.current.screen == TvScreen.DETAIL) { a.showDetailStatus(IllegalStateException("detail unavailable")); return }
        a.status.setText(R.string.tv_network_error)
        if (a.feedAction != null) a.setFeedAction(R.string.tv_retry) { a.refreshCatalogScreen() }
        else a.grid?.show(listOf(a.statusTile(R.string.tv_retry)))
        if (a.rows == null && a.grid == null) a.body.addView(a.button(a.getString(R.string.tv_retry)) { a.render(a.current) }.also { a.firstContent = it })
    }
}