package com.allforu

import android.util.Base64
import android.util.Log
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink

/**
 * LaMovie (lamovie.org) — Spanish movies, series & anime.
 * SPA + open JSON API (wp-api/v1, no auth): listings (20/page), genres,
 * search, detail, episodes, player (7 embeds/title: voe, filemoon,
 * goodstream, hlswish, vimeos, videoapp, fembed).
 */
class LaMovieProvider : MainAPI() {
    override var mainUrl = "https://lamovie.org"
    override var name = "LaMovie"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime, TvType.AnimeMovie)
    override var lang = "es"
    override val hasMainPage = true
    override val hasQuickSearch = true

    private val mapper = jacksonObjectMapper()
    private val UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    private val api = "$mainUrl/wp-api/v1"
    private val up = "$mainUrl/wp-content/uploads"

    private val genres = mapOf(
        17 to "Drama", 18 to "Comedia", 33 to "Suspense", 32 to "Acción",
        520 to "Animación", 96 to "Terror", 180 to "Crimen", 130 to "Aventura",
        115 to "Romance", 97 to "Misterio", 131 to "Ciencia ficción",
        229 to "Fantasía", 164 to "Documental", 165 to "Historia",
        398 to "Familia", 8 to "Música", 3056 to "Bélica", 674 to "Western",
        703 to "Kids"
    )

    private fun headers() = mapOf(
        "User-Agent" to UA, "Referer" to "$mainUrl/",
        "Accept" to "application/json"
    )

    private suspend fun apiGet(path: String): String =
        app.get(api + path, headers = headers()).text

    private fun posterOf(m: Map<*, *>): String? {
        val images = m["images"] as? Map<*, *>
        val p = images?.get("poster")?.toString() ?: return null
        if (p.startsWith("http")) return p
        return up + (if (p.startsWith("/")) p else "/$p")
    }

    private fun webUrl(m: Map<*, *>): String? {
        val slug = m["slug"]?.toString() ?: return null
        return when (m["type"]?.toString()) {
            "movies" -> "$mainUrl/peliculas/$slug/"
            "tvshows" -> "$mainUrl/series/$slug/"
            "animes" -> "$mainUrl/animes/$slug/"
            else -> null
        }
    }

    private fun toSearch(m: Map<*, *>): SearchResponse? {
        val title = m["title"]?.toString() ?: return null
        val url = webUrl(m) ?: return null
        val poster = posterOf(m)
        return when (m["type"]?.toString()) {
            "tvshows" -> newTvSeriesSearchResponse(title, url, TvType.TvSeries) { this.posterUrl = poster }
            "animes" -> newAnimeSearchResponse(title, url, TvType.Anime) { this.posterUrl = poster }
            else -> newMovieSearchResponse(title, url, TvType.Movie) { this.posterUrl = poster }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun listing(postType: String, page: Int, genreId: Int? = null): List<SearchResponse> {
        return try {
            val filter = if (genreId != null) "&filter=" + java.net.URLEncoder.encode(
                """{"genres":[$genreId]}""", "UTF-8"
            ) else ""
            val txt = apiGet("/listing/$postType?page=$page&orderBy=ID&order=desc&postType=$postType&postsPerPage=20$filter")
            val root: Map<String, Any> = mapper.readValue(txt)
            val data = root["data"] as? Map<*, *>
            val posts = data?.get("posts") as? List<*> ?: return emptyList()
            posts.mapNotNull { (it as? Map<*, *>)?.let { m -> toSearch(m) } }
        } catch (_: Exception) { emptyList() }
    }

    override val mainPage = mainPageOf(
        "movies" to "Películas",
        "tvshows" to "Series",
        "animes" to "Anime",
        "g:32" to "Acción",
        "g:17" to "Drama",
        "g:18" to "Comedia",
        "g:96" to "Terror",
        "g:131" to "Ciencia ficción",
        "g:115" to "Romance",
        "g:520" to "Animación"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        return try {
            val items = if (request.data.startsWith("g:")) {
                listing("movies", page, request.data.removePrefix("g:").toIntOrNull())
            } else {
                listing(request.data, page)
            }
            newHomePageResponse(HomePageList(request.name, items))
        } catch (e: Exception) {
            Log.e("AllForU", "lamovie home: ${e.message}")
            newHomePageResponse(HomePageList(request.name, emptyList()))
        }
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        return try {
            val enc = java.net.URLEncoder.encode(query, "UTF-8")
            val txt = apiGet("/search?postType=any&q=$enc&postsPerPage=20")
            val root: Map<String, Any> = mapper.readValue(txt)
            val data = root["data"] as? Map<*, *>
            val posts = data?.get("posts") as? List<*> ?: return emptyList()
            posts.mapNotNull { (it as? Map<*, *>)?.let { m -> toSearch(m) } }
        } catch (e: Exception) {
            Log.e("AllForU", "lamovie search: ${e.message}")
            null
        }
    }

    private fun apiType(pageUrl: String): String = when {
        pageUrl.contains("/series/") -> "tvshows"
        pageUrl.contains("/animes/") -> "animes"
        else -> "movies"
    }

    private fun slugOf(pageUrl: String): String =
        pageUrl.trimEnd('/').substringAfterLast("/")

    override suspend fun load(url: String): LoadResponse? {
        try {
            val pageUrl = url.substringBefore("#")
            val type = apiType(pageUrl)
            val slug = slugOf(pageUrl)
            val txt = apiGet("/single/$type?slug=$slug&postType=$type")
            val root: Map<String, Any> = mapper.readValue(txt)
            val t = root["data"] as? Map<*, *> ?: return null
            val title = t["title"]?.toString() ?: return null
            val poster = posterOf(t)
            val plot = t["overview"]?.toString()
            val year = t["release_date"]?.toString()?.take(4)?.toIntOrNull()
            @Suppress("UNCHECKED_CAST")
            val gids = (t["genres"] as? List<*>)?.mapNotNull { (it as? Number)?.toInt() } ?: emptyList()
            val tags = gids.mapNotNull { genres[it] }.toMutableList()
            val id = (t["_id"] as? Number)?.toInt() ?: return null
            posterCache[pageUrl] = poster ?: ""
            if (type == "movies") {
                return newMovieLoadResponse(title, url, TvType.Movie, "P$id") {
                    this.posterUrl = poster; this.plot = plot; this.year = year
                    this.tags = tags
                }
            }
            // series/anime → full episode list (paged)
            val eps = mutableListOf<Episode>()
            val seasons = mutableListOf<String>()
            try {
                val s0: Map<String, Any> = mapper.readValue(
                    apiGet("/single/episodes/list?_id=$id&season=1&page=1&postsPerPage=5")
                )
                val d0 = s0["data"] as? Map<*, *>
                @Suppress("UNCHECKED_CAST")
                (d0?.get("seasons") as? List<*>)?.forEach { (it?.toString())?.let { s -> seasons.add(s) } }
            } catch (_: Exception) {}
            if (seasons.isEmpty()) seasons.add("1")
            for (s in seasons) {
                var pg = 1
                while (true) {
                    try {
                        val et: Map<String, Any> = mapper.readValue(
                            apiGet("/single/episodes/list?_id=$id&season=$s&page=$pg&postsPerPage=50")
                        )
                        val ed = et["data"] as? Map<*, *>
                        @Suppress("UNCHECKED_CAST")
                        val posts = ed?.get("posts") as? List<*> ?: break
                        if (posts.isEmpty()) break
                        posts.forEach { e ->
                            val em = e as? Map<*, *> ?: return@forEach
                            val eid = (em["_id"] as? Number)?.toInt() ?: return@forEach
                            val sn = (em["season_number"] as? Number)?.toInt()
                                ?: s.toIntOrNull()
                            val en = (em["episode_number"] as? Number)?.toInt()
                            val enm = em["title"]?.toString()
                            eps.add(newEpisode("E$eid") {
                                this.name = if (en != null) "T${sn ?: s} E$en${if (!enm.isNullOrBlank()) " - $enm" else ""}"
                                else (enm ?: "Episodio")
                                this.season = sn
                                this.episode = en
                                this.posterUrl = poster
                            })
                        }
                        val pag = ed?.get("pagination") as? Map<*, *>
                        val last = (pag?.get("last_page") as? Number)?.toInt() ?: pg
                        if (pg >= last) break
                        pg++
                    } catch (_: Exception) { break }
                }
            }
            val tvt = if (type == "animes") TvType.Anime else TvType.TvSeries
            return newTvSeriesLoadResponse(title, url, tvt, eps) {
                this.posterUrl = poster; this.plot = plot; this.year = year
                this.tags = tags
            }
        } catch (e: Exception) {
            Log.e("AllForU", "lamovie load: ${e.message}")
            return null
        }
    }

    private val posterCache = mutableMapOf<String, String>()

    /**
     * Resolve only the requested movie / season-episode to LaMovie's player
     * id ("P{id}" or "E{id}").  Unlike [load] this never downloads every
     * season/episode, so long anime/series finish inside AllPlay's budget.
     */
    @Suppress("UNCHECKED_CAST")
    suspend fun dataFor(pageUrl: String, request: AllPlayRequest): String? {
        val clean = pageUrl.substringBefore("#")
        val type = apiType(clean)
        val wantsSeries = request.mediaType == "tv"
        if (!wantsSeries) {
            if (type != "movies") return null
            return "P${detailId(type, clean) ?: return null}"
        }
        if (type == "movies") return null
        val id = detailId(type, clean) ?: return null
        val season = request.season ?: 1
        val episode = request.episode ?: 1
        var pg = 1
        var first: String? = null
        while (pg <= 12) {
            val txt = try {
                apiGet("/single/episodes/list?_id=$id&season=$season&page=$pg&postsPerPage=50")
            } catch (_: Exception) {
                break
            }
            val root: Map<String, Any> = try { mapper.readValue(txt) } catch (_: Exception) { break }
            val ed = root["data"] as? Map<*, *> ?: break
            val posts = ed["posts"] as? List<*> ?: break
            if (posts.isEmpty()) break
            for (e in posts) {
                val em = e as? Map<*, *> ?: continue
                val eid = (em["_id"] as? Number)?.toInt() ?: continue
                if (first == null) first = "E$eid"
                val en = (em["episode_number"] as? Number)?.toInt()
                if (en == episode) return "E$eid"
            }
            val pag = ed["pagination"] as? Map<*, *>
            val last = (pag?.get("last_page") as? Number)?.toInt() ?: pg
            if (pg >= last) break
            pg++
        }
        if (episode == 1) first?.let { return it }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun detailId(type: String, pageUrl: String): Int? {
        return try {
            val slug = slugOf(pageUrl)
            val txt = apiGet("/single/$type?slug=$slug&postType=$type")
            val root: Map<String, Any> = mapper.readValue(txt)
            val t = root["data"] as? Map<*, *> ?: return null
            (t["_id"] as? Number)?.toInt()
        } catch (_: Exception) {
            null
        }
    }

    // ── Dean Edwards unpacker (Filemoon-clone embeds) ──
    private fun unpack(packed: String): String? {
        return try {
            val m = Regex(
                """(?s)\}\('(.*)',(\d+),(\d+),'(.*?)'\.split\('\|'\)"""
            ).find(packed) ?: return null
            val payload = m.groupValues[1]
            val radix = m.groupValues[2].toInt()
            val symtab = m.groupValues[4].split("|")
            fun unbase(v: String): Int {
                var r = 0
                val alpha = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
                for (c in v) r = r * radix + alpha.indexOf(c)
                return r
            }
            Regex("""\b\w+\b""").replace(payload) { mr ->
                val idx = try { unbase(mr.value) } catch (_: Exception) { -1 }
                if (idx in symtab.indices && symtab[idx].isNotEmpty()) symtab[idx] else mr.value
            }
        } catch (_: Exception) { null }
    }

    private fun directFile(html: String): String? {
        Regex("""(https?[^"'\s\\]+\.m3u8[^"'\s\\]*)""").find(html)?.groupValues?.get(1)?.let { return it }
        Regex("""file\s*:\s*"(https?[^"]+\.(?:mp4|m3u8)[^"]*)"""").find(html)?.groupValues?.get(1)?.let { return it }
        Regex("""(?s)eval\(function\(p,a,c,k,e,d?\).*?\.split\('\|'\)\)\)""").find(html)?.value?.let { packed ->
            unpack(packed)?.let { u ->
                Regex("""(https?[^"'\s\\]+\.(?:m3u8|mp4)[^"'\s\\]*)""").find(u)?.groupValues?.get(1)?.let { return it }
            }
        }
        return null
    }

    // ── Voe (new obfuscated player) ──
    private fun b64d(s: String): ByteArray? = try {
        val p = if (s.length % 4 != 0) s + "=".repeat(4 - s.length % 4) else s
        Base64.decode(p, Base64.DEFAULT)
    } catch (_: Exception) { null }

    private fun voeJson(html: String): Map<*, *>? {
        val raw = Regex("""(?s)<script[^>]*type="application/json"[^>]*>(.*?)</script>""")
            .find(html)?.groupValues?.get(1)?.trim() ?: return null
        val enc = raw.substringAfter("[\"", "").substringBeforeLast("\"]", "")
        if (enc.isEmpty()) return null
        return try {
            var v = enc.map { c ->
                when (c) {
                    in 'A'..'Z' -> ((c - 'A' + 13) % 26 + 'A'.code).toChar()
                    in 'a'..'z' -> ((c - 'a' + 13) % 26 + 'a'.code).toChar()
                    else -> c
                }
            }.joinToString("")
            for (p in listOf("@$", "^^", "~@", "%?", "*~", "!!", "#&")) v = v.replace(p, "_")
            v = v.replace("_", "")
            val b1 = b64d(v) ?: return null
            val b2 = b1.map { (it - 3).toByte() }.reversed().toByteArray()
            val b3 = b64d(String(b2, Charsets.ISO_8859_1)) ?: return null
            val m: Map<String, Any> = mapper.readValue(String(b3, Charsets.UTF_8))
            m
        } catch (_: Exception) { null }
    }

    override suspend fun loadLinks(
        data: String, isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var any = false
        try {
            // movie data "P{id}", episode data "E{id}".
            // CloudStream runs fixUrl() on episode data, so "E94785" arrives as
            // "https://lamovie.org/E94785" — match the id anywhere, not only at ^.
            val id = Regex("([PE])(\\d+)").findAll(data.substringAfter("#", data))
                .lastOrNull()?.groupValues?.get(2)
                ?: Regex("([PE])(\\d+)").findAll(data).lastOrNull()?.groupValues?.get(2)
                ?: return false
            val txt = apiGet("/player?postId=$id&demo=0")
            val root: Map<String, Any> = mapper.readValue(txt)
            val pdata = root["data"] as? Map<*, *>
            @Suppress("UNCHECKED_CAST")
            val embeds = pdata?.get("embeds") as? List<*> ?: emptyList<Any>()
            // vimeos-family embeds first (own unpacker handles them), voe can
            // hit CS's stale built-in extractor → demote, doodstream last
            val urls = embeds.mapNotNull { (it as? Map<*, *>)?.get("url")?.toString() }
            val ordered = urls.sortedBy { u ->
                when {
                    u.contains("vimeos") -> 0
                    u.contains("goodstream") -> 1
                    u.contains("filemoon") -> 2
                    u.contains("voe.") -> 3
                    u.contains("videoapp") -> 4
                    u.contains("doodstream") -> 5
                    else -> 3
                }
            }
            for (u in ordered.distinct()) {
                // dead "content unavailable" fallback page — skip without network
                if (u.contains("embed.html") || u.contains("la.movie/player")) continue
                if (resolveEmbed(u, subtitleCallback, callback)) any = true
            }
        } catch (e: Exception) {
            Log.e("AllForU", "lamovie links: ${e.message}")
        }
        return any
    }

    /**
     * Resolve one embed URL to playable links, returning true only when at least
     * one link was actually emitted.
     *
     * Order matters: CS's [loadExtractor] fuzzy-matches unrelated mirror domains
     * (Levenshtein partialRatio > 80) and returns true *after merely calling* the
     * matched extractor — even when that extractor throws and emits nothing. For
     * vimeos.net and voe.* that swallowed every link, so those hosts run our own
     * unpacker first and the packaged extractor is only trusted when it produces
     * a real link.
     */
    private suspend fun resolveEmbed(
        u: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val isVoe = u.contains("voe.")
        val isVimeos = u.contains("vimeos")
        // Vimeos serves a POST challenge page before exposing its HLS grant.
        // AllPlayHostResolver solves that challenge and returns the required
        // X-XVS-Playback header for the player.
        if (isVimeos) {
            val direct = try {
                AllPlayHostResolver.resolve(u, "$mainUrl/")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                emptyList()
            }
            if (direct.isNotEmpty()) {
                for (link in direct) {
                    val type = if (link.format.equals("hls", true) || link.url.contains(".m3u8", true)) {
                        ExtractorLinkType.M3U8
                    } else {
                        ExtractorLinkType.VIDEO
                    }
                    callback(newExtractorLink(name, "$name ${link.quality}".trim(), link.url, type) {
                        this.referer = link.referer
                        this.headers = link.headers
                    })
                }
                return true
            }
        }
        // 1) hosts our unpacker fully understands (vimeos-family, voe)
        if ((isVimeos || isVoe) && ownUnpack(u, callback)) return true
        // 2) packaged CS extractors (goodstream, hlswish, doodstream, ...);
        //    voe's packaged extractors are stale, so never try them first
        if (!isVoe && tryExtractor(u, subtitleCallback, callback)) return true
        // 3) generic fallback with our unpacker (filemoon clones, unknown hosts)
        if (!isVimeos && !isVoe && ownUnpack(u, callback)) return true
        // 4) voe last resort
        if (isVoe && tryExtractor(u, subtitleCallback, callback)) return true
        return false
    }

    /** [loadExtractor], but true only when a link is really produced. */
    private suspend fun tryExtractor(
        url: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var got = false
        try {
            loadExtractor(url, "$mainUrl/", subtitleCallback) { link ->
                got = true
                callback(link)
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
        }
        return got
    }

    /** Fetch the embed (following voe's JS domain redirect) and unpack the player. */
    private suspend fun ownUnpack(url: String, callback: (ExtractorLink) -> Unit): Boolean {
        return try {
            var page = url
            var html = app.get(
                page, headers = mapOf("User-Agent" to UA, "Referer" to "$mainUrl/")
            ).text
            // voe rotates domains via a JS redirect stub
            val redirect = Regex("""window\.location\.href\s*=\s*['"]([^'"]+)['"]""").find(html)
                ?.groupValues?.getOrNull(1)
                ?: Regex("""window\.location\.replace\(\s*['"]([^'"]+)['"]\s*\)""").find(html)
                    ?.groupValues?.getOrNull(1)
            redirect?.let { redir ->
                val next = AllPlayHostResolver.normalizeUrl(redir, page)
                if (!next.isNullOrBlank() && next != page) {
                    page = next
                    html = app.get(
                        page, headers = mapOf("User-Agent" to UA, "Referer" to url)
                    ).text
                }
            }
            var handled = false
            voeJson(html)?.let { m ->
                (m["source"] as? String)?.takeIf { it.startsWith("http") }?.let { file ->
                    callback(newExtractorLink(name, "$name HLS", file, ExtractorLinkType.M3U8) {
                        this.referer = page
                        this.headers = mapOf("User-Agent" to UA, "Referer" to page)
                    })
                    handled = true
                }
                (m["direct_access_url"] as? String)?.takeIf { it.startsWith("http") }?.let { file ->
                    callback(newExtractorLink(name, "$name MP4", file, ExtractorLinkType.VIDEO) {
                        this.referer = page
                        this.headers = mapOf("User-Agent" to UA, "Referer" to page)
                    })
                    handled = true
                }
            }
            if (!handled) directFile(html)?.let { file ->
                val t = if (file.contains("m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                callback(newExtractorLink(name, "$name HD", file, t) {
                    this.referer = page
                    this.headers = mapOf("User-Agent" to UA, "Referer" to page)
                })
                handled = true
            }
            handled
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            false
        }
    }
}
