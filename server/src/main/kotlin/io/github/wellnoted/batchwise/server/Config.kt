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
    /** Walmart.io affiliate credentials. All three are needed for product search; without them it's off. */
    val walmart: WalmartIoConfig? = null,
    /** Kroger Public API app credentials. Both the id and the secret are needed; without them Kroger is off. */
    val kroger: KrogerConfig? = null,
    /** Local agent CLIs the phone can chat with. Both are off unless a path is set. */
    val assistant: AssistantConfig = AssistantConfig(),
    /** The largest recipe photo the server will store. */
    val maxImageBytes: Int = DEFAULT_MAX_IMAGE_BYTES,
    /** Look barcodes up on Open Food Facts (only the barcode is sent). */
    val barcodeLookups: Boolean = true,
    /**
     * The tools `/mcp` offers, by name, or null for all of them. `mobile` stands for
     * the phone set that `/mcp/mobile` always serves. Fewer tools mean smaller
     * tool lists for every turn of a remote assistant.
     */
    val mcpTools: Set<String>? = null,
    /**
     * The public address OAuth clients (Gemini, claude.ai) reach, e.g.
     * `https://surface-studio.tailfdd689.ts.net`. Not [publicUrl]: on the NAS that's the
     * tailnet-only port 8443. Unset, the request's own host is used if it's in [allowedHosts].
     */
    val oauthBaseUrl: String? = null,
) {
    val dnsRebindingProtection: Boolean get() = "*" !in allowedHosts

    companion object {
        const val DEFAULT_MAX_IMAGE_BYTES = 8 * 1024 * 1024

        const val DEFAULT_PORT = 8484

        /** The port from `BATCHWISE_PORT`, or the default when it's unset or blank. A bad value fails with a clear message. */
        fun parsePort(raw: String?): Int {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return DEFAULT_PORT
            return text.toIntOrNull()?.takeIf { it in 1..65535 }
                ?: throw IllegalArgumentException("BATCHWISE_PORT must be a number from 1 to 65535, not '$text'")
        }

        fun fromEnv(env: Map<String, String> = System.getenv()) = Config(
            dataDir = Paths.get(env["BATCHWISE_DATA_DIR"] ?: "data"),
            host = env["BATCHWISE_HOST"] ?: "0.0.0.0",
            port = parsePort(env["BATCHWISE_PORT"]),
            allowedHosts = listOf("localhost", "127.0.0.1", "[::1]") +
                env["BATCHWISE_ALLOWED_HOSTS"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
            adminToken = env["BATCHWISE_ADMIN_TOKEN"]?.takeIf { it.isNotBlank() },
            allowPrivateFetch = env["BATCHWISE_ALLOW_PRIVATE_FETCH"].toBoolean(),
            foodsDb = env["BATCHWISE_FOODS_DB"]?.let { Paths.get(it) }
                ?: Paths.get(env["BATCHWISE_DATA_DIR"] ?: "data").resolve("foods.sqlite"),
            publicUrl = env["BATCHWISE_PUBLIC_URL"]?.takeIf { it.isNotBlank() }?.trimEnd('/'),
            serverName = env["BATCHWISE_NAME"]?.takeIf { it.isNotBlank() } ?: "BatchWise",
            walmart = WalmartIoConfig.fromEnv(env),
            kroger = KrogerConfig.fromEnv(env),
            assistant = AssistantConfig.fromEnv(env),
            maxImageBytes = env["BATCHWISE_MAX_IMAGE_BYTES"]?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_MAX_IMAGE_BYTES,
            barcodeLookups = env["BATCHWISE_BARCODE_LOOKUPS"]?.trim()?.lowercase() !in setOf("false", "off", "0", "no"),
            mcpTools = env["BATCHWISE_MCP_TOOLS"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet().takeIf { it.isNotEmpty() },
            oauthBaseUrl = parseOAuthBaseUrl(env["BATCHWISE_OAUTH_BASE_URL"]),
        )

        /** `BATCHWISE_OAUTH_BASE_URL`: an origin only (scheme, host, optional port), since `/mcp` and the OAuth paths hang off it. */
        fun parseOAuthBaseUrl(raw: String?): String? {
            val text = raw?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return null
            val uri = runCatching { java.net.URI(text) }.getOrNull()
            require(uri != null && uri.scheme in setOf("https", "http") && !uri.host.isNullOrEmpty() && uri.rawPath.isNullOrEmpty() && uri.rawQuery == null) {
                "BATCHWISE_OAUTH_BASE_URL must look like https://name.tailnet.ts.net, with no path, not '$text'"
            }
            return text
        }
    }
}

data class WalmartIoConfig(
    val consumerId: String,
    val keyVersion: String,
    /** Path to the PEM private key whose public half is uploaded to Walmart.io. */
    val privateKey: Path,
    /** Optional Impact publisher id, only needed for referral fees. */
    val publisherId: String? = null,
    /** Overridable for testing against a stub. */
    val apiBase: String = io.github.wellnoted.batchwise.core.cart.WalmartIoItems.API_BASE,
) {
    override fun toString() = "WalmartIoConfig(consumerId=$consumerId, keyVersion=$keyVersion, privateKey=$privateKey)"

    companion object {
        fun fromEnv(env: Map<String, String>): WalmartIoConfig? {
            val id = env["BATCHWISE_WALMART_CONSUMER_ID"]?.takeIf { it.isNotBlank() } ?: return null
            val version = env["BATCHWISE_WALMART_KEY_VERSION"]?.takeIf { it.isNotBlank() } ?: return null
            val key = env["BATCHWISE_WALMART_PRIVATE_KEY"]?.takeIf { it.isNotBlank() } ?: return null
            return WalmartIoConfig(
                id.trim(), version.trim(), Paths.get(key.trim()),
                env["BATCHWISE_WALMART_PUBLISHER_ID"]?.takeIf { it.isNotBlank() },
                env["BATCHWISE_WALMART_API_BASE"]?.takeIf { it.isNotBlank() } ?: io.github.wellnoted.batchwise.core.cart.WalmartIoItems.API_BASE,
            )
        }
    }
}

/**
 * A Kroger developer app (developer.kroger.com). The secret never leaves this class:
 * [toString] hides it and nothing logs it.
 */
data class KrogerConfig(
    val clientId: String,
    val clientSecret: String,
    /**
     * The OAuth redirect URI registered with the Kroger app, e.g.
     * `https://nas.tail1234.ts.net/api/kroger/callback`. Needed only for connecting an
     * account (adding to a cart). Defaults to `BATCHWISE_PUBLIC_URL` + `/api/kroger/callback`.
     */
    val redirectUri: String? = null,
    /** Overridable for testing against a stub. */
    val apiBase: String = io.github.wellnoted.batchwise.core.cart.KrogerApi.API_BASE,
) {
    override fun toString() = "KrogerConfig(clientId=$clientId, redirectUri=$redirectUri)"

    companion object {
        fun fromEnv(env: Map<String, String>): KrogerConfig? {
            val id = env["KROGER_CLIENT_ID"]?.takeIf { it.isNotBlank() } ?: return null
            val secret = env["KROGER_CLIENT_SECRET"]?.takeIf { it.isNotBlank() } ?: return null
            val redirect = env["KROGER_REDIRECT_URI"]?.takeIf { it.isNotBlank() }?.trim()
                ?: env["BATCHWISE_PUBLIC_URL"]?.takeIf { it.isNotBlank() }?.trim()?.trimEnd('/')?.plus("/api/kroger/callback")
            return KrogerConfig(
                id.trim(), secret.trim(), redirect,
                env["KROGER_API_BASE"]?.takeIf { it.isNotBlank() }?.trim() ?: io.github.wellnoted.batchwise.core.cart.KrogerApi.API_BASE,
            )
        }
    }
}

data class AssistantConfig(
    /** Path to the `claude` executable (Claude Code), or null to turn it off. */
    val claude: String? = null,
    /** Path to the `codex` executable, or null to turn it off. */
    val codex: String? = null,
    val timeoutSeconds: Long = 240,
    val claudeArgs: List<String> = emptyList(),
    val codexArgs: List<String> = emptyList(),
    /** The model a chat uses when the phone doesn't pick one. Null leaves it to the CLI's own default. */
    val claudeModel: String? = null,
    val codexModel: String? = null,
    /** Models offered in the phone's picker for Claude Code. Empty uses the CLI's aliases (opus, sonnet, haiku). */
    val claudeModels: List<String> = emptyList(),
) {
    companion object {
        fun fromEnv(env: Map<String, String>) = AssistantConfig(
            claude = env["BATCHWISE_ASSISTANT_CLAUDE"]?.takeIf { it.isNotBlank() }?.trim(),
            codex = env["BATCHWISE_ASSISTANT_CODEX"]?.takeIf { it.isNotBlank() }?.trim(),
            timeoutSeconds = env["BATCHWISE_ASSISTANT_TIMEOUT_SECONDS"]?.toLongOrNull()?.coerceIn(10, 1800) ?: 240,
            claudeArgs = env["BATCHWISE_ASSISTANT_CLAUDE_ARGS"].orEmpty().split(' ').filter { it.isNotBlank() },
            codexArgs = env["BATCHWISE_ASSISTANT_CODEX_ARGS"].orEmpty().split(' ').filter { it.isNotBlank() },
            claudeModel = env["BATCHWISE_ASSISTANT_CLAUDE_MODEL"]?.trim()?.takeIf { it.isNotEmpty() },
            codexModel = env["BATCHWISE_ASSISTANT_CODEX_MODEL"]?.trim()?.takeIf { it.isNotEmpty() },
            claudeModels = env["BATCHWISE_ASSISTANT_CLAUDE_MODELS"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
        )
    }
}
