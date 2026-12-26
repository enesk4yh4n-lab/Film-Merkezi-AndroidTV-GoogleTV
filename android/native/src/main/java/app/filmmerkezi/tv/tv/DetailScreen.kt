package app.filmmerkezi.tv.tv

import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.filmmerkezi.tv.R
import app.filmmerkezi.tv.core.CatalogPresentation
import app.filmmerkezi.tv.core.ContentIdentity
import app.filmmerkezi.tv.core.ContentKind
import app.filmmerkezi.tv.core.DataFailure
import app.filmmerkezi.tv.core.Detail
import app.filmmerkezi.tv.core.MatchingMode
import app.filmmerkezi.tv.core.*

internal class DetailScreen(private val a: TvActivity) {

    fun detail() {
        a.status.setText(R.string.tv_loading)
        showDetailStatus()
        val item = a.current.item ?: return
        a.launchScreen { token ->
            val detail = a.data.detail(item.card)
            val unified = a.data.work(detail.card)
            a.seriesWatch = if (detail.card.ref.kind == ContentKind.SERIES) a.data.tracking(detail.card) else null
            a.library = a.data.records()
            if (a.active(token)) {
                val display = if (a.settings.value.merge && a.settings.value.matchingMode == MatchingMode.STRICT)
                    CatalogPresentation.project(listOf(unified), a.settings.value.catalog()).firstOrNull { group ->
                        group.alternatives.any { it.ref.id == detail.card.ref.id }
                    }
                else unified
                a.current = a.current.copy(item = (display ?: unified.copy(alternatives = listOf(detail.card))).copy(card = detail.card))
                a.detailValue = detail
                showDetail(detail)
            }
        }
    }

    fun showDetailStatus(error: Throwable? = null) {
        val card = a.current.item?.card ?: return
        val retainPanelFocus = a.body.hasFocus() || a.currentFocus == null
        a.supportFragmentManager.findFragmentById(R.id.tv_content)?.let {
            a.supportFragmentManager.beginTransaction().remove(it).commitNow()
        }
        a.rows = null; a.grid = null; a.episodeGrid = null
        while (a.body.childCount > 1) a.body.removeViewAt(1)
        val code = (error as? DataFailure)?.httpCode
        val message = when {
            error == null -> a.getString(R.string.detail_loading_hint)
            code != null -> a.getString(R.string.detail_load_http, code)
            else -> a.getString(R.string.detail_load_failed_hint)
        }
        val panel = DetailStatusView(a, ContentIdentity.displayTitle(card), error != null, message,
            retry = { a.render(a.current) }, back = { a.onBackPressed() })
        a.body.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(24) })
        a.firstContent = panel.primary
        if (error != null && retainPanelFocus) {
            val previousFocus = a.currentFocus
            panel.post {
                if (panel.parent === a.body && a.current.screen == TvScreen.DETAIL &&
                    (a.currentFocus === previousFocus || a.currentFocus == null)) panel.primary.requestFocus()
            }
        }
        if (error != null) {
            a.status.setText(R.string.detail_load_failed)
            if (app.filmmerkezi.tv.BuildConfig.DEBUG || app.filmmerkezi.tv.BuildConfig.APPLICATION_ID.endsWith(".qa"))
                android.util.Log.w("FilmDetail", "detail failed ${card.ref.siteId}", error)
        }
    }

    fun showDetail(detail: Detail) {
        if (a.current.screen != TvScreen.DETAIL) return
        if (detail.card.ref.kind == ContentKind.COLLECTION) {
            a.collectionScreen.showCollectionDetail(detail)
            return
        }
        a.supportFragmentManager.findFragmentById(R.id.tv_content)?.let {
            a.supportFragmentManager.beginTransaction().remove(it).commitNow()
        }
        a.rows = null; a.grid = null; a.episodeGrid = null
        while (a.body.childCount > 1) a.body.removeViewAt(1)
        val seriesDetail = detail.card.ref.kind == ContentKind.SERIES
        a.unnumberedValues = emptyList(); a.unnumberedNext = null; a.unnumberedMode = false
        if (!seriesDetail) a.episodeValues = emptyList()
        a.applySeriesCatalog = null; a.declaredSeasons = detail.seasons
        if (seriesDetail) a.episodeValues = detail.episodes.map { it.copy(card = it.card.copy(seriesRef = it.series)) }
        val back = FrameLayout(a)
        back.addView(a.button(a.getString(R.string.classic_back)) { a.onBackPressed() }.also(ClassicDirections::standalone),
            FrameLayout.LayoutParams(a.dp(57), a.dp(31)).apply { topMargin = a.dp(14) })
        back.addView(ClassicUi.text(a, "", 10f, ClassicUi.gold).apply {
            id = R.id.fm_detail_progress; gravity = android.view.Gravity.CENTER_VERTICAL
        }, FrameLayout.LayoutParams(a.dp(680), a.dp(31), android.view.Gravity.RIGHT).apply { topMargin = a.dp(14) })
        a.body.addView(back, LinearLayout.LayoutParams(-1, a.dp(59)))
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val poster = ImageView(a).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = ClassicUi.shape(a, 0xFF1D2B3D.toInt(), 5f); clipToOutline = true
        }
        a.detailImage = poster
        val artWidth = if (seriesDetail) 102 else 175; val artHeight = if (seriesDetail) 145 else 249
        top.addView(poster, LinearLayout.LayoutParams(a.dp(artWidth), a.dp(artHeight)).apply { marginEnd = a.dp(if (seriesDetail) 18 else 22) })
        Posters.load(poster, detail.card, a.dp(artWidth), a.dp(artHeight))
        val copy = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, a.dp(4), 0, 0) }
        copy.addView(ClassicUi.text(a, a.getString(if (seriesDetail) R.string.classic_series else R.string.classic_movie), 9f, ClassicUi.gold)
            .apply { letterSpacing = 0.12f }, LinearLayout.LayoutParams(-1, a.dp(17)))
        copy.addView(ClassicUi.text(a, ContentIdentity.displayTitle(detail.card), if (seriesDetail) 18f else 23f, bold = true)
            .apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        val durationText = TvPolicy.durationMinutes(detail.duration)?.let { a.getString(R.string.tv_duration_minutes, it) } ?: detail.duration
        copy.addView(ClassicUi.text(a, listOfNotNull(
            detail.card.year?.toString(),
            durationText.takeIf { it.isNotBlank() && it != "0" },
            detail.card.imdb?.let { "IMDb " + it },
            detail.card.language.takeIf { it.isNotBlank() }
        ).joinToString("  ·  "), 12f, ClassicUi.gold), LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(if (seriesDetail) 6 else 9) })
        copy.addView(ClassicUi.text(a, detail.genres.joinToString(" / "), 12f, 0xFFA5B7CE.toInt()).apply { maxLines = 2 },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(if (seriesDetail) 6 else 9) })
        val controls = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val record = a.library.firstOrNull {
            it.identity == ContentIdentity.key(detail.card) || ContentIdentity.equivalent(it.card, detail.card)
        }
        val progress = if (seriesDetail) TvPolicy.continuing(a.library).firstOrNull { it.card.seriesIdentity == ContentIdentity.key(detail.card) } else record
        val resume = progress?.positionMs?.takeIf { it >= 10000 && (progress.durationMs <= 0 || it < progress.durationMs * 95 / 100) } ?: 0
        val play = ClassicUi.button(a, if (resume > 0) "▶ " + a.getString(R.string.tv_resume, a.time(resume)) else a.getString(R.string.classic_watch),
            R.id.tv_play_action, goldFill = seriesDetail) {
            if (seriesDetail) {
                val episode = progress?.card ?: a.episodeValues.firstOrNull { it.number.season == a.current.season }?.card
                    ?: a.episodeValues.firstOrNull()?.card ?: a.unnumberedValues.firstOrNull()
                if (episode == null) a.status.setText(R.string.series_no_episode_links)
                else a.requestEpisode(a.episodeItem(episode))
            } else a.requestStart(detail)
        }
        controls.addView(play, LinearLayout.LayoutParams(-2, a.dp(31))); a.firstContent = play
        var listed = record?.listed == true
        val save = a.button(a.getString(if (listed) R.string.tv_remove else R.string.tv_add), R.id.tv_list_action) {}
        save.setOnClickListener {
            save.isEnabled = false; val wanted = !listed
            a.launchScreen { t ->
                try {
                    a.data.update(detail.card, listed = wanted)
                    a.library = a.data.records()
                    if (a.active(t)) {
                        listed = wanted
                        save.setText(if (listed) R.string.tv_remove else R.string.tv_add)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (a.active(t)) a.status.setText(R.string.tv_save_error)
                } finally {
                    if (a.active(t)) save.isEnabled = true
                }
            }
        }
        controls.addView(save, LinearLayout.LayoutParams(-2, a.dp(31)).apply { marginStart = a.dp(8) })
        if (seriesDetail) controls.addView(a.button(a.getString(R.string.classic_operations)) { seriesOperations(detail) },
            LinearLayout.LayoutParams(-2, a.dp(31)).apply { marginStart = a.dp(8) })
        val item = a.current.item ?: UnifiedItem(ContentIdentity.key(detail.card), detail.card, listOf(detail.card))
        controls.addView(a.button(a.getString(R.string.classic_sites_count,
            item.alternatives.filter { Sites.isInstalled(it.ref.siteId) }.map { it.ref.siteId }.distinct().size),
            R.id.fm_detail_sites) { chooseProvider(a.current.item ?: item) },
            LinearLayout.LayoutParams(-2, a.dp(31)).apply { marginStart = a.dp(8) })
        ClassicDirections.horizontal(controls)
        copy.addView(controls, LinearLayout.LayoutParams(-1, a.dp(31)).apply { topMargin = a.dp(10) })
        val secondary = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        secondary.addView(a.button(a.getString(R.string.pool_find_sites), R.id.fm_find_sites) { findOtherSites() },
            LinearLayout.LayoutParams(-2, a.dp(29)))
        if (seriesDetail) secondary.addView(a.button(a.getString(if (a.seriesWatch?.following == true) R.string.fm_unfollow else R.string.fm_follow), R.id.fm_follow_series) {
            a.launchScreen { t ->
                a.data.follow(detail.card, a.episodeValues, a.seriesWatch?.following != true)
                a.seriesWatch = a.data.tracking(detail.card)
                if (a.active(t)) showDetail(detail)
            }
        }, LinearLayout.LayoutParams(-2, a.dp(29)).apply { marginStart = a.dp(8) })
        if (a.settings.value.merge && a.settings.value.matchingMode == MatchingMode.FLEXIBLE) {
            val candidates = CatalogPresentation.possible(detail.card, a.feeds.values.flatMap { it.items } + a.homePages.values.flatMap { it.items })
            if (candidates.isNotEmpty()) secondary.addView(a.button(a.getString(R.string.catalog_possible_matches)) {
                val panel = a.overlay(a.getString(R.string.catalog_possible_matches))
                panel.update(candidates.mapIndexed { i, c ->
                    ClassicRow(i.toString(), ContentIdentity.displayTitle(c.card), catalogPluginCode(c.card.ref.siteId))
                }) { panel.close(); a.open(candidates[it.toInt()]) }
            }, LinearLayout.LayoutParams(-2, a.dp(29)).apply { marginStart = a.dp(8) })
        }
        copy.addView(secondary, LinearLayout.LayoutParams(-1, a.dp(29)).apply { topMargin = a.dp(8) })
        ClassicDirections.horizontal(secondary)
        if (!seriesDetail) {
            a.collectionContext?.let { (collection, index) ->
                val actions = LinearLayout(a)
                if (index > 0) actions.addView(a.button(a.getString(R.string.fm_previous_member)) {
                    a.collectionScreen.openCollectionMember(collection, index - 1)
                }, LinearLayout.LayoutParams(-2, a.dp(28)))
                if (index + 1 < collection.collectionItems.size) actions.addView(a.button(a.getString(R.string.fm_next_member)) {
                    a.collectionScreen.openCollectionMember(collection, index + 1)
                }, LinearLayout.LayoutParams(-2, a.dp(28)))
                ClassicDirections.horizontal(actions)
                copy.addView(actions)
            }
            copy.addView(ClassicUi.text(a, detail.description.ifBlank { a.getString(R.string.tv_no_description) }, 13.5f, 0xFFC4CFDD.toInt())
                .apply {
                    maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END
                    setLineSpacing(a.dp(4).toFloat(), 1f)
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(16) })
            copy.addView(a.button(a.getString(R.string.classic_read_more)) {
                showFullText(ContentIdentity.displayTitle(detail.card), detail.description.ifBlank { a.getString(R.string.tv_no_description) })
            }.also(ClassicDirections::standalone), LinearLayout.LayoutParams(-2, a.dp(31)).apply { topMargin = a.dp(10) })
        } else copy.addView(a.button(a.getString(R.string.classic_cast)) {
            showFullText(a.getString(R.string.classic_cast), detail.cast.joinToString("\n").ifBlank { a.getString(R.string.classic_no_cast) })
        }.also(ClassicDirections::standalone), LinearLayout.LayoutParams(-2, a.dp(31)).apply { topMargin = a.dp(6) })
        if (seriesDetail) top.addView(ScrollView(a).apply { addView(copy) }, LinearLayout.LayoutParams(0, -1, 1f))
        else top.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        if (seriesDetail) a.body.addView(top, LinearLayout.LayoutParams(-1, a.dp(199)))
        else a.body.addView(ScrollView(a).apply { isFillViewport = false; addView(top) }, LinearLayout.LayoutParams(-1, 0, 1f))
        play.requestFocus(); a.status.text = ""
        if (seriesDetail) {
            val watched = a.episodeValues.count { e ->
                a.seriesWatch?.marks?.get(e.number.trackingKey())
                    ?: a.library.any { it.card.seriesIdentity == ContentIdentity.key(detail.card) && it.card.episodeNumber == e.number &&
                        it.durationMs > 0 && it.positionMs >= it.durationMs * 95 / 100 }
            }
            val summary = ClassicUi.text(a, a.getString(R.string.classic_episode_progress, watched, a.episodeValues.size), 12f, ClassicUi.gold)
            a.body.addView(summary, LinearLayout.LayoutParams(-1, a.dp(22)).apply { marginStart = a.dp(120) })
            a.body.addView(ClassicUi.text(a, a.getString(R.string.classic_episodes), 15.5f, bold = true), LinearLayout.LayoutParams(-1, a.dp(27)))
            val seasons = SeasonButtons(a).apply {
                id = R.id.tv_season; down = { a.episodeGrid?.focusContent() }
            }
            a.body.addView(seasons, LinearLayout.LayoutParams(-1, a.dp(28)).apply { bottomMargin = a.dp(9) })
            a.body.addView(FrameLayout(a).apply { id = R.id.tv_content }, LinearLayout.LayoutParams(-1, 0, 1f))
            a.episodeGrid = ClassicEpisodeGridFragment().also { f ->
                f.click = { tile -> a.tileClick(tile) }
                f.options = { tile -> a.episodeOptions(tile) }
                a.supportFragmentManager.beginTransaction().replace(R.id.tv_content, f).commitNow()
            }
            var requestedSeason = a.current.season
            fun updateSeasons() {
                val numbers = (a.declaredSeasons + a.episodeValues.map { it.number.season } +
                    if (a.unnumberedMode) listOf(1) else emptyList()).distinct().sorted()
                val chosen = requestedSeason.takeIf { it in numbers }
                    ?: a.episodeValues.map { it.number.season }.filter { it > 0 }.minOrNull() ?: numbers.firstOrNull() ?: 1
                a.current = a.current.copy(season = chosen, episodePage = if (a.current.season == chosen) a.current.episodePage else 0)
                seasons.continuousEpisodes = a.unnumberedMode || Sites.continuousArchive(detail.card.ref.siteId)
                seasons.bind(numbers, chosen)
                seasons.select = { n ->
                    if (a.current.season != n) { requestedSeason = n; a.current = a.current.copy(season = n, episodePage = 0) }
                    showEpisodes()
                }
                val updatedWatched = a.episodeValues.count { e ->
                    a.seriesWatch?.marks?.get(e.number.trackingKey())
                        ?: a.library.any { it.card.seriesIdentity == ContentIdentity.key(detail.card) && it.card.episodeNumber == e.number &&
                            it.durationMs > 0 && it.positionMs >= it.durationMs * 95 / 100 }
                }
                summary.text = a.getString(R.string.classic_episode_progress, updatedWatched,
                    if (a.unnumberedMode) a.unnumberedValues.size else a.episodeValues.size)
                showEpisodes()
            }
            a.episodeBusy = true; updateSeasons()
            a.applySeriesCatalog = { catalog ->
                a.episodeValues = catalog.episodes.map { it.copy(card = it.card.copy(seriesRef = it.series)) }
                a.declaredSeasons = catalog.seasons
                a.detailValue = detail.copy(episodes = a.episodeValues, seasons = a.declaredSeasons)
                a.episodeBusy = false; updateSeasons()
                val info = listOfNotNull(
                    catalog.failures.size.takeIf { it > 0 }?.let { a.getString(R.string.series_incomplete_sites, it) },
                    catalog.unverifiedParts.takeIf { it > 0 }?.let { a.getString(R.string.series_unverified_parts, it) }
                ).joinToString("  ·  ")
                a.status.text = info
                a.findViewById<TextView>(R.id.fm_detail_progress)?.text = info
            }
            a.launchScreen { t ->
                try {
                    val catalog = a.data.episodeCatalog(detail.card)
                    val tracking = a.data.tracking(detail.card)
                    val siteId = detail.card.ref.siteId
                    val named = if (Sites.supportsUnnumberedArchives(siteId) && catalog.episodes.isEmpty())
                        a.data.unnumberedEpisodes(detail.card).takeIf { it.cards.isNotEmpty() || Sites.continuousArchive(siteId) } else null
                    if (a.active(t)) {
                        a.unnumberedMode = named != null
                        a.unnumberedValues = named?.cards.orEmpty()
                        a.unnumberedNext = named?.next
                        a.seriesWatch = tracking
                        a.applySeriesCatalog?.invoke(catalog)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (a.active(t)) {
                        a.episodeBusy = false
                        a.status.setText(R.string.tv_episodes_failed)
                        showEpisodes()
                    }
                }
            }
        }
    }

    fun showFullText(title: String, value: String) {
        val scroll = ScrollView(a)
        scroll.addView(ClassicUi.text(a, value, 13.5f).apply {
            setPadding(a.dp(20), a.dp(16), a.dp(20), a.dp(16)); isFocusable = true
        })
        a.dialog = ClassicDialog.Builder(a).setTitle(title).setView(scroll).setPositiveButton(R.string.tv_back, null).create().also { it.show() }
    }

    fun seriesOperations(detail: Detail) {
        val labels = arrayOf(
            a.getString(R.string.tv_add), a.getString(R.string.classic_reload_episodes),
            a.getString(R.string.fm_season_watched), a.getString(R.string.fm_season_unwatched),
            a.getString(R.string.fm_clear_new), a.getString(R.string.tv_history)
        )
        val actions = if (a.unnumberedMode) listOf(0, 1, 5) else labels.indices.toList()
        a.dialog = ClassicDialog.Builder(a).setTitle(R.string.classic_operations)
            .setItems(actions.map { labels[it] }.toTypedArray()) { _, index ->
                val i = actions[index]
                when (i) {
                    0 -> a.findViewById<View>(R.id.tv_list_action)?.performClick()
                    1 -> { a.services.trim(); a.render(a.current) }
                    2, 3 -> a.launchScreen { t ->
                        a.data.markEpisodes(detail.card, a.episodeValues.filter { it.number.season == a.current.season }.map { it.number }, i == 2)
                        a.seriesWatch = a.data.tracking(detail.card)
                        if (a.active(t)) showDetail(detail)
                    }
                    4 -> a.launchScreen { t ->
                        a.data.clearNew(detail.card); a.seriesWatch = a.data.tracking(detail.card)
                        if (a.active(t)) showDetail(detail)
                    }
                    5 -> a.navigate(TvNav(TvScreen.HISTORY, history = true), true)
                }
            }.setNegativeButton(R.string.tv_cancel, null).create().also { it.show() }
    }

    fun episodeOptions(tile: TvTile) {
        val card = tile.item?.card ?: return
        val parent = a.detailValue?.card ?: return
        val number = card.episodeNumber
        val watched = number?.let { a.seriesWatch?.marks?.get(it.trackingKey()) } == true
        val actions = buildList {
            add(a.getString(R.string.classic_watch))
            add(a.getString(R.string.classic_episode_restart))
            if (number != null) add(a.getString(if (watched) R.string.fm_unwatched else R.string.fm_watched))
        }.toTypedArray()
        a.dialog = ClassicDialog.Builder(a).setTitle(tile.label).setItems(actions) { _, i ->
            when (i) {
                0 -> a.tileClick(tile)
                1 -> a.requestEpisode(checkNotNull(tile.item), true)
                2 -> if (number != null) a.launchScreen { t ->
                    a.data.markEpisodes(parent, listOf(number), !watched)
                    a.seriesWatch = a.data.tracking(parent)
                    if (a.active(t)) a.detailValue?.let { showDetail(it) }
                }
            }
        }.setNegativeButton(R.string.tv_cancel, null).create().also { it.show() }
    }

    fun episodeLabel(number: app.filmmerkezi.tv.core.EpisodeNumber, continuous: Boolean = false) =
        if (continuous) a.getString(R.string.continuous_episode_title, number.number)
        else if (number.season == 0) a.getString(R.string.catalog_special_number, number.number)
        else a.getString(R.string.classic_episode_title, number.season, number.number)

    fun showEpisodes() {
        if (a.unnumberedMode) {
            val offset = a.current.episodePage * TvPolicy.EPISODE_PAGE
            val values = buildList {
                if (offset > 0) add(TvTile("episodes:previous", a.getString(R.string.tv_previous_episodes), action = "episodes:previous"))
                addAll(a.unnumberedValues.drop(offset).take(TvPolicy.EPISODE_PAGE).map { card ->
                    TvTile(card.ref.id, card.title, UnifiedItem(ContentIdentity.key(card), card, listOf(card)))
                })
                if (a.unnumberedValues.size > offset + TvPolicy.EPISODE_PAGE || a.unnumberedNext != null)
                    add(TvTile("episodes:next", a.getString(R.string.tv_more_episodes), action = "episodes:next"))
                if (isEmpty()) add(a.statusTile(if (a.episodeBusy) R.string.tv_loading else R.string.series_no_episode_links, "episodes:retry"))
            }
            a.episodeGrid?.show(values)
            if (!a.playback.active && a.pendingCheckpoint == null && !a.entryBusy && a.ui.visibility == View.VISIBLE)
                a.returnEpisodeKey?.let { key ->
                    if (values.any { it.key == key }) { a.episodeGrid?.restore(key); a.returnEpisodeKey = null }
                }
            return
        }
        val season = a.episodeValues.filter { it.number.season == a.current.season }.sortedBy { it.number.number }
        val page = a.current.episodePage.coerceIn(0, ((season.size - 1).coerceAtLeast(0)) / TvPolicy.EPISODE_PAGE)
        if (page != a.current.episodePage) a.current = a.current.copy(episodePage = page)
        val offset = page * TvPolicy.EPISODE_PAGE
        val values = buildList {
            if (offset > 0) add(TvTile("episodes:previous", a.getString(R.string.tv_previous_episodes), action = "episodes:previous"))
            addAll(season.drop(offset).take(TvPolicy.EPISODE_PAGE).map { e ->
                TvTile(
                    e.card.ref.id,
                    (if (a.seriesWatch?.marks?.get(e.number.trackingKey()) == true) "✓ " else "") +
                        episodeLabel(e.number, Sites.continuousArchive(e.card.ref.siteId)),
                    UnifiedItem(ContentIdentity.key(e.card), e.card, (listOf(e.card) + e.alternatives).distinctBy { SeriesIdentity.sourceKey(it) })
                )
            })
            if (season.size > offset + TvPolicy.EPISODE_PAGE) add(TvTile("episodes:next", a.getString(R.string.tv_more_episodes), action = "episodes:next"))
            if (isEmpty()) add(a.statusTile(if (a.episodeBusy) R.string.tv_loading else R.string.series_no_episode_links, "episodes:retry"))
        }
        a.episodeGrid?.show(values)
        if (!a.playback.active && a.pendingCheckpoint == null && !a.entryBusy && a.ui.visibility == View.VISIBLE)
            a.returnEpisodeKey?.let { key ->
                if (values.any { it.key == key }) { a.episodeGrid?.restore(key); a.returnEpisodeKey = null }
            }
    }

    fun chooseProvider(item: UnifiedItem) {
        val window = a.overlay(a.getString(R.string.ux_watch_site), origin = a.findViewById(R.id.fm_detail_sites))
        providerOverlay = window
        updateProviders()
    }

    private var providerOverlay: ClassicOverlay? = null

    fun updateProviders() {
        val window = providerOverlay?.takeIf { it.showing } ?: return
        val item = a.current.item ?: return
        window.update(
            item.alternatives.filter { Sites.isInstalled(it.ref.siteId) }.map { c ->
                ClassicRow(
                    c.ref.id,
                    catalogPluginCode(c.ref.siteId) + "  ·  " + ContentIdentity.displayTitle(c),
                    listOfNotNull(c.sourceSeason?.let { a.getString(R.string.tv_season, it) }, c.language.takeIf { it.isNotBlank() })
                        .joinToString("  ·  "),
                    c.ref.id == item.card.ref.id
                )
            },
            listOf(ClassicAction("find", a.getString(R.string.pool_find_sites)) { findOtherSites() }),
            a.findViewById<TextView>(R.id.fm_detail_progress)?.text?.toString().orEmpty()
        ) { id ->
            item.alternatives.firstOrNull { it.ref.id == id }?.let { c ->
                window.close()
                a.current = a.current.copy(item = item.copy(card = c))
                a.detailValue = null
                a.render(a.current)
            }
        }
    }

    fun findOtherSites() {
        val detail = a.detailValue ?: return
        a.launchScreen { token ->
            a.data.discoverAlternatives(detail.card, true).collect { found ->
                if (a.active(token)) {
                    a.current = a.current.copy(item = found.item.copy(card = detail.card))
                    a.findViewById<android.widget.Button>(R.id.fm_detail_sites)?.text = a.getString(
                        R.string.classic_sites_count,
                        found.item.alternatives.filter { Sites.isInstalled(it.ref.siteId) }.map { it.ref.siteId }.distinct().size
                    )
                    a.findViewById<TextView>(R.id.fm_detail_progress)?.text = a.getString(
                        R.string.fm_alternatives_progress,
                        found.completed,
                        found.total,
                        found.item.alternatives.map { it.ref.siteId }.distinct().size,
                        found.failures.size
                    )
                    updateProviders()
                    if (!found.running && detail.card.ref.kind == ContentKind.SERIES) {
                        val catalog = a.data.episodeCatalog(detail.card)
                        if (a.active(token)) a.applySeriesCatalog?.invoke(catalog)
                    }
                }
            }
        }
    }
}