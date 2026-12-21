package org.ward.android.matrix

import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

data class MatrixServerDiscovery(
    val homeserverUrl: String,
    val supportsOidc: Boolean = false,
    val supportsPassword: Boolean = true,
    val supportsSso: Boolean = false,
    val rtcFociUrls: List<String> = emptyList(),
    val error: String = ""
)

data class MatrixAuthResult(
    val userId: String,
    val homeserverUrl: String,
    val deviceId: String,
    val accessToken: String,
    val refreshToken: String = "",
    val expiresInMs: Long = 0L,
    val oidcTokenEndpoint: String = "",
    val oidcClientId: String = ""
)

data class PendingBrowserAuth(
    val homeserverUrl: String,
    val state: String,
    val codeVerifier: String,
    val isOidc: Boolean,
    val clientHandle: Long = 0L,
    val existingDeviceId: String = ""
)

/**
 * Handles Matrix `.well-known/matrix/client` discovery, password login,
 * and Chrome Custom Tabs OIDC/MAS (MSC3861) + SSO (`ward://matrix-auth`) flows.
 */
object MatrixAuth {
    const val REDIRECT_URI = "ward://matrix-auth"
    private val gson = Gson()

    @Volatile
    private var pendingAuth: PendingBrowserAuth? = null

    private val _authEvents = MutableStateFlow<Result<MatrixAuthResult>?>(null)
    val authEvents: StateFlow<Result<MatrixAuthResult>?> = _authEvents

    fun clearAuthEvent() {
        _authEvents.value = null
    }

    fun normalizeHomeserverUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    fun extractServerName(input: String): String {
        val trimmed = input.trim()
        if (trimmed.isBlank() || trimmed.contains(' ')) return ""
        return when {
            trimmed.startsWith("https://") || trimmed.startsWith("http://") ->
                runCatching { Uri.parse(trimmed).host ?: "" }.getOrDefault("")
            trimmed.startsWith("@") || trimmed.startsWith("#") || trimmed.startsWith("!") ->
                if (trimmed.contains(":")) trimmed.substringAfter(':').trim() else ""
            trimmed.contains(":") -> {
                val after = trimmed.substringAfter(':').trim()
                if (after.isNotEmpty() && !after.all { it.isDigit() }) after else trimmed
            }
            else -> trimmed
        }
    }

    suspend fun discoverServer(serverOrUserId: String): MatrixServerDiscovery = withContext(Dispatchers.IO) {
        val server = extractServerName(serverOrUserId)
        if (server.isBlank()) return@withContext MatrixServerDiscovery("", error = "Enter a server or @user:server")

        if (MatrixBridge.isAvailable) {
            val json = runCatching { gson.fromJson(MatrixBridge.discoverServer(server), JsonObject::class.java) }.getOrNull()
            val hs = json?.get("homeserver_url")?.asString.orEmpty()
            if (hs.isNotBlank()) {
                val oidc = json?.has("auth_metadata") == true && !json.get("auth_metadata").isJsonNull
                val foci = json?.getAsJsonArray("rtc_foci")?.mapNotNull { it.asString } ?: emptyList()
                return@withContext MatrixServerDiscovery(
                    homeserverUrl = hs.trimEnd('/'),
                    supportsOidc = oidc,
                    supportsSso = true,
                    rtcFociUrls = foci
                )
            }
        }

        // Pure-JVM .well-known fallback
        var baseUrl = if (server.startsWith("http://") || server.startsWith("https://")) {
            server.trimEnd('/')
        } else {
            "https://$server"
        }
        runCatching {
            val wkUrl = URL("$baseUrl/.well-known/matrix/client")
            val conn = (wkUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
            }
            if (conn.responseCode in 200..299) {
                val body = conn.inputStream.bufferedReader().readText()
                val obj = gson.fromJson(body, JsonObject::class.java)
                val hs = obj?.getAsJsonObject("m.homeserver")?.get("base_url")?.asString
                if (!hs.isNullOrBlank()) baseUrl = hs.trimEnd('/')
            }
            conn.disconnect()
        }

        // Probe /_matrix/client/v3/login & /_matrix/client/v1/auth_metadata
        var supportsOidc = false
        var supportsPassword = true
        var supportsSso = false
        runCatching {
            val authConn = (URL("$baseUrl/_matrix/client/v1/auth_metadata").openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 6_000
            }
            if (authConn.responseCode in 200..299) supportsOidc = true
            authConn.disconnect()
        }
        runCatching {
            val loginConn = (URL("$baseUrl/_matrix/client/v3/login").openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 6_000
            }
            if (loginConn.responseCode in 200..299) {
                val body = loginConn.inputStream.bufferedReader().readText()
                val flows = gson.fromJson(body, JsonObject::class.java)?.getAsJsonArray("flows")
                if (flows != null) {
                    val types = flows.mapNotNull { it.asJsonObject.get("type")?.asString }.toSet()
                    supportsPassword = "m.login.password" in types
                    supportsSso = "m.login.sso" in types
                }
            }
            loginConn.disconnect()
        }

        MatrixServerDiscovery(
            homeserverUrl = baseUrl,
            supportsOidc = supportsOidc,
            supportsPassword = supportsPassword,
            supportsSso = supportsSso || supportsOidc
        )
    }

    suspend fun launchBrowserAuth(
        context: Context,
        homeserverUrl: String,
        dbDir: String,
        deviceId: String = ""
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanHs = normalizeHomeserverUrl(homeserverUrl)
                if (cleanHs.isBlank()) throw IllegalArgumentException("Invalid Matrix homeserver URL")
                var authUrl = ""
                var state = ""
                var verifier = ""
                var isOidc = false
                var handle = 0L

                if (MatrixBridge.isAvailable) {
                    val cfgMap = mutableMapOf<String, Any>("homeserver_url" to cleanHs, "data_dir" to dbDir)
                    if (deviceId.isNotBlank()) cfgMap["device_id"] = deviceId.trim()
                    val cfg = gson.toJson(cfgMap)
                    handle = MatrixBridge.createClient(cfg)
                    if (handle != 0L) {
                        val res = runCatching {
                            gson.fromJson(MatrixBridge.startOidcAuth(handle, REDIRECT_URI), JsonObject::class.java)
                        }.getOrNull()
                        val url = res?.get("auth_url")?.asString.orEmpty()
                        if (url.isNotBlank()) {
                            authUrl = url
                            state = res?.get("state")?.asString.orEmpty()
                            verifier = res?.get("code_verifier")?.asString.orEmpty()
                            isOidc = true
                        }
                    }
                }

                if (authUrl.isBlank()) {
                    authUrl = "$cleanHs/_matrix/client/v3/login/sso/redirect?redirectUrl=${Uri.encode(REDIRECT_URI)}"
                }

                // Release any abandoned client handle from a prior unfinished browser login attempt.
                pendingAuth?.clientHandle?.takeIf { it != 0L && MatrixBridge.isAvailable }?.let { prev ->
                    runCatching { MatrixBridge.destroyClient(prev) }
                }
                pendingAuth = PendingBrowserAuth(
                    homeserverUrl = cleanHs,
                    state = state,
                    codeVerifier = verifier,
                    isOidc = isOidc,
                    clientHandle = handle,
                    existingDeviceId = deviceId.trim()
                )

                try {
                    withContext(Dispatchers.Main) {
                        val customTabs = CustomTabsIntent.Builder()
                            .setShowTitle(true)
                            .build()
                        customTabs.intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        customTabs.launchUrl(context, Uri.parse(authUrl))
                    }
                } catch (e: Throwable) {
                    if (pendingAuth?.clientHandle == handle) pendingAuth = null
                    if (handle != 0L && MatrixBridge.isAvailable) {
                        runCatching { MatrixBridge.destroyClient(handle) }
                    }
                    throw e
                }
            }
        }

    suspend fun handleAuthCallback(uri: Uri): Result<MatrixAuthResult> = withContext(Dispatchers.IO) {
        val pending = pendingAuth ?: return@withContext Result.failure(IllegalStateException("No pending Matrix browser login"))
        pendingAuth = null
        val res = runCatching {
            try {
                val loginToken = uri.getQueryParameter("loginToken")
                val code = uri.getQueryParameter("code")
                if (pending.isOidc && !code.isNullOrBlank() && MatrixBridge.isAvailable && pending.clientHandle != 0L) {
                    val raw = MatrixBridge.finishOidcAuth(pending.clientHandle, uri.toString(), pending.state, pending.codeVerifier)
                    val obj = gson.fromJson(raw, JsonObject::class.java)
                    val err = obj?.get("error")?.asString
                    if (!err.isNullOrBlank()) throw IllegalStateException(err)
                    MatrixAuthResult(
                        userId = obj.get("user_id").asString,
                        homeserverUrl = pending.homeserverUrl,
                        deviceId = obj.get("device_id")?.asString ?: "",
                        accessToken = obj.get("access_token").asString,
                        refreshToken = obj.get("refresh_token")?.asString ?: "",
                        expiresInMs = obj.get("expires_in_ms")?.asLong ?: 0L,
                        oidcTokenEndpoint = obj.get("oidc_token_endpoint")?.asString ?: "",
                        oidcClientId = obj.get("oidc_client_id")?.asString ?: ""
                    )
                } else if (!loginToken.isNullOrBlank()) {
                    exchangeLoginToken(pending.homeserverUrl, loginToken, pending.existingDeviceId)
                } else {
                    val err = uri.getQueryParameter("error_description") ?: uri.getQueryParameter("error") ?: "Missing auth token"
                    throw IllegalStateException(err)
                }
            } finally {
                if (pending.clientHandle != 0L && MatrixBridge.isAvailable) {
                    MatrixBridge.destroyClient(pending.clientHandle)
                }
            }
        }
        _authEvents.value = res
        res
    }

    private fun exchangeLoginToken(
        homeserverUrl: String,
        loginToken: String,
        existingDeviceId: String = ""
    ): MatrixAuthResult {
        val url = URL("$homeserverUrl/_matrix/client/v3/login")
        val payloadMap = mutableMapOf<String, Any>(
            "type" to "m.login.token",
            "token" to loginToken,
            "initial_device_display_name" to "Ward Android",
            "refresh_token" to true
        )
        if (existingDeviceId.isNotBlank()) payloadMap["device_id"] = existingDeviceId
        val payload = gson.toJson(payloadMap)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 10_000
            readTimeout = 10_000
        }
        conn.outputStream.use { it.write(payload.toByteArray()) }
        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream).bufferedReader().readText()
        conn.disconnect()
        val obj = gson.fromJson(body, JsonObject::class.java)
        if (code !in 200..299) {
            throw IllegalStateException(obj?.get("error")?.asString ?: "SSO login failed ($code)")
        }
        return MatrixAuthResult(
            userId = obj.get("user_id").asString,
            homeserverUrl = homeserverUrl,
            deviceId = obj.get("device_id")?.asString ?: existingDeviceId,
            accessToken = obj.get("access_token").asString,
            refreshToken = obj.get("refresh_token")?.asString ?: "",
            expiresInMs = obj.get("expires_in_ms")?.asLong ?: 0L
        )
    }
}
