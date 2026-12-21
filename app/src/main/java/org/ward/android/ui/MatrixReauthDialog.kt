package org.ward.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ward.android.data.AccountEntity
import org.ward.android.matrix.MatrixAuth
import org.ward.android.matrix.MatrixBridge
import java.io.File

/**
 * In-place Matrix re-authentication dialog shown when an access token and refresh token
 * have expired or been revoked (`401 M_UNKNOWN_TOKEN`). Preserves all local Room chats,
 * messages, and the SQLite E2EE crypto store.
 */
@Composable
fun MatrixReauthDialog(
    account: AccountEntity,
    vm: AppViewModel,
    onDismiss: () -> Unit,
    onReauthenticated: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Sign in to Matrix again") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "Your session for ${account.jid} has expired. Sign in again to refresh your access token. Your chat history and E2EE encryption keys will be preserved.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        error = ""
                        scope.launch {
                            val hs = account.homeserverUrl.ifBlank {
                                MatrixAuth.discoverServer(account.jid).homeserverUrl
                            }.ifBlank { "https://matrix.org" }
                            val dbDir = File(context.filesDir, "matrix/auth").apply { mkdirs() }.absolutePath
                            MatrixAuth.launchBrowserAuth(
                                context = context,
                                homeserverUrl = hs,
                                dbDir = dbDir,
                                deviceId = account.matrixDeviceId
                            ).onSuccess {
                                busy = false
                                onDismiss()
                            }.onFailure { e ->
                                error = e.message ?: "Browser sign-in failed"
                                busy = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Sign in with browser (OIDC / SSO)")
                }
                if (busy) {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Signing in…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (error.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && password.isNotBlank(),
                onClick = {
                    busy = true
                    error = ""
                    scope.launch {
                        val hs = account.homeserverUrl.ifBlank {
                            MatrixAuth.discoverServer(account.jid).homeserverUrl
                        }.ifBlank { "https://matrix.org" }
                        if (!MatrixBridge.isAvailable) {
                            error = "Matrix native engine is not available."
                            busy = false
                            return@launch
                        }
                        val dbDir = File(context.filesDir, "matrix/reauth").apply { mkdirs() }.absolutePath
                        val cfgMap = mutableMapOf<String, Any>(
                            "homeserver_url" to hs,
                            "data_dir" to dbDir
                        )
                        if (account.matrixDeviceId.isNotBlank()) {
                            cfgMap["device_id"] = account.matrixDeviceId
                        }
                        val cfgJson = Gson().toJson(cfgMap)
                        val raw = withContext(Dispatchers.IO) {
                            val h = MatrixBridge.createClient(cfgJson)
                            if (h == 0L) {
                                return@withContext """{"error":"Failed to initialize Matrix client"}"""
                            }
                            try {
                                MatrixBridge.loginPassword(h, account.jid, password)
                            } finally {
                                MatrixBridge.destroyClient(h)
                            }
                        }
                        val obj = runCatching { Gson().fromJson(raw, JsonObject::class.java) }.getOrNull()
                        val token = obj?.get("access_token")?.asString.orEmpty()
                        val err = obj?.get("error")?.asString.orEmpty()
                        if (token.isNotBlank()) {
                            vm.reauthMatrixAccount(
                                accountId = account.id,
                                accessToken = token,
                                refreshToken = obj?.get("refresh_token")?.asString.orEmpty(),
                                expiresInMs = obj?.get("expires_in_ms")?.asLong ?: 0L,
                                deviceId = obj?.get("device_id")?.asString.orEmpty(),
                                homeserverUrl = hs
                            ) { res ->
                                busy = false
                                res.onSuccess {
                                    onReauthenticated()
                                    onDismiss()
                                }.onFailure { e ->
                                    error = e.message ?: "Failed to save updated credentials"
                                }
                            }
                        } else {
                            error = err.ifBlank { "Matrix sign-in failed" }
                            busy = false
                        }
                    }
                }
            ) {
                Text("Sign in")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
