package io.github.wellnoted.batchwise.web

import kotlinx.browser.window
import kotlinx.coroutines.await
import org.w3c.fetch.Headers
import org.w3c.fetch.RequestCredentials
import org.w3c.fetch.RequestInit
import org.w3c.fetch.SAME_ORIGIN

/** Same-origin `fetch`, so the session cookie goes along and nothing goes anywhere else. */
class FetchTransport : Transport {
    override suspend fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult {
        val h = Headers()
        headers.forEach { (k, v) -> h.append(k, v) }
        val init = RequestInit(method = method, headers = h, body = body, credentials = RequestCredentials.SAME_ORIGIN)
        val response = window.fetch(path, init).await()
        return HttpResult(response.status.toInt(), response.text().await())
    }
}
