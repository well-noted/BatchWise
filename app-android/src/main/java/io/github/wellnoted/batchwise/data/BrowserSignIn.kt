package io.github.wellnoted.batchwise.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.URLDecoder

// TODO(core): BrowserApprovalRequest and BrowserApprovalStatus mirror BrowserApproval and BrowserLoginStatus in the server's WebRoutes.kt.

/** The parts of a `batchwise://browser?v=1&url=…&id=…&code=…` link, shown on the web app's sign-in page. */
data class BrowserLink(val serverUrl: String, val loginId: String, val code: String)

@Serializable
data class BrowserApprovalRequest(val code: String, val personId: String? = null, val household: Boolean = false)

@Serializable
data class BrowserApprovalStatus(val status: String)

/** Who the browser signs in as: a household member's profile, or the household with none. */
sealed interface BrowserProfile {
    data class Member(val personId: String) : BrowserProfile
    data object Household : BrowserProfile
}

/**
 * A phone approving a browser that shows a sign-in QR (docs/WEB_APP_PLAN.md §6).
 * The phone only ever calls its own server with its own token: a QR from
 * another server is refused, so the token never goes anywhere it shouldn't.
 */
object BrowserSignIn {
    /** Pure Kotlin, not android.net.Uri, so the unit tests can run it. */
    fun parse(link: String): BrowserLink? {
        val uri = runCatching { URI(link.trim()) }.getOrNull() ?: return null
        if (uri.scheme != "batchwise" || uri.host != "browser") return null
        val query = uri.rawQuery?.split('&').orEmpty().mapNotNull { part ->
            val (k, v) = part.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            runCatching { URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8") }.getOrNull()
        }.toMap()
        val url = query["url"]?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return null
        val id = query["id"]?.takeIf { it.isNotBlank() } ?: return null
        val code = query["code"]?.takeIf { it.isNotBlank() } ?: return null
        return BrowserLink(url.trimEnd('/'), id, code)
    }

    /**
     * Whether [qrUrl] names the same server as [pairedUrl], this phone's server address.
     * Scheme, host and port must match (default ports filled in) and so must any path
     * prefix, ignoring a trailing slash or `/api`. http and https count as different.
     */
    fun sameServer(qrUrl: String, pairedUrl: String): Boolean {
        val a = origin(qrUrl) ?: return false
        val b = origin(pairedUrl) ?: return false
        return a == b
    }

    private fun origin(url: String): String? {
        val u = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val scheme = u.scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return null
        val host = u.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val port = if (u.port != -1) u.port else if (scheme == "https") 443 else 80
        val path = u.path.orEmpty().trimEnd('/').removeSuffix("/api").trimEnd('/')
        return "$scheme://$host:$port$path"
    }

    /**
     * Approves the browser through [transport] (this phone's own server and token). Returns
     * the person the browser was signed in as, or null for the household. Throws
     * [BrowserSignInException] with the server's own words when it says no.
     */
    fun approve(transport: SyncTransport, link: BrowserLink, profile: BrowserProfile): String? {
        val req = when (profile) {
            is BrowserProfile.Member -> BrowserApprovalRequest(link.code, personId = profile.personId)
            BrowserProfile.Household -> BrowserApprovalRequest(link.code, household = true)
        }
        val text = try {
            transport.post("/web/login/${enc(link.loginId)}/approve", AppJson.encodeToString(BrowserApprovalRequest.serializer(), req))
        } catch (e: SyncHttpException) {
            throw BrowserSignInException(errorMessage(e.code, e.message.orEmpty()), e)
        }
        val status = AppJson.decodeFromString(BrowserApprovalStatus.serializer(), text).status
        return status.removePrefix("approved").removePrefix(":").ifBlank { null }
    }

    /** What to tell the person: the server's `{"error":"…"}` when there is one, else a plain line for the status. */
    internal fun errorMessage(code: Int, message: String): String {
        val body = message.substringAfter(": ", "")
        val said = runCatching { AppJson.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()?.takeIf { it.isNotBlank() }
        return said?.replaceFirstChar { it.uppercase() }?.let { if (it.endsWith('.')) it else "$it." } ?: when (code) {
            401 -> "The server didn't accept this phone's token. Reconnect it in Server sync."
            403 -> "This phone's token can't sign in browsers. It needs a device token."
            404 -> "That sign-in has gone. Reload the sign-in page and scan again."
            429 -> "Too many tries. Wait a minute and scan again."
            else -> "The server said no (HTTP $code)."
        }
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

class BrowserSignInException(message: String, cause: Throwable? = null) : Exception(message, cause)
