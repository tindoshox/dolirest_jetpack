package za.co.smbi.dolirest.workspace

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import za.co.smbi.dolirest.BuildConfig
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.net.HttpURLConnection

data class Credentials(val domain: String, val apiKey: String, val pin: String)

class CredentialStore(context: Context) {
    private val preferences = context.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val alias = "dolirest-workspace"

    private fun key(): SecretKey {
        val existing = keyStore.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
        }.generateKey()
    }



    fun save(credentials: Credentials) {
        val data = JSONObject()
            .put("domain", credentials.domain)
            .put("key", credentials.apiKey)
            .put("pin", credentials.pin)
            .toString()

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())

        val value = cipher.iv + cipher.doFinal(data.toByteArray(Charsets.UTF_8))

        preferences.edit(commit = true) {
            putString(
                "credentials",
                Base64.encodeToString(value, Base64.NO_WRAP)
            )
        }
    }

    fun load(): Credentials? {
        val encoded = preferences.getString("credentials", null) ?: return null
        val value = Base64.decode(encoded, Base64.NO_WRAP)
        require(value.size > 12) { "Saved credentials are damaged." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, value.copyOfRange(0, 12)))
        val json = JSONObject(String(cipher.doFinal(value.copyOfRange(12, value.size)), Charsets.UTF_8))
        return Credentials(json.getString("domain"), json.getString("key"), json.getString("pin"))
    }

    fun clear() {
        check(preferences.edit().clear().commit()) { "Could not clear saved credentials." }
        keyStore.deleteEntry(alias)
    }
}

class ApiException(message: String, val status: Int? = null) : Exception(message)

internal class RequestPacer(
    private val intervalMillis: Long,
    private val checkActive: () -> Unit,
    private val nowNanos: () -> Long = System::nanoTime,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    private var lastFinished: Long? = null

    @Synchronized
    fun <T> run(request: () -> T): T {
        checkActive()
        lastFinished?.let { finished ->
            val remaining = intervalMillis - (nowNanos() - finished) / 1_000_000
            if (remaining > 0) {
                try {
                    sleep(remaining)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw CancellationException("Sync request pacing interrupted.", e)
                }
            }
        }
        checkActive()
        return try {
            request()
        } finally {
            lastFinished = nowNanos()
        }
    }
}

class DolibarrApi private constructor(private val credentials: Credentials, private val pacer: RequestPacer?) {
    constructor(credentials: Credentials) : this(credentials, null)

    /** Called when Dolibarr answers 401/403, so the app can clear data and ask the user to reconnect. */
    var onUnauthorized: (() -> Unit)? = null

    internal fun pacedForInitialSync(checkActive: () -> Unit): DolibarrApi =
        DolibarrApi(credentials, RequestPacer(250, checkActive)).also { it.onUnauthorized = onUnauthorized }

    companion object {
        private const val TAG = "DolirestHttp"
        private const val LOG_LIMIT = 800

        fun validateDomain(domain: String): String {
            require(domain.isNotBlank() && domain.none(Char::isWhitespace)) { "Enter your Dolibarr domain." }
            require(!domain.contains("://") && domain.none { it in "/?#@" }) {
                "Enter only your Dolibarr domain, without https:// or a path."
            }
            val uri = try {
                URI("https://$domain")
            } catch (error: URISyntaxException) {
                throw IllegalArgumentException("Enter a valid domain, optionally including a port.", error)
            }
            require(uri.host != null && uri.userInfo == null && uri.path.isNullOrEmpty() &&
                uri.port in -1..65535 && !domain.endsWith(":")) {
                "Enter a valid domain, optionally including a port."
            }
            return uri.rawAuthority
        }

        private val localHosts = setOf("localhost", "127.0.0.1", "[::1]", "10.0.2.2")

        // Plain HTTP is only used for local hosts in debug builds.
        fun schemeFor(domain: String, debug: Boolean = BuildConfig.DEBUG): String {
            val host = URI("https://$domain").host?.lowercase()
            return if (debug && host in localHosts) "http" else "https"
        }
    }

    /**
     * Runs one HTTP call and logs it under the DolirestHttp tag. The API key is never logged, and
     * request and response bodies are only logged in debug builds.
     */
    private fun call(method: String, endpoint: String, query: String = "", body: JSONObject? = null): Pair<Int, String> =
        pacer?.run { callUnpaced(method, endpoint, query, body) }
            ?: callUnpaced(method, endpoint, query, body)

    private fun callUnpaced(method: String, endpoint: String, query: String, body: JSONObject?): Pair<Int, String> {
        val domain = validateDomain(credentials.domain)
        val target = "$endpoint$query"
        val connection = URL("${schemeFor(domain)}://$domain/api/index.php/$target")
            .openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 20_000
        connection.instanceFollowRedirects = false
        connection.requestMethod = method
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("DOLAPIKEY", credentials.apiKey)
        if (pacer != null) connection.setRequestProperty("Connection", "close")
        val started = System.currentTimeMillis()
        fun elapsed() = System.currentTimeMillis() - started
        if (BuildConfig.DEBUG) Log.d(TAG, "--> $method $target" + (body?.let { " body=${it.toString().take(LOG_LIMIT)}" } ?: ""))
        else Log.d(TAG, "--> $method $endpoint")
        try {
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val status = connection.responseCode
            val text = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }?.trim().orEmpty()
            val summary = "<-- $status $method $endpoint (${elapsed()} ms, ${text.length} chars)"
            if (status in 200..299) {
                Log.d(TAG, summary + if (BuildConfig.DEBUG && method != "GET") " body=${text.take(LOG_LIMIT)}" else "")
            } else {
                Log.w(TAG, summary + if (BuildConfig.DEBUG) " body=${text.take(LOG_LIMIT)}" else "")
            }
            return status to text
        } catch (e: IOException) {
            Log.e(TAG, "<-- FAILED $method $endpoint after ${elapsed()} ms: ${e.javaClass.simpleName}: ${e.message}")
            throw e
        } finally {
            connection.disconnect()
        }
    }

    private fun failure(status: Int, rejected: Boolean): ApiException {
        if (status == 401 || status == 403) onUnauthorized?.invoke()
        return build(status, rejected)
    }

    private fun build(status: Int, rejected: Boolean) = ApiException(
        if (status == 401 || status == 403) "The API key is invalid or not authorised."
        else if (rejected) "Dolibarr rejected the request (HTTP $status)." else "Dolibarr request failed (HTTP $status).",
        status,
    )

    fun get(endpoint: String, query: String = ""): Any {
        val (status, text) = call("GET", endpoint, query)
        if (status !in 200..299) throw failure(status, false)
        return try {
            when {
                text.startsWith("[") -> JSONArray(text)
                text.startsWith("{") -> JSONObject(text)
                else -> throw ApiException("Dolibarr returned information the app could not read.")
            }
        } catch (e: JSONException) {
            Log.e(TAG, "Unreadable JSON from GET $endpoint: ${e.message}")
            throw ApiException("Dolibarr returned information the app could not read.")
        }
    }

    /** Performs a minimal authenticated request to confirm the Dolibarr server is reachable. */
    fun checkConnection() {
        get("thirdparties", "?limit=1")
    }

    /** Sends a JSON body with POST or PUT and returns the trimmed response text. */
    fun send(method: String, endpoint: String, body: JSONObject): String {
        val (status, text) = call(method, endpoint, body = body)
        if (status !in 200..299) throw failure(status, true)
        return text
    }

    fun delete(endpoint: String) {
        val (status, _) = call("DELETE", endpoint)
        if (status !in 200..299) throw failure(status, true)
    }

    fun forEachPage(
        endpoint: String,
        extraQuery: String = "&sortfield=t.rowid&sortorder=ASC",
        emptyOnNotFound: Boolean = false,
        onPage: (JSONArray) -> Unit,
    ) = forEachListPage(endpoint, extraQuery, emptyOnNotFound, ::get, onPage)

    fun rows(endpoint: String): List<JSONObject> {
        val result = mutableListOf<JSONObject>()
        forEachPage(endpoint) { data -> for (index in 0 until data.length()) result.add(data.getJSONObject(index)) }
        return result
    }
}
