package com.allforu

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.nicehttp.NiceResponse
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import android.util.Log

class MovieBoxProvider : MainAPI() {
    override var mainUrl = "https://api3.aoneroom.com"
    override var name = "MovieBox"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.AnimeMovie, TvType.Anime)
    override val hasMainPage = true
    override var lang = "en"

    private val mapper = jacksonObjectMapper()
    @Volatile var languageFilter: Set<String> = emptySet()
    private val DEVICE_ID = MboxCrypto.randomHex(32)
    private val MBOX_UA = "com.community.mbox.in/50020113 (Linux; U; Android 16; en_IN; Pixel 8; Build/BP22.250325.006; Cronet/133.0.6876.3)"
    private val FILE_UA = "com.community.mbox.in/50020126 (Linux; U; Android 14; en_IN; Pixel 8; Build/UD1A.230803.041; Cronet/145.0.7582.0)"

    // Web download/play API (h5-api). The play endpoint serves full-length,
    // per-resolution direct MP4s (VIP titles included, up to 1080p) but only to
    // whitelisted partner sites — this public site's origin/referer pair unlocks
    // it (same trick the web player uses). Needs the site referer or the CDN 429s.
    private val H5_API = "https://h5-api.aoneroom.com"
    private val H5_SITE = "https://netnaija.film"
    private val H5_UA = "Mozilla/5.0 (Linux; Android 13; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    // Official v4.0.01 client fingerprint (mirrors the maintained moviebox-tui
    // spoof). Older 3.0.x headers make the API serve the "update your app" dummy
    // clip instead of real streams, so these values matter for playback.
    private val androidVersions = listOf(
        "9" to "PQ3A.190605.03081104", "10" to "QP1A.191005.007.A3",
        "11" to "RP1A.200720.011", "12" to "S1B.220414.015", "13" to "TQ2A.230405.003")
    private val redmiDevices = listOf("23078RKD5C", "2201117TY", "2201117TG", "22101316G", "21121210G", "M2012K11AG", "M2007J20CG")
    private val versionCodes = listOf(50020117, 50020118, 50020119, 50020120, 50020121)
    private val timezones = listOf("Asia/Kolkata", "Asia/Shanghai", "Asia/Tokyo", "America/New_York", "Europe/London")
    private val spoofPrefixes = listOf("103.241", "49.36", "117.195", "106.198", "122.162", "157.32", "182.70", "103.58", "27.60", "59.90")

    private val androidVer = androidVersions.random()
    private val device = redmiDevices.random()
    private val versionCode = versionCodes.random()
    private val tz = timezones.random()
    private val netType = listOf("NETWORK_WIFI", "NETWORK_MOBILE").random()
    private val gaid = "${MboxCrypto.randomHex(8)}-${MboxCrypto.randomHex(4)}-${MboxCrypto.randomHex(4)}-${MboxCrypto.randomHex(4)}-${MboxCrypto.randomHex(12)}"
    private val ONEROOM_UA = "com.community.oneroom/$versionCode (Linux; U; Android ${androidVer.first}; en_US; $device; Build/${androidVer.second}; Cronet/135.0.7012.3)"
    private val SPOOF_IP = "${spoofPrefixes.random()}.${(1..254).random()}.${(1..254).random()}"

    // All API hosts the official client rotates through; 403/407/429/5xx on one
    // host means "try the next" (datacenter IPs get throttled per-host).
    // api3 first (primary, same as mainUrl); api6sg dropped (DNS dead since Oct 2026).
    private val hostPool = listOf(
        "https://api3.aoneroom.com", "https://api6.aoneroom.com", "https://api5.aoneroom.com",
        "https://api4.aoneroom.com", "https://api4sg.aoneroom.com", "https://api.inmoviebox.com")
    private val retryCodes = setOf(403, 406, 407, 429, 500, 502, 503, 504)
    @Volatile private var activeHost = 0

    private fun oneroomClientInfo(): String =
        """{"package_name":"com.community.oneroom","version_name":"4.0.01.0813.03","version_code":$versionCode,"os":"android","os_version":"${androidVer.first}","install_ch":"ps","device_id":"$DEVICE_ID","install_store":"ps","gaid":"$gaid","brand":"Redmi","model":"$device","system_language":"en","net":"$netType","region":"US","timezone":"$tz","sp_code":"40401","X-Play-Mode":"2"}"""

    private fun mboxClientInfo(): String =
        """{"package_name":"com.community.mbox.in","version_name":"3.0.13.0402.03","version_code":50020113,"os":"android","os_version":"16","device_id":"$DEVICE_ID","install_store":"ps","gaid":"$DEVICE_ID","brand":"Google","model":"Pixel 8","system_language":"en","net":"NETWORK_WIFI","region":"IN","timezone":"Asia/Calcutta","sp_code":""}"""

    private fun apiHeaders(url: String, token: String?, post: Boolean = false, body: String? = null, useMbox: Boolean = false): Map<String, String> {
        val method = if (post) "POST" else "GET"
        val ctype = if (post) "application/json; charset=utf-8" else "application/json"
        val map = mutableMapOf(
            "user-agent" to if (useMbox) MBOX_UA else ONEROOM_UA,
            "accept" to "application/json",
            "content-type" to ctype,
            "connection" to "keep-alive",
            "x-client-token" to MboxCrypto.generateXClientToken(),
            "x-tr-signature" to MboxCrypto.generateXTrSignature(method, "application/json", ctype, url, body),
            "x-client-info" to (if (useMbox) mboxClientInfo() else oneroomClientInfo()),
            "x-client-status" to "0",
            "accept-language" to "*",
            "sec-fetch-mode" to "cors",
            "x-forwarded-for" to SPOOF_IP)
        if (token != null) map["Authorization"] = "Bearer $token"
        return map
    }

    private suspend fun pooledGet(pathAndQuery: String, token: String?, useMbox: Boolean = false): NiceResponse? {
        val start = activeHost
        for (i in hostPool.indices) {
            val idx = (start + i) % hostPool.size
            val url = hostPool[idx] + pathAndQuery
            try {
                val r = app.get(url, headers = apiHeaders(url, token, useMbox = useMbox))
                if (r.code in 200..299) { activeHost = idx; return r }
                Log.d("AllForU", "pooledGet $idx code=${r.code} ${pathAndQuery.take(70)}")
                if (r.code !in retryCodes) { activeHost = idx; return r }
            } catch (e: Exception) {
                Log.d("AllForU", "pooledGet $idx ex=${e.message?.take(50)}")
            }
            activeHost = (idx + 1) % hostPool.size
        }
        return null
    }

    private suspend fun pooledPost(pathAndQuery: String, body: String, token: String?, useMbox: Boolean = false): NiceResponse? {
        val start = activeHost
        for (i in hostPool.indices) {
            val idx = (start + i) % hostPool.size
            val url = hostPool[idx] + pathAndQuery
            try {
                val headers = apiHeaders(url, token, true, body, useMbox)
                val r = app.post(
                    url,
                    headers = headers,
                    requestBody = body.toByteArray(Charsets.UTF_8).toRequestBody("application/json; charset=utf-8".toMediaType()))
                if (r.code in 200..299) { activeHost = idx; return r }
                Log.d("AllForU", "pooledPost $idx code=${r.code} ${pathAndQuery.take(70)}")
                if (r.code !in retryCodes) { activeHost = idx; return r }
            } catch (e: Exception) {
                Log.d("AllForU", "pooledPost $idx ex=${e.message?.take(50)}")
            }
            activeHost = (idx + 1) % hostPool.size
        }
        return null
    }

    @Volatile private var cachedToken: String? = null
    @Volatile private var tokenFetchedAt: Long = 0
    private val TOKEN_TTL = 24L * 60 * 60 * 1000
    @Volatile private var appCtx: android.content.Context? = null

    fun attachContext(ctx: android.content.Context) {
        try { appCtx = ctx.applicationContext } catch (_: Exception) {}
    }

    private fun readTokenPref(): Pair<String, Long>? {
        return try {
            val p = appCtx?.getSharedPreferences("mbox", android.content.Context.MODE_PRIVATE) ?: return null
            val t = p.getString("token", "") ?: ""
            val ts = p.getLong("token_ts", 0)
            if (t.isEmpty()) null else t to ts
        } catch (_: Exception) { null }
    }

    private fun writeTokenPref(t: String, ts: Long) {
        try {
            appCtx?.getSharedPreferences("mbox", android.content.Context.MODE_PRIVATE)
                ?.edit()?.putString("token", t)?.putLong("token_ts", ts)?.apply()
        } catch (_: Exception) {}
    }

    private fun toastDbg(msg: String) {
        try {
            val ctx = appCtx ?: return
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    android.widget.Toast.makeText(ctx, "DBG:" + msg.take(90), android.widget.Toast.LENGTH_LONG).show()
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    private suspend fun obtainToken(): String? {
        cachedToken?.let {
            if (System.currentTimeMillis() - tokenFetchedAt < TOKEN_TTL) return it
        }
        if (cachedToken == null) {
            val saved = readTokenPref()
            if (saved != null && System.currentTimeMillis() - saved.second < TOKEN_TTL) {
                cachedToken = saved.first
                tokenFetchedAt = saved.second
                return saved.first
            }
        }
        val ep = "/wefeed-mobile-bff/tab/ranking-list?tabId=0&categoryType=4516404531735022304&page=1&perPage=1"
        repeat(3) { attempt ->
            try {
                val res = pooledGet(ep, null)
                val xUser = res?.headers?.get("x-user") ?: res?.headers?.get("X-User")
                if (xUser != null) {
                    try {
                        val parsed = mapper.readValue<Map<String, Any>>(xUser)
                        val token = parsed["token"] as? String
                        if (!token.isNullOrEmpty()) {
                            cachedToken = token
                            tokenFetchedAt = System.currentTimeMillis()
                            writeTokenPref(token, tokenFetchedAt)
                            return token
                        }
                    } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                Log.d("AllForU", "obtainToken attempt $attempt ex=${e.message?.take(60)}")
            }
            try { Thread.sleep(1500L) } catch (_: Exception) {}
        }
        Log.d("AllForU", "obtainToken FAILED, proceeding unauthenticated")
        return cachedToken
    }

    private val homeSections = listOf(
        "4516404531735022304" to "Trending",
        "1|2" to "Series",
        "1|1006" to "Anime",
        "1|1;classify=Hindi dub;genre=Action" to "Action",
        "1|1;classify=Hindi dub;genre=Comedy" to "Comedy",
        "1|1;classify=Hindi dub;genre=Horror" to "Horror",
        "1|1;classify=Hindi dub;genre=Romance" to "Romance",
        "1|1;classify=Hindi dub;genre=Thriller" to "Thriller",
        "1|1;classify=Hindi dub;genre=Drama" to "Drama",
        "1|1;classify=Hindi dub;genre=Crime" to "Crime",
        "1|1;classify=Hindi dub;genre=Sci-Fi" to "Sci-Fi",
        "1|1;classify=Hindi dub;genre=Adventure" to "Adventure")

    private suspend fun fetchSection(sectionKey: String, perPage: Int = 20, page: Int = 1): List<SearchResponse> {
        val token = obtainToken()
        val isList = sectionKey.contains('|')
        if (!isList) {
            val path = "/wefeed-mobile-bff/tab/ranking-list?tabId=0&categoryType=${encode(sectionKey)}&page=$page&perPage=$perPage"
            val res = pooledGet(path, token, useMbox = true) ?: return emptyList()
            return parseSubjects(res.text)
        }
        // sectionKey format: "<unused>|<channelId>;classify=..;country=..;year=..;genre=.."
        val head = sectionKey.split(';')[0]
        val main = head.split('|')
        val channelId = main.getOrNull(1) ?: "1"
        val options = HashMap<String, String>()
        sectionKey.split(';').drop(1).forEach { chunk ->
            val i = chunk.indexOf('=')
            if (i >= 0) options[chunk.substring(0, i)] = chunk.substring(i + 1)
        }
        val payload = mapper.writeValueAsString(mapOf<String, Any>(
            "page" to page, "perPage" to perPage, "channelId" to channelId,
            "classify" to (options["classify"] ?: "All"),
            "country" to (options["country"] ?: "All"),
            "year" to (options["year"] ?: "All"),
            "genre" to (options["genre"] ?: "All"),
            "sort" to (options["sort"] ?: "ForYou")))
        val path = "/wefeed-mobile-bff/subject-api/list"
        val res = pooledPost(path, payload, token, useMbox = true) ?: return emptyList()
        return parseSubjects(res.text)
    }

    private fun typeFromSubject(subjectType: Any?): Boolean {
        val n = try { (subjectType as? Number)?.toInt() ?: subjectType.toString().toIntOrNull() ?: 1 } catch (_: Exception) { 1 }
        // 2 = series, 7 = anime, 6 = multi-season series pack (e.g. Friends).
        return n == 2 || n == 6 || n == 7
    }

    private fun parseSubjects(body: String): List<SearchResponse> {
        val out = mutableListOf<SearchResponse>()
        try {
            val root = mapper.readValue<Map<String, Any>>(body)
            val data = root["data"] as? Map<*, *> ?: return out
            val items = (data["items"] as? List<*>) ?: (data["subjects"] as? List<*>) ?: return out
            for (el in items) {
                val o = el as? Map<*, *> ?: continue
                val title = (o["title"] as? String ?: "").substringBefore('[').trim()
                val sid = o["subjectId"]?.toString() ?: continue
                if (title.isEmpty()) continue
                val cover = o["cover"] as? Map<*, *>
                out.add(newAnimeSearchResponse(title, sid, if (typeFromSubject(o["subjectType"])) TvType.TvSeries else TvType.Movie) {
                    this.posterUrl = cover?.get("url") as? String ?: ""
                    try { this.score = com.lagradost.cloudstream3.Score.from((o["imdbRatingValue"] as? Number)?.toDouble() ?: 0.0, com.lagradost.cloudstream3.Score.MAX) } catch (_: Exception) {}
                })
            }
        } catch (_: Exception) {}
        return out
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val lists = mutableListOf<HomePageList>()
        for ((key, title) in homeSections) {
            try {
                val items = fetchSection(key, page = page)
                if (items.isNotEmpty()) lists.add(HomePageList(title, items))
            } catch (_: Exception) {}
            try { Thread.sleep(150L) } catch (_: Exception) {}
        }
        return newHomePageResponse(lists, lists.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        val token = obtainToken()
        val payload = mapper.writeValueAsString(mapOf<String, Any>("page" to 1, "perPage" to 20, "keyword" to query))
        try {
            val res = pooledPost("/wefeed-mobile-bff/subject-api/search/v2", payload, token, useMbox = true) ?: return null
            val root = mapper.readValue<Map<String, Any>>(res.text)
            val data = root["data"] as? Map<*, *> ?: return null
            val results = data["results"] as? List<*> ?: return null
            val out = mutableListOf<SearchResponse>()
            for (group in results) {
                val subjects = (group as? Map<*, *>)?.get("subjects") as? List<*> ?: continue
                for (sub in subjects) {
                    val o = sub as? Map<*, *> ?: continue
                    val sid = o["subjectId"]?.toString() ?: continue
                    val title = (o["title"] as? String ?: "").substringBefore('[').trim()
                    if (title.isEmpty()) continue
                    val cover = o["cover"] as? Map<*, *>
                    out.add(newAnimeSearchResponse(title, sid, if (typeFromSubject(o["subjectType"])) TvType.TvSeries else TvType.Movie) {
                        this.posterUrl = cover?.get("url") as? String ?: ""
                    })
                }
            }
            return out
        } catch (_: Exception) { return null }
    }

    override suspend fun load(url: String): LoadResponse? {
        val token = obtainToken()
        val sid = url.substringAfterLast('/').substringBefore('?').substringBefore('&')
        if (sid.isBlank()) return null
        val ep = "/wefeed-mobile-bff/subject-api/get?subjectId=${encode(sid)}"
        return try {
            val res = pooledGet(ep, token, useMbox = true) ?: return null
            val root = mapper.readValue<Map<String, Any>>(res.text)
            val data = root["data"] as? Map<*, *> ?: return null
            val title = (data["title"] as? String ?: "").substringBefore('[').trim()
            val cover = data["cover"] as? Map<*, *>
            val poster = cover?.get("url") as? String ?: ""
            val desc = data["description"] as? String ?: ""
            val releaseDate = data["releaseDate"] as? String ?: ""
            val year = Regex("^\\d{4}").find(releaseDate)?.value?.toIntOrNull()
            val isSeries = typeFromSubject(data["subjectType"])
            if (!isSeries) {
                return newMovieLoadResponse(title, url, TvType.Movie, "$sid|1|1") {
                    this.posterUrl = poster
                    this.backgroundPosterUrl = poster
                    this.plot = desc
                    this.year = year
                }
            }
            val episodes = mutableListOf<Episode>()
            val dubs = data["dubs"] as? List<*>
            val subjectIds = mutableListOf<String>(sid)
            dubs?.forEach { d ->
                val o = d as? Map<*, *> ?: return@forEach
                (o["subjectId"]?.toString())?.let { if (!subjectIds.contains(it)) subjectIds.add(it) }
            }
            for (curSid in subjectIds) {
                try {
                    val sePath = "/wefeed-mobile-bff/subject-api/season-info?subjectId=${encode(curSid)}"
                    val seRes = pooledGet(sePath, token, useMbox = true) ?: continue
                    val seRoot = mapper.readValue<Map<String, Any>>(seRes.text)
                    val seasons = (seRoot["data"] as? Map<*, *>)?.get("seasons") as? List<*> ?: continue
                    for (se in seasons) {
                        val so = se as? Map<*, *> ?: continue
                        val sn = (so["se"]?.toString())?.toIntOrNull() ?: 0
                        val maxEp = (so["maxEp"]?.toString())?.toIntOrNull() ?: 0
                        if (maxEp <= 0) {
                            // Whole-title pack: play-info only answers with se=0&ep=0.
                            episodes.add(newEpisode("${curSid}|0|0") {
                                name = "Watch"
                                season = 1
                                episode = 1
                            })
                        } else {
                            for (e in 1..maxEp) {
                                episodes.add(newEpisode("${curSid}|${sn}|$e") {
                                    name = if (sn > 0) "Season $sn Episode $e" else "Episode $e"
                                    season = if (sn > 0) sn else 1
                                    episode = e
                                })
                            }
                        }
                    }
                } catch (_: Exception) {}
            }
            if (episodes.isEmpty()) episodes.add(newEpisode("$sid|0|0") {
                name = "Watch"
                season = 1
                episode = 1
            })
            Log.d("AllForU", "load series sid=$sid title=${title.take(30)} eps=${episodes.size} sample=${episodes.firstOrNull()?.data}")
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.backgroundPosterUrl = poster
                this.plot = desc
                this.year = year
            }
        } catch (_: Exception) { null }
    }

    /** Known anti-scraper dummy URLs (verified live + matches the maintained
     *  moviebox-tui client blocklist): served INSTEAD of real streams. */
    private fun isTrapUrl(u: String): Boolean {
        val l = u.lowercase()
        return l.contains("1c7de0bd3393702d9191801f15f88f8d")
            || l.contains("9a0461bc39da389663bf3dbb17091d3f")
            || l.contains("b164fbfb4347792950bdfbfb563d39d9")
            || l.contains("/notice.mp4")
            || (l.contains("macdn.aoneroom.com") && l.contains("/other/"))
    }

    private fun isAuthFailure(root: Map<String, Any>?): Boolean {
        val code = (root?.get("code") as? Number)?.toInt()
            ?: (root?.get("code") as? String)?.toIntOrNull()
            ?: return false
        return code == 401 || code == 403 || code == 407
    }

    private fun invalidateToken() {
        try {
            cachedToken = null
            tokenFetchedAt = 0
            appCtx?.getSharedPreferences("mbox", android.content.Context.MODE_PRIVATE)
                ?.edit()?.putString("token", "")?.putLong("token_ts", 0)?.apply()
        } catch (_: Exception) {}
    }

    override suspend fun loadLinks(
        data: String, isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val token = obtainToken()
        Log.d("AllForU", "loadLinks data=[$data] token=${token != null}")
        if (token == null) Log.d("AllForU", "no token, trying unauthenticated")
        val parts = data.split('|')
        // data may be bare "sid|se|ep" or mainUrl-resolved "https://.../sid|se|ep"
        val sid = (parts.getOrNull(0) ?: data).substringAfterLast('/').substringBefore('?').substringBefore('&').trim()
            .ifEmpty { data.substringAfterLast('/').substringBefore('?').substringBefore('&').substringBefore('|').trim() }
        val se = parts.getOrNull(1)?.toIntOrNull() ?: 1
        val ep = parts.getOrNull(2)?.toIntOrNull() ?: 1
        Log.d("AllForU", "sid=$sid se=$se ep=$ep")
        if (sid.isBlank()) return false

        // Every audio language is a separate subjectId in `dubs`; each returns its
        // own streams. Collect them all so all audio tracks are offered. The h5-api
        // detail carries the web's FULL dub list (each dub with its own detailPath);
        // the mobile get only returns a subset.
        val dubs = mutableListOf<Dub>()
        val seenSid = mutableSetOf<String>()
        try {
            h5Dubs(sid).forEach { o ->
                val dsid = o["subjectId"]?.toString() ?: ""
                val ln = o["lanName"] as? String
                val lc = o["lanCode"] as? String
                val orig = (o["original"] as? Boolean) ?: false
                val dp = o["detailPath"]?.toString() ?: ""
                if (dsid.isNotEmpty() && seenSid.add(dsid) && keepAudio(lc, ln, orig)) {
                    dubs.add(Dub(dsid, langLabel(ln, lc, orig), dp))
                }
            }
        } catch (_: Exception) {}
        if (dubs.isEmpty()) {
            val getPath = "/wefeed-mobile-bff/subject-api/get?subjectId=${encode(sid)}"
            try {
                val gres = pooledGet(getPath, token, useMbox = true)
                val gdata = try { mapper.readValue<Map<String, Any>>(gres!!.text)["data"] as? Map<*, *> } catch (_: Exception) { null }
                (gdata?.get("dubs") as? List<*>)?.forEach { d ->
                    val o = d as? Map<*, *> ?: return@forEach
                    val dsid = o["subjectId"]?.toString() ?: ""
                    val ln = o["lanName"] as? String
                    val lc = o["lanCode"] as? String
                    val orig = (o["original"] as? Boolean) ?: false
                    if (dsid.isNotEmpty() && seenSid.add(dsid) && keepAudio(lc, ln, orig)) {
                        dubs.add(Dub(dsid, langLabel(ln, lc, orig)))
                    }
                }
            } catch (_: Exception) {}
        }
        if (dubs.isEmpty()) dubs.add(Dub(sid, "Original"))
        val wanted = languageFilter
        if (wanted.isNotEmpty()) {
            val filtered = dubs.filter { d -> languageMatches(d.lang, wanted) }
            if (filtered.isEmpty()) {
                Log.d("AllForU", "no audio matching $wanted in ${dubs.map { it.lang }}")
                return false
            }
            dubs.clear()
            dubs.addAll(filtered)
        }
        Log.d("AllForU", "dubs=${dubs.joinToString { it.lang + "=" + it.sid }}")

        val combos = mutableListOf(se to ep)
        if (!(se == 0 && ep == 0)) combos.add(0 to 0)
        if (!(se == 1 && ep == 1)) combos.add(1 to 1)

        // h5-api play (the web-player source): per track it serves EVERY resolution
        // with full-length URLs — VIP titles included, up to 1080p — when called
        // with the whitelisted site origin/referer. The mobile play-info returns
        // only a single low stream for such titles. Falls back per-track below.
        val h5Map = java.util.concurrent.ConcurrentHashMap<String, List<Pend>>()
        try {
            coroutineScope {
                dubs.take(16).map { dub ->
                    async {
                        try { h5Map[dub.sid] = h5ResolveDub(dub, combos) } catch (_: Exception) {}
                    }
                }.awaitAll()
            }
        } catch (e: Exception) { Log.d("AllForU", "h5 pass failed: ${e.message?.take(60)}") }
        Log.d("AllForU", "h5 pass: dubs=${h5Map.size} links=${h5Map.values.sumOf { it.size }}")

        // token may expire mid-session (401/403/407) — exactly one refresh per call
        val refreshed = java.util.concurrent.atomic.AtomicBoolean(false)
        var liveToken = token

        suspend fun resolveDub(dub: Dub): List<Pend> {
            val out = mutableListOf<Pend>()
            for ((cse, cep) in combos) {
                if (out.isNotEmpty()) break
                // v2 first (the maintained endpoint), then legacy v1
                val epPaths = listOf(
                    "/wefeed-mobile-bff/subject-api/play-info/v2?subjectId=${encode(dub.sid)}&se=$cse&ep=$cep",
                    "/wefeed-mobile-bff/subject-api/play-info?subjectId=${encode(dub.sid)}&se=$cse&ep=$cep"
                )
                for (epPath in epPaths) {
                    if (out.isNotEmpty()) break
                    var attempt = 0
                    while (attempt < 2) {
                        try {
                            val res = pooledGet(epPath, liveToken) ?: break
                            val root = try { mapper.readValue<Map<String, Any>>(res.text) } catch (_: Exception) { null }
                            if (root != null && isAuthFailure(root) && refreshed.compareAndSet(false, true)) {
                                Log.d("AllForU", "token expired, renewing once")
                                invalidateToken()
                                liveToken = try { obtainToken() } catch (_: Exception) { liveToken }
                                attempt++
                                continue
                            }
                            val streams = ((root?.get("data") as? Map<*, *>)?.get("streams")) as? List<*> ?: emptyList<Any>()
                            val displayMax = qualityFromRes(((root?.get("data") as? Map<*, *>)?.get("displayResolutions")) as? String)
                            for (s in streams) {
                                val o = s as? Map<*, *> ?: continue
                                val format = o["format"] as? String ?: ""
                                val resText = o["resolutions"] as? String ?: ""
                                val signCookie = o["signCookie"] as? String ?: ""
                                val streamId = o["id"]?.toString() ?: ""
                                val rawUrl = o["url"] as? String ?: continue
                                if (rawUrl.isBlank()) continue
                                val size = (o["size"] as? String)?.toLongOrNull()
                                    ?: (o["size"] as? Number)?.toLong() ?: 0L
                                val dur = (o["duration"] as? Number)?.toLong()
                                    ?: (o["duration"] as? String)?.toLongOrNull() ?: 0L
                                val dashUrl = extractSignedDashUrl(signCookie)
                                if (dashUrl == null) {
                                    // TRAP REJECT: the API serves a ~21s "update your app" dummy
                                    // mp4 as `url` when it has no real stream. Never let it
                                    // become a playable source (known trap URLs + short/small).
                                    if (isTrapUrl(rawUrl)) continue
                                    if (dur in 1L until 120L) continue
                                    if (size in 1L until 100_000_000L) continue
                                }
                                val u = dashUrl ?: rawUrl
                                val quality = qualityFromRes(resText) ?: displayMax ?: 1080
                                val type = when {
                                    dashUrl != null -> ExtractorLinkType.DASH
                                    format.contains("m3u8", true) || format.contains("hls", true) || u.contains(".m3u8") -> ExtractorLinkType.M3U8
                                    format.contains("mpd", true) || u.contains(".mpd") -> ExtractorLinkType.DASH
                                    else -> ExtractorLinkType.VIDEO
                                }
                                out.add(Pend(dub.sid, streamId, dub.lang, quality, u, type, size, dashUrl != null, signCookie, false))
                            }
                        } catch (_: Exception) { Log.d("AllForU", "play-info exception dub=${dub.lang}") }
                        break
                    }
                }
            }
            // No signed track from the playback API: the API is serving the shared
            // "update your app" placeholder for every title. Recover the original
            // files via the resource listing + resource-position failover API
            // (same recovery the maintained moviebox-tui client uses, PR #210).
            if (out.none { it.dash }) {
                for ((cse, cep) in combos) {
                    if (out.isNotEmpty()) break
                    val rPath = "/wefeed-mobile-bff/subject-api/resource/v2?subjectId=${encode(dub.sid)}&page=1&perPage=20&all=0&startPosition=1&endPosition=1&pagerMode=2&resolution=0&se=$cse&epFrom=$cep&epTo=$cep&isVip=true"
                    var rres = try { pooledGet(rPath, liveToken) } catch (_: Exception) { null }
                    var rroot = rres?.let { try { mapper.readValue<Map<String, Any>>(it.text) } catch (_: Exception) { null } }
                    if (rroot != null && isAuthFailure(rroot) && refreshed.compareAndSet(false, true)) {
                        invalidateToken()
                        liveToken = try { obtainToken() } catch (_: Exception) { liveToken }
                        rres = try { pooledGet(rPath, liveToken) } catch (_: Exception) { null }
                        rroot = rres?.let { try { mapper.readValue<Map<String, Any>>(it.text) } catch (_: Exception) { null } }
                    }
                    if (rres == null) continue
                    val items = (((rroot?.get("data") as? Map<*, *>)?.get("list")) as? List<*>)
                        ?: (rroot?.get("list") as? List<*>) ?: emptyList<Any>()
                    for (el in items) {
                        val o = el as? Map<*, *> ?: continue
                        val rid = o["resourceId"]?.toString() ?: continue
                        val link = o["resourceLink"] as? String ?: continue
                        if (link.isBlank()) continue
                        val resN = (o["resolution"] as? Number)?.toInt()
                            ?: (o["resolution"] as? String)?.toIntOrNull() ?: 0
                        val quality = when {
                            resN >= 2160 -> 2160
                            resN >= 1080 -> 1080
                            resN >= 720 -> 720
                            resN >= 480 -> 480
                            resN >= 360 -> 360
                            else -> 480
                        }
                        if (!isTrapUrl(link) && link.startsWith("http")) {
                            out.add(Pend(dub.sid, "", dub.lang, quality, link, ExtractorLinkType.VIDEO, sizeOfMap(o), false, "", true))
                            continue
                        }
                        val fail = java.net.URLEncoder.encode(link, "UTF-8")
                        val posPath = "/wefeed-mobile-bff/subject-api/resource-position/v2?subjectId=${encode(dub.sid)}&resourceId=$rid&failUrl=$fail&failCode=404&resourceNum=0&isVip=true"
                        val pres = try { pooledGet(posPath, liveToken) } catch (_: Exception) { null } ?: continue
                        val proot = try { mapper.readValue<Map<String, Any>>(pres.text) } catch (_: Exception) { null } ?: continue
                        val plist = (((proot["data"] as? Map<*, *>)?.get("list")) as? List<*>)
                            ?: (proot["list"] as? List<*>) ?: emptyList<Any>()
                        for (pel in plist) {
                            val po = pel as? Map<*, *> ?: continue
                            if (po["resourceId"]?.toString() != rid) continue
                            val plink = po["resourceLink"] as? String ?: continue
                            if (plink.isBlank() || isTrapUrl(plink)) continue
                            out.add(Pend(dub.sid, "", dub.lang, quality, plink, ExtractorLinkType.VIDEO, sizeOfMap(po), false, "", true))
                            break
                        }
                    }
                }
            }
            return out
        }

        val capped = dubs.take(16)
        val missing = capped.filter { h5Map[it.sid].isNullOrEmpty() }
        val legacy = if (missing.isNotEmpty()) {
            try {
                coroutineScope {
                    missing.map { async { resolveDub(it) } }.awaitAll()
                }.flatten()
            } catch (e: Exception) {
                Log.d("AllForU", "parallel resolve failed: ${e.message}")
                emptyList()
            }
        } else emptyList()
        val pending = (capped.flatMap { h5Map[it.sid] ?: emptyList() } + legacy)
            .distinctBy { "${it.lang}|${it.url}" }.toMutableList()

        // Real per-language tracks are CloudFront-signed DASH; if a language has a
        // signed track, prefer it for that language and drop placeholder rows.
        val dashLangs = pending.filter { it.dash }.map { it.lang.lowercase() }.toSet()
        val chosen = pending.filter { it.dash || it.lang.lowercase() !in dashLangs }

        // One best-quality link per language, plus every stream as a distinct entry.
        val seen = mutableSetOf<String>()
        val ordered = chosen.sortedWith(compareBy({ it.lang.lowercase() }, { -it.quality }))
        var anyLink = false
        for (p in ordered) {
            val key = "${p.lang.lowercase()}|${p.url}"
            if (!seen.add(key)) continue
            val label = if (p.direct && p.size > 0) "MovieBox · ${p.lang} · ${p.quality}p · ${fmtSize(p.size)}"
                else "MovieBox · ${p.lang} · ${p.quality}p"
            callback(
                newExtractorLink(name, label, p.url, p.type) {
                    this.quality = p.quality
                    if (p.direct) {
                        // Direct MP4 files: the app CDN 429s with the API referer;
                        // h5-sourced files need the whitelisted site referer.
                        this.headers = if (p.refOv.isNotEmpty())
                            mapOf("User-Agent" to FILE_UA, "Referer" to p.refOv)
                        else mapOf("User-Agent" to FILE_UA)
                    } else {
                        this.referer = mainUrl
                        this.headers = mapOf(
                            "Referer" to mainUrl,
                            "User-Agent" to FILE_UA,
                            "Cookie" to p.cookie)
                    }
                }
            )
            anyLink = true
            try {
                if (p.streamId.isNotEmpty()) {
                    var capsDone = false
                    if (p.refOv.isNotEmpty()) {
                        try {
                            val capU = "$H5_API/wefeed-h5api-bff/subject/caption?format=MP4&id=${encode(p.streamId)}&subjectId=${encode(p.sid)}&detailPath=${encode(p.dp)}"
                            val capRes = app.get(capU, headers = h5Headers(p.dp))
                            val capRoot = mapper.readValue<Map<String, Any>>(capRes.text)
                            val caps = ((capRoot["data"] as? Map<*, *>)?.get("captions")) as? List<*> ?: emptyList<Any>()
                            for (c in caps) {
                                val co = c as? Map<*, *> ?: continue
                                val cu = co["url"] as? String ?: continue
                                if (cu.isBlank()) continue
                                subtitleCallback(SubtitleFile(co["lanName"] as? String ?: co["lan"] as? String ?: "Unknown", cu))
                            }
                            capsDone = caps.isNotEmpty()
                        } catch (_: Exception) {}
                    }
                    if (!capsDone) {
                        val capPath = "/wefeed-mobile-bff/subject-api/get-stream-captions?subjectId=${encode(p.sid)}&streamId=${p.streamId}"
                        val capRes = pooledGet(capPath, token)
                        val capRoot = capRes?.let { mapper.readValue<Map<String, Any>>(it.text) }
                        val caps = (((capRoot?.get("data") as? Map<*, *>)?.get("extCaptions")) as? List<*>)
                            ?: emptyList<Any>()
                        for (c in caps) {
                            val co = c as? Map<*, *> ?: continue
                            val cu = co["url"] as? String ?: continue
                            if (cu.isBlank()) continue
                            subtitleCallback(SubtitleFile(co["lanName"] as? String ?: co["language"] as? String ?: "Unknown", cu))
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        Log.d("AllForU", "loadLinks done links=$anyLink " + chosen.groupBy { it.lang }.map { (l, ps) -> "$l:${ps.maxOf { p -> p.quality }}" }.joinToString(","))
        return anyLink
    }

    private data class Dub(val sid: String, val lang: String, val dp: String = "")
    private data class Pend(
        val sid: String, val streamId: String, val lang: String, val quality: Int,
        val url: String, val type: ExtractorLinkType, val size: Long,
        val dash: Boolean, val cookie: String, val direct: Boolean,
        val refOv: String = "", val dp: String = ""
    )

    private fun sizeOfMap(o: Map<*, *>): Long =
        (o["size"] as? String)?.toLongOrNull() ?: (o["size"] as? Number)?.toLong() ?: 0L

    private fun h5Headers(detailPath: String): Map<String, String> = mapOf(
        "User-Agent" to H5_UA, "Accept" to "application/json",
        "Origin" to H5_SITE,
        "Referer" to if (detailPath.isNotBlank()) "$H5_SITE/videoPlayPage/$detailPath" else "$H5_SITE/")

    private suspend fun h5Play(subjectId: String, se: Int, ep: Int, detailPath: String): List<Map<*, *>> {
        return try {
            val u = "$H5_API/wefeed-h5api-bff/subject/play?subjectId=${encode(subjectId)}&se=$se&ep=$ep&detailPath=${encode(detailPath)}"
            val res = app.get(u, headers = h5Headers(detailPath))
            val data = mapper.readValue<Map<String, Any>>(res.text)["data"] as? Map<*, *>
            (data?.get("streams") as? List<*>)?.mapNotNull { it as? Map<*, *> } ?: emptyList()
        } catch (_: Exception) { emptyList() }
    }

    private suspend fun h5Dubs(subjectId: String): List<Map<*, *>> {
        return try {
            val u = "$H5_API/wefeed-h5api-bff/detail?subjectId=${encode(subjectId)}"
            val res = app.get(u, headers = mapOf(
                "User-Agent" to H5_UA, "Accept" to "application/json",
                "Origin" to H5_SITE, "Referer" to "$H5_SITE/"))
            val subj = (mapper.readValue<Map<String, Any>>(res.text)["data"] as? Map<*, *>)?.get("subject") as? Map<*, *>
            (subj?.get("dubs") as? List<*>)?.mapNotNull { it as? Map<*, *> } ?: emptyList()
        } catch (_: Exception) { emptyList() }
    }

    /** All playable streams for one audio track from the h5 web-play API. */
    private suspend fun h5ResolveDub(dub: Dub, combos: List<Pair<Int, Int>>): List<Pend> {
        val out = mutableListOf<Pend>()
        for ((cse, cep) in combos) {
            if (out.isNotEmpty()) break
            for (o in h5Play(dub.sid, cse, cep, dub.dp)) {
                if ((o["vipLocked"] as? Boolean) == true) continue
                val u = (o["url"] as? String ?: "").trim()
                if (!u.startsWith("http")) continue
                val quality = qualityFromRes(o["resolutions"] as? String) ?: 1080
                val fmt = o["format"] as? String ?: ""
                val type = when {
                    fmt.contains("m3u8", true) || u.contains(".m3u8") -> ExtractorLinkType.M3U8
                    fmt.contains("mpd", true) || u.contains(".mpd") -> ExtractorLinkType.DASH
                    else -> ExtractorLinkType.VIDEO
                }
                out.add(Pend(dub.sid, o["id"]?.toString() ?: "", dub.lang, quality, u, type, sizeOfMap(o), false, "", true, "$H5_SITE/", dub.dp))
            }
        }
        return out
    }

    private val LANG_NAMES = mapOf(
        "en" to "English", "hi" to "Hindi", "ta" to "Tamil", "te" to "Telugu",
        "ml" to "Malayalam", "kn" to "Kannada", "bn" to "Bengali", "mr" to "Marathi",
        "pa" to "Punjabi", "gu" to "Gujarati", "ur" to "Urdu", "es" to "Spanish",
        "esla" to "Spanish (LatAm)", "pt" to "Portuguese", "ptbr" to "Portuguese (BR)",
        "fr" to "French", "de" to "German", "it" to "Italian", "ja" to "Japanese",
        "ko" to "Korean", "zh" to "Chinese", "ar" to "Arabic", "ru" to "Russian",
        "tr" to "Turkish", "id" to "Indonesian", "vi" to "Vietnamese",
        "th" to "Thai", "fil" to "Filipino", "fa" to "Persian"
    )

    /** Official MovieBox (region IN) offers English + Indian regional dubs plus the
     *  original track. Other foreign dubs (esla/ptbr/fr/de/it...) are not listed. */
    private val INDIAN_AUDIO_CODES = setOf("en", "hi", "ta", "te", "ml", "kn", "bn", "pa", "mr", "gu", "ur", "as", "or")
    private val INDIAN_AUDIO_NAMES = listOf(
        "hindi", "tamil", "telugu", "malayalam", "kannada", "bengali", "bangla",
        "punjabi", "marathi", "gujarati", "urdu", "english", "assamese", "odia", "oriya")

    private fun languageMatches(label: String, wanted: Set<String>): Boolean {
        val l = label.trim().lowercase()
        for (w in wanted) {
            val k = w.trim().lowercase()
            if (k.isEmpty()) continue
            if (k == "multi" || k == "auto") return true
            if (l.contains(k)) return true
            if (k == "english" && (l == "original" || l.contains("original audio"))) return true
            if (k == "japanese" && l.contains("original") ) return true
        }
        return false
    }

    private fun keepAudio(lanCode: String?, lanName: String?, original: Boolean): Boolean {
        if (original) return true
        val c = (lanCode ?: "").trim().lowercase()
        val n = (lanName ?: "").trim().lowercase()
        if (c in INDIAN_AUDIO_CODES) return true
        if (n.contains("original")) return true
        return INDIAN_AUDIO_NAMES.any { n.contains(it) }
    }

    /** "1080,720,480" / "360" -> highest integer quality. */
    private fun qualityFromRes(resText: String?): Int? =
        resText?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.filter { it > 0 }?.maxOrNull()

    /** "Original Audio"/"Hindi dub"/"esla dub" -> friendly display name. */
    private fun langLabel(lanName: String?, lanCode: String?, original: Boolean): String {
        val code = (lanCode ?: "").lowercase()
        val raw = (lanName ?: "").trim()
        val isOriginal = original || raw.contains("original", true)
        var name = raw
            .replace(Regex("\\s*dub\\s*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^original\\s*audio$", RegexOption.IGNORE_CASE), "")
            .trim()
        val mapped = LANG_NAMES[name.lowercase()]
        if (name.isEmpty() || mapped != null) {
            name = mapped ?: LANG_NAMES[code]
                ?: code.replaceFirstChar { it.uppercase() }.ifEmpty { "Original" }
        }
        if (isOriginal) name += " (Original)"
        return name
    }

    private fun fmtSize(bytes: Long): String {
        if (bytes <= 0) return "Unknown"
        val gb = bytes / (1024.0 * 1024 * 1024)
        if (gb >= 0.1) return if (gb >= 10) String.format("%.0f GB", gb) else String.format("%.1f GB", gb)
        return String.format("%.0f MB", bytes / (1024.0 * 1024))
    }

    private fun extractSignedDashUrl(signCookie: String): String? {
        if (signCookie.isBlank()) return null
        // Newer MovieBox: Edge-Cache-Cookie=urlprefix=<base64url dir>:sign=...:t=...
        try {
            val prefix = Regex("urlprefix=([^:;]+)").find(signCookie)?.groupValues?.get(1)
            if (!prefix.isNullOrBlank()) {
                val decoded = String(java.util.Base64.getUrlDecoder().decode(prefix.trim()))
                if (decoded.startsWith("http")) {
                    val base = decoded.replace(Regex("\\*+$"), "").trimEnd('/')
                    if (base.isNotBlank()) return "$base/index.mpd"
                }
            }
        } catch (_: Exception) {}
        // Legacy: CloudFront-Policy=<base64url JSON>
        return try {
            var policy = signCookie.substringAfter("CloudFront-Policy=", "").substringBefore(";").trim()
            if (policy.isEmpty()) return null
            while (policy.length % 4 != 0) policy += "="
            val decoded = String(java.util.Base64.getUrlDecoder().decode(policy))
            val resource = Regex("https?://[^\"]+").find(decoded)?.value ?: return null
            val base = resource.removeSuffix("/*").removeSuffix("*").trimEnd('/')
            if (base.isBlank()) return null
            "$base/index.mpd"
        } catch (_: Exception) { null }
    }

    private fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
}