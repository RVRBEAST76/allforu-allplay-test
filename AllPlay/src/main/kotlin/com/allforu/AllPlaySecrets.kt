package com.allforu

import android.util.Base64

/**
 * Built-in metadata credentials.  AllPlay users never see or enter an API key.
 */
object AllPlaySecrets {
    val tmdbApiKey: String by lazy {
        String(
            Base64.decode("MGZiNDY1OGY4NzIwNDExNDIyNTUzZTFjZDUwYzE3NDk=", Base64.NO_WRAP),
            Charsets.UTF_8
        )
    }
}
