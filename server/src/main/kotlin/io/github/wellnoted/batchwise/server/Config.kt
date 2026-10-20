package io.github.wellnoted.batchwise.server

import java.nio.file.Path
import java.nio.file.Paths

/** Server settings, read from environment variables so Docker and NAS setups need no config file. */
data class Config(
    val dataDir: Path,
    val host: String,
    val port: Int,
    /**
     * Host names clients may use to reach the server, e.g. `nas.tailnet-name.ts.net`.
     * MCP endpoints check the Host header against this list to block DNS
     * rebinding. `*` disables the check.
     */
    val allowedHosts: List<String>,
    /** A bootstrap admin token for the first device. Prefer `token create --admin`. */
    val adminToken: String?,
    /** Allow URL import from private addresses. Only for testing on a LAN. */
    val allowPrivateFetch: Boolean,
    /** The USDA database from tools/usda-builder. Optional: without it, only library foods can be matched. */
    val foodsDb: Path,
    /** The address phones use to reach this server, e.g. `https://nas.tail1234.ts.net`. Goes into pairing QR codes. */
    val publicUrl: String?,
    /** Shown on the phone when pairing. */
    val serverName: String,
) {
    val dnsRebindingProtection: Boolean get() = "*" !in allowedHosts

    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()) = Config(
            dataDir = Paths.get(env["BATCHWISE_DATA_DIR"] ?: "data"),
            host = env["BATCHWISE_HOST"] ?: "0.0.0.0",
            port = env["BATCHWISE_PORT"]?.toInt() ?: 8484,
            allowedHosts = listOf("localhost", "127.0.0.1", "[::1]") +
                env["BATCHWISE_ALLOWED_HOSTS"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
            adminToken = env["BATCHWISE_ADMIN_TOKEN"]?.takeIf { it.isNotBlank() },
            allowPrivateFetch = env["BATCHWISE_ALLOW_PRIVATE_FETCH"].toBoolean(),
            foodsDb = env["BATCHWISE_FOODS_DB"]?.let { Paths.get(it) }
                ?: Paths.get(env["BATCHWISE_DATA_DIR"] ?: "data").resolve("foods.sqlite"),
            publicUrl = env["BATCHWISE_PUBLIC_URL"]?.takeIf { it.isNotBlank() }?.trimEnd('/'),
            serverName = env["BATCHWISE_NAME"]?.takeIf { it.isNotBlank() } ?: "BatchWise",
        )
    }
}
