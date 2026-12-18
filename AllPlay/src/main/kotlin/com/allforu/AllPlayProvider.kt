package com.allforu

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Base64
import android.widget.Toast
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPage
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Every link comes from the source adapter registry: MovieBox, LaMovie,
 * Web Scan and any installed AllForU video provider.
 */
class AllPlayProvider : MainAPI() {
    companion object {
        var appContext: Context? = null
        const val SETTINGS_REF = "allplay|settings"
        private const val REF = "allplay|"
        private const val POSTER_BASE = "https://image.tmdb.org/t/p/"
        private const val ICON_URL =
            "https://raw.githubusercontent.com/RVRBEAST76/allforu-allplay-test/main/assets/allplay.png"
    }

    override var mainUrl = "https://www.themoviedb.org"
    override var name = "AllPlay"
    override var lang = "en"
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime,
        TvType.AnimeMovie
    )
    override val hasMainPage = true
    override val hasQuickSearch = true

    override val mainPage = listOf(
        mainPage("allplay", "AllPlay", true)
    )

    private data class ItemRef(
        val mediaType: String,
        val id: Int,
        val isAnime: Boolean
    )

    private data class StreamRef(
        val mediaType: String,
        val id: Int,
        val season: Int,
        val episode: Int,
        val isAnime: Boolean,
        val title: String,
        val year: Int?
    )

    // --------------------------------------------------------------- home

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // AllPlay has no separate Home catalogue.  Opening the plugin goes
        // straight to the full-screen settings control center; the single card
        // remains as a fallback if a CloudStream build ignores the dialog call.
        if (page == 1) {
            try { openSettings() } catch (_: Exception) {}
        }
        return newHomePageResponse(request, listOf(settingsCard()), false)
    }

    // --------------------------------------------------------------- search

    override suspend fun search(query: String): List<SearchResponse>? {
        val q = query.trim()
        if (q.isBlank()) return null

        val items = try {
            TmdbApi().search(q)
        } catch (e: Exception) {
            return listOf(errorCard("TMDB", e.message ?: "Search failed"))
        }
        return items.mapNotNull { it.toSearchResponse() }.ifEmpty { null }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse>? = search(query)

    // --------------------------------------------------------------- detail

    override suspend fun load(url: String): LoadResponse? {
        if (url == SETTINGS_REF || url.startsWith("${REF}settings")) {
            openSettings()
            return settingsLoadResponse(url)
        }

        val ref = decodeItemRef(url) ?: return null

        val api = TmdbApi()
        val meta = try {
            api.meta(ref.mediaType, ref.id, ref.isAnime)
        } catch (e: Exception) {
            return errorLoadResponse(e.message ?: "TMDB request failed", url)
        }
        val item = meta.item

        if (ref.mediaType == "tv") {
            val episodes = ArrayList<Episode>()
            // Keep the CloudStream fallback details page fast.  The full
            // season/episode list lives in the in-settings browser.
            for (seasonNo in meta.seasonNumbers.take(2)) {
                val seasonEps = try { api.seasonEpisodes(item.id, seasonNo) } catch (_: Exception) { emptyList() }
                for (ep in seasonEps) {
                    val epRef = encodeStreamRef(
                        mediaType = "tv",
                        id = item.id,
                        season = seasonNo,
                        episode = ep.episode,
                        isAnime = item.isAnime,
                        title = item.title,
                        year = item.year
                    )
                    episodes.add(
                        newEpisode(epRef, initializer = {
                            this.name = ep.name.ifBlank { "Episode ${ep.episode}" }
                            this.season = seasonNo
                            this.episode = ep.episode
                        }, fix = false)
                    )
                }
            }
            if (episodes.isEmpty()) {
                val epRef = encodeStreamRef(
                    mediaType = "tv",
                    id = item.id,
                    season = 1,
                    episode = 1,
                    isAnime = item.isAnime,
                    title = item.title,
                    year = item.year
                )
                episodes.add(
                    newEpisode(epRef, initializer = {
                        this.name = "Episode 1"
                        this.season = 1
                        this.episode = 1
                    }, fix = false)
                )
            }
            return newTvSeriesLoadResponse(item.title, url, item.tvType(), episodes) {
                this.posterUrl = item.posterUrl()
                this.backgroundPosterUrl = item.backdropUrl()
                this.plot = item.overview.ifBlank { "No overview available." }
                this.year = item.year
                if (item.genres.isNotEmpty()) this.tags = item.genres
                if (item.rating > 0.0) this.score = Score.from10(item.rating)
            }
        }

        val streamRef = encodeStreamRef(
            mediaType = "movie",
            id = item.id,
            season = 1,
            episode = 0,
            isAnime = item.isAnime,
            title = item.title,
            year = item.year
        )
        return newMovieLoadResponse(item.title, url, item.tvType(), streamRef) {
            this.posterUrl = item.posterUrl()
            this.backgroundPosterUrl = item.backdropUrl()
            this.plot = item.overview.ifBlank { "No overview available." }
            this.year = item.year
            if (item.genres.isNotEmpty()) this.tags = item.genres
            if (item.rating > 0.0) this.score = Score.from10(item.rating)
        }
    }

    // --------------------------------------------------------------- links

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (data == SETTINGS_REF || data.startsWith("${REF}settings")) {
            openSettings()
            return false
        }
        val ref = decodeStreamRef(data) ?: return false
        val context = appContext ?: return false
        val section = when {
            ref.mediaType == "movie" && ref.isAnime -> AllPlayPrefs.SECTION_ANIME
            ref.mediaType == "movie" -> AllPlayPrefs.SECTION_MOVIES
            ref.isAnime -> AllPlayPrefs.SECTION_ANIME
            else -> AllPlayPrefs.SECTION_SERIES
        }
        val meta = try {
            withTimeoutOrNull(12_000L) {
                TmdbApi().meta(ref.mediaType, ref.id, ref.isAnime)
            }
        } catch (_: Exception) {
            null
        }
        val full = meta?.item
        val aliasSet = LinkedHashSet<String>()
        full?.aliases?.forEach { aliasSet.add(it) }
        full?.translations?.values?.forEach { aliasSet.add(it) }
        aliasSet.remove(full?.title)
        aliasSet.remove(full?.originalTitle)
        val request = AllPlayRequest(
            tmdbId = ref.id,
            mediaType = ref.mediaType,
            title = full?.title ?: ref.title,
            originalTitle = full?.originalTitle ?: ref.title,
            year = full?.year ?: ref.year,
            season = if (ref.mediaType == "tv") ref.season else null,
            episode = if (ref.mediaType == "tv") ref.episode else null,
            languages = AllPlayPrefs.languages(context, section),
            quality = AllPlayPrefs.quality(context, section),
            isAnime = ref.isAnime,
            aliases = aliasSet.take(20).toList(),
            translations = full?.translations.orEmpty(),
            imdbId = full?.imdbId.orEmpty()
        )
        val links = AllPlayEngine.resolve(request)
        var any = false
        for (link in links) {
            link.subtitles.forEach { sub ->
                if (sub.url.isNotBlank()) {
                    subtitleCallback(
                        newSubtitleFile(
                            sub.label.ifBlank { sub.language.ifBlank { "Subtitle" } },
                            sub.url
                        ) {
                            if (link.headers.isNotEmpty()) this.headers = link.headers
                        }
                    )
                }
            }
            val type = when {
                link.format.equals("hls", true) || link.url.contains(".m3u8", true) -> ExtractorLinkType.M3U8
                link.format.equals("dash", true) || link.url.contains(".mpd", true) -> ExtractorLinkType.DASH
                else -> ExtractorLinkType.VIDEO
            }
            val sourceName = link.sourceName.ifBlank { "AllPlay" }
            val label = buildString {
                append(sourceName)
                if (link.label.isNotBlank()) append(" · ").append(link.label)
                if (link.language.isNotBlank()) append(" · ").append(link.language)
            }
            callback(
                newExtractorLink(sourceName, label, link.url, type) {
                    this.quality = qualityOf("${link.quality} ${link.label}")
                    if (link.headers.isNotEmpty()) this.headers = link.headers
                    if (link.referer.isNotBlank()) this.referer = link.referer
                }
            )
            any = true
        }
        return any
    }

    // --------------------------------------------------------------- cards

    private fun settingsCard(): SearchResponse =
        newMovieSearchResponse(
            "⚙️ AllPlay Settings",
            SETTINGS_REF,
            TvType.Movie,
            fix = false
        ) {
            this.posterUrl = ICON_URL
        }

    private fun errorCard(title: String, message: String): SearchResponse =
        newMovieSearchResponse(
            "⚠️ $title: $message",
            SETTINGS_REF,
            TvType.Movie,
            fix = false
        ) {
            this.posterUrl = ICON_URL
        }

    private suspend fun settingsLoadResponse(url: String): LoadResponse =
        newMovieLoadResponse("AllPlay Settings", url, TvType.Movie, SETTINGS_REF) {
            this.posterUrl = ICON_URL
            this.plot = "Search movies, series and anime inside AllPlay settings, pick a language and quality, then play any direct link with one tap."
        }

    private suspend fun errorLoadResponse(message: String, url: String): LoadResponse =
        newMovieLoadResponse("AllPlay · Metadata", url, TvType.Movie, SETTINGS_REF) {
            this.posterUrl = ICON_URL
            this.plot = "Metadata request failed: $message. Check the internet connection and try again."
        }

    // --------------------------------------------------------------- search mapping

    private fun TmdbItem.toSearchResponse(): SearchResponse? {
        if (id <= 0 || title.isBlank()) return null
        val url = encodeItemRef(this)
        val type = tvType()
        return if (type == TvType.Movie || type == TvType.AnimeMovie) {
            newMovieSearchResponse(title, url, type, fix = false) {
                this.posterUrl = this@toSearchResponse.posterUrl()
            }
        } else {
            newTvSeriesSearchResponse(title, url, type, fix = false) {
                this.posterUrl = this@toSearchResponse.posterUrl()
            }
        }
    }

    private fun TmdbItem.tvType(): TvType = when {
        isAnime && mediaType == "tv" -> TvType.Anime
        isAnime -> TvType.AnimeMovie
        mediaType == "tv" -> TvType.TvSeries
        else -> TvType.Movie
    }

    private fun TmdbItem.posterUrl(): String =
        if (posterPath.isBlank()) ICON_URL else "$POSTER_BASE/w500$posterPath"

    private fun TmdbItem.backdropUrl(): String =
        if (backdropPath.isBlank()) posterUrl() else "$POSTER_BASE/w780$backdropPath"

    // --------------------------------------------------------------- refs

    private fun encodeItemRef(item: TmdbItem): String =
        "${REF}tmdb|${item.mediaType}|${item.id}|${if (item.isAnime) 1 else 0}"

    private fun decodeItemRef(url: String): ItemRef? {
        if (!url.startsWith("${REF}tmdb|")) return null
        val parts = url.substringAfter("${REF}tmdb|").split("|")
        if (parts.size < 3) return null
        val type = parts[0]
        if (type != "movie" && type != "tv") return null
        val id = parts[1].toIntOrNull() ?: return null
        val anime = parts.getOrNull(2) == "1"
        return ItemRef(type, id, anime)
    }

    private fun encodeStreamRef(
        mediaType: String,
        id: Int,
        season: Int,
        episode: Int,
        isAnime: Boolean,
        title: String,
        year: Int?
    ): String {
        val title64 = Base64.encodeToString(
            title.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        return "${REF}stream|$mediaType|$id|$season|$episode|${if (isAnime) 1 else 0}|$title64|${year ?: 0}"
    }

    private fun decodeStreamRef(data: String): StreamRef? {
        if (!data.startsWith("${REF}stream|")) return null
        val parts = data.substringAfter("${REF}stream|").split("|")
        if (parts.size < 7) return null
        val type = parts[0]
        if (type != "movie" && type != "tv") return null
        val id = parts[1].toIntOrNull() ?: return null
        val season = parts[2].toIntOrNull() ?: 1
        val episode = parts[3].toIntOrNull() ?: 0
        val anime = parts[4] == "1"
        val title = try {
            String(
                Base64.decode(parts[5], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING),
                Charsets.UTF_8
            )
        } catch (_: Exception) {
            ""
        }.ifBlank { "TMDB #$id" }
        val year = parts.getOrNull(6)?.toIntOrNull()?.takeIf { it > 1000 }
        return StreamRef(type, id, season, episode, anime, title, year)
    }

    // --------------------------------------------------------------- helpers

    private suspend fun openSettings() {
        withContext(Dispatchers.Main) {
            val activity = CommonActivity.activity ?: chainActivity(appContext)
            if (activity != null) {
                AllPlaySettings.show(activity)
            } else {
                appContext?.let {
                    Toast.makeText(
                        it,
                        "Open CloudStream home once, then tap AllPlay Settings again",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun chainActivity(context: Context?): Activity? {
        var current = context
        var guard = 0
        while (current != null && guard < 25) {
            if (current is Activity) return current
            current = (current as? ContextWrapper)?.baseContext
            guard++
        }
        return null
    }

    private fun qualityOf(value: String): Int {
        val lower = value.lowercase()
        Regex("(\\d{3,4})p").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            if (it in 144..4320) return it
        }
        val direct = getQualityFromName(value)
        if (direct != 400) return direct
        return when {
            lower.contains("4k") || lower.contains("uhd") || lower.contains("ultra hd") -> 2160
            lower.contains("fhd") || lower.contains("full hd") -> 1080
            lower.contains("hd") -> 720
            lower.contains("sd") -> 480
            else -> direct
        }
    }
}
