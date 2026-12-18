package com.allforu

import android.content.Context
import android.util.Log
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Broad web discovery adapter.
 *
 * 1. Asks 11 search engines in parallel (Google, Bing HTML/RSS, Yahoo,
 *    DuckDuckGo, Brave, Startpage, Ecosia, Mojeek, Qwant, Yandex) for pages
 *    matching the selected title / episode / language.
 * 2. Fetches candidate pages in parallel.
 * 3. Collects iframes, video/source tags, meta tags, JSON-LD and raw
 *    .m3u8/.mp4/.mpd URLs from each page.
 * 4. Sends every embed through [AllPlayHostResolver] (Doodstream, MixDrop,
 *    Filemoon, Voe, StreamWish, Streamtape, etc.) or keeps direct streams.
 *
 * Search is cached briefly, and every network stage has a timeout so one
 * slow/blocked site cannot stall the whole AllPlay link list.
 */
class WebDiscoverySource(private val context: Context? = null) : AllPlaySource {
    override val id = "web"
    override val name = "Web Scan"
    override val timeoutMs = 12_000L
    override val candidateTimeoutMs = 14_000L

    private val searchCache = ConcurrentHashMap<String, CacheEntry<List<SearchHit>>>()
    private val pageCache = ConcurrentHashMap<String, CacheEntry<String>>()

    private data class CacheEntry<T>(val at: Long, val value: T)
    private data class SearchHit(val url: String, val title: String)

    override suspend fun find(request: AllPlayRequest): List<AllPlayCandidate> {
        val queries = buildQueries(request)
        // Run the language-specific and generic queries together.  Engines
        // inside each query also run in parallel, so the whole discovery step
        // costs one search timeout rather than one timeout per query/engine.
        val batches = coroutineScope {
            queries.map { query ->
                async {
                    searchCached(query).filter { isHitRelevant(it, request) }
                }
            }.awaitAll()
        }
        val hits = LinkedHashMap<String, SearchHit>()
        val perHost = HashMap<String, Int>()
        for (found in batches) {
            for (hit in found) {
                if (hits.size >= MAX_CANDIDATES) break
                if (hits.containsKey(hit.url)) continue
                val host = AllPlayHostResolver.hostOf(hit.url)
                if ((perHost[host] ?: 0) >= 2) continue
                perHost[host] = (perHost[host] ?: 0) + 1
                hits[hit.url] = hit
            }
        }
        if (hits.isEmpty()) return emptyList()
        return hits.values.map { hit ->
            AllPlayCandidate(
                sourceId = id,
                sourceName = name,
                title = hit.title.ifBlank { request.title },
                url = hit.url,
                language = "",
                quality = "Auto"
            )
        }
    }

    override suspend fun resolve(
        candidate: AllPlayCandidate,
        request: AllPlayRequest
    ): List<AllPlayLink> {
        val pageUrl = candidate.url.trim()
        if (pageUrl.isBlank()) return emptyList()

        if (AllPlayHostResolver.isDirectMedia(pageUrl)) {
            return AllPlayHostResolver.resolve(pageUrl, pageUrl)
        }
        if (AllPlayHostResolver.isKnownPlayerHost(pageUrl) && looksLikeEmbedUrl(pageUrl)) {
            val direct = try {
                AllPlayHostResolver.resolve(pageUrl, pageUrl)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            if (direct.isNotEmpty()) return direct
        }

        val html = fetchPage(pageUrl) ?: return emptyList()
        val doc = try {
            Jsoup.parse(html, pageUrl)
        } catch (_: Exception) {
            return emptyList()
        }
        val pageText = (doc.title() + " " + doc.body()?.text().orEmpty()).lowercase()
        if (!looksRelevant(pageText, pageUrl, request)) return emptyList()

        val refs = collectRefs(doc, html, pageUrl)
        if (refs.isEmpty()) return emptyList()
        val pageLanguage = detectLanguage(pageText, request)

        val links = coroutineScope {
            refs.sortedByDescending { refPriority(it) }
                .take(MAX_EMBED_REFS)
                .map { ref ->
                    async {
                        try {
                            resolveRef(ref, pageUrl, request, pageLanguage)
                        } catch (e: CancellationException) {
                            if (!currentCoroutineContext().isActive) throw e
                            emptyList()
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }.awaitAll().flatten()
        }
        return links
            .filter { it.url.isNotBlank() && !AllPlayHostResolver.isTracker(it.url) }
            .distinctBy { it.url }
            .take(MAX_LINKS)
    }

    // ------------------------------------------------------------- search layer

    private fun buildQueries(request: AllPlayRequest): List<String> {
        val title = request.title.trim()
        val original = request.originalTitle.trim()
        val first = title.ifBlank { original }
        if (first.isBlank()) return emptyList()
        val ep = if (request.mediaType == "tv" || request.isAnime) {
            val s = request.season ?: 1
            val e = request.episode ?: 1
            " S${s.toString().padStart(2, '0')}E${e.toString().padStart(2, '0')}"
        } else ""
        val language = request.languages.firstOrNull()
            ?.takeIf { it.isNotBlank() && !it.equals("Multi", true) && !it.equals("Auto", true) }
        val queries = ArrayList<String>()
        if (language != null) {
            queries.add("\"$first\"$ep $language watch online")
        }
        queries.add("\"$first\"$ep watch online free")
        if (original.isNotBlank() && original != first) {
            if (language != null) {
                queries.add("\"$original\"$ep $language watch online")
            } else {
                queries.add("\"$original\"$ep watch online free")
            }
        }
        return queries.distinct().take(3)
    }

    private suspend fun searchCached(query: String): List<SearchHit> {
        val now = System.currentTimeMillis()
        searchCache[query]?.let {
            if (now - it.at < SEARCH_CACHE_MS) return it.value
        }
        val fresh = searchWeb(query)
        if (fresh.isNotEmpty()) searchCache[query] = CacheEntry(now, fresh)
        return fresh
    }

    private suspend fun searchWeb(query: String): List<SearchHit> {
        val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        val engines = listOf(
            "https://www.google.com/search?q=$encoded&num=20&hl=en&gl=us",
            "https://www.bing.com/search?q=$encoded&count=20&setlang=en",
            "https://www.bing.com/search?format=rss&q=$encoded&count=20",
            "https://search.yahoo.com/search?p=$encoded",
            "https://html.duckduckgo.com/html/?q=$encoded",
            "https://search.brave.com/search?q=$encoded&source=web",
            "https://www.startpage.com/sp/search?query=$encoded",
            "https://www.ecosia.org/search?q=$encoded",
            "https://www.mojeek.com/search?q=$encoded",
            "https://www.qwant.com/?q=$encoded&t=web",
            "https://yandex.com/search/?text=$encoded&lr=0"
        )
        // Query all engines together, not one-by-one: a blocked engine costs
        // one timeout instead of delaying the fallbacks.  Merge every engine's
        // hits and de-duplicate.
        return coroutineScope {
            engines.mapIndexed { index, engineUrl ->
                async {
                    try {
                        val response = app.get(
                            engineUrl,
                            headers = AllPlayHostResolver.browserHeaders(),
                            timeout = 7L
                        )
                        if (response.code !in 200..299) emptyList()
                        else parseSearchResults(index, response.text)
                    } catch (e: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw e
                        emptyList()
                    } catch (e: Exception) {
                        Log.d("AllForU", "web search engine $index failed: ${e.message}")
                        emptyList()
                    }
                }
            }.awaitAll().flatten().distinctBy { it.url }.take(48)
        }
    }

    private fun parseSearchResults(engine: Int, html: String): List<SearchHit> {
        // engine 2 is Bing's lightweight RSS endpoint (XML, very resilient
        // when the normal HTML search page is bot-challenged).
        if (engine == 2) return parseRssResults(html)
        val doc = try {
            Jsoup.parse(html)
        } catch (_: Exception) {
            return emptyList()
        }
        val anchors = when (engine) {
            0 -> doc.select("a[href]")
            1 -> doc.select("li.b_algo h2 a[href], li.b_algo a[href]").ifEmpty { doc.select("a[href]") }
            3 -> doc.select("div.algo h3 a[href], div.algo a[href], h3.title a[href], ol li h3 a[href]").ifEmpty { doc.select("h3 a[href]") }
            4 -> doc.select("a.result__a[href], a.result__url[href]")
            5 -> doc.select("div.snippet a[href], div.snippet-title a[href], a.heading-serpresult[href]").ifEmpty { doc.select("a[href]") }
            6 -> doc.select("div.w-gl__result a[href], a.result-link[href], .w-gl__result-title a[href]").ifEmpty { doc.select("a[href]") }
            7 -> doc.select("article.result a[href], a.result__link[href], .result a[href]").ifEmpty { doc.select("a[href]") }
            8 -> doc.select("ul.results-standard li a.title[href], li a.title[href], h2 a[href]").ifEmpty { doc.select("a[href]") }
            9 -> doc.select("article a[href], div.result a[href], .web-result a[href]").ifEmpty { doc.select("a[href]") }
            10 -> doc.select("li.serp-item a[href], a.OrganicTitle-Link[href], h2 a[href]").ifEmpty { doc.select("a[href]") }
            else -> doc.select("a.result__a[href], a.result__url[href]")
        }
        val out = ArrayList<SearchHit>()
        val seen = LinkedHashSet<String>()
        val perHost = HashMap<String, Int>()
        for (anchor in anchors) {
            val raw = anchor.absUrl("href").ifBlank { anchor.attr("href") }
            if (raw.isBlank()) continue
            val decoded = AllPlayHostResolver.decodeRedirect(raw)
            val clean = cleanSearchUrl(decoded) ?: continue
            if (!isAllowedResultUrl(clean)) continue
            val host = AllPlayHostResolver.hostOf(clean)
            if ((perHost[host] ?: 0) >= 2) continue
            if (!seen.add(clean)) continue
            perHost[host] = (perHost[host] ?: 0) + 1
            val title = anchor.text().trim().ifBlank { anchor.attr("title").trim() }
            out.add(SearchHit(clean, title))
            if (out.size >= MAX_SEARCH_HITS) break
        }
        return out
    }

    private fun parseRssResults(xml: String): List<SearchHit> {
        val doc = try {
            Jsoup.parse(xml, "", org.jsoup.parser.Parser.xmlParser())
        } catch (_: Exception) {
            return emptyList()
        }
        val out = ArrayList<SearchHit>()
        val seen = LinkedHashSet<String>()
        for (item in doc.select("item")) {
            val raw = item.selectFirst("link")?.text()?.trim().orEmpty()
            if (raw.isBlank()) continue
            val decoded = AllPlayHostResolver.decodeRedirect(raw)
            val clean = cleanSearchUrl(decoded) ?: continue
            if (!isAllowedResultUrl(clean)) continue
            if (!seen.add(clean)) continue
            val title = item.selectFirst("title")?.text()?.trim().orEmpty()
            out.add(SearchHit(clean, title))
            if (out.size >= MAX_SEARCH_HITS) break
        }
        return out
    }

    private fun isHitRelevant(hit: SearchHit, request: AllPlayRequest): Boolean {
        val tokens = titleTokens(request)
        if (tokens.isEmpty()) return true
        val haystack = (hit.title + " " + hit.url).lowercase()
        return tokens.any { haystack.contains(it) }
    }

    private fun cleanSearchUrl(raw: String): String? {
        val value = raw.trim()
        if (!value.startsWith("http://", true) && !value.startsWith("https://", true)) return null
        val noFragment = value.substringBefore("#").trim()
        if (noFragment.isBlank()) return null
        val base = noFragment.substringBefore("?")
        val query = noFragment.substringAfter("?", "")
        if (query.isBlank()) return base
        val kept = query.split("&").filterNot { part ->
            val key = part.substringBefore("=").lowercase()
            key.startsWith("utm_") || key == "fbclid" || key == "gclid" || key == "igshid" ||
                key == "mc_cid" || key == "mc_eid" || key == "ref" || key == "ref_src"
        }
        return base + if (kept.isEmpty()) "" else "?" + kept.joinToString("&")
    }

    private fun isAllowedResultUrl(url: String): Boolean {
        val host = AllPlayHostResolver.hostOf(url)
        if (host.isBlank()) return false
        if (DENY_HOST_HINTS.any { host.contains(it) }) return false
        val lower = url.lowercase()
        if (lower.matches(Regex(""".*\.(?:jpg|jpeg|png|gif|webp|svg|css|js|zip|rar|apk)(?:\?.*)?$"""))) {
            return false
        }
        return true
    }

    // -------------------------------------------------------------- page scrape

    private suspend fun fetchPage(url: String): String? {
        val now = System.currentTimeMillis()
        pageCache[url]?.let {
            if (now - it.at < PAGE_CACHE_MS) return it.value
        }
        return try {
            val response = app.get(
                url,
                headers = AllPlayHostResolver.browserHeaders(),
                timeout = 7L
            )
            if (response.code !in 200..299) return null
            val text = response.text
            if (text.isBlank()) return null
            if (text.length > 2_500_000) {
                pageCache[url] = CacheEntry(now, text.take(2_500_000))
                text.take(2_500_000)
            } else {
                pageCache[url] = CacheEntry(now, text)
                text
            }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun looksRelevant(pageText: String, url: String, request: AllPlayRequest): Boolean {
        val tokens = titleTokens(request)
        if (tokens.isEmpty()) return true
        val haystack = (pageText + " " + url).lowercase()
        return tokens.any { haystack.contains(it) }
    }

    private fun titleTokens(request: AllPlayRequest): List<String> {
        val result = LinkedHashSet<String>()
        for (title in listOf(request.title, request.originalTitle)) {
            val normalized = title.lowercase()
                .replace(Regex("\\[[^\\]]*]"), " ")
                .replace(Regex("\\([^)]*\\)"), " ")
                .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            for (token in normalized.split(Regex("\\s+"))) {
                val hasNonAscii = token.any { it.code > 127 }
                if ((token.length >= 4 || (hasNonAscii && token.length >= 2)) && token !in STOP_WORDS) {
                    result.add(token)
                }
            }
        }
        return result.toList()
    }

    private fun collectRefs(doc: Document, rawHtml: String, pageUrl: String): List<String> {
        val refs = LinkedHashSet<String>()

        fun add(raw: String, acceptPageLink: Boolean = true) {
            val normalized = AllPlayHostResolver.normalizeUrl(raw, pageUrl) ?: return
            if (AllPlayHostResolver.isTracker(normalized)) return
            val host = AllPlayHostResolver.hostOf(normalized)
            if (host.isBlank()) return
            val lower = normalized.lowercase()
            if (lower.matches(Regex(""".*\.(?:jpg|jpeg|png|gif|webp|svg|css|js|woff2?|ttf|ico)(?:\?.*)?$"""))) {
                return
            }
            if (!acceptPageLink && !looksLikeEmbedUrl(normalized) &&
                !AllPlayHostResolver.isKnownPlayerHost(normalized)
            ) return
            refs.add(normalized)
        }

        val metaSelectors = listOf(
            "meta[property=og:video]",
            "meta[property=og:video:url]",
            "meta[property=og:video:secure_url]",
            "meta[name=twitter:player:stream]",
            "meta[name=twitter:player]",
            "meta[itemprop=contentUrl]",
            "link[rel=preload][as=video]"
        )
        for (selector in metaSelectors) {
            doc.select(selector).forEach { el ->
                add(el.attr("content").ifBlank { el.attr("href") })
            }
        }

        doc.select("script[type=application/ld+json]").forEach { script ->
            val text = script.data()
            val patterns = listOf(
                Regex(""""contentUrl"\s*:\s*"([^"]+)"""", RegexOption.IGNORE_CASE),
                Regex(""""embedUrl"\s*:\s*"([^"]+)"""", RegexOption.IGNORE_CASE),
                Regex(""""url"\s*:\s*"(https?://[^"]+\.(?:mp4|m3u8|mpd)[^"]*)"""", RegexOption.IGNORE_CASE)
            )
            for (pattern in patterns) {
                pattern.findAll(text).forEach { match -> add(match.groupValues.getOrNull(1).orEmpty()) }
            }
        }

        doc.select("iframe, video, source, embed, object, a").forEach { el ->
            val tag = el.tagName().lowercase()
            val attrs = when (tag) {
                "iframe" -> listOf("src", "data-src", "data-lazy-src", "data-url", "data-embed", "data-video")
                "video", "source" -> listOf("src", "data-src", "data-lazy-src")
                "embed" -> listOf("src")
                "object" -> listOf("data", "src")
                "a" -> listOf("href", "data-href", "data-url")
                else -> emptyList()
            }
            for (attr in attrs) {
                val raw = el.attr(attr)
                if (raw.isBlank()) continue
                add(raw, acceptPageLink = tag != "a")
            }
        }

        // Plain media URLs embedded in JS / inline players.
        val searchable = rawHtml.replace("\\/", "/").replace("&amp;", "&")
        Regex("""(?:https?:)?//[^\s"'<>\\]+?\.(?:m3u8|mp4|mpd)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
            .findAll(searchable)
            .forEach { match -> add(match.value) }
        Regex("""["'=(\s]([^"'<>\s]+?\.(?:m3u8|mp4|mpd)(?:\?[^"'<>\s]*)?)""", RegexOption.IGNORE_CASE)
            .findAll(searchable)
            .forEach { match -> add(match.groupValues.getOrNull(1).orEmpty()) }

        // Raw embed links only for known player hosts (avoids pulling every
        // navigation link on the page).
        Regex("""(?:https?:)?//[^\s"'<>\\]+""").findAll(searchable).forEach { match ->
            val value = match.value
            if (AllPlayHostResolver.isKnownPlayerHost(value)) add(value, acceptPageLink = true)
        }

        return refs.toList()
    }

    private suspend fun resolveRef(
        ref: String,
        pageUrl: String,
        request: AllPlayRequest,
        pageLanguage: String
    ): List<AllPlayLink> {
        if (AllPlayHostResolver.isDirectMedia(ref)) {
            val quality = qualityFromUrl(ref)
            return listOf(
                AllPlayLink(
                    sourceName = "Web · ${AllPlayHostResolver.hostOf(ref).ifBlank { "CDN" }}",
                    label = "Direct · $quality",
                    url = ref,
                    language = pageLanguage,
                    quality = quality,
                    headers = AllPlayHostResolver.browserHeaders(pageUrl),
                    referer = pageUrl,
                    format = AllPlayHostResolver.mediaFormat(ref)
                )
            )
        }

        // collectRefs() already filtered anchors and trackers, so every
        // remaining URL is a media/meta/iframe candidate.  Try the extractor
        // registry even when the host is not in our short hint list.
        val resolved = AllPlayHostResolver.resolve(ref, pageUrl)
        return resolved.map { link ->
            link.copy(
                language = link.language.ifBlank { pageLanguage }
            )
        }
    }

    private fun refPriority(url: String): Int {
        if (AllPlayHostResolver.isDirectMedia(url)) return 5
        if (AllPlayHostResolver.isKnownPlayerHost(url)) return 4
        if (url.contains("/embed", true) || url.contains("/player", true)) return 3
        if (url.contains("/e/", true) || url.contains("/d/", true)) return 2
        return 1
    }

    private fun looksLikeEmbedUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("/embed") || lower.contains("/player") ||
            lower.contains("/e/") || lower.contains("/d/") || lower.contains("/v/") ||
            lower.contains("player.") || lower.contains("embed.")
    }

    private fun detectLanguage(pageText: String, request: AllPlayRequest): String {
        val detected = AllPlayLanguages.detect(pageText)
        if (detected.isNotEmpty() && request.languages.isNotEmpty()) {
            val selected = detected.firstOrNull { name ->
                request.languages.any { wanted -> AllPlayLanguages.strictlyMatches(name, wanted) }
            }
            if (selected != null) return selected
        }
        return detected.take(2).joinToString(" / ")
    }

    private fun qualityFromUrl(url: String): String {
        Regex("(?:^|[^0-9])(2160|1080|720|480|360)p?", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return "${it}p" }
        val lower = url.lowercase()
        return when {
            lower.contains("4k") || lower.contains("uhd") -> "2160p"
            lower.contains("fhd") -> "1080p"
            lower.contains("hd") -> "720p"
            else -> "Auto"
        }
    }

    companion object {
        private const val SEARCH_CACHE_MS = 10 * 60 * 1000L
        private const val PAGE_CACHE_MS = 4 * 60 * 1000L
        private const val MAX_CANDIDATES = 10
        private const val MAX_SEARCH_HITS = 20
        private const val MAX_EMBED_REFS = 12
        private const val MAX_LINKS = 32

        private val STOP_WORDS = setOf(
            "the", "and", "with", "from", "this", "that", "movie", "movies",
            "film", "films", "watch", "online", "free", "full", "series",
            "season", "episode", "part", "sub", "dub", "hindi", "tamil",
            "english", "telugu", "malayalam", "kannada", "spanish"
        )

        private val DENY_HOST_HINTS = listOf(
            "google.", "bing.com", "duckduckgo.com", "yandex.", "baidu.com",
            "brave.com", "startpage.com", "ecosia.org", "mojeek.com", "qwant.com",
            "youtube.com", "youtu.be", "facebook.com", "fbcdn", "twitter.com",
            "x.com", "instagram.com", "tiktok.com", "pinterest.", "linkedin.com",
            "reddit.com", "wikipedia.org", "wikimedia.org", "amazon.", "amzn.",
            "imdb.com", "themoviedb.org", "rottentomatoes.com", "metacritic.com",
            "justwatch.com", "apple.com", "play.google.com", "spotify.com",
            "microsoft.com", "bing.net", "gstatic.com", "googleusercontent.com",
            "cloudflare.com", "cloudflareinsights.com", "github.com", "gitlab.com",
            "quora.com", "stackoverflow.com", "medium.com", "blogspot.com",
            "wordpress.com", "feedburner.com", "doubleclick.net", "adservice",
            "porn", "xxx", "xhamster", "xnxx", "xvideos", "redtube", "youporn",
            "pornhub", "stripchat", "chaturbate", "onlyfans", "hentai", "sexvid",
            "desisex", "indiansex", "masalasex", "fuck", "milf", "cam4", "bongacams"
        )
    }
}
