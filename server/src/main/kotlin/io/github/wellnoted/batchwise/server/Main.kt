package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.foods.UsdaDatabase
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.server.cio.CIO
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

Environment: BATCHWISE_DATA_DIR (./data), BATCHWISE_HOST (0.0.0.0), BATCHWISE_PORT (8484),
             BATCHWISE_ALLOWED_HOSTS (extra Host names, e.g. your Tailscale name; * disables the check),
             BATCHWISE_ADMIN_TOKEN (optional bootstrap token),
             BATCHWISE_FOODS_DB (USDA foods.sqlite; default <data dir>/foods.sqlite)
"""

fun main(args: Array<String>) {
    val config = Config.fromEnv()
    when (args.firstOrNull() ?: "serve") {
        "serve" -> serve(config)
        "token" -> runBlocking { tokenCommand(config, args.drop(1)) }
        "-h", "--help", "help" -> println(USAGE.trim())
        else -> { System.err.println(USAGE.trim()); exitProcess(2) }
    }
}

private fun serve(config: Config) {
    val store = FileStore(config.dataDir)
    val usda = UsdaDatabase.open(config.foodsDb)
    println(if (usda != null) "USDA foods: ${usda.size} from ${config.foodsDb}" else "No USDA database at ${config.foodsDb}; ingredient matching uses library foods only")
    val service = BatchWiseService(store, usda)
    val fetcher = PageFetcher(allowPrivate = config.allowPrivateFetch)
    if (store.tokens.isEmpty() && config.adminToken == null) {
        println("No tokens yet. Create one for your phone with:  batchwise-server token create --name phone --admin")
    }
    println("BatchWise server on http://${config.host}:${config.port}  (data: ${config.dataDir.toAbsolutePath()})")
    println("MCP endpoint: /mcp   REST: /api   Allowed hosts: ${config.allowedHosts.joinToString()}")
    embeddedServer(CIO, host = config.host, port = config.port) {
        batchWiseModule(service, config, fetcher)
    }.start(wait = true)
}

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
            println("${t.id}  ${t.name.padEnd(20)} ${if (t.admin) "admin " else ""}${t.scopes.entries.joinToString { "${it.key.name.lowercase()}=${it.value.name.lowercase()}" }}  created ${t.createdAt}")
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

private fun List<String>.valueAfter(flag: String) = indexOf(flag).takeIf { it >= 0 }?.let { getOrNull(it + 1) }
