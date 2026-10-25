package io.github.wellnoted.batchwise.data

import android.net.Uri
import kotlinx.serialization.Serializable
import java.net.HttpURLConnection
import java.net.URL

// TODO(core): PairingOffer, PairRequest and PairedDevice mirror the server's Devices.kt. Moving them to core/state/SyncWire.kt would share them.

/** What a paired phone gets from `POST /api/pairing`: a one-use code inside a `batchwise://pair` URI. */
@Serializable
data class PairingOffer(val code: String, val uri: String, val serverUrl: String, val expiresAt: String, val qrSvg: String? = null)

@Serializable
data class PairRequest(val code: String, val deviceName: String)

@Serializable
data class PairedDevice(
    val token: String, val deviceId: String, val deviceName: String, val serverName: String,
    /** Set when the QR was made for a household member: this phone becomes theirs ([ThisPhone]). */
    val personId: String? = null,
    val personName: String? = null,
)

/** The parts of a `batchwise://pair?v=1&url=…&code=…&name=…` link. */
data class PairingLink(val serverUrl: String, val code: String, val serverName: String?)

object Pairing {
    fun parse(link: String): PairingLink? {
        val uri = runCatching { Uri.parse(link.trim()) }.getOrNull() ?: return null
        if (uri.scheme != "batchwise" || uri.host != "pair") return null
        val url = uri.getQueryParameter("url")?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return null
        val code = uri.getQueryParameter("code")?.takeIf { it.isNotBlank() } ?: return null
        return PairingLink(url.trimEnd('/'), code, uri.getQueryParameter("name"))
    }

    /** Redeems a pairing code (unauthenticated: the code is the credential) and saves the server and token. */
    fun redeem(store: Store, link: PairingLink, deviceName: String): PairedDevice {
        val body = AppJson.encodeToString(PairRequest.serializer(), PairRequest(link.code, deviceName))
        val c = URL(link.serverUrl + "/api/pair").openConnection() as HttpURLConnection
        val text = try {
            c.requestMethod = "POST"
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val t = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) throw SyncHttpException(code, "HTTP $code: ${t.take(200)}")
            t
        } finally {
            c.disconnect()
        }
        val paired = AppJson.decodeFromString(PairedDevice.serializer(), text)
        store.setMeta(SyncClient.META_URL, link.serverUrl)
        store.setMeta(SyncClient.META_TOKEN, paired.token)
        store.setMeta(SyncClient.META_DEVICE, paired.deviceId)
        link.serverName?.let { store.setMeta(META_SERVER_NAME, it) }
        paired.personId?.let { ThisPhone.set(store, it) }
        return paired
    }

    /** Asks the server for a pairing code another phone can scan. Needs this phone to be paired already. */
    fun offer(client: SyncClient, minutes: Int = 10): PairingOffer = client.createPairing(minutes)

    const val META_SERVER_NAME = "sync_server_name"
}
