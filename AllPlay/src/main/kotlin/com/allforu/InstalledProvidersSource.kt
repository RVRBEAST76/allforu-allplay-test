package com.allforu

import android.content.Context
import android.util.Base64
import android.util.Log
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * AllForU installed-provider source.
 *
 * Instead of bundling every AllForU site again, this adapter reads the
 * providers which CloudStream already has loaded in [APIHolder] and calls
 * their normal MainAPI search / load / loadLinks methods.  That means any
 * AllForU movie, series or anime plugin the user has installed is available
 * inside AllPlay automatically, and new AllForU plugins are picked up as soon
 * as CloudStream loads them.
 *
 * Only providers in the com.allforu package are used.  Live TV, IPTV, radio,
 * music, comics, rating and utility plugins are excluded, as are the two
 * adapters AllPlay already embeds (MovieBox and LaMovie) to avoid duplicates.
 */
class InstalledProvidersSource(private val context: Context? = null) : AllPlaySource {
    override val id = "allforu-installed"
    override val name = "AllForU Sources"

    // Provider searches are fanned out internally; allow enough time for
    // several batches while still keeping one slow site from stalling all.
    override val timeoutMs = 30_000L
    override val candidateTimeoutMs = 18_000L

    override suspend fun find(request: AllPlayRequest): List<AllPlayCandidate> {
        val providers = availableProviders()
        if (providers.isEmpty()) {
            Log.d(TAG, "No eligible AllForU providers loaded (apis=${apiRegistryCount()})")
            return emptyList()
        }

        val queries = request.orderedTitles(5)
        if (queries.isEmpty()) return emptyList()

        val started = System.currentTimeMillis()
        val gate = Semaphore(MAX_SEARCH_PARALLEL)
        var providerErrors = 0
        val found = coroutineScope {
            providers.map { provider ->
                async {
                    gate.withPermit {
                        val results = try {
                            searchProvider(provider, queries)
                        } catch (e: CancellationException) {
                            if (!currentCoroutineContext().isActive) throw e
                            providerErrors++
                            emptyList()
                        } catch (e: Throwable) {
                            providerErrors++
                            Log.d(TAG, "${providerName(provider)} search failed: ${e.javaClass.simpleName}")
                            emptyList()
                        }
                        bestCandidate(provider, results, request)?.let { listOf(it) }
                            ?: emptyList()
                    }
                }
            }.awaitAll().flatten()
        }

        Log.d(
            TAG,
            "Scanned ${providers.size} providers in ${System.currentTimeMillis() - started}ms " +
                "queries=${queries.size} candidates=${found.size} errors=$providerErrors " +
                "for '${request.title}'"
        )
        return found
            .distinctBy { "${it.sourceId}|${it.url}" }
    }

    override suspend fun resolve(
        candidate: AllPlayCandidate,
        request: AllPlayRequest
    ): List<AllPlayLink> {
        val provider = availableProviders().firstOrNull { providerKey(it) == candidate.sourceId }
            ?: return emptyList()

        val loaded: LoadResponse = try {
            provider.load(candidate.url) ?: return emptyList()
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            return emptyList()
        } catch (_: Throwable) {
            return emptyList()
        }

        val dataUrl: String? = if (request.mediaType == "tv") {
            pickEpisodeData(loaded, request)
        } else {
            (loaded as? MovieLoadResponse)?.dataUrl
        }
        if (dataUrl.isNullOrBlank()) return emptyList()

        val subs = java.util.Collections.synchronizedList(ArrayList<AllPlaySubtitle>())
        val out = java.util.Collections.synchronizedList(ArrayList<AllPlayLink>())
        try {
            provider.loadLinks(
                dataUrl,
                false,
                { sub: SubtitleFile ->
                    val url = sub.url.orEmpty()
                    if (url.isNotBlank()) {
                        subs.add(
                            AllPlaySubtitle(
                                url = url,
                                language = sub.lang.orEmpty(),
                                label = sub.lang.orEmpty()
                            )
                        )
                    }
                }
            ) { link: ExtractorLink ->
                val url = normalizeUrl(link.url.orEmpty())
                val linkType = try {
                    link.type
                } catch (_: Throwable) {
                    null
                }
                if (!isPlayable(url, linkType)) return@loadLinks

                val rawName = link.name.orEmpty().trim()
                val rawSource = link.source.orEmpty().trim()
                val language = detectLinkLanguage(provider, rawName, rawSource)
                val quality = detectQuality(link.quality, "$rawName $rawSource $url")
                val label = buildLabel(provider.name, rawName, rawSource, quality, language)
                val referer = link.referer.orEmpty().ifBlank { candidate.url }
                val headers = LinkedHashMap<String, String>()
                headers.putAll(link.headers.orEmpty())
                if (headers.keys.none { it.equals("User-Agent", true) }) {
                    AllPlayHostResolver.browserHeaders()["User-Agent"]?.let { headers["User-Agent"] = it }
                }
                out.add(
                    AllPlayLink(
                        sourceName = provider.name,
                        label = label,
                        url = url,
                        language = language,
                        quality = quality,
                        headers = headers,
                        referer = referer,
                        subtitles = subs.toList(),
                        format = formatFrom(linkType, url)
                    )
                )
            }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
        } catch (_: Throwable) {
            // Some providers throw after emitting a few links; keep what was emitted.
        }
        return out
    }

    private suspend fun searchProvider(
        provider: MainAPI,
        queries: List<String>
    ): List<SearchResponse> {
        val found = LinkedHashMap<String, SearchResponse>()
        val started = System.nanoTime()
        for (query in queries) {
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            val remaining = PROVIDER_SEARCH_TIMEOUT_MS - elapsedMs
            if (remaining < 300L) break
            try {
                // Timeout each query separately and keep what already came back.
                // A single hung query must never discard earlier valid results.
                val results = withTimeoutOrNull(minOf(PER_QUERY_TIMEOUT_MS, remaining)) {
                    provider.search(query)
                }
                results?.forEach { item ->
                    val name = try { item.name } catch (_: Throwable) { "" }
                    val url = try { item.url } catch (_: Throwable) { "" }
                    if (name.isNotBlank() && url.isNotBlank()) {
                        found.putIfAbsent(url, item)
                    }
                }
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive) throw e
            } catch (_: Throwable) {
                // Try the next query variant if this provider failed one query.
            }
        }
        return found.values.toList()
    }

    private fun bestCandidate(
        provider: MainAPI,
        results: List<SearchResponse>,
        request: AllPlayRequest
    ): AllPlayCandidate? {
        val providerName = provider.name.orEmpty().trim()
        if (providerName.isBlank()) return null
        val ranked = results.mapNotNull { item ->
            val score = scoreResult(item, request)
            if (score < MIN_TITLE_SCORE) null else item to score
        }.sortedByDescending { it.second }
        val best = ranked.firstOrNull()?.first ?: return null
        return AllPlayCandidate(
            sourceId = providerKey(provider),
            sourceName = providerName,
            title = best.name.orEmpty(),
            url = best.url,
            language = providerLanguage(provider).orEmpty().ifBlank { "Multi" },
            quality = "Auto"
        )
    }

    private fun scoreResult(item: SearchResponse, request: AllPlayRequest): Int {
        val type = try {
            item.type
        } catch (_: Throwable) {
            null
        }
        if (!typeAllowed(type, request)) return -1
        val name = try { item.name.orEmpty() } catch (_: Throwable) { "" }
        if (name.isBlank()) return -1
        var score = bestTitleScore(request, name)
        if (score < MIN_TITLE_SCORE) return -1
        if (request.isAnime && type in ANIME_TYPES) score += 8
        if (!request.isAnime && type in NORMAL_TYPES) score += 5
        if (type == TvType.Others) score -= 20
        val year = request.year
        if (year != null) {
            val foundYear = Regex("(19|20)\\d{2}").find(name)?.value?.toIntOrNull()
            if (foundYear == year) score += 8
            else if (foundYear != null) score -= 12
        }
        return score
    }

    private fun typeAllowed(type: TvType?, request: AllPlayRequest): Boolean {
        if (type == null) return false
        val wantsSeries = request.mediaType == "tv"
        return if (request.isAnime) {
            if (wantsSeries) {
                type == TvType.Anime || type == TvType.TvSeries || type == TvType.OVA || type == TvType.Others
            } else {
                type == TvType.AnimeMovie || type == TvType.Movie || type == TvType.OVA || type == TvType.Others
            }
        } else {
            if (wantsSeries) {
                type == TvType.TvSeries || type == TvType.AsianDrama || type == TvType.Cartoon ||
                    type == TvType.Anime || type == TvType.Others
            } else {
                type == TvType.Movie || type == TvType.Documentary || type == TvType.AnimeMovie ||
                    type == TvType.OVA || type == TvType.Others
            }
        }
    }

    private fun pickEpisodeData(loaded: LoadResponse, request: AllPlayRequest): String? {
        data class RawEp(val data: String, val season: Int?, val episode: Int?, val name: String)
        data class ParsedEp(val data: String, val season: Int?, val episode: Int?)

        val rawEpisodes: List<RawEp> = try {
            when (loaded) {
                is TvSeriesLoadResponse -> loaded.episodes.orEmpty().map { ep ->
                    RawEp(ep.data.orEmpty(), ep.season, ep.episode, ep.name.orEmpty())
                }
                is AnimeLoadResponse -> loaded.episodes.values.flatten()
                    .map { ep -> RawEp(ep.data.orEmpty(), ep.season, ep.episode, ep.name.orEmpty()) }
                    .distinctBy { it.data }
                else -> emptyList()
            }
        } catch (_: Throwable) {
            emptyList()
        }.filter { it.data.isNotBlank() }
        if (rawEpisodes.isEmpty()) return null

        // Several AllForU providers build episode entries without setting
        // Episode.season / Episode.episode and only put "Episode 5" (or
        // "Épisode 5", "Odc. 5", "الحلقة 5", "S2E5") in the name.  Parse those
        // labels so reversed episode lists still resolve the right episode.
        val episodes = rawEpisodes.map { ep ->
            val sxe = Regex("""(?i)\bS(\d{1,2})\s*[._-]?\s*E(\d{1,3})\b""").find(ep.name)
            val longSe = Regex("""(?i)Season\s*(\d{1,2})\s*Episode\s*(\d{1,3})""").find(ep.name)
            val epOnly = Regex("""(?i)(?:Episode|Épisode|Episodio|Episódio|Ep\.?|Odc\.?|Odcinek|Folge|Bölüm|الحلقة)\s*#?\s*(\d{1,4})""")
                .find(ep.name)
            val shortE = Regex("""(?i)\bE(\d{1,3})\b""").find(ep.name)
            val seasonValue = ep.season?.takeIf { it > 0 }
                ?: sxe?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: longSe?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: ep.season?.takeIf { it == 0 }
            val episodeValue = ep.episode?.takeIf { it > 0 }
                ?: sxe?.groupValues?.getOrNull(2)?.toIntOrNull()
                ?: longSe?.groupValues?.getOrNull(2)?.toIntOrNull()
                ?: epOnly?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: shortE?.groupValues?.getOrNull(1)?.toIntOrNull()
            ParsedEp(ep.data, seasonValue, episodeValue)
        }

        val season = request.season ?: 1
        val episode = request.episode ?: 1
        val exact = episodes.firstOrNull { ep ->
            (ep.season ?: 1) == season && (ep.episode ?: 0) == episode
        }
        if (exact != null) return exact.data

        // Season 0 / missing season means season 1 when the user asked for S1.
        if (season == 1) {
            val unknownSeason = episodes.firstOrNull { ep ->
                (ep.season == null || ep.season == 0) && (ep.episode ?: 0) == episode
            }
            if (unknownSeason != null) return unknownSeason.data
        }

        // Last-resort for S1 lists whose names carry no episode number at all.
        if (season == 1 && episodes.all { (it.episode ?: 0) <= 0 } && episodes.size >= episode) {
            return episodes.getOrNull(episode - 1)?.data
        }

        // Only one truly unnumbered episode exists and S1E1 was requested.
        val only = episodes.singleOrNull()
        if (only != null && season == 1 && episode == 1 &&
            (only.season ?: 1) == 1 && (only.episode ?: 0) <= 0
        ) {
            return only.data
        }
        return null
    }

    private fun detectLinkLanguage(provider: MainAPI, label: String, source: String): String {
        val text = listOf(label, source).filter { it.isNotBlank() }.joinToString(" ")
        val detected = AllPlayLanguages.detect(text)
        if (detected.isNotEmpty()) return detected.joinToString(" / ")
        if (Regex("(?<![a-z])multi(?![a-z])", RegexOption.IGNORE_CASE).containsMatchIn(text)) return "Multi"
        return providerLanguage(provider) ?: "Multi"
    }

    private fun providerLanguage(provider: MainAPI): String? {
        val code = try { provider.lang.orEmpty().trim() } catch (_: Throwable) { "" }
        if (code.isNotBlank()) {
            AllPlayLanguages.nameOfCode(code)?.let { return it }
            AllPlayLanguages.detect(code).firstOrNull()?.let { return it }
        }
        return null
    }

    private fun detectQuality(linkQuality: Int, text: String): String {
        if (linkQuality > 0) return "${linkQuality}p"
        val match = Regex("(?<![0-9])(2160|1440|1080|720|480|360|240)p(?![0-9])", RegexOption.IGNORE_CASE)
            .find(text)
        if (match != null) return match.value.lowercase()
        if (Regex("(?<![a-z0-9])4k(?![a-z0-9])", RegexOption.IGNORE_CASE).containsMatchIn(text)) return "4K"
        return "Auto"
    }

    private fun buildLabel(
        providerName: String,
        rawName: String,
        rawSource: String,
        quality: String,
        language: String
    ): String {
        val parts = LinkedHashSet<String>()
        if (rawName.isNotBlank()) parts.add(rawName)
        if (rawSource.isNotBlank() && !rawSource.equals(rawName, true) &&
            !rawSource.equals(providerName, true) && !rawName.contains(rawSource, true)
        ) {
            parts.add(rawSource)
        }
        if (quality != "Auto" && parts.none { it.contains(quality, true) }) parts.add(quality)
        if (parts.isEmpty() && language.isNotBlank()) parts.add(language)
        return parts.joinToString(" · ").ifBlank { language.ifBlank { "Stream" } }
    }

    private fun normalizeUrl(value: String): String {
        val url = value.trim().replace("&amp;", "&")
        return when {
            url.startsWith("//") -> "https:$url"
            else -> url
        }
    }

    private fun isPlayable(url: String, type: ExtractorLinkType?): Boolean {
        if (url.isBlank()) return false
        if (type == ExtractorLinkType.TORRENT || type == ExtractorLinkType.MAGNET) return false
        if (url.startsWith("magnet:", true)) return false
        return url.startsWith("http://", true) || url.startsWith("https://", true)
    }

    private fun formatFrom(type: ExtractorLinkType?, url: String): String {
        val lower = url.lowercase()
        return when {
            type == ExtractorLinkType.M3U8 || lower.contains(".m3u8") -> "hls"
            type == ExtractorLinkType.DASH || lower.contains(".mpd") -> "dash"
            type == ExtractorLinkType.VIDEO -> "video"
            lower.contains(".mp4") || lower.contains(".mkv") || lower.contains(".webm") -> "video"
            else -> ""
        }
    }

    companion object {
        private const val TAG = "AllPlay/Installed"
        private const val MAX_SEARCH_PARALLEL = 16
        private const val PROVIDER_SEARCH_TIMEOUT_MS = 5_200L
        private const val PER_QUERY_TIMEOUT_MS = 2_300L
        private const val MIN_TITLE_SCORE = 42

        private const val CLASS_PREFIX = "com.allforu."

        private val ANIME_TYPES = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)
        private val NORMAL_TYPES = setOf(
            TvType.Movie, TvType.TvSeries, TvType.AsianDrama, TvType.Documentary, TvType.Cartoon
        )

        /**
         * Live TV, IPTV, radio, music, comics, rating and utility plugins are
         * not video-on-demand sources and are deliberately not called.  The
         * two adapters embedded in AllPlay are excluded to avoid duplicates.
         */
        private val EXCLUDED_CLASSES = setOf(
            "com.allforu.AllPlayProvider",
            "com.allforu.MovieBoxProvider",
            "com.allforu.LaMovieProvider",
            "com.allforu.BBLiveProvider",
            "com.allforu.JioTvProvider",
            "com.allforu.LiveSportsProvider",
            "com.allforu.Live4UProvider",
            "com.allforu.LiveTvProvider",
            "com.allforu.M3uPlayerProvider",
            "com.allforu.NextGenProvider",
            "com.allforu.OfcLiveProvider",
            "com.allforu.RateProvider",
            "com.allforu.SimpMusicProvider",
            "com.allforu.SmartTubeProvider",
            "com.allforu.ComixProvider"
        )

        private val VOD_TYPES = setOf(
            TvType.Movie,
            TvType.TvSeries,
            TvType.Anime,
            TvType.AnimeMovie,
            TvType.OVA,
            TvType.AsianDrama,
            TvType.Cartoon,
            TvType.Documentary,
            TvType.Others
        )

        fun availableProviders(): List<MainAPI> {
            // CloudStream's runtime registry is APIHolder.apis (plugin mappings
            // are added there by addPluginMapping).  allProviders is a legacy
            // registry that is often empty at runtime, so read both and union
            // them to stay compatible with every CloudStream build.
            val loaded = ArrayList<MainAPI>()
            try {
                loaded.addAll(APIHolder.apis.toList())
            } catch (t: Throwable) {
                Log.w(TAG, "APIHolder.apis unavailable: ${t.javaClass.simpleName}")
            }
            try {
                loaded.addAll(APIHolder.allProviders.toList())
            } catch (t: Throwable) {
                Log.w(TAG, "APIHolder.allProviders unavailable: ${t.javaClass.simpleName}")
            }
            if (loaded.isEmpty()) {
                Log.w(TAG, "APIHolder returned no providers at all")
                return emptyList()
            }
            return loaded
                .asSequence()
                .filter { provider -> isEligible(provider) }
                .distinctBy { provider -> providerKey(provider) }
                .toList()
        }

        private fun apiRegistryCount(): Int {
            val apis = try { APIHolder.apis.size } catch (_: Throwable) { 0 }
            val all = try { APIHolder.allProviders.size } catch (_: Throwable) { 0 }
            return apis + all
        }

        private fun providerName(provider: MainAPI): String =
            try { provider.name.orEmpty().ifBlank { provider.javaClass.simpleName } } catch (_: Throwable) { provider.javaClass.simpleName }

        fun installedCount(): Int = availableProviders().size

        fun installedNames(): List<String> = availableProviders().map { it.name.orEmpty() }

        private fun isEligible(provider: MainAPI): Boolean {
            return try {
                val cls = provider.javaClass.name
                if (!cls.startsWith(CLASS_PREFIX)) return false
                if (cls in EXCLUDED_CLASSES) return false
                if (cls == "com.allforu.Stream4LivProvider" && !provider.hasMainPage) return false
                if (provider.name.isNullOrBlank()) return false
                val types = provider.supportedTypes.orEmpty()
                types.any { it in VOD_TYPES }
            } catch (_: Throwable) {
                false
            }
        }

        internal fun providerKey(provider: MainAPI): String {
            val raw = try {
                buildString {
                    append(provider.javaClass.name)
                    append('\n')
                    append(provider.name.orEmpty())
                    append('\n')
                    append(provider.mainUrl.orEmpty())
                }
            } catch (_: Throwable) {
                provider.javaClass.name
            }
            val encoded = Base64.encodeToString(
                raw.toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP or Base64.URL_SAFE
            )
            return "allforu:$encoded"
        }
    }
}
