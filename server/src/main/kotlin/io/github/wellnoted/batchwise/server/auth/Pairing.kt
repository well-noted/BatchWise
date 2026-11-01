package io.github.wellnoted.batchwise.server.auth

import kotlinx.serialization.Serializable
import java.net.URLEncoder

/**
 * A one-time code that lets a new phone obtain its own device token by
 * scanning a QR code. The secret appears only in the QR, and only its hash is
 * stored. A code expires after a few minutes and works once.
 */
@Serializable
data class PairingCode(
    val id: String,
    val hash: String,
    val createdAt: String,
    val expiresAt: String,
    val createdBy: String,
    val usedAt: String? = null,
    /** The device token issued with this code. */
    val tokenId: String? = null,
    /** The household member this invite is for, so the new phone knows who "me" is. */
    val personId: String? = null,
    /** A short typed code for signing in a browser (`pair --browser`). Only `/api/web/session` takes these. */
    val forBrowser: Boolean = false,
)

/**
 * A browser waiting to be signed in by a phone that scans its QR code (or by
 * `pair --approve`). [codeHash] is the short code in the QR, which the approver
 * must send back; [secretHash] is held by the browser alone (an HttpOnly cookie),
 * so only the browser that started the sign-in can collect the device token.
 */
@Serializable
data class BrowserLogin(
    val id: String,
    val codeHash: String,
    val secretHash: String,
    val deviceName: String,
    val createdAt: String,
    val expiresAt: String,
    val approvedAt: String? = null,
    val approvedBy: String? = null,
    /** The profile the browser signs in as. Null is the household without a profile. */
    val personId: String? = null,
)

object Pairing {
    /**
     * The QR payload. Apps register the `batchwise` scheme, and anything else
     * can read the same parameters:
     * `batchwise://pair?v=1&url=<server base url>&code=<secret>&name=<server name>`,
     * plus `&person=<person id>` when the invite is for a household member.
     */
    fun uri(serverUrl: String, code: String, serverName: String, personId: String? = null): String =
        "batchwise://pair?v=1&url=${enc(serverUrl.trimEnd('/'))}&code=${enc(code)}&name=${enc(serverName)}" +
            personId?.let { "&person=${enc(it)}" }.orEmpty()

    fun newCode(): String = "bwp_" + Tokens.generate().removePrefix("bw_")

    /**
     * The QR a browser shows for a phone to scan:
     * `batchwise://browser?v=1&url=<server base url>&id=<login id>&code=<short code>`.
     */
    fun browserUri(serverUrl: String, loginId: String, code: String): String =
        "batchwise://browser?v=1&url=${enc(serverUrl.trimEnd('/'))}&id=${enc(loginId)}&code=${enc(code)}"

    private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
}
