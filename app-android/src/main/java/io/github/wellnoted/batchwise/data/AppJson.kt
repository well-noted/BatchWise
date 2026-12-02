package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.state.ChangeJson
import kotlinx.serialization.json.Json

/**
 * The one Json instance for everything the app stores. Configured like the server's, plus [ChangeJson]: a
 * change of a kind this build doesn't know (from a newer server) reads as an Unknown change instead of
 * failing, in the sync feed and in this phone's own stored batches alike, and goes back out unchanged.
 */
val AppJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    classDiscriminator = "kind"
    serializersModule = ChangeJson.module
}
