package io.github.wellnoted.batchwise.web

import kotlinx.browser.window
import kotlinx.coroutines.await
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.w3c.fetch.Headers
import org.w3c.fetch.RequestCredentials
import org.w3c.fetch.RequestInit
import org.w3c.fetch.SAME_ORIGIN

/**
 * Uploads a photo the person picked as a recipe's photo. The bytes go as they are;
 * the server checks them, hashes them and stores them (POST /api/recipes/{id}/photo).
 */
suspend fun uploadRecipePhoto(recipeId: String, file: org.w3c.files.File) = uploadPhoto("/api/recipes/${BatchWiseApi.enc(recipeId)}/photo", file)

/** The same for an inventory item's own photo. */
suspend fun uploadItemPhoto(itemId: String, file: org.w3c.files.File) = uploadPhoto("/api/inventory/${BatchWiseApi.enc(itemId)}/photo", file)

private suspend fun uploadPhoto(path: String, file: org.w3c.files.File) {
    val h = Headers()
    h.append("Content-Type", file.type.ifEmpty { "image/jpeg" })
    h.append(BatchWiseApi.CSRF_HEADER, "1")
    val response = window.fetch(path, RequestInit(method = "POST", headers = h, body = file, credentials = RequestCredentials.SAME_ORIGIN)).await()
    if (!response.ok) {
        val text = response.text().await()
        val message = runCatching { WebJson.parseToJsonElement(text).jsonObject["error"]!!.jsonPrimitive.content }
            .getOrDefault("the photo wasn't saved (${response.status})")
        throw ApiException(response.status.toInt(), message)
    }
}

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
