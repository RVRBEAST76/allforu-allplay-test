package com.allforu

import android.content.Context
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.CancellationException

/**
 * Real source adapters for AllPlay.
 *
 * MovieBox (multi Indian + English + original audio) is the primary adapter.
 * LaMovie (Spanish movies / series / anime) is the secondary adapter.
 *
 * Both adapters only use the sites' own public APIs / HTML pages.  Search
 * engines are not required on the playback path.
 */
class MovieBoxSourceAdapter(private val context: Context? = null) : AllPlaySource {
    override val id = "moviebox"
    override val name = "MovieBox"

    private fun newProvider(): MovieBoxProvider = MovieBoxProvider().also { p ->
        try { context?.let { p.attachContext(it) } } catch (_: Exception) {}
    }

    override suspend fun find(request: AllPlayRequest): List<AllPlayCandidate> {
        val provider = newProvider()
        val queries = listOf(request.title, request.originalTitle)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val found = LinkedHashMap<String, SearchResponse>()
        for (q in queries) {
            try {
                provider.search(q)?.forEach { item ->
                    if (item.name.isNotBlank() && item.url.isNotBlank()) found.putIfAbsent(item.url, item)
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        }
        if (found.isEmpty()) return emptyList()

        val isSeriesRequest = request.mediaType == "tv"
        val ranked = found.values.map { item ->
            val seriesItem = item.type == TvType.TvSeries || item.type == TvType.Anime
            var score = titleScore(request.title, item.name)
            if (request.originalTitle != request.title) {
                score = maxOf(score, titleScore(request.originalTitle, item.name))
            }
            if (seriesItem == isSeriesRequest) score += 12
            else score -= 18
            item to score
        }.filter { it.second >= 45 }
            .sortedByDescending { it.second }
            .map { it.first }
            .distinctBy { it.url }
            .take(2)

        val out = ArrayList<AllPlayCandidate>()
        for (item in ranked) {
            val seriesItem = item.type == TvType.TvSeries || item.type == TvType.Anime
            if (!isSeriesRequest) {
                if (seriesItem && request.mediaType != "tv") {
                    // Movie request: only use movie entries.
                    continue
                }
                out.add(
                    AllPlayCandidate(
                        sourceId = id,
                        sourceName = name,
                        title = item.name,
                        url = "${item.url}|1|1",
                        language = "Multi",
                        quality = "Auto"
                    )
                )
                continue
            }

            if (!seriesItem) continue
            val season = request.season ?: 1
            val episode = request.episode ?: 1
            // MovieBox's h5 play endpoint resolves any season/episode from the
            // main subjectId and returns every audio track for it, so no extra
            // season-info round trip is needed here.
            out.add(
                AllPlayCandidate(
                    sourceId = id,
                    sourceName = name,
                    title = item.name,
                    url = "${item.url}|$season|$episode",
                    language = "Multi",
                    quality = "Auto"
                )
            )
        }
        return out
    }

    override suspend fun resolve(
        candidate: AllPlayCandidate,
        request: AllPlayRequest
    ): List<AllPlayLink> {
        val provider = newProvider()
        // Show every audio track the source returns; the UI ranks the
        // selected language first instead of hiding other languages.
        provider.languageFilter = emptySet()
        val subs = ArrayList<AllPlaySubtitle>()
        val out = ArrayList<AllPlayLink>()
        val ok = try {
            provider.loadLinks(
                candidate.url,
                false,
                { sub: SubtitleFile ->
                    if (sub.url.isNotBlank()) {
                        subs.add(
                            AllPlaySubtitle(
                                url = sub.url,
                                language = sub.lang.orEmpty(),
                                label = sub.lang.orEmpty()
                            )
                        )
                    }
                }
            ) { link: ExtractorLink ->
                val labelParts = link.name.split('·').map { it.trim() }.filter { it.isNotEmpty() }
                val parsedLang = labelParts.getOrNull(1).orEmpty()
                val parsedQuality = when {
                    link.quality > 0 -> "${link.quality}p"
                    labelParts.getOrNull(2)?.contains("p", true) == true -> labelParts[2]
                    else -> "Auto"
                }
                val lang = parsedLang.ifBlank { "Multi" }
                out.add(
                    AllPlayLink(
                        sourceName = name,
                        label = buildString {
                            if (lang.isNotBlank()) append(lang)
                            if (parsedQuality.isNotBlank() && parsedQuality != "Auto") {
                                if (isNotEmpty()) append(" · ")
                                append(parsedQuality)
                            }
                        },
                        url = link.url,
                        language = lang,
                        quality = parsedQuality,
                        headers = link.headers.orEmpty(),
                        referer = link.referer.orEmpty(),
                        subtitles = subs.toList(),
                        format = AllPlayHostResolver.mediaFormat(link.url, link.type)
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        return if (ok) out else emptyList()
    }
}

class LaMovieSourceAdapter(private val context: Context? = null) : AllPlaySource {
    override val id = "lamovie"
    override val name = "LaMovie"

    private fun newProvider(): LaMovieProvider = LaMovieProvider()

    override suspend fun find(request: AllPlayRequest): List<AllPlayCandidate> {
        val provider = newProvider()
        val queries = listOf(request.title, request.originalTitle)
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val found = LinkedHashMap<String, SearchResponse>()
        for (q in queries) {
            try {
                provider.search(q)?.forEach { item ->
                    if (item.name.isNotBlank() && item.url.isNotBlank()) found.putIfAbsent(item.url, item)
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        }
        if (found.isEmpty()) return emptyList()

        val isSeriesRequest = request.mediaType == "tv" || request.isAnime
        val ranked = found.values.map { item ->
            val seriesItem = item.type == TvType.TvSeries || item.type == TvType.Anime
            var score = titleScore(request.title, item.name)
            if (request.originalTitle != request.title) {
                score = maxOf(score, titleScore(request.originalTitle, item.name))
            }
            if (seriesItem == isSeriesRequest) score += 12 else score -= 18
            item to score
        }.filter { it.second >= 45 }
            .sortedByDescending { it.second }
            .map { it.first }
            .distinctBy { it.url }
            .take(2)

        val out = ArrayList<AllPlayCandidate>()
        for (item in ranked) {
            val loaded = try { provider.load(item.url) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            val data = when {
                request.mediaType != "tv" && !request.isAnime ->
                    (loaded as? MovieLoadResponse)?.dataUrl
                else -> {
                    val season = request.season ?: 1
                    val episode = request.episode ?: 1
                    val eps = (loaded as? TvSeriesLoadResponse)?.episodes.orEmpty()
                    val exact = eps.firstOrNull { e ->
                        (e.season ?: 1) == season && (e.episode ?: 0) == episode
                    }
                    val picked = exact ?: eps.firstOrNull { e -> (e.episode ?: 0) == episode } ?: eps.firstOrNull()
                    picked?.data
                }
            }
            if (data.isNullOrBlank()) continue
            out.add(
                AllPlayCandidate(
                    sourceId = id,
                    sourceName = name,
                    title = item.name,
                    url = data,
                    language = "Spanish",
                    quality = "Auto"
                )
            )
        }
        return out
    }

    override suspend fun resolve(
        candidate: AllPlayCandidate,
        request: AllPlayRequest
    ): List<AllPlayLink> {
        val provider = newProvider()
        val subs = ArrayList<AllPlaySubtitle>()
        val out = ArrayList<AllPlayLink>()
        val ok = try {
            provider.loadLinks(
                candidate.url,
                false,
                { sub: SubtitleFile ->
                    if (sub.url.isNotBlank()) {
                        subs.add(
                            AllPlaySubtitle(
                                url = sub.url,
                                language = sub.lang.orEmpty(),
                                label = sub.lang.orEmpty()
                            )
                        )
                    }
                }
            ) { link: ExtractorLink ->
                val parsedQuality = if (link.quality > 0) "${link.quality}p" else "Auto"
                out.add(
                    AllPlayLink(
                        sourceName = name,
                        label = if (parsedQuality == "Auto") "Spanish" else "Spanish · $parsedQuality",
                        url = link.url,
                        language = "Spanish",
                        quality = parsedQuality,
                        headers = link.headers.orEmpty(),
                        referer = link.referer.orEmpty(),
                        subtitles = subs.toList(),
                        format = AllPlayHostResolver.mediaFormat(link.url, link.type)
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        return if (ok) out else emptyList()
    }
}

internal fun normalizeTitle(value: String): String =
    value.lowercase()
        .replace(Regex("\\[[^\\]]*]"), " ")
        .replace(Regex("\\([^)]*\\)"), " ")
        .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

internal fun titleScore(target: String, candidate: String): Int {
    val t = normalizeTitle(target)
    val c = normalizeTitle(candidate)
    if (t.isEmpty() || c.isEmpty()) return 0
    if (t == c) return 100
    if (c.startsWith(t) || t.startsWith(c)) return 86
    val tt = t.split(' ').filter { it.length > 1 }.toSet()
    val cc = c.split(' ').filter { it.length > 1 }.toSet()
    if (tt.isEmpty() || cc.isEmpty()) return 0
    val inter = tt.count { it in cc }
    val union = tt.size + cc.size - inter
    return 35 + (inter * 50 / union.coerceAtLeast(1))
}
