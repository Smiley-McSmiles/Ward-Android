package org.ward.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.ward.android.matrix.MatrixSession

/**
 * Matrix Secret Storage (SSSS) & Server-Side Key Backup unlock / setup sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatrixRecoverySheet(
    session: MatrixSession,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var keyInput by remember { mutableStateOf("") }
    var generatedKey by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("Matrix Recovery Key & Backup", style = MaterialTheme.typography.titleLarge)
            }

            Text(
                "Enter your Base58 Recovery Key (Es...) or passphrase to unlock cross-signing & restore encrypted room keys.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedTextField(
                value = keyInput,
                onValueChange = { keyInput = it },
                label = { Text("Recovery Key or Passphrase") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy && keyInput.isNotBlank(),
                    onClick = {
                        busy = true
                        status = ""
                        isError = false
                        scope.launch {
                            val res = session.unlockRecoveryKey(keyInput.trim())
                            status = res.fold(
                                onSuccess = { summary ->
                                    isError = false
                                    val msg = session.resyncAllChats()
                                    "$summary · $msg"
                                },
                                onFailure = {
                                    isError = true
                                    it.message ?: "Unlock failed"
                                }
                            )
                            busy = false
                        }
                    }
                ) {
                    Text("Unlock & Restore")
                }

                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        status = ""
                        isError = false
                        generatedKey = ""
                        scope.launch {
                            val res = session.setupRecoveryKey("")
                            res.onSuccess {
                                generatedKey = it
                                isError = false
                                status = "Recovery Key created & uploaded to Secret Storage. Save it safely!"
                            }.onFailure {
                                generatedKey = ""
                                isError = true
                                status = it.message ?: "Setup failed"
                            }
                            busy = false
                        }
                    }
                ) {
                    Text("Create New Key")
                }
            }

            if (generatedKey.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            generatedKey,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = {
                            clipboard.setText(AnnotatedString(generatedKey))
                            isError = false
                            status = "Recovery Key copied to clipboard"
                        }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy Recovery Key")
                        }
                    }
                }
            }

            if (status.isNotBlank()) {
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}
