package io.github.wellnoted.batchwise.server.web

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.prepareGet
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.isSuccess
import io.ktor.http.URLBuilder
import io.ktor.http.takeFrom
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

class FetchRefusedException(message: String) : RuntimeException(message)

/**
 * Fetches recipe pages for URL import. The server usually sits on a home
 * network, so a URL supplied by an agent must never reach the LAN, the
 * tailnet, or the server itself. Every hop, redirects included, is resolved
 * and checked against private, loopback, link-local and CGNAT ranges.
 */
open class PageFetcher(
    private val allowPrivate: Boolean = false,
    private val maxBytes: Int = 5 * 1024 * 1024,
    private val maxRedirects: Int = 5,
) : AutoCloseable {
    private val client = HttpClient(CIO) {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) { requestTimeoutMillis = 20_000; connectTimeoutMillis = 10_000 }
    }

    suspend fun fetch(url: String): String =
        get(url, "text/html,application/xhtml+xml", maxBytes, "page").decodeToString()

    /** A picture from [url], at most [limit] bytes. Same address checks as a page, redirects included. */
    open suspend fun fetchImage(url: String, limit: Int): ByteArray =
        get(url, "image/jpeg,image/png,image/webp", limit, "image")

    private suspend fun get(url: String, accept: String, limit: Int, what: String): ByteArray {
        var current = Url(url)
        repeat(maxRedirects + 1) {
            check(current)
            // prepareGet streams the body, so the size cap applies before the page is buffered.
            // The block yields either the page body or the next URL to follow.
            val (body, next) = client.prepareGet(current) {
                header(HttpHeaders.UserAgent, "BatchWise/0.1 (+recipe import)")
                header(HttpHeaders.Accept, accept)
            }.execute<Pair<ByteArray?, Url?>> { response ->
                if (response.status.value in 300..399) {
                    val location = response.headers[HttpHeaders.Location] ?: throw FetchRefusedException("redirect without Location")
                    return@execute null to URLBuilder(current).takeFrom(location).build()
                }
                if (!response.status.isSuccess()) throw FetchRefusedException("HTTP ${response.status.value} from ${current.host}")
                val bytes = response.bodyAsChannel().readRemaining(limit + 1L).readByteArray()
                if (bytes.size > limit) throw FetchRefusedException("$what is larger than ${limit / 1024} KB")
                bytes to null
            }
            if (body != null) return body
            current = next!!
        }
        throw FetchRefusedException("too many redirects")
    }

    private fun check(url: Url) {
        if (url.protocol.name !in setOf("http", "https")) throw FetchRefusedException("only http(s) URLs can be imported")
        if (allowPrivate) return
        val addresses = runCatching { InetAddress.getAllByName(url.host).toList() }
            .getOrElse { throw FetchRefusedException("cannot resolve ${url.host}") }
        addresses.firstOrNull(::isPrivate)?.let {
            throw FetchRefusedException("refusing to fetch ${url.host}: it resolves to a private address (${it.hostAddress})")
        }
    }

    override fun close() = client.close()

    companion object {
        fun isPrivate(a: InetAddress): Boolean {
            if (a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress || a.isMulticastAddress) return true
            val b = a.address
            return when (a) {
                // 100.64.0.0/10 is carrier-grade NAT, which is also where Tailscale addresses live.
                is Inet4Address -> (b[0].toInt() and 0xFF) == 100 && (b[1].toInt() and 0xC0) == 64 ||
                    (b[0].toInt() and 0xFF) == 0
                // fc00::/7 unique local
                is Inet6Address -> (b[0].toInt() and 0xFE) == 0xFC
                else -> false
            }
        }
    }
}
