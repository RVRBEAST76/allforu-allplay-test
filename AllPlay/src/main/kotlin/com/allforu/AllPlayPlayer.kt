package com.allforu

import android.app.Activity
import android.content.Intent
import android.net.Uri
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.ui.player.ExtractorUri
import com.lagradost.cloudstream3.ui.player.GeneratorPlayer
import com.lagradost.cloudstream3.ui.player.NoVideoGenerator
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import java.net.URLEncoder

/**
 * Opens the real CloudStream player for an AllPlay direct link.
 *
 * The player receives a custom VideoGenerator so HTTP headers such as
 * Referer / User-Agent are kept (needed by the MovieBox CDN).  If the
 * internal navigation ever changes between CloudStream versions, fall back
 * to CloudStream's public cloudstreamplayer:// deep link.
 */
object AllPlayPlayer {
    fun play(act: Activity, link: AllPlayLink, title: String) {
        val extractor = buildExtractor(link)
        try {
            val generator = AllPlayVideoGenerator(listOf(extractor))
            val args = GeneratorPlayer.newInstance(generator, 0, hashMapOf())
            val helperClass = Class.forName("com.lagradost.cloudstream3.utils.UIHelper")
            val helper = helperClass.getField("INSTANCE").get(null)
            val navClass = Class.forName("androidx.navigation.NavOptions")
            val navigate = helperClass.getMethod(
                "navigate",
                Activity::class.java,
                Int::class.javaPrimitiveType,
                android.os.Bundle::class.java,
                navClass
            )
            navigate.invoke(helper, act, R.id.global_to_navigation_player, args, null)
            return
        } catch (_: Throwable) {
        }
        try {
            val deep = "cloudstreamplayer://" +
                URLEncoder.encode(link.url, "UTF-8") +
                "?name=" + URLEncoder.encode(title.ifBlank { "AllPlay" }, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(deep)).apply {
                setClassName(act.packageName, "com.lagradost.cloudstream3.MainActivity")
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            act.startActivity(intent)
        } catch (_: Throwable) {
            try {
                act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url)))
            } catch (_: Throwable) {
            }
        }
    }

    private fun buildExtractor(link: AllPlayLink): ExtractorLink {
        val type = when {
            link.format.equals("hls", true) || link.url.contains(".m3u8", true) -> ExtractorLinkType.M3U8
            link.format.equals("dash", true) || link.url.contains(".mpd", true) -> ExtractorLinkType.DASH
            else -> ExtractorLinkType.VIDEO
        }
        val source = link.sourceName.ifBlank { "AllPlay" }
        return runBlocking {
            newExtractorLink(source, link.label.ifBlank { source }, link.url, type) {
                this.quality = parseQuality(link.quality)
                if (link.headers.isNotEmpty()) this.headers = link.headers
                if (link.referer.isNotBlank()) this.referer = link.referer
            }
        }
    }

    private fun parseQuality(value: String): Int =
        Regex("(\\d{3,4})").find(value)?.groupValues?.get(1)?.toIntOrNull() ?: 0
}

private class AllPlayVideoGenerator(
    private val links: List<ExtractorLink>
) : NoVideoGenerator(1) {
    override suspend fun generateLinks(
        clearCache: Boolean,
        sourceTypes: Set<ExtractorLinkType>,
        callback: (Pair<ExtractorLink?, ExtractorUri?>) -> Unit,
        subtitleCallback: (SubtitleData) -> Unit,
        offset: Int,
        isCasting: Boolean
    ): Boolean {
        for (link in links) {
            if (link.url.isBlank()) continue
            val uri = ExtractorUri(
                Uri.parse(link.url),
                link.name,
                null,
                null,
                link.name,
                null,
                null,
                null,
                null,
                null,
                TvType.Movie
            )
            callback(link to uri)
        }
        return links.isNotEmpty()
    }
}
