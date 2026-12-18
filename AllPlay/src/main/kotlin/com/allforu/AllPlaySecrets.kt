package com.allforu

import android.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/**
 * Built-in metadata credentials.  AllPlay users never see or enter an API key.
 *
 * Both a v4 Read Access Token (JWT, first choice) and a v3 API key (fallback)
 * are embedded, encoded, from the AllForU project credentials.  If TMDB ever
 * revokes one credential the client automatically rotates to the next one.
 */
object AllPlaySecrets {
    private val ENCODED = listOf(
        "ZXlKaGJHY2lPaUpJVXpJMU5pSjkuZXlKaGRXUWlPaUkxTnpsa1pXWXlaRFk1WldGbE5EazRaakppT1RJNE1UZ3lORGRqTTJWaU1DSXNJbk4xWWlJNklqWTJNamRtTUdKbE5qSm1Nek0xTURFMFltUTROVEZtTWlJc0luTmpiM0JsY3lJNld5SmhjR2xmY21WaFpDSmRMQ0oyWlhKemFXOXVJam94ZlEuaDNLcFB2a2lhejh1TnoxYm50QUtxc1ByeEdfNFVVV2FZM2tZTUU2TjZtOA==",
        "M2ZkMmJlNmYwYzcwYTJhNTk4ZjA4NGRkZmI3NTQ4N2M="
    )

    val tmdbCredentials: List<String> by lazy {
        ENCODED.map { encoded ->
            String(Base64.decode(encoded, Base64.NO_WRAP), Charsets.UTF_8)
        }.filter { it.isNotBlank() }
    }

    /** Backwards-compatible first credential. */
    val tmdbApiKey: String
        get() = tmdbCredentials.first()

    internal val preferredCredential = AtomicInteger(0)
}
