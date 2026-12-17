package com.allforu

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.util.Base64

object MboxCrypto {
    private val KEY = Base64.getDecoder().decode(
        Base64.getDecoder().decode("NzZpUmwwN3MweFNOOWpxbUVXQXQ3OUVCSlp1bElRSXNWNjRGWnIyTw==")
            .toString(Charsets.ISO_8859_1)
    )

    fun md5Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    fun md5Hex(s: String): String = md5Hex(s.toByteArray(Charsets.UTF_8))

    fun randomHex(len: Int): String {
        val chars = "0123456789abcdef"
        val rnd = java.security.SecureRandom()
        return buildString { repeat(len) { append(chars[rnd.nextInt(16)]) } }
    }

    private fun canonical(method: String, accept: String, ctype: String, url: String, body: String?, ts: Long): String {
        val u = java.net.URI(url)
        val path = u.path.ifEmpty { "/" }
        val rawQuery = u.rawQuery ?: ""
        val params = sortedMapOf<String, MutableList<String>>()
        rawQuery.split('&').filter { it.isNotEmpty() }.forEach { part ->
            val i = part.indexOf('=')
            val rawK = if (i >= 0) part.substring(0, i) else part
            val rawV = if (i >= 0) part.substring(i + 1) else ""
            // The official client canonicalizes DECODED query pairs (url::query_pairs),
            // so percent-encoded params (e.g. failUrl=) must be decoded before signing.
            val k = java.net.URLDecoder.decode(rawK, "UTF-8")
            val v = java.net.URLDecoder.decode(rawV, "UTF-8")
            params.getOrPut(k) { mutableListOf() }.add(v)
        }
        val query = params.entries.flatMap { (k, vs) -> vs.map { "$k=$it" } }.joinToString("&")
        val canonicalUrl = if (query.isNotEmpty()) "$path?$query" else path
        var bodyLength = ""
        var bodyHash = ""
        if (body != null) {
            val raw = body.toByteArray(Charsets.UTF_8)
            bodyLength = raw.size.toString()
            bodyHash = md5Hex(if (raw.size > 102400) raw.copyOfRange(0, 102400) else raw)
        }
        return buildString {
            append(method.uppercase()).append('\n')
            append(accept).append('\n')
            append(ctype).append('\n')
            append(bodyLength).append('\n')
            append(ts).append('\n')
            append(bodyHash).append('\n')
            append(canonicalUrl)
        }
    }

    fun generateXClientToken(): String {
        val ts = System.currentTimeMillis().toString()
        return ts + "," + md5Hex(ts.reversed())
    }

    fun generateXTrSignature(method: String, accept: String, ctype: String, url: String, body: String?): String {
        val ts = System.currentTimeMillis()
        val message = canonical(method, accept, ctype, url, body, ts).toByteArray(Charsets.UTF_8)
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(KEY, "HmacMD5"))
        val sig = mac.doFinal(message)
        return "$ts|2|${Base64.getEncoder().encodeToString(sig)}"
    }
}
