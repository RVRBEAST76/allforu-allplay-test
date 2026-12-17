package com.allforu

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

    /** Search or browse this site for a matching movie / episode. */
    suspend fun find(request: AllPlayRequest): List<AllPlayCandidate>

    /** Resolve a candidate's player page / embed into direct stream links. */
    suspend fun resolve(candidate: AllPlayCandidate, request: AllPlayRequest): List<AllPlayLink>
}

/** Shared host resolvers (streamtape, doodstream, filemoon, etc.) can live here. */
object AllPlayHostResolver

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
        val all = ArrayList<AllPlayLink>()
        for (source in sources()) {
            try {
                val candidates = source.find(request)
                for (candidate in candidates) {
                    try {
                        all.addAll(source.resolve(candidate, request))
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
            }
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
