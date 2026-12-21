package org.ward.android.matrix

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.ward.android.WardCore

/**
 * Registers and maintains a UnifiedPush HTTP pusher (`/_matrix/client/v3/pushers/set`)
 * so Matrix notifications wake Ward reliably without FCM / Google Play Services.
 */
object MatrixPushRegistrar {
    private const val TAG = "MatrixPushRegistrar"
    private const val PREF_NAME = "ward_matrix_push"
    private const val KEY_ENDPOINT = "unifiedpush_endpoint"
    private val gson = Gson()

    fun requestRegistration(context: Context) {
        val intent = Intent("org.unifiedpush.android.distributor.ACTION_REGISTER").apply {
            putExtra("application", context.packageName)
            putExtra("token", "ward-matrix-up")
        }
        runCatching { context.sendBroadcast(intent) }
            .onFailure { Log.d(TAG, "No UnifiedPush distributor broadcast: ${it.message}") }
    }

    fun savedEndpoint(context: Context): String =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getString(KEY_ENDPOINT, "") ?: ""

    fun saveEndpoint(context: Context, endpoint: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ENDPOINT, endpoint)
            .apply()
    }

    fun registerPusherForSession(nativeHandle: Long, deviceId: String, endpoint: String) {
        if (nativeHandle == 0L || endpoint.isBlank() || !MatrixBridge.isAvailable) return
        val pusherJson = gson.toJson(
            mapOf(
                "pushkey" to endpoint,
                "kind" to "http",
                "app_id" to "org.ward.android",
                "app_display_name" to "Ward Android",
                "device_display_name" to deviceId.ifBlank { "Ward Android" },
                "lang" to "en",
                "data" to mapOf(
                    "url" to endpoint,
                    "format" to "event_id_only"
                )
            )
        )
        MatrixBridge.setPusher(nativeHandle, pusherJson)
    }
}

class MatrixUnifiedPushReceiver : BroadcastReceiver() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        when (intent.action) {
            "org.unifiedpush.android.connector.NEW_ENDPOINT" -> {
                val endpoint = intent.getStringExtra("endpoint") ?: return
                MatrixPushRegistrar.saveEndpoint(appCtx, endpoint)
                val pending = goAsync()
                scope.launch {
                    try {
                        val core = WardCore.init(appCtx)
                        core.allSessions()
                            .filterIsInstance<MatrixSession>()
                            .forEach { it.registerUnifiedPush(endpoint) }
                    } catch (_: Exception) {
                    } finally {
                        pending.finish()
                    }
                }
            }
            "org.unifiedpush.android.connector.MESSAGE" -> {
                val pending = goAsync()
                scope.launch {
                    try {
                        val core = WardCore.init(appCtx)
                        var matrixSessions = core.allSessions().filterIsInstance<MatrixSession>()
                        if (matrixSessions.isEmpty()) {
                            val accounts = core.dao.accountsNow().filter { it.enabled && it.isMatrix }
                            for (acc in accounts) {
                                runCatching { core.connectAccount(acc) }
                            }
                            kotlinx.coroutines.delay(800L)
                            matrixSessions = core.allSessions().filterIsInstance<MatrixSession>()
                        }
                        matrixSessions.forEach { it.triggerSyncNow() }
                    } catch (_: Exception) {
                    } finally {
                        pending.finish()
                    }
                }
            }
            "org.unifiedpush.android.connector.UNREGISTERED" -> {
                MatrixPushRegistrar.saveEndpoint(appCtx, "")
            }
        }
    }
}
