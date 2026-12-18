package com.allforu

import android.util.Log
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
    val isAnime: Boolean,
    /** Alternative / localized titles from TMDB details. */
    val aliases: List<String> = emptyList(),
    /** ISO-639-1 code -> localized title from TMDB translations. */
    val translations: Map<String, String> = emptyMap(),
    val imdbId: String = ""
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
    val subtitles: List<AllPlaySubtitle> = emptyList(),
    /** "hls", "dash", "video" or blank when the player should infer from the URL. */
    val format: String = ""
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
        // Discovery for every source runs in parallel.  Candidate resolution
        // then shares one engine-wide semaphore: a source that returns many
        // candidates (for example the installed AllForU adapter) gets the
        // same fair concurrency as the smaller adapters, and one slow host
        // cannot delay the links already resolving elsewhere.
        val discovered: List<Pair<AllPlaySource, AllPlayCandidate>> = coroutineScope {
            sources().map { source ->
                async {
                    val started = System.currentTimeMillis()
                    try {
                        val candidates = withTimeoutOrNull(source.timeoutMs) {
                            source.find(request)
                        } ?: emptyList()
                        Log.d(
                            LOG_TAG,
                            "${source.name} found ${candidates.size} candidate(s) in " +
                                "${System.currentTimeMillis() - started}ms"
                        )
                        candidates.map { source to it }
                    } catch (e: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw e
                        Log.w(LOG_TAG, "${source.name} discovery failed: ${e.javaClass.simpleName}")
                        emptyList()
                    } catch (e: Throwable) {
                        Log.w(LOG_TAG, "${source.name} discovery error: ${e.message ?: e.javaClass.simpleName}")
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }
        if (discovered.isEmpty()) {
            Log.d(LOG_TAG, "No candidates discovered for '${request.title}'")
            return emptyList()
        }

        val gate = Semaphore(MAX_PARALLEL_CANDIDATES)
        val all = coroutineScope {
            discovered.map { (source, candidate) ->
                async {
                    gate.withPermit {
                        try {
                            withTimeoutOrNull(source.candidateTimeoutMs) {
                                source.resolve(candidate, request)
                            } ?: emptyList()
                        } catch (e: CancellationException) {
                            if (!currentCoroutineContext().isActive) throw e
                            emptyList()
                        } catch (e: Throwable) {
                            Log.w(
                                LOG_TAG,
                                "${source.name} resolve failed for '${candidate.title}': " +
                                    (e.message ?: e.javaClass.simpleName)
                            )
                            emptyList()
                        }
                    }
                }
            }.awaitAll().flatten()
        }
        val ordered = all
            .filter { it.url.isNotBlank() }
            .distinctBy { it.url }
            .sortedWith(
                compareByDescending<AllPlayLink> { linkScore(it, request.languages.toList(), request.quality) }
                    .thenBy { it.sourceName.lowercase() }
            )
        Log.d(
            LOG_TAG,
            "Resolved ${ordered.size} link(s) from ${discovered.size} candidate(s) " +
                "sources=${ordered.map { it.sourceName }.distinct().joinToString(",")}"
        )
        return ordered
    }

    private const val MAX_PARALLEL_CANDIDATES = 16
    private const val LOG_TAG = "AllPlay/Engine"

    private fun linkScore(
        link: AllPlayLink,
        preferred: List<String>,
        preferredQuality: String
    ): Int {
        val q = qualityRank(link.quality)
        var score = q
        if (preferredQuality != "Auto" && link.quality.equals(preferredQuality, true)) score += 10
        if (preferred.any { AllPlayLanguages.strictlyMatches(link.language, it) }) score += 8
        if (AllPlayLanguages.isNeutral(link.language)) score += 2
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
