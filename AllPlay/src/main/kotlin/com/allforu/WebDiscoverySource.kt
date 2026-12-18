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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Powerful web discovery adapter.
 *
 * 1. Runs SearXNG JSON (plus HTML fallback hosts) and a wide set of normal
 *    search engines in parallel for streaming queries, localized aliases and
 *    direct-video queries (OK.ru / Dailymotion).
 * 2. Ranks every result by title/alias match, year, episode, streaming words
 *    and known playable hosts, then limits duplicates per host.
 * 3. Reads candidate pages and extracts iframes, data-* player attributes,
 *    JSON-LD, inline script URLs and direct .m3u8/.mp4/.mpd links.
 * 4. Resolves embeds through [AllPlayHostResolver] (OK.ru HLS, Dailymotion,
 *    Voe, Doodstream, MixDrop plus the app extractor registry), and follows one
 *    nested embed page when a site wraps another player.
 *
 * Every engine/page/embed stage is timeout-protected and cached briefly.
 * There is no separate VidSrc adapter or TMDB-ID embed API here.
 */
class WebDiscoverySource(private val context: Context? = null) : AllPlaySource {
    override val id = "web"
    override val name = "Web Scan"
    override val timeoutMs = 18_000L
    override val candidateTimeoutMs = 24_000L

    private val mapper = jacksonObjectMapper()
    private val searchCache = ConcurrentHashMap<String, CacheEntry<List<SearchHit>>>()
    private val pageCache = ConcurrentHashMap<String, CacheEntry<String>>()
    private val refGate = Semaphore(MAX_PARALLEL_REFS)
    private val hostGate = Semaphore(MAX_PARALLEL_HOST_RESOLVES)

    private data class CacheEntry<T>(val at: Long, val value: T)

    private data class SearchHit(
        val url: String,
        val title: String = "",
        val snippet: String = "",
        val engine: String = "",
        val priority: Int = 0
    )

    private enum class ResultMode { HTML, RSS, SEARX }

    private data class EngineSpec(
        val name: String,
        val url: String,
        val mode: ResultMode,
        val priority: Int
    )

    // --------------------------------------------------------------- discover

    override suspend fun find(request: AllPlayRequest): List<AllPlayCandidate> {
        val queries = buildQueries(request)
        if (queries.isEmpty()) return emptyList()

        val started = System.currentTimeMillis()
        val batches = coroutineScope {
            queries.map { query ->
                async {
                    try {
                        searchCached(query)
                    } catch (e: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw e
                        emptyList()
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll()
        }

        val merged = LinkedHashMap<String, SearchHit>()
        for (batch in batches) {
            for (hit in batch) {
                if (!isAllowedResultUrl(hit.url)) continue
                if (!isHitRelevant(hit, request)) continue
                if (isClipLike(hit.title)) continue
                if (episodeMismatch(hit.title + " " + hit.url, request)) continue
                val canonical = canonicalCandidateUrl(hit.url)
                if (!isAllowedResultUrl(canonical)) continue
                if (!isUsableHitUrl(canonical)) continue
                val cleanHit = hit.copy(url = canonical)
                val previous = merged[canonical]
                if (previous == null || hitRank(cleanHit, request) > hitRank(previous, request)) {
                    merged[canonical] = cleanHit
                }
            }
        }
        if (merged.isEmpty()) {
            Log.d(TAG, "WebScan found no relevant results for '${request.title}' queries=${queries.size}")
            return emptyList()
        }

        val ranked = merged.values.sortedByDescending { hitRank(it, request) }
        val perHost = HashMap<String, Int>()
        val out = ArrayList<AllPlayCandidate>()
        for (hit in ranked) {
            if (out.size >= MAX_CANDIDATES) break
            val host = AllPlayHostResolver.hostOf(hit.url)
            if ((perHost[host] ?: 0) >= MAX_PER_HOST) continue
            perHost[host] = (perHost[host] ?: 0) + 1
            out.add(
                AllPlayCandidate(
                    sourceId = id,
                    sourceName = name,
                    title = hit.title.ifBlank { request.title },
                    url = hit.url,
                    language = "",
                    quality = "Auto"
                )
            )
        }
        Log.d(
            TAG,
            "WebScan picked ${out.size} candidate(s) from ${merged.size} relevant results in " +
                "${System.currentTimeMillis() - started}ms for '${request.title}'"
        )
        return out
    }

    private fun buildQueries(request: AllPlayRequest): List<String> {
        val titles = request.orderedTitles(5)
        val primary = titles.firstOrNull()?.trim().orEmpty()
        if (primary.isEmpty()) return emptyList()
        val secondary = titles.firstOrNull {
            normalizeTitle(it) != normalizeTitle(primary) && normalizeTitle(it).isNotBlank()
        }?.trim() ?: primary
        val isSeries = request.mediaType == "tv"
        val ep = if (isSeries) {
            val s = request.season ?: 1
            val e = request.episode ?: 1
            " S${s.toString().padStart(2, '0')}E${e.toString().padStart(2, '0')}"
        } else ""
        val queries = LinkedHashSet<String>()
        queries.add("\"$primary\"$ep watch online free")
        if (isSeries) {
            val s = request.season ?: 1
            val e = request.episode ?: 1
            queries.add("\"$secondary\"$ep watch online")
            queries.add("\"$primary\" ${s}x$e watch online")
        } else {
            queries.add("\"$secondary\"$ep full movie")
            queries.add("\"$primary\"$ep ok.ru")
        }
        return queries.toList()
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

    private fun engineSpecs(encoded: String): List<EngineSpec> {
        val engines = ArrayList<EngineSpec>()
        for (host in SEARX_HOSTS) {
            engines.add(EngineSpec("searx:$host", "$host/search?q=$encoded&format=json", ResultMode.SEARX, 22))
        }
        engines.add(EngineSpec("google", "https://www.google.com/search?q=$encoded&num=20&hl=en&gl=us", ResultMode.HTML, 12))
        engines.add(EngineSpec("bing", "https://www.bing.com/search?q=$encoded&count=20&setlang=en", ResultMode.HTML, 11))
        engines.add(EngineSpec("bing_rss", "https://www.bing.com/search?format=rss&q=$encoded&count=20", ResultMode.RSS, 11))
        engines.add(EngineSpec("yahoo", "https://search.yahoo.com/search?p=$encoded", ResultMode.HTML, 10))
        engines.add(EngineSpec("ddg", "https://html.duckduckgo.com/html/?q=$encoded", ResultMode.HTML, 11))
        engines.add(EngineSpec("brave", "https://search.brave.com/search?q=$encoded&source=web", ResultMode.HTML, 11))
        engines.add(EngineSpec("startpage", "https://www.startpage.com/sp/search?query=$encoded", ResultMode.HTML, 10))
        engines.add(EngineSpec("ecosia", "https://www.ecosia.org/search?q=$encoded", ResultMode.HTML, 9))
        engines.add(EngineSpec("mojeek", "https://www.mojeek.com/search?q=$encoded", ResultMode.HTML, 9))
        engines.add(EngineSpec("qwant", "https://www.qwant.com/?q=$encoded&t=web", ResultMode.HTML, 9))
        engines.add(EngineSpec("yandex", "https://yandex.com/search/?text=$encoded&lr=0", ResultMode.HTML, 11))
        return engines
    }

    private suspend fun searchWeb(query: String): List<SearchHit> {
        val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        val specs = engineSpecs(encoded)
        val all = coroutineScope {
            specs.map { spec ->
                async {
                    try {
                        val response = app.get(
                            spec.url,
                            headers = AllPlayHostResolver.browserHeaders(),
                            timeout = 8L
                        )
                        if (response.code !in 200..299) {
                            Log.d(TAG, "${spec.name} HTTP ${response.code}")
                            emptyList()
                        } else {
                            val body = response.text
                            val hits = when (spec.mode) {
                                ResultMode.SEARX -> parseSearx(spec, body)
                                ResultMode.RSS -> parseRssResults(body)
                                ResultMode.HTML -> parseHtmlResults(spec, body)
                            }
                            if (hits.isNotEmpty()) {
                                Log.d(TAG, "${spec.name} -> ${hits.size} hits")
                            }
                            hits
                        }
                    } catch (e: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw e
                        emptyList()
                    } catch (e: Exception) {
                        Log.d(TAG, "${spec.name} failed: ${e.message ?: e.javaClass.simpleName}")
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }

        val merged = LinkedHashMap<String, SearchHit>()
        for (hit in all) {
            val old = merged[hit.url]
            if (old == null || hit.priority > old.priority) merged[hit.url] = hit
        }
        return merged.values.toList()
    }

    private fun parseSearx(spec: EngineSpec, text: String): List<SearchHit> {
        val trimmed = text.trimStart()
        if (trimmed.startsWith("{")) {
            return try {
                val root = mapper.readTree(text)
                val results = root.path("results")
                if (!results.isArray) return emptyList()
                val out = ArrayList<SearchHit>()
                val seen = LinkedHashSet<String>()
                for (node in results) {
                    addSearxNode(spec, node, out, seen)
                    if (out.size >= MAX_SEARCH_HITS) break
                }
                out
            } catch (e: Exception) {
                Log.d(TAG, "searx json parse failed for ${spec.name}: ${e.message}")
                emptyList()
            }
        }
        return parseSearxHtml(spec, text)
    }

    private fun addSearxNode(
        spec: EngineSpec,
        node: JsonNode,
        out: MutableList<SearchHit>,
        seen: MutableSet<String>
    ) {
        val engine = node.path("engine").asText("").trim()
        val rawUrl = node.path("url").asText("").trim()
        if (rawUrl.isBlank()) return
        val host = AllPlayHostResolver.hostOf(rawUrl)
        val knownPlayable = host.contains("ok.ru") || host.contains("okru") ||
            host.contains("dailymotion") || host.contains("dai.ly")
        // Mwmbl/Wiby results are mostly noise for normal pages, but they often
        // surface direct OK.ru / Dailymotion videos that Yandex missed.
        if (!knownPlayable && LOW_QUALITY_SEARX_ENGINES.any { engine.contains(it, true) }) return
        val decoded = AllPlayHostResolver.decodeRedirect(rawUrl)
        val clean = cleanSearchUrl(decoded) ?: return
        if (!isAllowedResultUrl(clean) || !seen.add(clean)) return
        val title = node.path("title").asText("").trim()
        val snippet = node.path("content").asText("").trim()
        val engineBoost = if (HIGH_QUALITY_SEARX_ENGINES.any { engine.contains(it, true) }) 4 else 0
        out.add(SearchHit(clean, title, snippet, "searx/$engine", spec.priority + engineBoost))
    }

    private fun parseSearxHtml(spec: EngineSpec, html: String): List<SearchHit> {
        val doc = try { Jsoup.parse(html, spec.url) } catch (_: Exception) { return emptyList() }
        val anchors = doc.select(
            "article.result h3 a[href], article.result a.url_header[href], " +
                "div.result h3 a[href], .result h3 a[href], h3 a[href]"
        )
        return parseAnchors(spec, anchors, doc) { anchor ->
            anchor.closest("article.result, div.result, .result")?.selectFirst(".content, p")?.text().orEmpty()
        }
    }

    private fun parseHtmlResults(spec: EngineSpec, html: String): List<SearchHit> {
        val doc = try { Jsoup.parse(html, spec.url) } catch (_: Exception) { return emptyList() }
        val anchors = when (spec.name) {
            "google" -> doc.select("div.MjjYud a[href], div.g a[href], a[href]")
            "bing" -> doc.select("li.b_algo h2 a[href], li.b_algo a[href]").ifEmpty { doc.select("a[href]") }
            "yahoo" -> doc.select("div.algo h3 a[href], div.algo a[href], h3.title a[href], ol li h3 a[href]").ifEmpty { doc.select("h3 a[href]") }
            "ddg" -> doc.select("a.result__a[href], a.result__url[href]")
            "brave" -> doc.select("div.snippet a[href], div.snippet-title a[href], a.heading-serpresult[href]").ifEmpty { doc.select("a[href]") }
            "startpage" -> doc.select("div.w-gl__result a[href], a.result-link[href], .w-gl__result-title a[href]").ifEmpty { doc.select("a[href]") }
            "ecosia" -> doc.select("article.result a[href], a.result__link[href], .result a[href]").ifEmpty { doc.select("a[href]") }
            "mojeek" -> doc.select("ul.results-standard li a.title[href], li a.title[href], h2 a[href]").ifEmpty { doc.select("a[href]") }
            "qwant" -> doc.select("article a[href], div.result a[href], .web-result a[href]").ifEmpty { doc.select("a[href]") }
            "yandex" -> doc.select("li.serp-item a[href], a.OrganicTitle-Link[href], h2 a[href]").ifEmpty { doc.select("a[href]") }
            else -> doc.select("a[href]")
        }
        return parseAnchors(spec, anchors, doc) { anchor ->
            anchor.closest(
                "li.b_algo, div.g, div.algo, div.result, article.result, article, " +
                    ".web-result, .serp-item, li.serp-item"
            )?.select("p, .b_caption p, .result__snippet, .snippet, .content, .description, .text")
                ?.firstOrNull()?.text().orEmpty()
        }
    }

    private fun parseAnchors(
        spec: EngineSpec,
        anchors: Iterable<org.jsoup.nodes.Element>,
        doc: Document,
        snippetOf: (org.jsoup.nodes.Element) -> String
    ): List<SearchHit> {
        val out = ArrayList<SearchHit>()
        val seen = LinkedHashSet<String>()
        for (anchor in anchors) {
            val raw = anchor.absUrl("href").ifBlank { anchor.attr("href") }
            if (raw.isBlank()) continue
            val decoded = AllPlayHostResolver.decodeRedirect(raw)
            val clean = cleanSearchUrl(decoded) ?: continue
            if (!isAllowedResultUrl(clean) || !seen.add(clean)) continue
            val title = anchor.text().trim().ifBlank { anchor.attr("title").trim() }
            val snippet = try { snippetOf(anchor).trim().take(400) } catch (_: Exception) { "" }
            out.add(SearchHit(clean, title, snippet, spec.name, spec.priority))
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
            if (!isAllowedResultUrl(clean) || !seen.add(clean)) continue
            val title = item.selectFirst("title")?.text()?.trim().orEmpty()
            val snippet = item.selectFirst("description")?.text()?.trim().orEmpty().take(400)
            out.add(SearchHit(clean, title, snippet, "bing_rss", 11))
            if (out.size >= MAX_SEARCH_HITS) break
        }
        return out
    }

    // ---------------------------------------------------------------- ranking

    private fun isHitRelevant(hit: SearchHit, request: AllPlayRequest): Boolean {
        val tokens = titleTokens(request)
        if (tokens.isEmpty()) return true
        val haystack = normalizeTitle(hit.title + " " + hit.snippet + " " + hit.url)
        return tokens.any { haystack.contains(it) }
    }

    private fun isClipLike(title: String): Boolean {
        val lower = title.lowercase()
        return CLIP_HINTS.any { lower.contains(it) }
    }

    private fun hitRank(hit: SearchHit, request: AllPlayRequest): Int {
        val lower = (hit.title + " " + hit.snippet + " " + hit.url).lowercase()
        val normalized = normalizeTitle(lower)
        var score = hit.priority
        val normalizedTitles = request.orderedTitles(6)
            .map { normalizeTitle(it) }
            .filter { it.length >= 2 }
        val prefixMatch = normalizedTitles.any {
            normalized == it || normalized.startsWith("$it ")
        }
        if (prefixMatch) {
            score += 18
        } else if (normalizedTitles.any { normalized.contains(it) }) {
            score += 7
        }
        val directHost = AllPlayHostResolver.hostOf(hit.url).let { host ->
            host.contains("ok.ru") || host.contains("okru") ||
                host.contains("dailymotion") || host.contains("dai.ly")
        }
        if (directHost && !prefixMatch && CLIP_HINTS.none { lower.contains(it) } &&
            !FULL_VIDEO_HINTS.any { lower.contains(it) }
        ) {
            score -= 15
        }
        request.year?.let { year ->
            val foundYear = Regex("(19|20)\\d{2}").find(hit.title)?.value?.toIntOrNull()
            if (foundYear == year) score += 4 else if (foundYear != null) score -= 8
        }
        if (request.mediaType == "tv") {
            val s = request.season ?: 1
            val e = request.episode ?: 1
            val epPatterns = listOf(
                "s${s.toString().padStart(2, '0')}e${e.toString().padStart(2, '0')}",
                "s${s}e${e}",
                "t${s}e${e}",
                "${s}x${e.toString().padStart(2, '0')}",
                "season $s episode $e",
                "temporada $s episodio $e"
            )
            if (epPatterns.any { lower.contains(it) }) score += 12
        }
        if (STREAM_HINTS.any { lower.contains(it) }) score += 5
        val host = AllPlayHostResolver.hostOf(hit.url)
        if (host.contains("ok.ru") || host.contains("okru")) score += 28
        if (host.contains("dailymotion") || host.contains("dai.ly")) score += 22
        if (looksLikeEmbedUrl(hit.url)) score += 6
        return score
    }

    /**
     * Reject search hits that explicitly advertise a different episode
     * (e.g. S03E01 or Temporada 1 Episodio 4 while the user asked S01E01).
     * Hits with no episode marker at all are allowed through.
     */
    private fun episodeMismatch(text: String, request: AllPlayRequest): Boolean {
        if (request.mediaType != "tv") return false
        val wanted = (request.season ?: 1) to (request.episode ?: 1)
        val lower = text.lowercase()
        val pairs = LinkedHashSet<Pair<Int, Int>>()
        fun collect(pattern: Regex) {
            pattern.findAll(lower).forEach { m ->
                val s = m.groupValues.getOrNull(1)?.toIntOrNull()
                val e = m.groupValues.getOrNull(2)?.toIntOrNull()
                if (s != null && e != null && s >= 0 && e > 0) pairs.add(s to e)
            }
        }
        collect(Regex("""\bs(\d{1,2})[ ._-]?e(\d{1,3})\b"""))
        collect(Regex("""\bt(\d{1,2})[ ._-]?e(\d{1,3})\b"""))
        collect(Regex("""\b(\d{1,2})x(\d{1,3})\b"""))
        collect(Regex("""\b(\d{1,2})\+(\d{1,3})\b"""))
        collect(Regex("""season[\s/_-]*(\d{1,2})[\s\S]{0,24}?episode[\s/_-]*(\d{1,3})"""))
        collect(Regex("""temporada[\s/_-]*(\d{1,2})[\s\S]{0,24}?(?:episodio|cap[ií]tulo)[\s/_-]*(\d{1,3})"""))
        return pairs.isNotEmpty() && wanted !in pairs
    }

    private fun titleTokens(request: AllPlayRequest): List<String> {
        val result = LinkedHashSet<String>()
        val titles = LinkedHashSet<String>()
        titles.add(request.title)
        titles.add(request.originalTitle)
        for (lang in request.languages) {
            val code = AllPlayLanguages.codeOf(lang)?.substringBefore('-')?.lowercase()
            if (code != null) request.translations[code]?.let { titles.add(it) }
        }
        request.aliases.take(10).forEach { titles.add(it) }
        request.translations.values.take(6).forEach { titles.add(it) }

        for (title in titles) {
            val normalized = normalizeTitle(title)
            if (normalized.isBlank()) continue
            for (token in normalized.split(Regex("\\s+"))) {
                val hasNonAscii = token.any { it.code > 127 }
                if ((token.length >= 4 || (hasNonAscii && token.length >= 2)) && token !in STOP_WORDS) {
                    result.add(token)
                }
            }
        }
        if (result.isEmpty()) {
            val fallback = normalizeTitle(request.title.ifBlank { request.originalTitle })
            if (fallback.length >= 2) result.add(fallback)
        }
        return result.toList()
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

    private fun canonicalCandidateUrl(raw: String): String {
        val url = raw.trim()
        val okId = Regex("""(?i)ok\.ru/video(?:embed)?/(\d+)""")
            .find(url)?.groupValues?.getOrNull(1)
        if (okId != null) return "https://ok.ru/videoembed/$okId"
        return url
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

    private fun isUsableHitUrl(url: String): Boolean {
        val host = AllPlayHostResolver.hostOf(url)
        if (host.contains("ok.ru") || host.contains("okru")) {
            return Regex("""(?i)ok\.ru/video(?:embed)?/\d+""").containsMatchIn(url)
        }
        return true
    }

    // -------------------------------------------------------------- page scrape

    override suspend fun resolve(
        candidate: AllPlayCandidate,
        request: AllPlayRequest
    ): List<AllPlayLink> {
        val pageUrl = candidate.url.trim()
        if (pageUrl.isBlank()) return emptyList()

        if (AllPlayHostResolver.isDirectMedia(pageUrl)) {
            return safeHostResolve(pageUrl, pageUrl, timeoutMs = 7_000L)
        }
        val isPlayer = AllPlayHostResolver.isKnownPlayerHost(pageUrl) || looksLikeEmbedUrl(pageUrl)
        if (isPlayer) {
            val direct = safeHostResolve(pageUrl, pageUrl, timeoutMs = 9_000L)
            if (direct.isNotEmpty()) return direct
        }

        val html = fetchPage(pageUrl) ?: return emptyList()
        val doc = try {
            Jsoup.parse(html, pageUrl)
        } catch (_: Exception) {
            return emptyList()
        }
        val pageText = (doc.title() + " " + doc.body()?.text().orEmpty()).lowercase()
        val relevant = isPlayer || looksRelevant(pageText, pageUrl, request)
        if (!relevant) {
            Log.d(TAG, "Skipped unrelated page ${AllPlayHostResolver.hostOf(pageUrl)}")
            return emptyList()
        }

        val refs = collectRefs(doc, html, pageUrl)
        if (refs.isEmpty()) return emptyList()
        val pageLanguage = detectLanguage(pageText.lowercase(), request)

        val links = coroutineScope {
            refs.sortedByDescending { refPriority(it) }
                .take(MAX_EMBED_REFS)
                .map { ref ->
                    async {
                        try {
                            refGate.withPermit {
                                withTimeoutOrNull(REF_TIMEOUT_MS) {
                                    resolveRef(ref, pageUrl, request, pageLanguage, depth = 0)
                                } ?: emptyList()
                            }
                        } catch (e: CancellationException) {
                            if (!currentCoroutineContext().isActive) throw e
                            emptyList()
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }.awaitAll().flatten()
        }
        val result = links
            .filter { it.url.isNotBlank() && !AllPlayHostResolver.isTracker(it.url) }
            .distinctBy { it.url }
            .take(MAX_LINKS)
        if (result.isNotEmpty()) {
            Log.d(TAG, "Resolved ${result.size} link(s) from ${AllPlayHostResolver.hostOf(pageUrl)}")
        }
        return result
    }

    private suspend fun safeHostResolve(url: String, referer: String, timeoutMs: Long): List<AllPlayLink> {
        return try {
            // Use a separate gate from refGate: refGate is already held by
            // the outer ref task, and acquiring the same non-reentrant
            // Semaphore again would deadlock under load.
            hostGate.withPermit {
                withTimeoutOrNull(timeoutMs) {
                    AllPlayHostResolver.resolve(url, referer)
                } ?: emptyList()
            }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun fetchPage(url: String, referer: String = ""): String? {
        val now = System.currentTimeMillis()
        pageCache[url]?.let {
            if (now - it.at < PAGE_CACHE_MS) return it.value
        }
        return try {
            val response = app.get(
                url,
                headers = AllPlayHostResolver.browserHeaders(referer),
                timeout = 7L
            )
            if (response.code !in 200..299) return null
            val text = response.text
            if (text.isBlank()) null
            else if (text.length > 2_500_000) {
                val cut = text.take(2_500_000)
                pageCache[url] = CacheEntry(now, cut)
                cut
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
        val haystack = normalizeTitle(pageText + " " + url)
        return tokens.any { haystack.contains(it) }
    }

    private fun collectRefs(doc: Document, rawHtml: String, pageUrl: String): List<String> {
        val refs = LinkedHashSet<String>()

        fun add(raw: String, acceptPageLink: Boolean = true) {
            val trimmed = raw.trim().trim('"', '\'', ' ', '\n', '\r', '\t')
                .trimEnd('.', ',', ';', ')', ']', '}')
            val normalized = AllPlayHostResolver.normalizeUrl(trimmed, pageUrl) ?: return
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

        doc.select("iframe, video, source, embed, object, a, [data-player], [data-video], [data-embed], [data-file]").forEach { el ->
            val tag = el.tagName().lowercase()
            val attrs = when (tag) {
                "iframe" -> listOf("src", "data-src", "data-lazy-src", "data-url", "data-embed", "data-video", "data-player", "data-file")
                "video", "source" -> listOf("src", "data-src", "data-lazy-src", "data-url", "data-video", "data-file")
                "embed" -> listOf("src", "data-src")
                "object" -> listOf("data", "src")
                "a" -> listOf("href", "data-href", "data-url", "data-embed", "data-player", "data-video", "data-file")
                else -> listOf("data-src", "data-url", "data-video", "data-player", "data-embed", "data-file")
            }
            for (attr in attrs) {
                val raw = el.attr(attr)
                if (raw.isBlank()) continue
                add(raw, acceptPageLink = tag != "a")
            }
        }

        val searchable = rawHtml
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("\\u003d", "=")
            .replace("\\u002F", "/")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
        Regex("""(?:https?:)?//[^\s"'<>\\]+?\.(?:m3u8|mp4|mpd)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
            .findAll(searchable)
            .forEach { match -> add(match.value) }
        Regex("""["'=(\s]([^"'<>\s]+?\.(?:m3u8|mp4|mpd)(?:\?[^"'<>\s]*)?)""", RegexOption.IGNORE_CASE)
            .findAll(searchable)
            .forEach { match -> add(match.groupValues.getOrNull(1).orEmpty()) }
        Regex("""(?:https?:)?//[^\s"'<>\\]+""").findAll(searchable).forEach { match ->
            val value = match.value
            if (AllPlayHostResolver.isKnownPlayerHost(value) || looksLikeEmbedUrl(value)) {
                add(value, acceptPageLink = true)
            }
        }
        return refs.toList()
    }

    private suspend fun resolveRef(
        ref: String,
        pageUrl: String,
        request: AllPlayRequest,
        pageLanguage: String,
        depth: Int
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

        val resolved = safeHostResolve(ref, pageUrl, timeoutMs = 7_000L)
        if (resolved.isNotEmpty()) {
            return resolved.map { link ->
                link.copy(
                    language = link.language.ifBlank { pageLanguage },
                    referer = link.referer.ifBlank { pageUrl }
                )
            }
        }

        // One nested level: many sites wrap an embeddable player inside their
        // own /movie, /embed or /player page (for example an iframe pointing
        // to a third-party host).  Follow it and resolve its media.
        if (depth >= 1) return emptyList()
        val html = fetchPage(ref, pageUrl) ?: return emptyList()
        val doc = try { Jsoup.parse(html, ref) } catch (_: Exception) { return emptyList() }
        val nested = collectRefs(doc, html, ref).sortedByDescending { refPriority(it) }.take(4)
        if (nested.isEmpty()) return emptyList()
        return coroutineScope {
            nested.map { child ->
                async {
                    try {
                        withTimeoutOrNull(5_000L) {
                            resolveRef(child, ref, request, pageLanguage, depth + 1)
                        } ?: emptyList()
                    } catch (e: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw e
                        emptyList()
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll().flatten().distinctBy { it.url }.take(8)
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
        private const val TAG = "AllPlay/WebScan"
        private const val SEARCH_CACHE_MS = 10 * 60 * 1000L
        private const val PAGE_CACHE_MS = 4 * 60 * 1000L
        private const val MAX_SEARCH_HITS = 28
        private const val MAX_CANDIDATES = 12
        private const val MAX_PER_HOST = 2
        private const val MAX_PARALLEL_REFS = 6
        private const val MAX_PARALLEL_HOST_RESOLVES = 8
        private const val REF_TIMEOUT_MS = 6_500L
        private const val MAX_EMBED_REFS = 10
        private const val MAX_LINKS = 32

        private val SEARX_HOSTS = listOf(
            "https://searxng.world",
            "https://searx.tiekoetter.com",
            "https://search.hbubli.cc"
        )

        private val LOW_QUALITY_SEARX_ENGINES = listOf("mwmbl", "wiby")
        private val HIGH_QUALITY_SEARX_ENGINES = listOf(
            "yandex", "google", "bing", "brave", "duckduckgo", "qwant", "startpage"
        )

        private val STREAM_HINTS = listOf(
            "watch", "online", "full movie", "full episode", "pelicula", "película",
            "completa", "ver ", "stream", "1080", "720", "bluray", "web-dl", "hdrip",
            "ok.ru", "okru", "dailymotion", "embed", "player", "free", "series",
            "temporada", "capitulo", "capítulo", "subtitulado", "latino", "castellano"
        )

        private val FULL_VIDEO_HINTS = listOf(
            "full movie", "full film", "full episode", "complete movie", "whole movie",
            "pelicula completa", "película completa", "filme completo", "film completo",
            "1080", "720p", "bluray", "blu-ray", "web-dl", "hdrip", "dvdrip"
        )

        private val CLIP_HINTS = listOf(
            "trailer", "teaser", "official clip", "movie clip", "film clip",
            "fight scene", "best scene", "scene", "reaction", "review",
            "interview", "behind the scenes", "behind-the-scenes", "making of",
            "audio launch", "video song", "lyrical", "full show",
            "theatre celebration", "theatre celebrations", "promo"
        )

        private val STOP_WORDS = setOf(
            "the", "and", "with", "from", "this", "that", "movie", "movies",
            "film", "films", "watch", "online", "free", "full", "series",
            "season", "episode", "part", "sub", "dub", "hindi", "tamil",
            "english", "telugu", "malayalam", "kannada", "spanish", "para", "por",
            "los", "las", "del", "una", "uno", "que", "con", "sur", "les", "des",
            "der", "die", "das", "und", "mit", "von", "den", "het", "een"
        )

        private val DENY_HOST_HINTS = listOf(
            "google.", "bing.com", "duckduckgo.com", "yandex.", "baidu.com",
            "brave.com", "startpage.com", "ecosia.org", "mojeek.com", "qwant.com",
            "searx.", "searxng.", "youtube.com", "youtu.be", "facebook.com", "fbcdn",
            "twitter.com", "x.com", "instagram.com", "tiktok.com", "pinterest.",
            "linkedin.com", "reddit.com", "wikipedia.org", "wikimedia.org", "amazon.",
            "amzn.", "imdb.com", "themoviedb.org", "rottentomatoes.com", "metacritic.com",
            "justwatch.com", "apple.com", "play.google.com", "spotify.com",
            "microsoft.com", "bing.net", "gstatic.com", "googleusercontent.com",
            "cloudflare.com", "cloudflareinsights.com", "github.com", "gitlab.com",
            "quora.com", "stackoverflow.com", "medium.com", "blogspot.com",
            "wordpress.com", "feedburner.com", "doubleclick.net", "adservice",
            "clip.cafe", "porn", "xxx", "xhamster", "xnxx", "xvideos", "redtube", "youporn",
            "pornhub", "stripchat", "chaturbate", "onlyfans", "hentai", "sexvid",
            "desisex", "indiansex", "masalasex", "fuck", "milf", "cam4", "bongacams"
        )
    }
}
