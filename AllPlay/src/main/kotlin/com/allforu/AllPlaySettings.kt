package com.allforu

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.runBlocking
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Full-screen AllPlay control center.
 *
 * Everything lives inside this settings dialog:
 *  - Movies / Series / Anime tabs with poster browser + search
 *  - Title detail with poster, plot, season/episode (for series / anime)
 *  - Language and quality chips
 *  - Direct URL links list with a Play button next to every link
 *  - Play opens the real CloudStream player with the required headers
 */
object AllPlaySettings {
    fun show(context: Context?) {
        val activity = activityOf(context) ?: run {
            context?.let {
                Toast.makeText(
                    it,
                    "Open CloudStream home once, then tap AllPlay Settings again",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }
        AllPlaySettingsScreen(activity).show()
    }

    private fun activityOf(context: Context?): Activity? {
        var current = context
        var guard = 0
        while (current != null && guard < 25) {
            if (current is Activity) return current
            current = (current as? ContextWrapper)?.baseContext
            guard++
        }
        return try {
            com.lagradost.cloudstream3.CommonActivity.activity
        } catch (_: Exception) {
            null
        }
    }
}

private class AllPlaySettingsScreen(private val act: Activity) {
    private val d = act.resources.displayMetrics.density

    private val C_BG = Color.rgb(6, 10, 22)
    private val C_BG2 = Color.rgb(12, 20, 42)
    private val C_CARD = Color.rgb(16, 25, 47)
    private val C_CARD2 = Color.rgb(24, 36, 64)
    private val C_TEXT = Color.rgb(245, 248, 255)
    private val C_SUB = Color.rgb(154, 168, 199)
    private val C_ACCENT = Color.rgb(63, 196, 255)
    private val C_ACCENT2 = Color.rgb(122, 132, 255)
    private val C_GOLD = Color.rgb(255, 209, 102)
    private val C_GREEN = Color.rgb(70, 224, 176)
    private val C_RED = Color.rgb(255, 107, 122)

    private var dialog: Dialog? = null
    private var languageDialog: AlertDialog? = null
    private var bodyHost: FrameLayout? = null

    private val api = TmdbApi()
    private val io = Executors.newFixedThreadPool(4)
    private val posterExecutor = Executors.newFixedThreadPool(4)
    private val ui = Handler(Looper.getMainLooper())
    private val posterCache = HashMap<String, Bitmap?>()

    private var selectedSection = AllPlayPrefs.SECTION_MOVIES
    private var searchQuery = ""

    private var catalogSeq = 0
    private var detailSeq = 0
    private var linkSeq = 0

    private var catalogGrid: LinearLayout? = null
    private var catalogStatus: TextView? = null
    private var searchEdit: EditText? = null
    private val tabViews = LinkedHashMap<String, TextView>()

    private var currentDetail: TmdbItem? = null
    private var currentSeasonNumbers: List<Int> = emptyList()
    private var currentEpisodes: List<TmdbEpisode> = emptyList()
    private var selectedSeason = 1
    private var selectedEpisode = 1
    private var selectedLanguage = "Tamil"
    private var selectedQuality = "Auto"
    private var currentLinks: List<AllPlayLink> = emptyList()

    private var detailPoster: ImageView? = null
    private var detailTitle: TextView? = null
    private var detailMeta: TextView? = null
    private var detailGenres: TextView? = null
    private var detailPlot: TextView? = null
    private var seasonBox: LinearLayout? = null
    private var episodeBox: LinearLayout? = null
    private var languageBox: LinearLayout? = null
    private var qualityBox: LinearLayout? = null
    private var linksStatus: TextView? = null
    private var linksList: LinearLayout? = null

    fun show() {
        val root = buildRoot()
        val dlg = Dialog(act).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(root)
            setCanceledOnTouchOutside(false)
            setOnDismissListener {
                catalogSeq++
                detailSeq++
                linkSeq++
                try { languageDialog?.dismiss() } catch (_: Exception) {}
                try { io.shutdownNow() } catch (_: Exception) {}
                try { posterExecutor.shutdownNow() } catch (_: Exception) {}
            }
        }
        dialog = dlg
        dlg.show()
        dlg.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        showCatalog()
        loadCatalog(selectedSection, "")
    }

    private fun buildRoot(): View {
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(C_BG, C_BG2)
            )
            setPadding(dp(14), dp(12), dp(14), dp(8))
        }
        root.addView(header(), lpMatchWrap())

        val host = FrameLayout(act)
        bodyHost = host
        root.addView(
            host,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(10)
            }
        )

        val footer = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        val installed = try { InstalledProvidersSource.installedCount() } catch (_: Throwable) { 0 }
        val sourcesLine = if (installed > 0) {
            "Sources: MovieBox · LaMovie · Web Scan · $installed AllForU providers"
        } else {
            "Sources: MovieBox · LaMovie · Web Scan · AllForU providers: none loaded"
        }
        footer.addView(
            label(sourcesLine, 9f, C_SUB).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        root.addView(footer, lpMatchWrap())
        return root
    }

    private fun header(): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val icon = label("▶", 21f, C_BG, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(C_ACCENT, C_ACCENT2)
            ).apply { cornerRadius = dp(13).toFloat() }
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)))

        val titles = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label("AllPlay", 21f, C_TEXT, true).apply {
            setPadding(dp(10), 0, 0, 0)
        })
        titles.addView(label("Search · ${AllPlayPrefs.languages.size} languages · Direct Links · Play", 10f, C_SUB).apply {
            setPadding(dp(10), dp(2), 0, 0)
        })
        row.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val close = label("✕", 16f, C_SUB, true).apply {
            gravity = Gravity.CENTER
            background = rounded(C_CARD2, 12f)
            isClickable = true
            setOnClickListener { dialog?.dismiss() }
        }
        row.addView(close, LinearLayout.LayoutParams(dp(40), dp(40)))
        return row
    }

    // ------------------------------------------------------------- catalog

    private fun showCatalog() {
        detailSeq++
        linkSeq++
        catalogSeq++
        currentDetail = null
        currentLinks = emptyList()
        bodyHost?.removeAllViews()
        tabViews.clear()

        val container = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        container.addView(sectionTabs(), lpMatchWrap())
        container.addView(searchRow(), lpMatchWrap().apply { topMargin = dp(10) })

        val status = label("", 11f, C_SUB).apply {
            setPadding(dp(4), dp(8), dp(4), dp(2))
            maxLines = 2
        }
        catalogStatus = status
        container.addView(status, lpMatchWrap())

        val scroll = ScrollView(act).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val grid = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(12))
        }
        catalogGrid = grid
        scroll.addView(grid)
        container.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        bodyHost?.addView(
            container,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        updateTabs()
    }

    private fun sectionTabs(): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(C_CARD, 16f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        for (section in AllPlayPrefs.sections) {
            val tab = label(AllPlayPrefs.sectionLabel(section), 12.5f, C_SUB, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(9), 0, dp(9))
                isClickable = true
                setOnClickListener {
                    if (selectedSection != section) {
                        selectedSection = section
                        searchQuery = ""
                        showCatalog()
                        loadCatalog(selectedSection, "")
                    }
                }
            }
            tabViews[section] = tab
            row.addView(
                tab,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(2), 0, dp(2), 0)
                }
            )
        }
        return row
    }

    private fun updateTabs() {
        for ((section, view) in tabViews) {
            val active = section == selectedSection
            view.setTextColor(if (active) C_BG else C_SUB)
            view.background = if (active) {
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(C_ACCENT, C_ACCENT2)
                ).apply { cornerRadius = dp(12).toFloat() }
            } else {
                rounded(Color.TRANSPARENT, 12f)
            }
        }
    }

    private fun searchRow(): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val edit = EditText(act).apply {
            hint = "Search movie / series / anime..."
            setHintTextColor(Color.rgb(105, 120, 152))
            setTextColor(C_TEXT)
            textSize = 13f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = rounded(C_CARD, 12f, Color.rgb(41, 58, 95))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setText(searchQuery)
            setSelection(text.length)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    doSearch()
                    true
                } else false
            }
        }
        searchEdit = edit
        row.addView(
            edit,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        val search = label("SEARCH", 11.5f, C_BG, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(C_ACCENT, C_ACCENT2)
            ).apply { cornerRadius = dp(12).toFloat() }
            isClickable = true
            setOnClickListener { doSearch() }
        }
        row.addView(
            search,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        )
        return row
    }

    private fun doSearch() {
        val q = searchEdit?.text?.toString()?.trim().orEmpty()
        searchQuery = q
        loadCatalog(selectedSection, q)
    }

    private fun loadCatalog(section: String, query: String) {
        val seq = ++catalogSeq
        val status = catalogStatus ?: return
        val grid = catalogGrid ?: return
        status.setTextColor(C_SUB)
        status.text = if (query.isBlank()) {
            "Loading ${AllPlayPrefs.sectionLabel(section)}…"
        } else {
            "Searching \"$query\"…"
        }
        grid.removeAllViews()

        io.execute {
            val items = try {
                runBlocking {
                    if (query.isBlank()) {
                        api.home(section, 1)
                    } else {
                        api.search(query)
                    }
                }
            } catch (e: Exception) {
                emptyList()
            }
            val error = items.isEmpty()
            ui.post {
                if (seq != catalogSeq || dialog?.isShowing != true) return@post
                val currentStatus = catalogStatus ?: return@post
                val currentGrid = catalogGrid ?: return@post
                if (items.isEmpty()) {
                    currentStatus.setTextColor(C_GOLD)
                    currentStatus.text = if (query.isBlank()) {
                        "No titles loaded. Check the internet connection and try again."
                    } else {
                        "No results for \"$query\". Try the original English title."
                    }
                    return@post
                }
                val ordered = if (query.isBlank()) {
                    items
                } else {
                    items.sortedByDescending { if (matchesSection(it, section)) 1 else 0 }
                }
                currentStatus.setTextColor(C_SUB)
                currentStatus.text = if (query.isBlank()) {
                    "${AllPlayPrefs.sectionLabel(section)} · ${ordered.size} titles"
                } else {
                    "Results for \"$query\" · ${ordered.size}"
                }
                renderCatalogGrid(currentGrid, ordered)
            }
        }
    }

    private fun matchesSection(item: TmdbItem, section: String): Boolean = when (section) {
        AllPlayPrefs.SECTION_MOVIES -> item.mediaType == "movie" && !item.isAnime
        AllPlayPrefs.SECTION_SERIES -> item.mediaType == "tv" && !item.isAnime
        AllPlayPrefs.SECTION_ANIME -> item.isAnime
        else -> true
    }

    private fun renderCatalogGrid(grid: LinearLayout, items: List<TmdbItem>) {
        grid.removeAllViews()
        var index = 0
        while (index < items.size) {
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = 2f
            }
            for (col in 0 until 2) {
                val item = items.getOrNull(index + col)
                if (item == null) {
                    row.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
                    continue
                }
                val card = posterCard(item)
                row.addView(
                    card,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    }
                )
            }
            grid.addView(row, lpMatchWrap())
            index += 2
        }
    }

    private fun posterCard(item: TmdbItem): View {
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C_CARD, 14f, Color.rgb(31, 46, 78))
            setPadding(dp(7), dp(7), dp(7), dp(8))
            isClickable = true
            setOnClickListener { showDetail(item) }
        }
        val image = ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(C_CARD2, 10f)
            setPadding(0, 0, 0, 0)
        }
        card.addView(
            image,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(168)
            )
        )
        loadPoster(image, posterUrl(item))

        card.addView(label(item.title, 11.5f, C_TEXT, true).apply {
            setPadding(dp(2), dp(7), dp(2), 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, lpMatchWrap())

        val kind = when {
            item.isAnime -> "Anime"
            item.mediaType == "tv" -> "Series"
            else -> "Movie"
        }
        val meta = buildString {
            append(kind)
            item.year?.let { append(" · ").append(it) }
            if (item.rating > 0.0) append(" · ⭐ ").append(String.format("%.1f", item.rating))
        }
        card.addView(label(meta, 9.5f, C_SUB).apply {
            setPadding(dp(2), dp(3), dp(2), 0)
        }, lpMatchWrap())
        return card
    }

    private fun posterUrl(item: TmdbItem): String =
        if (item.posterPath.isBlank()) "" else "https://image.tmdb.org/t/p/w500${item.posterPath}"

    private fun backdropUrl(item: TmdbItem): String =
        if (item.backdropPath.isBlank()) posterUrl(item) else "https://image.tmdb.org/t/p/w780${item.backdropPath}"

    private fun loadPoster(view: ImageView, url: String) {
        if (url.isBlank()) {
            view.setImageDrawable(null)
            return
        }
        view.tag = url
        val cached = synchronized(posterCache) { posterCache[url] }
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }
        view.setImageDrawable(null)
        posterExecutor.execute {
            val bitmap = try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 15000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AllPlay")
                conn.inputStream.use { BitmapFactory.decodeStream(it) }
            } catch (_: Throwable) {
                null
            }
            if (bitmap != null) {
                synchronized(posterCache) {
                    if (posterCache.size > 140) posterCache.clear()
                    posterCache[url] = bitmap
                }
            }
            ui.post {
                if (view.tag == url && bitmap != null && dialog?.isShowing == true) {
                    view.setImageBitmap(bitmap)
                }
            }
        }
    }

    // -------------------------------------------------------------- detail

    private fun showDetail(item: TmdbItem) {
        catalogSeq++
        detailSeq++
        linkSeq++
        currentDetail = item
        currentSeasonNumbers = emptyList()
        currentEpisodes = emptyList()
        currentLinks = emptyList()
        selectedSeason = 1
        selectedEpisode = 1
        val section = sectionFor(item)
        selectedLanguage = AllPlayPrefs.languages(act, section).firstOrNull() ?: "Tamil"
        selectedQuality = AllPlayPrefs.quality(act, section)

        val container = buildDetailView()
        bodyHost?.removeAllViews()
        bodyHost?.addView(
            container,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        updateDetailHeader()
        renderSeasonChips()
        renderEpisodeChips()
        renderLanguageChips()
        renderQualityChips()
        setLinksStatus("Loading title details & scanning sources…", C_GOLD)
        linksList?.removeAllViews()

        // Metadata brings localized aliases / IMDb id used by every source.
        // loadDetailMeta() triggers findLinks() once it arrives (or immediately
        // with the original metadata if the extra request fails).
        loadDetailMeta(item)
    }

    private fun buildDetailView(): View {
        val container = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val back = label("‹ BACK", 11.5f, C_ACCENT, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(C_CARD2, 11f, Color.rgb(44, 61, 98))
            isClickable = true
            setOnClickListener {
                showCatalog()
                loadCatalog(selectedSection, searchQuery)
            }
        }
        top.addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        top.addView(label("  TITLE DETAILS", 10.5f, C_SUB, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        container.addView(top, lpMatchWrap())

        val scroll = ScrollView(act).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val content = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(14))
        }

        val hero = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val poster = ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(C_CARD2, 12f)
        }
        detailPoster = poster
        hero.addView(poster, LinearLayout.LayoutParams(dp(108), dp(162)))

        val right = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val title = label("", 18f, C_TEXT, true)
        detailTitle = title
        right.addView(title, lpMatchWrap())
        val meta = label("", 11f, C_ACCENT, true).apply {
            setPadding(0, dp(5), 0, 0)
        }
        detailMeta = meta
        right.addView(meta, lpMatchWrap())
        val genres = label("", 10.5f, C_SUB).apply {
            setPadding(0, dp(4), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        detailGenres = genres
        right.addView(genres, lpMatchWrap())
        hero.addView(
            right,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
        )
        content.addView(hero, lpMatchWrap())

        val plot = label("", 11.5f, C_SUB).apply {
            setPadding(0, dp(10), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
        }
        detailPlot = plot
        content.addView(plot, lpMatchWrap())

        val season = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        seasonBox = season
        content.addView(season, lpMatchWrap())

        val episode = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        episodeBox = episode
        content.addView(episode, lpMatchWrap())

        val language = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        languageBox = language
        content.addView(language, lpMatchWrap())

        val quality = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        qualityBox = quality
        content.addView(quality, lpMatchWrap())

        val links = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val status = label("DIRECT LINKS", 11f, C_ACCENT, true).apply {
            setPadding(0, dp(12), 0, dp(2))
            maxLines = 2
        }
        linksStatus = status
        links.addView(status, lpMatchWrap())
        val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        linksList = list
        links.addView(list, lpMatchWrap())
        content.addView(links, lpMatchWrap())

        scroll.addView(content)
        container.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        return container
    }

    private fun updateDetailHeader() {
        val item = currentDetail ?: return
        detailTitle?.text = item.title
        val kind = when {
            item.isAnime -> "Anime"
            item.mediaType == "tv" -> "Series"
            else -> "Movie"
        }
        val meta = buildString {
            append(kind)
            item.year?.let { append(" · ").append(it) }
            if (item.rating > 0.0) append(" · ⭐ ").append(String.format("%.1f", item.rating))
            if (item.originalLanguage.isNotBlank()) append(" · ").append(item.originalLanguage.uppercase())
        }
        detailMeta?.text = meta
        detailGenres?.text = if (item.genres.isEmpty()) "" else item.genres.joinToString(" · ")
        detailPlot?.text = item.overview.ifBlank {
            if (item.mediaType == "tv" || item.isAnime) "Loading story and episodes…" else "No overview available."
        }
        detailPoster?.let { loadPoster(it, posterUrl(item)) }
    }

    private fun loadDetailMeta(item: TmdbItem) {
        val seq = detailSeq
        io.execute {
            val meta = try {
                runBlocking { api.meta(item.mediaType, item.id, item.isAnime) }
            } catch (_: Exception) {
                null
            }
            var episodes: List<TmdbEpisode> = emptyList()
            var seasonNumbers: List<Int> = emptyList()
            if (meta != null && meta.item.mediaType == "tv") {
                seasonNumbers = meta.seasonNumbers
                val firstSeason = seasonNumbers.firstOrNull { it > 0 } ?: seasonNumbers.firstOrNull()
                if (firstSeason != null) {
                    episodes = try {
                        runBlocking { api.seasonEpisodes(item.id, firstSeason) }
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }
            ui.post {
                if (seq != detailSeq || currentDetail?.id != item.id || dialog?.isShowing != true) return@post
                if (meta != null) {
                    currentDetail = meta.item
                    updateDetailHeader()
                } else {
                    detailPlot?.text = item.overview.ifBlank { "No overview available." }
                }
                if (meta != null && meta.item.mediaType == "tv") {
                    val firstSeason = seasonNumbers.firstOrNull { it > 0 } ?: seasonNumbers.firstOrNull() ?: 1
                    currentSeasonNumbers = seasonNumbers
                    selectedSeason = firstSeason
                    currentEpisodes = episodes
                    selectedEpisode = episodes.firstOrNull()?.episode ?: 1
                    renderSeasonChips()
                    renderEpisodeChips()
                }
                // Run the source scan only after enriched TMDB aliases and
                // episodes are available, so every provider receives them.
                findLinks()
            }
        }
    }

    private fun renderSeasonChips() {
        val box = seasonBox ?: return
        box.removeAllViews()
        val item = currentDetail ?: return
        if (item.mediaType != "tv") return
        box.addView(label("SEASON", 10.5f, C_GOLD, true).apply {
            setPadding(0, dp(12), 0, dp(4))
        }, lpMatchWrap())
        if (currentSeasonNumbers.isEmpty()) {
            box.addView(label("Season 1", 11f, C_TEXT, true).apply {
                setPadding(0, dp(4), 0, dp(2))
            }, lpMatchWrap())
            return
        }
        val pairs = currentSeasonNumbers.map { it.toString() to "Season $it" }
        box.addView(
            chipScroll(pairs, selectedSeason.toString()) { value ->
                val season = value.toIntOrNull() ?: return@chipScroll
                if (season != selectedSeason) {
                    selectedSeason = season
                    selectedEpisode = 1
                    currentEpisodes = emptyList()
                    renderSeasonChips()
                    renderEpisodeChips()
                    setLinksStatus(searchingStatus(), C_GOLD)
                    linksList?.removeAllViews()
                    loadSeasonEpisodes(season)
                    findLinks()
                }
            },
            lpMatchWrap()
        )
    }

    private fun loadSeasonEpisodes(season: Int) {
        val item = currentDetail ?: return
        val seq = detailSeq
        io.execute {
            val eps = try {
                runBlocking { api.seasonEpisodes(item.id, season) }
            } catch (_: Exception) {
                emptyList()
            }
            ui.post {
                if (seq != detailSeq || currentDetail?.id != item.id || selectedSeason != season || dialog?.isShowing != true) return@post
                currentEpisodes = eps
                selectedEpisode = eps.firstOrNull()?.episode ?: 1
                renderEpisodeChips()
                if (eps.isNotEmpty()) findLinks()
            }
        }
    }

    private fun renderEpisodeChips() {
        val box = episodeBox ?: return
        box.removeAllViews()
        val item = currentDetail ?: return
        if (item.mediaType != "tv") return
        box.addView(label("EPISODE", 10.5f, C_GOLD, true).apply {
            setPadding(0, dp(10), 0, dp(4))
        }, lpMatchWrap())
        if (currentEpisodes.isEmpty()) {
            box.addView(label("Episode $selectedEpisode", 11f, C_TEXT, true).apply {
                setPadding(0, dp(4), 0, dp(2))
            }, lpMatchWrap())
            return
        }
        val pairs = currentEpisodes.map { ep -> ep.episode.toString() to "E${ep.episode}" }
        box.addView(
            chipScroll(pairs, selectedEpisode.toString()) { value ->
                val ep = value.toIntOrNull() ?: return@chipScroll
                if (ep != selectedEpisode) {
                    selectedEpisode = ep
                    renderEpisodeChips()
                    setLinksStatus(searchingStatus(), C_GOLD)
                    linksList?.removeAllViews()
                    findLinks()
                }
            },
            lpMatchWrap()
        )
        val current = currentEpisodes.firstOrNull { it.episode == selectedEpisode }
        val name = current?.name?.takeIf { it.isNotBlank() }
        if (name != null) {
            box.addView(label(name, 10.5f, C_SUB).apply {
                setPadding(0, dp(5), 0, 0)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, lpMatchWrap())
        }
    }

    private fun renderLanguageChips() {
        val box = languageBox ?: return
        box.removeAllViews()
        box.addView(label("LANGUAGE / AUDIO", 10.5f, C_GOLD, true).apply {
            setPadding(0, dp(10), 0, dp(4))
        }, lpMatchWrap())
        val quick = LinkedHashSet<String>(AllPlayPrefs.quickLanguages)
        if (selectedLanguage !in quick) quick.add(selectedLanguage)
        box.addView(
            chipGrid(
                items = quick.toList(),
                columns = 3,
                isSelected = { it == selectedLanguage },
                onClick = { lang -> chooseLanguage(lang) }
            ),
            lpMatchWrap()
        )
        val allButton = label(
            "🌐 ALL LANGUAGES · ${AllPlayPrefs.languages.size}  ·  selected: $selectedLanguage",
            11f,
            C_TEXT,
            true
        ).apply {
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = rounded(C_CARD2, 11f, C_GOLD)
            isClickable = true
            setOnClickListener { showAllLanguagesDialog() }
        }
        box.addView(allButton, lpMatchWrap().apply { topMargin = dp(7) })
        box.addView(label(
            "Tap ALL LANGUAGES to search the complete catalogue by name, code or native script.",
            9.5f, C_SUB
        ).apply {
            setPadding(dp(3), dp(4), dp(3), 0)
        }, lpMatchWrap())
    }

    private fun chooseLanguage(lang: String) {
        selectedLanguage = lang
        currentDetail?.let {
            AllPlayPrefs.setLanguages(act, sectionFor(it), linkedSetOf(lang))
        }
        renderLanguageChips()
        setLinksStatus(searchingStatus(), C_GOLD)
        linksList?.removeAllViews()
        findLinks()
    }

    private fun showAllLanguagesDialog() {
        val container = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(4))
        }
        container.addView(label("ALL LANGUAGES", 15f, C_TEXT, true), lpMatchWrap())
        container.addView(label(
            "${AllPlayPrefs.languages.size} choices · current: $selectedLanguage",
            10f, C_ACCENT
        ).apply {
            setPadding(0, dp(3), 0, dp(9))
        }, lpMatchWrap())

        val search = EditText(act).apply {
            hint = "Search language, code or native name…"
            setHintTextColor(Color.rgb(105, 120, 152))
            setTextColor(C_TEXT)
            textSize = 13f
            isSingleLine = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(C_CARD, 11f, Color.rgb(41, 58, 95))
        }
        container.addView(search, lpMatchWrap())

        val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(act).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(list)
        }
        container.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(390)
            ).apply { topMargin = dp(8) }
        )

        fun renderList(filter: String) {
            list.removeAllViews()
            val q = filter.trim().lowercase()
            val filtered = if (q.isBlank()) {
                AllPlayPrefs.languages
            } else {
                AllPlayPrefs.languages.filter { lang ->
                    if (q == "multi") return@filter lang.equals("Multi", true)
                    val info = AllPlayLanguages.info(lang)
                    lang.lowercase().contains(q) ||
                        (info != null && (
                            info.name.lowercase().contains(q) ||
                                info.code.lowercase().contains(q) ||
                                info.nativeName.lowercase().contains(q) ||
                                info.aliases.any { it.lowercase().contains(q) }
                            ))
                }
            }
            if (filtered.isEmpty()) {
                list.addView(label("No language matches \"$filter\".", 11.5f, C_SUB).apply {
                    setPadding(dp(8), dp(14), dp(8), dp(14))
                }, lpMatchWrap())
                return
            }
            for (lang in filtered) {
                val info = AllPlayLanguages.info(lang)
                val display = if (lang.equals("Multi", true)) {
                    "Multi · multi-audio / unknown"
                } else {
                    info?.label ?: lang
                }
                val active = lang == selectedLanguage
                val row = label(display, 12f, if (active) C_BG else C_TEXT, active).apply {
                    setPadding(dp(12), dp(11), dp(12), dp(11))
                    background = if (active) {
                        GradientDrawable(
                            GradientDrawable.Orientation.TL_BR,
                            intArrayOf(C_ACCENT, C_ACCENT2)
                        ).apply { cornerRadius = dp(10).toFloat() }
                    } else {
                        rounded(C_CARD, 10f)
                    }
                    isClickable = true
                    setOnClickListener {
                        chooseLanguage(lang)
                        languageDialog?.dismiss()
                    }
                }
                list.addView(row, lpMatchWrap().apply { topMargin = dp(3) })
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderList(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        renderList("")

        val dlg = AlertDialog.Builder(act)
            .setView(container)
            .setNegativeButton("CLOSE", null)
            .create()
        languageDialog = dlg
        dlg.setOnDismissListener {
            if (languageDialog === dlg) languageDialog = null
        }
        dlg.show()
        try {
            dlg.window?.setBackgroundDrawable(rounded(C_CARD, 18f, Color.rgb(44, 61, 98)))
        } catch (_: Throwable) {
        }
    }

    private fun renderQualityChips() {
        val box = qualityBox ?: return
        box.removeAllViews()
        box.addView(label("QUALITY", 10.5f, C_GOLD, true).apply {
            setPadding(0, dp(8), 0, dp(4))
        }, lpMatchWrap())
        box.addView(
            chipGrid(
                items = AllPlayPrefs.qualities,
                columns = 3,
                isSelected = { it == selectedQuality },
                onClick = { q ->
                    if (q != selectedQuality) {
                        selectedQuality = q
                        currentDetail?.let {
                            AllPlayPrefs.setQuality(act, sectionFor(it), q)
                        }
                        renderQualityChips()
                        if (currentLinks.isNotEmpty()) renderLinks()
                    }
                }
            ),
            lpMatchWrap()
        )
    }

    private fun sectionFor(item: TmdbItem): String = when {
        item.isAnime -> AllPlayPrefs.SECTION_ANIME
        item.mediaType == "movie" -> AllPlayPrefs.SECTION_MOVIES
        else -> AllPlayPrefs.SECTION_SERIES
    }

    // --------------------------------------------------------------- links

    private fun findLinks() {
        val item = currentDetail ?: return
        val seq = ++linkSeq
        val lang = selectedLanguage
        val quality = selectedQuality
        val season = selectedSeason
        val episode = selectedEpisode
        setLinksStatus(searchingStatus(), C_GOLD)
        val preferredCode = AllPlayLanguages.codeOf(lang)?.substringBefore('-')?.lowercase()
        val aliasSet = LinkedHashSet<String>()
        preferredCode?.let { code ->
            item.translations[code]?.trim()?.takeIf { it.isNotEmpty() }?.let { aliasSet.add(it) }
        }
        item.aliases.forEach { value ->
            value.trim().takeIf { it.isNotEmpty() }?.let { aliasSet.add(it) }
        }
        item.translations.values.forEach { value ->
            value.trim().takeIf { it.isNotEmpty() }?.let { aliasSet.add(it) }
        }
        aliasSet.remove(item.title)
        aliasSet.remove(item.originalTitle)
        val request = AllPlayRequest(
            tmdbId = item.id,
            mediaType = item.mediaType,
            title = item.title,
            originalTitle = item.originalTitle,
            year = item.year,
            season = if (item.mediaType == "tv") season else null,
            episode = if (item.mediaType == "tv") episode else null,
            languages = linkedSetOf(lang),
            quality = quality,
            isAnime = item.isAnime,
            aliases = aliasSet.take(20).toList(),
            translations = item.translations,
            imdbId = item.imdbId
        )
        io.execute {
            val links = try {
                runBlocking { AllPlayEngine.resolve(request) }
            } catch (_: Exception) {
                emptyList()
            }
            ui.post {
                if (seq != linkSeq || currentDetail?.id != item.id || dialog?.isShowing != true) return@post
                currentLinks = links
                renderLinks()
            }
        }
    }

    private fun searchingStatus(): String {
        val installed = try { InstalledProvidersSource.installedCount() } catch (_: Throwable) { 0 }
        val extra = if (installed > 0) " + $installed AllForU providers" else ""
        return "Scanning MovieBox · LaMovie · Web Scan$extra · $selectedLanguage…"
    }

    private fun setLinksStatus(text: String, color: Int) {
        linksStatus?.text = text
        linksStatus?.setTextColor(color)
    }

    private fun renderLinks() {
        val list = linksList ?: return
        list.removeAllViews()
        val all = currentLinks
        if (all.isEmpty()) {
            val installed = try { InstalledProvidersSource.installedCount() } catch (_: Throwable) { 0 }
            setLinksStatus("NO DIRECT LINKS · $selectedLanguage", C_GOLD)
            val message = buildString {
                append("No playable link returned for this title. Scanned MovieBox, LaMovie and Web Scan")
                if (installed > 0) {
                    append(" plus $installed installed AllForU providers")
                } else {
                    append(". No AllForU provider plugins are loaded — install them from the AllForU repo to unlock every source")
                }
                append(". Try another language or title, or a different Season/Episode.")
            }
            list.addView(label(
                message,
                10.5f, C_SUB
            ).apply {
                setPadding(0, dp(4), 0, 0)
                setLineSpacing(dp(2).toFloat(), 1f)
            }, lpMatchWrap())
            return
        }

        val exactCount = all.count { AllPlayLanguages.strictlyMatches(it.language, selectedLanguage) }
        val neutralCount = all.count { AllPlayLanguages.isNeutral(it.language) }
        val sorted = all.sortedWith(
            compareByDescending<AllPlayLink> { languageRank(it.language, selectedLanguage) }
                .thenByDescending { qualityRank(it.quality) }
                .thenByDescending { linkQualityMatches(it.quality, selectedQuality) }
                .thenBy { it.sourceName.lowercase() }
        )
        val sources = all.map { it.sourceName }.filter { it.isNotBlank() }.distinct().size
        val wantsMulti = selectedLanguage.equals("Multi", true) || selectedLanguage.equals("Auto", true)
        val status = when {
            wantsMulti -> "DIRECT LINKS · ${sorted.size} links · $sources sources"
            exactCount > 0 -> buildString {
                append("DIRECT LINKS · ${sorted.size} links · $selectedLanguage $exactCount")
                if (neutralCount > 0) append(" · multi/unknown $neutralCount")
            }
            neutralCount > 0 -> "DIRECT LINKS · ${sorted.size} links · no $selectedLanguage tag · multi/unknown $neutralCount"
            else -> "DIRECT LINKS · ${sorted.size} links · no $selectedLanguage tag · showing all languages"
        }
        setLinksStatus(status, if (wantsMulti || exactCount > 0) C_GREEN else C_GOLD)
        for (link in sorted) {
            list.addView(linkCard(link), lpMatchWrap().apply { topMargin = dp(8) })
        }
    }

    private fun languageRank(label: String, selected: String): Int = when {
        AllPlayLanguages.strictlyMatches(label, selected) -> 3
        AllPlayLanguages.isNeutral(label) -> 2
        else -> 0
    }

    private fun linkCard(link: AllPlayLink): View {
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(C_CARD, 14f, Color.rgb(31, 46, 78))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val textCol = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val title = buildString {
            append(link.sourceName.ifBlank { "AllPlay" })
            if (link.label.isNotBlank()) append(" · ").append(link.label)
            if (link.language.isNotBlank() && !link.label.contains(link.language, true)) {
                append(" · ").append(link.language)
            }
            if (link.quality.isNotBlank() && link.quality != "Auto" &&
                !link.label.contains(link.quality, true) && !link.language.contains(link.quality, true)
            ) {
                append(" · ").append(link.quality)
            }
        }
        textCol.addView(label(title, 11.5f, C_TEXT, true), lpMatchWrap())
        textCol.addView(label(link.url, 9.5f, C_SUB).apply {
            setPadding(0, dp(3), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextIsSelectable(true)
        }, lpMatchWrap())
        card.addView(
            textCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        )
        val play = label("▶ PLAY", 11.5f, C_BG, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(C_GREEN, C_ACCENT)
            ).apply { cornerRadius = dp(12).toFloat() }
            isClickable = true
            setOnClickListener { play(link) }
        }
        card.addView(play, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun play(link: AllPlayLink) {
        val title = currentDetail?.let { "${it.title}${if (it.mediaType == "tv") " · S${selectedSeason} E$selectedEpisode" else ""}" }
            ?: "AllPlay"
        try {
            dialog?.dismiss()
            AllPlayPlayer.play(act, link, title)
        } catch (t: Throwable) {
            Toast.makeText(act, "Playback failed: ${t.message ?: "unknown"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun languageMatches(label: String, wanted: String): Boolean =
        AllPlayLanguages.strictlyMatches(label, wanted)

    private fun qualityRank(value: String): Int {
        val q = value.lowercase()
        return when {
            q.contains("2160") || q.contains("4k") || q.contains("uhd") -> 5
            q.contains("1080") || q.contains("fhd") -> 4
            q.contains("720") || q.contains("hd") -> 3
            q.contains("480") || q.contains("sd") -> 2
            else -> 1
        }
    }

    private fun linkQualityMatches(value: String, wanted: String): Int =
        if (wanted != "Auto" && value.equals(wanted, true)) 1 else 0

    // ------------------------------------------------------------- builders

    private fun chipScroll(
        items: List<Pair<String, String>>,
        selectedValue: String,
        onClick: (String) -> Unit
    ): View {
        val scroll = HorizontalScrollView(act).apply {
            isHorizontalScrollBarEnabled = false
        }
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        for ((value, text) in items) {
            val active = value == selectedValue
            val chip = label(text, 11f, if (active) C_BG else C_TEXT, active).apply {
                gravity = Gravity.CENTER
                setPadding(dp(11), dp(8), dp(11), dp(8))
                background = if (active) {
                    GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        intArrayOf(C_ACCENT, C_ACCENT2)
                    ).apply { cornerRadius = dp(11).toFloat() }
                } else {
                    rounded(C_CARD2, 11f, Color.rgb(44, 61, 98))
                }
                isClickable = true
                setOnClickListener { onClick(value) }
            }
            row.addView(
                chip,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(3), 0, dp(3), 0) }
            )
        }
        scroll.addView(row)
        return scroll
    }

    private fun chipGrid(
        items: List<String>,
        columns: Int,
        isSelected: (String) -> Boolean,
        onClick: (String) -> Unit
    ): View {
        val grid = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        var index = 0
        while (index < items.size) {
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = columns.toFloat()
            }
            for (col in 0 until columns) {
                val item = items.getOrNull(index + col)
                if (item == null) {
                    row.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
                    continue
                }
                val active = isSelected(item)
                val chip = label(item, 11f, if (active) C_BG else C_TEXT, active).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(6), dp(8), dp(6), dp(8))
                    background = if (active) {
                        GradientDrawable(
                            GradientDrawable.Orientation.TL_BR,
                            intArrayOf(C_ACCENT, C_ACCENT2)
                        ).apply { cornerRadius = dp(11).toFloat() }
                    } else {
                        rounded(C_CARD2, 11f, Color.rgb(44, 61, 98))
                    }
                    isClickable = true
                    setOnClickListener { onClick(item) }
                }
                row.addView(
                    chip,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(dp(3), dp(3), dp(3), dp(3))
                    }
                )
            }
            grid.addView(row, lpMatchWrap())
            index += columns
        }
        return grid
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(act).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(Typeface.DEFAULT_BOLD)
        }

    private fun rounded(color: Int, radius: Float, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radius).toFloat()
            setColor(color)
            if (stroke != null) setStroke(dp(1f), stroke)
        }

    private fun lpMatchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    private fun dp(value: Int): Int = (value * d + 0.5f).toInt()
    private fun dp(value: Float): Int = (value * d + 0.5f).toInt()
}
