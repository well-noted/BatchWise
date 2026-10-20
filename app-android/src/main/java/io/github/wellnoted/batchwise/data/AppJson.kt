package io.github.wellnoted.batchwise.data

import kotlinx.serialization.json.Json

/** The one Json instance for everything the app stores. Configured like the server's. */
val AppJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    classDiscriminator = "kind"
}
