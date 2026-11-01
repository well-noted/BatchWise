package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.server.auth.QrText
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.core.cart.PriceProvider
import io.github.wellnoted.batchwise.server.foods.ChainedLookup
import io.github.wellnoted.batchwise.server.foods.OpenFoodFactsLookup
import io.github.wellnoted.batchwise.server.foods.UpcItemDbLookup
import io.github.wellnoted.batchwise.server.foods.UsdaDatabase
import io.github.wellnoted.batchwise.server.prices.KrogerService
import io.github.wellnoted.batchwise.server.prices.WalmartIoProvider
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.server.cio.CIO
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.runBlocking
import java.time.Instant
import java.util.UUID
import kotlin.system.exitProcess

private const val USAGE = """
batchwise-server [command]

  serve                                  Run the server (default)
  token create --name NAME [--admin] [--scope domain=access ...]
                                         Create an access token. Domains: recipes, plan, inventory, household,
                                         lists, all. Access: none, read, propose, direct. Default for agents:
                                         all=propose. --admin is for the household's own devices.
  token list                             List tokens (never shows the secrets)
  token revoke ID                        Revoke a token
  health                                 Ask the server on this machine's BATCHWISE_PORT if it is up (exit 0 if so). For container health checks.
  pair [--url URL] [--minutes N] [--person NAME|ID] [--invert] [--ascii] [--svg FILE]
                                         Show a QR code that pairs a phone with this server. It works once and
                                         expires after N minutes (default 10). URL is how phones reach the server
                                         (default BATCHWISE_PUBLIC_URL). --person makes it an invite for that
                                         household member. --invert suits light-on-dark terminals,
                                         --ascii suits consoles without Unicode, and --svg also writes an image.
  pair --browser [--person NAME|ID] [--minutes N]
                                         Print a one-time code to type on a browser's sign-in page (the web app at
                                         /app/). With --person the browser signs in as that member's profile;
                                         without, for the household.
  pair --approve CODE [--person NAME|ID | --household]
                                         Approve the browser showing CODE under its QR, as a phone would by
                                         scanning it. It signs in for the household unless --person is given.
  oauth code [--minutes N]               Print a one-time code to type on the sign-in page when linking an app
                                         such as Gemini or claude.ai. It works once and expires after N minutes
                                         (default 10, at most 60).
  oauth clients                          List apps registered through OAuth and whether they're linked
  oauth revoke CLIENT                    Remove a registered app (by id or name) and revoke its tokens

Environment: BATCHWISE_DATA_DIR (./data), BATCHWISE_HOST (0.0.0.0), BATCHWISE_PORT (8484),
             BATCHWISE_ALLOWED_HOSTS (extra Host names, e.g. your Tailscale name; * disables the check),
             BATCHWISE_ADMIN_TOKEN (optional bootstrap token),
             BATCHWISE_FOODS_DB (USDA foods.sqlite; default <data dir>/foods.sqlite),
             BATCHWISE_PUBLIC_URL (e.g. https://nas.tail1234.ts.net, used in pairing QR codes),
             BATCHWISE_OAUTH_BASE_URL (the public https origin OAuth clients reach, e.g. https://batchwise.tail1234.ts.net),
             BATCHWISE_NAME (shown on the phone when pairing; default BatchWise),
             BATCHWISE_WALMART_CONSUMER_ID, BATCHWISE_WALMART_KEY_VERSION, BATCHWISE_WALMART_PRIVATE_KEY
             (PEM path) and optional BATCHWISE_WALMART_PUBLISHER_ID: Walmart.io product search,
             KROGER_CLIENT_ID, KROGER_CLIENT_SECRET and KROGER_REDIRECT_URI (default <public url>/api/kroger/callback):
             Kroger product search and cart (register an app at developer.kroger.com),
             BATCHWISE_ASSISTANT_CLAUDE / BATCHWISE_ASSISTANT_CODEX (paths to the CLIs): phone chat with a local agent
"""

fun main(args: Array<String>) {
    val config = try {
        Config.fromEnv()
    } catch (e: IllegalArgumentException) {
        System.err.println(e.message); exitProcess(2)
    }
    when (args.firstOrNull() ?: "serve") {
        "serve" -> serve(config)
        "health" -> exitProcess(if (healthy(config)) 0 else 1)
        "token" -> runBlocking { tokenCommand(config, args.drop(1)) }
        "pair" -> runBlocking { pairCommand(config, args.drop(1)) }
        "oauth" -> runBlocking { oauthCommand(config, args.drop(1)) }
        "-h", "--help", "help" -> println(USAGE.trim())
        else -> { System.err.println(USAGE.trim()); exitProcess(2) }
    }
}

private fun serve(config: Config) {
    val store = FileStore(config.dataDir)
    store.rotateAudit()?.let { r ->
        println("Audit log: moved ${r.archived} older changes to ${r.archive.fileName} (${r.bytesBefore / 1_048_576} MB down to ${r.bytesAfter / 1_048_576} MB). They can still be undone and synced.")
    }
    val usda = UsdaDatabase.open(config.foodsDb)
    if (usda != null) {
        println("USDA foods: ${usda.size} from ${config.foodsDb}")
    } else {
        System.err.println()
        System.err.println("WARNING: no food database at ${config.foodsDb.toAbsolutePath()}")
        System.err.println("         Foods linked to USDA can't be looked up, so recipes using them can't be portioned.")
        System.err.println("         Put foods.sqlite (from tools/usda-builder) in ${config.foodsDb.toAbsolutePath().parent} and restart.")
        System.err.println()
    }
    val providers = buildMap<String, PriceProvider> {
        config.walmart?.let { w ->
            val key = runCatching { WalmartIoProvider.loadKey(w.privateKey) }.getOrElse {
                System.err.println("Walmart.io product search is off: can't read the private key at ${w.privateKey} (${it.message})"); null
            }
            if (key != null) {
                put("walmart", WalmartIoProvider(w.consumerId, w.keyVersion, key, w.publisherId, w.apiBase))
                println("Walmart.io product search: on (consumer ${w.consumerId}, key version ${w.keyVersion})")
            }
        } ?: println("Walmart.io product search: off (set BATCHWISE_WALMART_CONSUMER_ID, _KEY_VERSION and _PRIVATE_KEY to enable)")
    }
    val kroger = config.kroger?.let { k ->
        KrogerService(k, KrogerService.stateFileIn(config.dataDir)).also {
            println("Kroger: on (client ${k.clientId}; " + (if (k.redirectUri != null) "account sign-in redirect ${k.redirectUri}" else "no KROGER_REDIRECT_URI, so adding to a cart can't be connected") + ")")
        }
    } ?: run { println("Kroger: off (set KROGER_CLIENT_ID and KROGER_CLIENT_SECRET to enable)"); null }
    val allProviders = if (kroger != null) providers + ("kroger" to kroger) else providers
    val lookups = if (config.barcodeLookups) ChainedLookup(listOf(OpenFoodFactsLookup(), UpcItemDbLookup())) else null
    println("Barcode lookups: " + if (lookups != null) "Open Food Facts, then UPCitemdb" else "off")
    val service = BatchWiseService(store, usda, allProviders, serverZone = java.time.ZoneId.systemDefault(), foodsDbPath = config.foodsDb, products = lookups, kroger = kroger)
    kotlinx.coroutines.runBlocking { service.migrateInventory() }?.let { println("Inventory: ${it.changes.size} items brought up to date (undoable: ${it.id})") }
    val fetcher = PageFetcher(allowPrivate = config.allowPrivateFetch)
    if (store.tokens.isEmpty() && config.adminToken == null) {
        println("No devices yet. Pair your phone with:  batchwise-server pair --url <how your phone reaches this server>")
    }
    println("BatchWise server on http://${config.host}:${config.port}  (data: ${config.dataDir.toAbsolutePath()})")
    println("MCP endpoint: /mcp   REST: /api   Allowed hosts: ${config.allowedHosts.joinToString()}")
    val launchers = mutableListOf<String>()
    val assistant = io.github.wellnoted.batchwise.server.web.defaultAssistant(config) { launchers += it }
    println(
        if (assistant == null && launchers.isEmpty()) "Assistant bridge: off (set BATCHWISE_ASSISTANT_CLAUDE and/or BATCHWISE_ASSISTANT_CODEX to enable)"
        else "Assistant bridge: " + (assistant?.describe() ?: "off"),
    )
    launchers.forEach { println("  $it") }
    val server = embeddedServer(
        CIO,
        configure = {
            connector { port = config.port; host = config.host }
            // Assistant turns can take minutes; don't drop the phone's connection meanwhile.
            connectionIdleTimeoutSeconds = (config.assistant.timeoutSeconds + 60).toInt()
        },
    ) {
        batchWiseModule(service, config, fetcher, assistant)
    }
    // SIGTERM (docker stop, TrueNAS) lets in-flight requests finish. Every change is written to disk before it is
    // answered, so there is nothing else to flush.
    Runtime.getRuntime().addShutdownHook(Thread({
        println("Shutting down: finishing requests in flight")
        server.stop(gracePeriodMillis = 1_000, timeoutMillis = 15_000)
        println("Stopped")
    }, "shutdown"))
    server.start(wait = true)
}

/** True when the server on this machine answers `/health` with 200. */
private fun healthy(config: Config): Boolean = runCatching {
    val c = java.net.URI("http://127.0.0.1:${config.port}/health").toURL().openConnection() as java.net.HttpURLConnection
    c.connectTimeout = 3_000; c.readTimeout = 3_000
    c.responseCode == 200
}.getOrDefault(false)

private suspend fun tokenCommand(config: Config, args: List<String>) {
    val store = FileStore(config.dataDir)
    when (args.firstOrNull()) {
        "create" -> {
            val name = args.valueAfter("--name") ?: run { System.err.println("--name is required"); exitProcess(2) }
            val admin = "--admin" in args
            val scopeSpecs = args.indices.filter { args[it] == "--scope" }.mapNotNull { args.getOrNull(it + 1) }
            val scopes = when {
                admin -> Tokens.parseScopes(listOf("all=direct"))
                scopeSpecs.isEmpty() -> Tokens.DEFAULT_AGENT_SCOPES
                else -> Tokens.parseScopes(scopeSpecs)
            }
            val token = Tokens.generate()
            val record = TokenRecord(UUID.randomUUID().toString().take(8), name, Tokens.hash(token), scopes, admin, Instant.now().toString())
            store.updateTokens { it + record }
            println("Created token ${record.id} for '$name'${if (admin) " (admin)" else ""}")
            println("Scopes: " + scopes.entries.joinToString { "${it.key.name.lowercase()}=${it.value.name.lowercase()}" })
            println()
            println(token)
            println()
            println("Store it now. It can't be shown again.")
        }
        "list" -> store.tokens.forEach { t ->
            println(
                "${t.id}  ${t.name.padEnd(20)} ${if (t.admin) "admin " else ""}${t.scopes.entries.joinToString { "${it.key.name.lowercase()}=${it.value.name.lowercase()}" }}  created ${t.createdAt}" +
                    t.expiresAt.let { if (it != null) "  expires $it" else "" } + t.resource.let { if (it != null) "  for $it" else "" },
            )
        }
        "revoke" -> {
            val id = args.getOrNull(1) ?: run { System.err.println("token revoke ID"); exitProcess(2) }
            val before = store.tokens.size
            store.updateTokens { list -> list.filterNot { it.id == id } }
            println(if (store.tokens.size < before) "Revoked $id" else "No token $id")
        }
        else -> { System.err.println(USAGE.trim()); exitProcess(2) }
    }
}

private suspend fun pairCommand(config: Config, args: List<String>) {
    if ("--browser" in args || "--approve" in args) return browserCommand(config, args)
    val url = args.valueAfter("--url") ?: config.publicUrl ?: run {
        System.err.println("Set BATCHWISE_PUBLIC_URL or pass --url, e.g. --url https://nas.tail1234.ts.net")
        exitProcess(2)
    }
    val minutes = args.valueAfter("--minutes")?.toLongOrNull() ?: 10
    val store = FileStore(config.dataDir)
    val person = args.valueAfter("--person")?.let { key ->
        val people = store.snapshot.data.household.people
        people.firstOrNull { it.id == key } ?: people.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: run {
            System.err.println("No household member '$key'. Members: ${people.joinToString { "${it.name} (${it.id})" }.ifEmpty { "none yet" }}")
            exitProcess(2)
        }
    }
    val offer = Devices(store).createPairing("cli", url, config.serverName, java.time.Duration.ofMinutes(minutes), person?.id)
    args.valueAfter("--svg")?.let { file ->
        java.nio.file.Files.writeString(java.nio.file.Paths.get(file), QrText.svg(offer.uri))
        println("QR code written to $file. Open it and scan it from the screen.")
    }
    println("Scan with the BatchWise app (Settings > Connect to server):")
    println()
    val invert = "--invert" in args
    println(if ("--ascii" in args) QrText.ascii(offer.uri, invert) else QrText.terminal(offer.uri, invert))
    println("Server:  ${offer.serverUrl}")
    person?.let { println("For:     ${it.name}") }
    println("Expires: ${offer.expiresAt} (works once)")
    println()
    println("Can't scan? Paste this link in the app instead:")
    println(offer.uri)
}

private suspend fun browserCommand(config: Config, args: List<String>) {
    val store = FileStore(config.dataDir)
    val person = args.valueAfter("--person")?.let { key ->
        val people = store.snapshot.data.household.people
        people.firstOrNull { it.id == key } ?: people.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: run {
            System.err.println("No household member '$key'. Members: ${people.joinToString { "${it.name} (${it.id})" }.ifEmpty { "none yet" }}")
            exitProcess(2)
        }
    }
    val signIn = BrowserSignIn(store)
    val approve = args.valueAfter("--approve")
    if (approve != null) {
        val login = try {
            signIn.approve("cli", null, approve, person?.id, null, household = person == null)
        } catch (e: IllegalArgumentException) {
            System.err.println(e.message); exitProcess(1)
        }
        println("Approved '${login.deviceName}'" + (person?.let { " as ${it.name}" } ?: " for the household") + ". It signs in within a few seconds.")
        return
    }
    val minutes = (args.valueAfter("--minutes")?.toLongOrNull() ?: 10).coerceIn(1, 60)
    val (code, expires) = signIn.createCode("cli", person?.id, java.time.Duration.ofMinutes(minutes))
    println("Type this on the browser's BatchWise sign-in page:")
    println()
    println("    $code")
    println()
    println((person?.let { "Signs in as ${it.name}. " } ?: "Signs in for the household. ") + "Expires: $expires (works once)")
    config.publicUrl?.let { println("Open: ${it.trimEnd('/')}/app/") }
}

private suspend fun oauthCommand(config: Config, args: List<String>) {
    val oauth = OAuthService(FileStore(config.dataDir))
    when (args.firstOrNull()) {
        "code" -> {
            val minutes = (args.valueAfter("--minutes")?.toLongOrNull() ?: 10).coerceIn(1, 60)
            val (code, expires) = oauth.createApprovalCode(java.time.Duration.ofMinutes(minutes))
            println("Type this on the BatchWise sign-in page:")
            println()
            println("    $code")
            println()
            println("Expires: $expires (works once)")
        }
        "clients" -> {
            val clients = oauth.clients()
            if (clients.isEmpty()) println("No OAuth apps registered yet.")
            clients.forEach { c ->
                val hosts = c.client.redirectUris.map { runCatching { java.net.URI(it).host }.getOrNull() ?: it }.distinct().joinToString()
                println("${c.client.id}  ${c.client.name.padEnd(20)} ${if (c.linked > 0) "linked (token ${c.tokenIds.joinToString()})" else "not linked"}  redirects to $hosts  registered ${c.client.createdAt}")
            }
        }
        "revoke" -> {
            val key = args.getOrNull(1) ?: run { System.err.println("oauth revoke CLIENT"); exitProcess(2) }
            val gone = oauth.revokeClient(key)
            if (gone.isEmpty()) println("No OAuth app $key") else gone.forEach { println("Removed ${it.id} (${it.name}) and revoked its tokens") }
        }
        else -> { System.err.println(USAGE.trim()); exitProcess(2) }
    }
}

private fun List<String>.valueAfter(flag: String) = indexOf(flag).takeIf { it >= 0 }?.let { getOrNull(it + 1) }
