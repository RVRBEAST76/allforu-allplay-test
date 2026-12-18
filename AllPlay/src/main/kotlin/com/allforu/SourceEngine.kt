package com.allforu

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withPermit

/**
 * Source adapter contract for AllPlay.
 *
 * A source adapter is responsible for one site (for example one Tamil, Spanish
 * or anime catalogue).  The adapter searches/discoveries candidates and the
 * resolver turns a candidate into a direct playable link.  Host-specific
 * resolvers can be added under [AllPlayHostResolver].
 */
data class AllPlayRequest(
    val tmdbId: Int,
    val mediaType: String,
    val title: String,
    val originalTitle: String,
    val year: Int?,
    val season: Int?,
    val episode: Int?,
    val languages: Set<String>,
    val quality: String,
    val isAnime: Boolean
)

data class AllPlayCandidate(
    val sourceId: String,
    val sourceName: String,
    val title: String,
    val url: String,
    val language: String = "Multi",
    val quality: String = "Auto",
    val headers: Map<String, String> = emptyMap(),
    val referer: String = ""
)

data class AllPlaySubtitle(
    val url: String,
    val language: String = "",
    val label: String = ""
)

data class AllPlayLink(
    val sourceName: String,
    val label: String,
    val url: String,
    val language: String = "",
    val quality: String = "Auto",
    val headers: Map<String, String> = emptyMap(),
    val referer: String = "",
    val subtitles: List<AllPlaySubtitle> = emptyList()
)

interface AllPlaySource {
    val id: String
    val name: String

    /** Budget for discovery (search/browse) so one slow site cannot hold the whole scan. */
    val timeoutMs: Long get() = 25_000L

    /** Budget for resolving a single candidate page / embed. */
    val candidateTimeoutMs: Long get() = 18_000L

    /** Search or browse this site for a matching movie / episode. */
    suspend fun find(request: AllPlayRequest): List<AllPlayCandidate>

    /** Resolve a candidate's player page / embed into direct stream links. */
    suspend fun resolve(candidate: AllPlayCandidate, request: AllPlayRequest): List<AllPlayLink>
}

object AllPlayEngine {
    private val adapters = ArrayList<AllPlaySource>()

    @Synchronized
    fun register(source: AllPlaySource) {
        if (adapters.none { it.id == source.id }) adapters.add(source)
    }

    @Synchronized
    fun sources(): List<AllPlaySource> = adapters.toList()

    @Synchronized
    fun clear() {
        adapters.clear()
    }

    suspend fun resolve(request: AllPlayRequest): List<AllPlayLink> {
        val preferred = request.languages.map { it.lowercase() }
        // All sources run in parallel.  Within a source, candidates are also
        // resolved in parallel (bounded by a small semaphore) and each one has
        // its own timeout, so one slow/blocked website cannot throw away links
        // that other websites already returned.
        val all = coroutineScope {
            sources().map { source ->
                async {
                    try {
                        val candidates = withTimeoutOrNull(source.timeoutMs) {
                            source.find(request)
                        } ?: emptyList()
                        if (candidates.isEmpty()) return@async emptyList()
                        val gate = kotlinx.coroutines.sync.Semaphore(4)
                        coroutineScope {
                            candidates.map { candidate ->
                                async {
                                    gate.withPermit {
                                        try {
                                            withTimeoutOrNull(source.candidateTimeoutMs) {
                                                source.resolve(candidate, request)
                                            } ?: emptyList()
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            emptyList()
                                        }
                                    }
                                }
                            }.awaitAll().flatten()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }

        return all
            .filter { it.url.isNotBlank() }
            .distinctBy { it.url }
            .sortedWith(
                compareByDescending<AllPlayLink> { linkScore(it, preferred, request.quality) }
                    .thenBy { it.sourceName.lowercase() }
            )
    }

    private fun linkScore(
        link: AllPlayLink,
        preferred: List<String>,
        preferredQuality: String
    ): Int {
        val q = qualityRank(link.quality)
        var score = q
        if (preferredQuality != "Auto" && link.quality.equals(preferredQuality, true)) score += 10
        val lang = link.language.lowercase()
        if (preferred.any { lang.contains(it) || it.contains(lang) } && lang.isNotBlank()) score += 8
        if (lang.contains("multi")) score += 3
        return score
    }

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
}
