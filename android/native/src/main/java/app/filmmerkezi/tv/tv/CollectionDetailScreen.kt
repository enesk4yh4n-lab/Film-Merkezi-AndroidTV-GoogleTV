package app.filmmerkezi.tv.tv

import android.widget.Button
import android.widget.LinearLayout
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.ContentIdentity
import app.filmmerkezi.tv.core.ContentKind
import app.filmmerkezi.tv.core.Detail
import app.filmmerkezi.tv.core.UnifiedItem

internal class CollectionDetailScreen(private val a: TvActivity) {

    fun showCollections() = a.launchScreen { token ->
        a.status.setText(R.string.tv_loading)
        val cards = a.data.collections()
        if (a.active(token)) {
            val rows = cards.map { card ->
                val item = UnifiedItem(ContentIdentity.key(card), card, listOf(card))
                TvTile(item.identity, card.title, item)
            }
            a.grid?.show(rows.ifEmpty { listOf(a.statusTile(R.string.tv_no_results, "collections:empty")) })
            a.status.setText(if (cards.isEmpty()) R.string.tv_no_results else R.string.fm_collections)
        }
    }

    fun showCollectionDetail(detail: Detail) {
        a.supportFragmentManager.findFragmentById(R.id.tv_content)?.let {
            a.supportFragmentManager.beginTransaction().remove(it).commitNow()
        }
        while (a.body.childCount > 1) a.body.removeViewAt(1)
        val actions = LinearLayout(a)
        actions.addView(a.button(a.getString(R.string.classic_back)) { a.onBackPressed() }.also { a.firstContent = it },
            LinearLayout.LayoutParams(-2, a.dp(31)))
        var listed = a.library.any { it.identity == ContentIdentity.key(detail.card) && it.listed }
        lateinit var listButton: Button
        listButton = a.button(a.getString(if (listed) R.string.tv_remove else R.string.tv_add)) {
            val heldFocus = listButton.hasFocus()
            // Disabling a focused TV button moves focus elsewhere before the write completes.
            listButton.isClickable = false
            a.launchScreen { t ->
                try {
                    a.data.update(detail.card, listed = !listed)
                    a.library = a.data.records()
                    if (a.active(t)) {
                        listed = !listed
                        listButton.setText(if (listed) R.string.tv_remove else R.string.tv_add)
                    }
                } finally {
                    listButton.isClickable = true
                    if (heldFocus && listButton.isAttachedToWindow && (a.currentFocus == null || a.currentFocus === listButton))
                        listButton.requestFocus()
                }
            }
        }
        actions.addView(listButton, LinearLayout.LayoutParams(-2, a.dp(31)))
        if (a.collectionPage > 0) actions.addView(a.button(a.getString(R.string.tv_previous)) {
            a.collectionPage--
            showCollectionDetail(detail)
        }, LinearLayout.LayoutParams(-2, a.dp(31)))
        if ((a.collectionPage + 1) * 24 < detail.collectionItems.size) actions.addView(a.button(a.getString(R.string.tv_more)) {
            a.collectionPage++
            showCollectionDetail(detail)
        }, LinearLayout.LayoutParams(-2, a.dp(31)))
        ClassicDirections.horizontal(actions)
        a.body.addView(actions, LinearLayout.LayoutParams(-1, a.dp(42)))
        a.body.addView(ClassicUi.text(a, detail.card.title, 20f, bold = true))
        a.body.addView(ClassicUi.text(a, a.getString(R.string.fm_collection_scope), 11f, ClassicUi.muted))
        val fragment = a.gridContainer(true)
        val entries = detail.collectionItems.drop(a.collectionPage * 24).take(24)
        a.launchScreen { token ->
            val visible = entries.mapIndexedNotNull { i, e ->
                if (a.data.hiddenCollectionEntry(e)) null
                else TvTile(
                    "collection:" + (a.collectionPage * 24 + i),
                    if (e.knownYear == null) a.getString(R.string.fm_collection_member_without_year, e.ordinal, e.title)
                    else a.getString(R.string.fm_collection_member, e.ordinal, e.title, e.year)
                )
            }
            if (a.active(token)) fragment.show(visible)
        }
        fragment.click = { tile -> tile.key.substringAfter("collection:").toIntOrNull()?.let { openCollectionMember(detail, it) } }
        fragment.focusContent()
    }

    fun openCollectionMember(collection: Detail, index: Int) {
        val entry = collection.collectionItems.getOrNull(index) ?: return
        a.launchScreen { token ->
            a.status.setText(R.string.tv_loading)
            val matches = a.data.collectionMatches(entry, true)
            fun openMatch(item: UnifiedItem) {
                a.collectionContext = collection to index
                if (a.current.item?.card?.ref?.kind == ContentKind.COLLECTION) a.open(item)
                else a.render(TvNav(TvScreen.DETAIL, item))
            }
            if (a.active(token)) when {
                matches.isEmpty() -> a.status.setText(R.string.tv_no_results)
                matches.size == 1 && entry.knownYear != null -> openMatch(matches.single())
                else -> a.dialog = ClassicDialog.Builder(a).setTitle(entry.title)
                    .setItems(matches.map { it.card.title + (it.card.year?.let { year -> "  ·  $year" } ?: "") }.toTypedArray())
                    { _, i -> openMatch(matches[i]) }
                    .setNegativeButton(R.string.tv_cancel, null).create().also { it.show() }
            }
        }
    }
}