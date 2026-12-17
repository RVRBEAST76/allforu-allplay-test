package com.allforu

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.cloudstream3.app
import java.net.URLEncoder

data class TmdbItem(
    val id: Int,
    val mediaType: String,
    val title: String,
    val originalTitle: String,
    val year: Int?,
    val posterPath: String,
    val backdropPath: String,
    val overview: String,
    val rating: Double,
    val genres: List<String>,
    val originalLanguage: String,
    val isAnime: Boolean
)

data class TmdbEpisode(
    val season: Int,
    val episode: Int,
    val name: String,
    val overview: String,
    val stillPath: String,
    val airDate: String
)

data class TmdbSeason(
    val season: Int,
    val name: String,
    val episodes: List<TmdbEpisode>
)

data class TmdbDetail(
    val item: TmdbItem,
    val seasons: List<TmdbSeason>
)

data class TmdbSeriesMeta(
    val item: TmdbItem,
    val seasonNumbers: List<Int>
)

/**
 * Thin TMDB v3 client.  Both a normal v3 API key and a v4 Read Access Token
 * (JWT) are accepted from the AllPlay settings page.
 */
class TmdbApi(private val key: String) {
    private val mapper = jacksonObjectMapper()
    private val bearer = key.startsWith("eyJ")

    private val headers: Map<String, String>
        get() = if (bearer) {
            mapOf(
                "Accept" to "application/json",
                "Authorization" to "Bearer $key"
            )
        } else {
            mapOf("Accept" to "application/json")
        }

    private suspend fun get(path: String, params: Map<String, String> = emptyMap()): JsonNode {
        if (key.isBlank()) throw RuntimeException("TMDB API key missing")
        val allParams = LinkedHashMap<String, String>()
        allParams.putAll(params)
        if (!bearer) allParams["api_key"] = key
        val query = allParams.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val url = "https://api.themoviedb.org/3$path" + if (query.isBlank()) "" else "?$query"
        val response = app.get(url, headers = headers, timeout = 30L)
        if (response.code !in 200..299) {
            throw RuntimeException("TMDB HTTP ${response.code}")
        }
        return mapper.readTree(response.text)
    }

    suspend fun testConnection(): Boolean {
        val root = get("/configuration")
        return root.has("images")
    }

    suspend fun home(section: String, page: Int): List<TmdbItem> {
        val root = when (section) {
            AllPlayPrefs.SECTION_MOVIES -> get(
                "/movie/popular",
                mapOf("page" to page.toString(), "language" to "en-US")
            )
            AllPlayPrefs.SECTION_SERIES -> get(
                "/tv/popular",
                mapOf("page" to page.toString(), "language" to "en-US")
            )
            AllPlayPrefs.SECTION_ANIME -> get(
                "/discover/tv",
                mapOf(
                    "page" to page.toString(),
                    "language" to "en-US",
                    "with_genres" to "16",
                    "with_original_language" to "ja",
                    "sort_by" to "popularity.desc"
                )
            )
            else -> return emptyList()
        }
        val forceAnime = section == AllPlayPrefs.SECTION_ANIME
        val fallbackType = if (section == AllPlayPrefs.SECTION_MOVIES) "movie" else "tv"
        return root.path("results").array().mapNotNull { node ->
            parseItem(node, fallbackType, forceAnime)
        }
    }

    suspend fun search(query: String): List<TmdbItem> {
        val root = get(
            "/search/multi",
            mapOf(
                "query" to query,
                "include_adult" to "false",
                "language" to "en-US",
                "page" to "1"
            )
        )
        return root.path("results").array().mapNotNull { node ->
            val type = node.text("media_type")
            if (type != "movie" && type != "tv") return@mapNotNull null
            parseItem(node, type, false)
        }
    }

    suspend fun detail(mediaType: String, id: Int, animeHint: Boolean = false): TmdbDetail {
        if (mediaType == "movie") {
            val root = get(
                "/movie/$id",
                mapOf(
                    "language" to "en-US",
                    "append_to_response" to "credits,external_ids"
                )
            )
            val item = parseItem(root, "movie", animeHint)
                ?: throw RuntimeException("TMDB movie $id could not be parsed")
            return TmdbDetail(item, emptyList())
        }

        val root = get(
            "/tv/$id",
            mapOf(
                "language" to "en-US",
                "append_to_response" to "credits,external_ids"
            )
        )
        val item = parseItem(root, "tv", animeHint)
            ?: throw RuntimeException("TMDB series $id could not be parsed")

        val seasons = ArrayList<TmdbSeason>()
        root.path("seasons").array().forEach { seasonNode ->
            val number = seasonNode.int("season_number") ?: return@forEach
            val episodeCount = seasonNode.int("episode_count") ?: 0
            if (episodeCount <= 0 && number != 0) return@forEach
            val seasonName = seasonNode.text("name").ifBlank { "Season $number" }
            val episodes = try {
                val seasonRoot = get(
                    "/tv/$id/season/$number",
                    mapOf("language" to "en-US")
                )
                seasonRoot.path("episodes").array().mapNotNull { ep ->
                    val epNo = ep.int("episode_number") ?: return@mapNotNull null
                    TmdbEpisode(
                        season = number,
                        episode = epNo,
                        name = ep.text("name").ifBlank { "Episode $epNo" },
                        overview = ep.text("overview"),
                        stillPath = ep.text("still_path"),
                        airDate = ep.text("air_date")
                    )
                }
            } catch (_: Exception) {
                emptyList()
            }
            if (episodes.isNotEmpty()) {
                seasons.add(TmdbSeason(number, seasonName, episodes))
            }
        }
        return TmdbDetail(item, seasons)
    }

    /**
     * Lightweight metadata fetch used by the in-settings browser.  It does not
     * download every season (which is slow for long series); season episodes are
     * loaded only when the user opens a series or picks a season.
     */
    suspend fun meta(mediaType: String, id: Int, animeHint: Boolean = false): TmdbSeriesMeta {
        if (mediaType == "movie") {
            val root = get(
                "/movie/$id",
                mapOf(
                    "language" to "en-US",
                    "append_to_response" to "credits,external_ids"
                )
            )
            val item = parseItem(root, "movie", animeHint)
                ?: throw RuntimeException("TMDB movie $id could not be parsed")
            return TmdbSeriesMeta(item, emptyList())
        }
        val root = get(
            "/tv/$id",
            mapOf(
                "language" to "en-US",
                "append_to_response" to "credits,external_ids"
            )
        )
        val item = parseItem(root, "tv", animeHint)
            ?: throw RuntimeException("TMDB series $id could not be parsed")
        val seasons = root.path("seasons").array().mapNotNull { seasonNode ->
            val number = seasonNode.int("season_number") ?: return@mapNotNull null
            val count = seasonNode.int("episode_count") ?: 0
            if (count <= 0) return@mapNotNull null
            number
        }.filter { it > 0 }.distinct().sorted()
        return TmdbSeriesMeta(item, seasons)
    }

    suspend fun seasonEpisodes(id: Int, season: Int): List<TmdbEpisode> {
        val root = get(
            "/tv/$id/season/$season",
            mapOf("language" to "en-US")
        )
        return root.path("episodes").array().mapNotNull { ep ->
            val epNo = ep.int("episode_number") ?: return@mapNotNull null
            TmdbEpisode(
                season = season,
                episode = epNo,
                name = ep.text("name").ifBlank { "Episode $epNo" },
                overview = ep.text("overview"),
                stillPath = ep.text("still_path"),
                airDate = ep.text("air_date")
            )
        }
    }

    private fun parseItem(
        node: JsonNode,
        fallbackType: String,
        forceAnime: Boolean
    ): TmdbItem? {
        val type = node.text("media_type").ifBlank { fallbackType }
        val id = node.int("id") ?: return null
        val originalLanguage = node.text("original_language")
        val genreIds = node.path("genre_ids").array().mapNotNull { item ->
            when {
                item.isInt || item.isLong -> item.asInt()
                item.isTextual -> item.asText("").toIntOrNull()
                else -> null
            }
        }
        val genreNames = node.path("genres").array().map { it.text("name") }.filter { it.isNotBlank() }
        val isAnimation = genreIds.contains(16) ||
            genreNames.any { it.equals("Animation", true) || it.equals("Anime", true) }
        val isAnime = forceAnime || (isAnimation && originalLanguage == "ja")

        val title = if (type == "movie") {
            node.text("title").ifBlank { node.text("original_title") }
        } else {
            node.text("name").ifBlank { node.text("original_name") }
        }.ifBlank { "Untitled" }
        val originalTitle = if (type == "movie") {
            node.text("original_title").ifBlank { title }
        } else {
            node.text("original_name").ifBlank { title }
        }
        val date = if (type == "movie") {
            node.text("release_date")
        } else {
            node.text("first_air_date")
        }
        val year = Regex("(19|20)\\d{2}").find(date)?.value?.toIntOrNull()
        val rating = node.path("vote_average").asDouble(0.0).let {
            if (it.isFinite() && it > 0.0) it else 0.0
        }

        return TmdbItem(
            id = id,
            mediaType = type,
            title = title,
            originalTitle = originalTitle,
            year = year,
            posterPath = node.text("poster_path"),
            backdropPath = node.text("backdrop_path"),
            overview = node.text("overview"),
            rating = rating,
            genres = genreNames,
            originalLanguage = originalLanguage,
            isAnime = isAnime
        )
    }

    private fun JsonNode.text(field: String): String {
        val value = path(field)
        return if (value.isMissingNode || value.isNull) "" else value.asText("")
    }

    private fun JsonNode.int(field: String): Int? {
        val value = path(field)
        if (value.isMissingNode || value.isNull) return null
        return when {
            value.isInt || value.isLong -> value.asInt()
            value.isTextual -> value.asText("").toIntOrNull()
            else -> null
        }
    }

    private fun JsonNode.array(): List<JsonNode> {
        if (!isArray) return emptyList()
        val result = ArrayList<JsonNode>()
        for (item in this) result.add(item)
        return result
    }
}
