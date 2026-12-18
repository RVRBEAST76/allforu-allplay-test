package com.allforu

import android.content.Context
import android.util.Log
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.net.URLEncoder

/**
 * Additional built-in source: VidSrc (vidsrc.buzz).
 *
 * Unlike the installed AllForU adapters, this source needs no plugin.  It
 * looks up the TMDB id directly, reads the player's server list and asks the
 * player API for each server's HLS stream.  That gives AllPlay one more
 * independent multi-language source even on a fresh install.
 */
class VidSrcSource(private val context: Context? = null) : AllPlaySource {
    override val id = "vidsrc"
    override val name = "VidSrc"
    override val timeoutMs = 12_000L
    override val candidateTimeoutMs = 18_000L

    private val mapper = jacksonObjectMapper()

    override suspend fun find(request: AllPlayRequest): List<AllPlayCandidate> {
        if (request.tmdbId <= 0) return emptyList()
        val pageUrl = if (request.mediaType == "tv") {
            val season = request.season ?: 1
            val episode = request.episode ?: 1
            "$EMBED_BASE/tv/${request.tmdbId}/$season/$episode"
        } else {
            "$EMBED_BASE/movie/${request.tmdbId}"
        }
        return listOf(
            AllPlayCandidate(
                sourceId = id,
                sourceName = name,
                title = request.title,
                url = pageUrl,
                language = "Multi",
                quality = "Auto"
            )
        )
    }

    override suspend fun resolve(
        candidate: AllPlayCandidate,
        request: AllPlayRequest
    ): List<AllPlayLink> {
        val pageUrl = candidate.url.trim()
        if (!pageUrl.startsWith("http", true)) return emptyList()

        val html = try {
            val response = app.get(
                pageUrl,
                headers = AllPlayHostResolver.browserHeaders(pageUrl),
                timeout = 12L
            )
            if (response.code !in 200..299) return emptyList()
            response.text
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return emptyList()
        }

        val q = extractQ(html) ?: return emptyList()
        val token = q.path("t").asText("")
        if (token.isBlank()) return emptyList()
        val servers = ArrayList<Server>()
        q.path("ssr").path("servers").forEach { node ->
            val ref = node.path("ref").asText("")
            if (ref.isNotBlank()) {
                servers.add(
                    Server(
                        ref = ref,
                        name = node.path("name").asText(""),
                        language = node.path("lang").asText("")
                    )
                )
            }
        }
        if (servers.isEmpty()) return emptyList()

        val base = baseUrl(html, pageUrl) ?: return emptyList()
        val apiUrl = runCatching { URI(base).resolve("api.php").toString() }.getOrNull() ?: return emptyList()
        val gate = Semaphore(MAX_PARALLEL_SERVERS)

        val links = coroutineScope {
            servers.take(MAX_SERVERS).map { server ->
                async {
                    gate.withPermit {
                        try {
                            withTimeoutOrNull(SERVER_TIMEOUT_MS) {
                                resolveServer(server, apiUrl, base, token, pageUrl)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        return links.distinctBy { it.url }
    }

    private suspend fun resolveServer(
        server: Server,
        apiUrl: String,
        base: String,
        token: String,
        pageUrl: String
    ): AllPlayLink? {
        val encodedRef = URLEncoder.encode(server.ref, "UTF-8")
        val encodedToken = URLEncoder.encode(token, "UTF-8")
        val playUrl = "$apiUrl?a=play&ref=$encodedRef&t=$encodedToken"
        val response = app.get(
            playUrl,
            headers = AllPlayHostResolver.browserHeaders(pageUrl),
            timeout = 12L
        )
        if (response.code !in 200..299) return null
        val body = response.text.trim()
        if (body.isBlank()) return null
        val node = try {
            mapper.readTree(body)
        } catch (_: Throwable) {
            return null
        }
        val path = node.path("url").asText("").trim()
        if (path.isBlank()) return null
        val streamUrl = normalizeStreamUrl(path, base) ?: return null
        val type = node.path("type").asText("").lowercase()

        val language = AllPlayLanguages.detect("${server.language} ${server.name}")
            .joinToString(" / ")
            .ifBlank { "Multi" }
        val labelParts = LinkedHashSet<String>()
        if (server.name.isNotBlank()) labelParts.add(server.name)
        if (language != "Multi" && labelParts.none { it.contains(language, true) }) {
            labelParts.add(language)
        }
        val label = labelParts.joinToString(" · ").ifBlank { "VidSrc Server" }
        val headers = LinkedHashMap<String, String>()
        headers.putAll(AllPlayHostResolver.browserHeaders(pageUrl))
        headers["Accept"] = "application/vnd.apple.mpegurl,application/x-mpegURL,video/*,*/*;q=0.8"
        return AllPlayLink(
            sourceName = name,
            label = label,
            url = streamUrl,
            language = language,
            quality = "Auto",
            headers = headers,
            referer = pageUrl,
            format = if (type == "hls" || streamUrl.contains("m3u8", true) || streamUrl.contains("_stream", true)) "hls" else "video"
        )
    }

    private fun normalizeStreamUrl(path: String, base: String): String? {
        val value = path.trim()
        if (value.isBlank()) return null
        val resolved = try {
            URI(base).resolve(value).toString()
        } catch (_: Throwable) {
            value
        }
        return when {
            resolved.startsWith("http://", true) || resolved.startsWith("https://", true) -> resolved
            resolved.startsWith("//") -> "https:$resolved"
            else -> null
        }
    }

    private fun baseUrl(html: String, pageUrl: String): String? {
        val href = Regex("""<base\s+[^>]*href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.trim()
        return try {
            val page = URI(pageUrl)
            if (!href.isNullOrBlank()) page.resolve(href).toString() else page.toString()
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractQ(html: String): JsonNode? {
        val marker = Regex("""var\s+Q\s*=\s*\{""").find(html) ?: return null
        val start = html.indexOf('{', marker.range.first)
        if (start < 0) return null
        val json = balancedObject(html, start) ?: return null
        return try {
            mapper.readTree(json)
        } catch (e: Throwable) {
            Log.d(TAG, "VidSrc Q parse failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Extract one balanced { ... } object while respecting quoted strings. */
    private fun balancedObject(source: String, start: Int): String? {
        if (start !in source.indices || source[start] != '{') return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until source.length) {
            val c = source[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private data class Server(val ref: String, val name: String, val language: String)

    companion object {
        private const val TAG = "AllPlay/VidSrc"
        private const val EMBED_BASE = "https://vidsrc.buzz/embed"
        private const val MAX_SERVERS = 10
        private const val MAX_PARALLEL_SERVERS = 4
        private const val SERVER_TIMEOUT_MS = 10_000L
    }
}
