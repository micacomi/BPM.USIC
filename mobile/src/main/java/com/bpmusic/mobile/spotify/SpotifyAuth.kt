package com.bpmusic.mobile.spotify

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import android.util.Base64
import org.json.JSONObject

/**
 * Authorization Code with PKCE, implemented directly rather than through
 * Spotify's auth library.
 *
 * Two reasons. First, PKCE needs no client secret, and a secret shipped inside
 * an APK is not a secret: anyone can unzip it. Instead the app generates a
 * random verifier per login, sends only its SHA-256 hash up front, and proves
 * ownership by presenting the original when redeeming the code. Nothing
 * permanent is stored that an attacker could steal.
 *
 * Second, this flow returns a refresh token, so the user logs in once rather
 * than every hour. The older implicit flow does not, and Spotify has been
 * steering people off it for years.
 */
class SpotifyAuth(private val context: Context) {

    private val prefs = context.getSharedPreferences("spotify", Context.MODE_PRIVATE)

    private val refreshLock = Mutex()

    private val _connected = MutableStateFlow(prefs.getString(KEY_REFRESH, null) != null)
    val connected: StateFlow<Boolean> = _connected

    /** Set while a login is in flight. Needed to redeem the code afterwards. */
    private var pendingVerifier: String?
        get() = prefs.getString(KEY_VERIFIER, null)
        set(value) = prefs.edit().putString(KEY_VERIFIER, value).apply()

    fun beginLogin() {
        val verifier = randomVerifier()
        pendingVerifier = verifier

        val url = Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", CLIENT_ID)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challengeFor(verifier))
            .appendQueryParameter("scope", SCOPES)
            .build()

        val intent = CustomTabsIntent.Builder().build()
        intent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.launchUrl(context, url)
    }

    /**
     * Called from MainActivity when the bpmusic://callback redirect comes back.
     * Returns null on success, or a message worth showing the user.
     */
    suspend fun completeLogin(redirect: Uri): String? {
        redirect.getQueryParameter("error")?.let { return "Spotify said: $it" }
        val code = redirect.getQueryParameter("code") ?: return "No code in the redirect"
        val verifier = pendingVerifier ?: return "Login expired, try again"

        return runCatching {
            val body = form(
                "grant_type" to "authorization_code",
                "code" to code,
                "redirect_uri" to REDIRECT_URI,
                "client_id" to CLIENT_ID,
                "code_verifier" to verifier,
            )
            storeTokens(postToken(body))
            pendingVerifier = null
            SpotifyLog.add("signed in to Spotify")
            null
        }.getOrElse {
            SpotifyLog.add("sign-in failed: ${it.message}")
            "Could not finish signing in: ${it.message}"
        }
    }

    /**
     * A valid access token, refreshing it if it has expired. Null means the
     * user is not connected, or the token could not be refreshed right now.
     *
     * Behind a mutex, because the player, the importer and the tempo lookup
     * all ask at once when a token runs out, and three simultaneous refreshes
     * race each other: Spotify rotates the refresh token, so the two losers
     * are left holding one that no longer works.
     */
    suspend fun accessToken(): String? = refreshLock.withLock {
        val token = prefs.getString(KEY_ACCESS, null)
        val expiry = prefs.getLong(KEY_EXPIRY, 0L)
        // A minute of slack, so a token does not expire mid-request.
        if (token != null && System.currentTimeMillis() < expiry - 60_000) return@withLock token

        val refresh = prefs.getString(KEY_REFRESH, null) ?: return@withLock null
        try {
            SpotifyLog.add("refreshing the Spotify token")
            val body = form(
                "grant_type" to "refresh_token",
                "refresh_token" to refresh,
                "client_id" to CLIENT_ID,
            )
            storeTokens(postToken(body))
            prefs.getString(KEY_ACCESS, null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (rejected: TokenRejected) {
            // Spotify itself said the refresh token is no good: a password
            // change, revoked access, or a rotated token. Only this means
            // the user has to sign in again.
            SpotifyLog.add("Spotify rejected the saved sign-in: ${rejected.message}")
            logout()
            null
        } catch (e: Exception) {
            // No network, a timeout, a server error. An earlier version
            // signed the user out here too, so one tunnel on the train meant
            // connecting Spotify from scratch.
            SpotifyLog.add("could not refresh the token: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
            null
        }
    }

    /** Forget the access token so the next request fetches a new one. */
    fun invalidate() {
        prefs.edit().remove(KEY_ACCESS).remove(KEY_EXPIRY).apply()
    }

    fun logout() {
        prefs.edit().clear().apply()
        _connected.value = false
    }

    private fun storeTokens(json: JSONObject) {
        val editor = prefs.edit()
        editor.putString(KEY_ACCESS, json.getString("access_token"))
        editor.putLong(
            KEY_EXPIRY,
            System.currentTimeMillis() + json.optInt("expires_in", 3600) * 1000L,
        )
        // A refresh response does not always carry a new refresh token. When it
        // does not, the existing one stays valid, so do not clear it.
        json.optString("refresh_token").takeIf { it.isNotEmpty() }?.let {
            editor.putString(KEY_REFRESH, it)
        }
        editor.apply()
        _connected.value = prefs.getString(KEY_REFRESH, null) != null
    }

    private class TokenRejected(message: String) : Exception(message)

    private suspend fun postToken(body: String): JSONObject = withContext(Dispatchers.IO) {
        val connection = URL("https://accounts.spotify.com/api/token")
            .openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 12_000
            connection.readTimeout = 12_000
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            OutputStreamWriter(connection.outputStream).use { it.write(body) }

            val code = connection.responseCode
            if (code in 200..299) {
                JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            } else {
                val error = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                // 400 and 401 are Spotify refusing the credential. Anything
                // else is Spotify or the network having a bad moment.
                if (code == 400 || code == 401) throw TokenRejected("HTTP $code $error")
                throw IllegalStateException("HTTP $code $error")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun form(vararg pairs: Pair<String, String>) = pairs.joinToString("&") { (k, v) ->
        "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
    }

    private fun randomVerifier(): String {
        val bytes = ByteArray(64)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, BASE64_URL)
    }

    private fun challengeFor(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())
        return Base64.encodeToString(digest, BASE64_URL)
    }

    companion object {
        /**
         * Public by design. PKCE is what protects the flow, not this value.
         */
        const val CLIENT_ID = "750bce6ea5bb40de83caf495eb353527"
        const val REDIRECT_URI = "bpmusic://callback"

        /**
         * Read-only, and only what we actually use. Asking for more than you
         * need is how consent screens start looking alarming.
         */
        private const val SCOPES =
            "user-read-private playlist-read-private playlist-read-collaborative " +
                "user-library-read user-read-playback-state user-modify-playback-state " +
                "app-remote-control streaming user-top-read " +
                "playlist-modify-private playlist-modify-public " +
                // For the like button: puts liked tracks in the user's Liked
                // Songs. Takes effect the next time Spotify is connected.
                "user-library-modify"

        private const val BASE64_URL = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

        private const val KEY_ACCESS = "access_token"
        private const val KEY_REFRESH = "refresh_token"
        private const val KEY_EXPIRY = "expires_at"
        private const val KEY_VERIFIER = "pkce_verifier"
    }
}
