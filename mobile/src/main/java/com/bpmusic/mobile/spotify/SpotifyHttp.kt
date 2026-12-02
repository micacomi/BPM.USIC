package com.bpmusic.mobile.spotify

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** One answer from the Web API. Code 0 means no answer at all. */
class HttpResult(val code: Int, val body: String, val retryAfterSec: Long = 0) {

    val ok: Boolean get() = code in 200..299

    fun json(): JSONObject? = if (ok && body.isNotBlank()) runCatching { JSONObject(body) }.getOrNull() else null

    /** Spotify's own explanation, pulled out of its error envelope. */
    fun message(): String {
        if (ok) return ""
        val error = runCatching { JSONObject(body).optJSONObject("error") }.getOrNull()
        val text = error?.optString("message").orEmpty()
        val reason = error?.optString("reason").orEmpty().takeIf { it.isNotEmpty() && it != "UNKNOWN" }
        return listOfNotNull(text.takeIf { it.isNotEmpty() }, reason).joinToString(", ")
            .ifEmpty { body.take(160).replace('\n', ' ') }
    }
}

/**
 * The one place that talks HTTP to Spotify.
 *
 * There used to be three copies of this, in the player, the catalogue client
 * and the auth code, each handling errors slightly differently and one of
 * them not at all. Now every request gets the same treatment: a fresh token
 * if the old one was refused, a wait if Spotify says it is being asked too
 * often, and a line in [SpotifyLog] whenever the answer is not a success, so
 * a failure is never silent.
 */
class SpotifyHttp(private val auth: SpotifyAuth) {

    suspend fun get(path: String): HttpResult = send("GET", path, null)

    suspend fun send(method: String, path: String, body: String?): HttpResult = withContext(Dispatchers.IO) {
        var result = once(method, path, body)

        // A refused token is usually one that expired a moment early. Get a
        // new one and try exactly once more.
        if (result.code == 401 && auth.connected.value) {
            auth.invalidate()
            result = once(method, path, body)
        }

        // Rate limited: Spotify says how long to wait. Reads are worth
        // waiting for. Player commands are not, the player decides itself.
        var waits = 0
        while (result.code == 429 && method == "GET" && waits < MAX_RATE_WAITS) {
            waits++
            delay(result.retryAfterSec.coerceIn(1, 10) * 1000)
            result = once(method, path, body)
        }

        if (!result.ok) {
            SpotifyLog.add("$method ${shorten(path)} -> ${if (result.code == 0) "no answer" else result.code} ${result.message()}".trim())
        }
        result
    }

    private suspend fun once(method: String, path: String, body: String?): HttpResult {
        val token = auth.accessToken() ?: return HttpResult(401, "{\"error\":{\"message\":\"Not signed in to Spotify\"}}")
        val url = if (path.startsWith("http")) path else BASE + path
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                setRequestProperty("Authorization", "Bearer $token")
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
            }
            if (method != "GET") {
                val bytes = body?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
                connection.doOutput = true
                if (body != null) connection.setRequestProperty("Content-Type", "application/json")
                // A known length, even zero. Without it a bodiless PUT is
                // sent chunked, and Spotify answers 411.
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val retryAfter = connection.getHeaderField("Retry-After")?.toLongOrNull() ?: 2L
            HttpResult(code, text, retryAfter)
        } catch (e: Exception) {
            HttpResult(0, e.javaClass.simpleName + ": " + e.message.orEmpty())
        } finally {
            connection?.disconnect()
        }
    }

    /** Paths without the query string, so ids and uris do not flood the log. */
    private fun shorten(path: String): String =
        path.removePrefix(BASE).substringBefore('?').take(80)

    companion object {
        const val BASE = "https://api.spotify.com/v1"
        private const val TIMEOUT_MS = 12_000
        private const val MAX_RATE_WAITS = 2
    }
}
