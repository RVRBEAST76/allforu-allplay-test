package com.allforu

import android.util.Log
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlinx.coroutines.isActive
import java.net.URI
import java.net.URLDecoder

/**
 * Host resolution layer for AllPlay.
 *
 * The CloudStream app already ships extractors for Doodstream / MixDrop /
 * Streamtape / Filemoon / Voe / StreamWish / Streamhide / etc.  We invoke that
 * extractor registry with the page referer and wrap the results as AllPlay
 * links (including headers so the player can fetch protected CDN URLs).
 *
 * MixDrop also has a small direct-page fallback for mirrors where the app's
 * extractor is out of date.  Direct .mp4/.m3u8/.mpd URLs bypass extractors.
 */
object AllPlayHostResolver {
    private val MEDIA_REGEX = Regex(
        """\.(?:m3u8|mp4|mpd|mkv|webm)(?:$|[?#])""",
        RegexOption.IGNORE_CASE
    )

    private val PLAYER_HOST_HINTS = listOf(
        "dood", "d0o", "ds2play", "doodstream",
        "mixdrop", "mxdrop",
        "streamtape", "strtape",
        "filemoon", "filemoon.sx", "filemoon.to",
        "voe", "voe.sx", "voe-unblock", "voeunblock",
        "streamwish", "strwish", "wishembed", "wishfast",
        "streamhide", "hideload", "streamhide.to",
        "embedrise", "embedsito", "embedsito.com", "streamlare",
        "vidhide", "vidhidepro", "doodstream.com", "dood.wf",
        "player4u", "upns", "upstream", "nmoe", "moonplayer",
        "swishsrv", "hlswish", "goodstream", "vimeos", "vidsrc",
        "2embed", "multiembed", "superembed", "embed.su", "vidsrc.to",
        "vidsrc.me", "vidsrc.xyz", "vidsrc.cc", "moviesapi", "warez",
        "fembed", "fembed.com", "fembed.net", "vidsrc.in", "vidsrc.dev",
        "lulustream", "luluvdo", "hgcloud", "hglink", "streamembed", "streamhls",
        "streamsb", "streamsilk", "streamm4u", "maxstream", "rabbitstream",
        "rapidvid", "myvidplay", "ok.ru", "okru", "dailymotion", "dai.ly",
        "vimeo.com", "gdriveplayer", "megacloud", "krakenfiles", "filegram",
        "filesim", "gofile.io", "fastream", "sendvid", "flaswish", "playerwish",
        "ds2video", "acefile", "asnwish", "awish", "dwish", "ewish", "mwish",
        "guccihide", "movhide", "obeywish", "jodwish", "hxfile", "flyfile",
        "streamsil", "shavetape", "hglink.to", "hgcloud.to"
    )

    private val TRACKER_HINTS = listOf(
        "google", "googleapis", "gstatic", "googletagmanager", "doubleclick",
        "googlesyndication", "googleadservices", "bing.com", "duckduckgo",
        "facebook", "fbcdn", "twitter", "x.com", "instagram", "tiktok",
        "youtube", "youtu.be", "w3.org", "schema.org", "cloudflareinsights",
        "jsdelivr", "cdnjs", "bootstrapcdn", "jquery", "fontawesome",
        "analytics", "gtag", "hotjar", "clarity.ms", "adservice", "adsystem",
        "taboola", "outbrain", "popads", "propellerads", "histats", "statcounter",
        "disqus", "gravatar", "wp.com", "w.org", "gmpg.org", "bing.net"
    )

    fun isDirectMedia(url: String): Boolean = MEDIA_REGEX.containsMatchIn(url)

    fun mediaFormat(url: String, type: ExtractorLinkType? = null): String {
        val lower = url.lowercase()
        return when {
            type == ExtractorLinkType.M3U8 -> "hls"
            type == ExtractorLinkType.DASH -> "dash"
            type == ExtractorLinkType.VIDEO -> "video"
            lower.contains(".m3u8") -> "hls"
            lower.contains(".mpd") -> "dash"
            lower.contains(".mp4") || lower.contains(".mkv") ||
                lower.contains(".webm") || lower.contains(".mov") -> "video"
            else -> ""
        }
    }

    fun hostOf(url: String): String = try {
        URI(url.trim()).host?.lowercase().orEmpty().removePrefix("www.")
    } catch (_: Exception) {
        Regex("""https?://([^/]+)""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1)?.lowercase()?.removePrefix("www.").orEmpty()
    }

    fun isKnownPlayerHost(url: String): Boolean {
        val host = hostOf(url)
        if (host.isBlank()) return false
        return PLAYER_HOST_HINTS.any { hint -> host == hint || host.contains(hint) } ||
            url.contains("/embed", true) || url.contains("/player", true) ||
            url.contains("/e/", true) || url.contains("/d/", true)
    }

    fun isTracker(url: String): Boolean {
        val host = hostOf(url)
        if (host.isBlank()) return true
        return TRACKER_HINTS.any { hint -> host.contains(hint) }
    }

    /**
     * Resolve an embed host URL into one or more playable links.
     * @param url embed URL found on a movie page (or a direct media URL)
     * @param referer the movie/detail page that contained the embed
     */
    suspend fun resolve(url: String, referer: String): List<AllPlayLink> {
        val clean = url.trim()
        if (clean.isBlank()) return emptyList()
        if (isDirectMedia(clean)) {
            return listOf(
                AllPlayLink(
                    sourceName = "Web · ${hostOf(clean).ifBlank { "CDN" }}",
                    label = "Direct ${qualityFromUrl(clean)}",
                    url = clean,
                    language = "",
                    quality = qualityFromUrl(clean),
                    headers = browserHeaders(referer),
                    referer = referer,
                    format = mediaFormat(clean)
                )
            )
        }
        if (isTracker(clean)) return emptyList()

        val out = ArrayList<AllPlayLink>()
        val subtitles = ArrayList<AllPlaySubtitle>()
        val got = try {
            loadExtractor(
                clean,
                referer.ifBlank { "https://www.google.com/" },
                { sub: SubtitleFile ->
                    if (sub.url.isNotBlank()) {
                        subtitles.add(
                            AllPlaySubtitle(
                                url = sub.url,
                                language = sub.lang.orEmpty(),
                                label = sub.lang.orEmpty()
                            )
                        )
                    }
                }
            ) { link: ExtractorLink ->
                val lang = guessLanguages(listOf(link.name, link.source).joinToString(" ")).firstOrNull().orEmpty()
                out.add(
                    AllPlayLink(
                        sourceName = "Web · ${hostOf(clean).ifBlank { link.source.ifBlank { "Player" } }}",
                        label = link.name.ifBlank { "Web player" },
                        url = link.url,
                        language = lang,
                        quality = if (link.quality > 0) "${link.quality}p" else qualityFromUrl(link.url),
                        headers = link.headers.orEmpty(),
                        referer = link.referer.ifBlank { referer },
                        subtitles = subtitles.toList(),
                        format = mediaFormat(link.url, link.type)
                    )
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw e
            false
        } catch (e: Exception) {
            Log.d("AllForU", "host resolver failed host=${hostOf(clean)}: ${e.message}")
            false
        }
        if (out.isNotEmpty()) return out.distinctBy { it.url }

        // MixDrop mirror fallback (some newly rotated domains are not yet in the
        // app's extractor table).  The page exposes MDCore.wurl / wurl.
        val host = hostOf(clean)
        if (host.contains("mixdrop", true) || clean.contains("mixdrop", true)) {
            try {
                out.addAll(resolveMixDrop(clean, referer).map { it.copy(subtitles = subtitles.toList()) })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        // Doodstream fallback using the public /d/ page + /pass_md5/ flow.
        // Works even when the app's extractor table has not caught up with a
        // newly rotated dood.* mirror.
        if (out.isEmpty() && (host.contains("dood", true) || clean.contains("dood", true))) {
            try {
                out.addAll(resolveDood(clean, referer).map { it.copy(subtitles = subtitles.toList()) })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        return out.distinctBy { it.url }
    }

    private suspend fun resolveDood(url: String, referer: String): List<AllPlayLink> {
        val pageUrl = url.replace("/e/", "/d/").replace("/f/", "/d/")
        val pageRes = app.get(
            pageUrl,
            headers = browserHeaders(referer),
            timeout = 12L
        )
        val html = pageRes.text
        val passPath = Regex("""/pass_md5/[^'"\s<>]+""", RegexOption.IGNORE_CASE)
            .find(html)?.value ?: return emptyList()
        val finalUrl = pageRes.url
        val origin = try {
            val uri = URI(finalUrl)
            "${uri.scheme}://${uri.host}"
        } catch (_: Exception) {
            val uri = URI(pageUrl)
            "${uri.scheme}://${uri.host}"
        }
        val passUrl = origin + passPath
        val passRes = app.get(
            passUrl,
            headers = browserHeaders(finalUrl),
            timeout = 12L
        )
        val baseDirect = passRes.text.trim()
        if (!baseDirect.startsWith("http://", true) && !baseDirect.startsWith("https://", true)) {
            return emptyList()
        }
        val token = passPath.substringAfterLast('/')
        val random = buildString {
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
            repeat(10) { append(alphabet[(Math.random() * alphabet.length).toInt()]) }
        }
        val direct = baseDirect + random + "?token=" + token
        val quality = Regex("""\d{3,4}[pP]""")
            .find(html.substringAfter("<title>", "").substringBefore("</title>", ""))
            ?.value?.lowercase() ?: qualityFromUrl(direct)
        return listOf(
            AllPlayLink(
                sourceName = "Web · Doodstream",
                label = "Doodstream · $quality",
                url = direct,
                language = "",
                quality = quality,
                headers = browserHeaders(url) + mapOf(
                    "Referer" to url,
                    "User-Agent" to browserHeaders(url)["User-Agent"].orEmpty()
                ),
                referer = url,
                format = mediaFormat(direct)
            )
        )
    }

    private suspend fun resolveMixDrop(url: String, referer: String): List<AllPlayLink> {
        val res = app.get(
            url,
            headers = browserHeaders(referer),
            timeout = 12L
        )
        val html = res.text
        val patterns = listOf(
            Regex("""MDCore\.wurl\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""\bwurl\s*[:=]\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""file\s*[:=]\s*["']([^"']+\.(?:mp4|m3u8)[^"']*)["']""", RegexOption.IGNORE_CASE)
        )
        val raw = patterns.firstNotNullOfOrNull { it.find(html)?.groupValues?.getOrNull(1) } ?: return emptyList()
        val media = normalizeUrl(raw, url) ?: return emptyList()
        val quality = qualityFromUrl(media)
        return listOf(
            AllPlayLink(
                sourceName = "Web · MixDrop",
                label = "MixDrop · $quality",
                url = media,
                language = "",
                quality = quality,
                headers = browserHeaders(referer) + mapOf("Referer" to url),
                referer = url,
                format = mediaFormat(media)
            )
        )
    }

    fun normalizeUrl(raw: String, base: String): String? {
        val value = raw.trim().replace("&amp;", "&")
            .trim('"', '\'', ' ', '\n', '\r', '\t')
        if (value.isBlank()) return null
        if (value.startsWith("javascript:", true) || value.startsWith("data:", true) ||
            value.startsWith("mailto:", true) || value.startsWith("#")
        ) return null
        val candidates = when {
            value.startsWith("//") -> listOf("https:$value", "http:$value")
            value.startsWith("http://", true) || value.startsWith("https://", true) -> listOf(value)
            else -> try {
                val baseUri = URI(base)
                val scheme = baseUri.scheme ?: "https"
                val host = baseUri.host
                if (host.isNullOrBlank()) listOf(value) else {
                    val prefix = "$scheme://$host"
                    if (value.startsWith("/")) listOf("$prefix$value", "$prefix/${value.trimStart('/')}")
                    else listOf("$prefix/$value")
                }
            } catch (_: Exception) {
                listOf(value)
            }
        }
        return candidates.firstOrNull { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }

    fun decodeRedirect(raw: String): String {
        val value = raw.trim()
        if (!value.startsWith("http", true)) return value
        val host = hostOf(value)
        if (host.contains("yahoo.", true) || value.contains("/RU=", true)) {
            val ru = Regex("""/RU=([^/]+)/""").find(value)?.groupValues?.getOrNull(1)
            if (ru != null) {
                return try {
                    URLDecoder.decode(ru, "UTF-8")
                } catch (_: Exception) {
                    value
                }
            }
        }
        val knownRedirectHost = host.contains("google.", true) || host.contains("bing.", true) ||
            host.contains("duckduckgo.", true) || host.endsWith("google.com") ||
            host.contains("yahoo.", true) || host.contains("brave.com", true) ||
            host.contains("startpage.com", true) || host.contains("ecosia.org", true) ||
            host.contains("qwant.com", true)
        if (!knownRedirectHost) return value
        return try {
            val uri = URI(value)
            val query = uri.rawQuery.orEmpty()
            val param = query.split('&').firstOrNull {
                it.startsWith("q=") || it.startsWith("u=") || it.startsWith("uddg=") ||
                    it.startsWith("url=") || it.startsWith("query=") || it.startsWith("target=")
            }
            if (param == null) value else {
                val encoded = param.substringAfter('=')
                var decoded = URLDecoder.decode(encoded, "UTF-8")
                // Bing occasionally wraps redirect targets with an "a1" prefix
                // before the base64 payload.
                if (!decoded.startsWith("http", true) && decoded.startsWith("a1")) {
                    val b64 = decoded.substring(2).replace('-', '+').replace('_', '/')
                    val padded = b64 + "=".repeat((4 - b64.length % 4) % 4)
                    decoded = try {
                        String(android.util.Base64.decode(padded, android.util.Base64.DEFAULT), Charsets.UTF_8)
                    } catch (_: Exception) {
                        decoded
                    }
                }
                if (decoded.startsWith("http", true)) decoded else value
            }
        } catch (_: Exception) {
            value
        }
    }

    fun browserHeaders(referer: String = ""): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] =
            "Mozilla/5.0 (Linux; Android 13; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        headers["Accept"] = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        headers["Accept-Language"] = "en-US,en;q=0.9,ta;q=0.8,es;q=0.7"
        if (referer.isNotBlank()) headers["Referer"] = referer
        return headers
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

    private fun guessLanguages(text: String): List<String> = AllPlayLanguages.detect(text).take(3)
}
