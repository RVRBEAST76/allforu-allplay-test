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
        val queries = request.orderedTitles(4)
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
            var score = bestTitleScore(request, item.name)
            if (seriesItem == isSeriesRequest) score += 12
            else score -= 18
            request.year?.let { year ->
                val foundYear = Regex("(19|20)\\d{2}").find(item.name)?.value?.toIntOrNull()
                if (foundYear == year) score += 6 else if (foundYear != null) score -= 8
            }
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
        val queries = LinkedHashSet<String>()
        request.orderedTitles(6).forEach { queries.add(it) }
        queries.addAll(
            request.orderedTitles(3).map { it.substringBefore(':').trim() }
                .filter { it.isNotEmpty() }
        )
        val found = LinkedHashMap<String, SearchResponse>()
        for (q in queries.take(8)) {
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
            var score = bestTitleScore(request, item.name)
            if (seriesItem == isSeriesRequest) score += 12 else score -= 18
            request.year?.let { year ->
                val foundYear = Regex("(19|20)\\d{2}").find(item.name)?.value?.toIntOrNull()
                if (foundYear == year) score += 6 else if (foundYear != null) score -= 8
            }
            item to score
        }.filter { it.second >= 45 }
            .sortedByDescending { it.second }
            .map { it.first }
            .distinctBy { it.url }
            .take(2)

        val out = ArrayList<AllPlayCandidate>()
        for (item in ranked) {
            val data = try {
                provider.dataFor(item.url, request)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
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
    java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .lowercase()
        .replace("&", " and ")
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

/**
 * Query titles in priority order: selected-language translation first, then
 * the English title, original title, other translations and alternative titles.
 */
internal fun AllPlayRequest.orderedTitles(limit: Int = 8): List<String> {
    val out = LinkedHashSet<String>()
    val codes = languages.mapNotNull { lang ->
        AllPlayLanguages.codeOf(lang)?.trim()?.lowercase()
            ?.substringBefore('-')?.substringBefore('_')?.takeIf { it.isNotBlank() }
    }.distinct()
    for (code in codes) {
        translations[code]?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
    }
    title.trim().takeIf { it.isNotEmpty() }?.let { out.add(it) }
    originalTitle.trim().takeIf { it.isNotEmpty() }?.let { out.add(it) }
    translations.values.forEach { value ->
        value.trim().takeIf { it.isNotEmpty() }?.let { out.add(it) }
    }
    aliases.forEach { value ->
        value.trim().takeIf { it.isNotEmpty() }?.let { out.add(it) }
    }
    return out.take(limit)
}

internal fun bestTitleScore(request: AllPlayRequest, candidateName: String): Int {
    var best = titleScore(request.title, candidateName)
    if (request.originalTitle.isNotBlank()) {
        best = maxOf(best, titleScore(request.originalTitle, candidateName))
    }
    for (alias in request.aliases) {
        if (alias.isBlank()) continue
        best = maxOf(best, titleScore(alias, candidateName))
        if (best >= 100) break
    }
    if (best < 100) {
        val selected = request.languages.mapNotNull { AllPlayLanguages.codeOf(it) }.distinct()
        for (code in selected) {
            val localized = request.translations[code] ?: continue
            best = maxOf(best, titleScore(localized, candidateName))
            if (best >= 100) break
        }
    }
    return best
}
