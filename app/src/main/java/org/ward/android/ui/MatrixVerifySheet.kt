package org.ward.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.ward.android.matrix.MatrixSasState
import org.ward.android.matrix.MatrixSession

/**
 * Interactive Matrix cross-device & user SAS Emoji verification sheet (`m.sas.v1`).
 * Works both when Ward initiates verification (broadcasting to all other devices such as
 * Element X, or targeting a specific device) and when Element X / another Matrix client
 * sends an incoming `m.key.verification.request`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatrixVerifySheet(
    session: MatrixSession,
    userId: String,
    deviceId: String,
    autoStart: Boolean = false,
    onDismiss: () -> Unit
) {
    val sasState by session.sasState.collectAsState()
    val effectiveUser = sasState?.userId?.takeIf { it.isNotBlank() } ?: userId
    val effectiveDevice = sasState?.deviceId?.takeIf { it.isNotBlank() } ?: deviceId

    LaunchedEffect(autoStart, effectiveUser, effectiveDevice) {
        if (autoStart && sasState == null && effectiveUser.isNotBlank()) {
            session.startSasVerification(effectiveUser, effectiveDevice.ifBlank { "*" })
        }
    }

    ModalBottomSheet(onDismissRequest = {
        val cur = sasState
        if (cur != null && cur.phase in listOf("DONE", "CANCELLED", "ERROR")) {
            session.clearSasState()
        }
        onDismiss()
    }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    if (sasState?.phase == "INCOMING_REQUEST") "Incoming Verification Request" else "Verify Matrix Session",
                    style = MaterialTheme.typography.titleLarge
                )
            }
            Text(
                if (effectiveDevice == "*" || effectiveDevice.isBlank()) {
                    "$effectiveUser (all other devices)"
                } else {
                    "$effectiveUser ($effectiveDevice)"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            SasVerificationBody(
                sas = sasState,
                isBroadcast = effectiveDevice == "*" || effectiveDevice.isBlank(),
                onStart = { session.startSasVerification(effectiveUser, effectiveDevice.ifBlank { "*" }) },
                onConfirm = { tx -> session.confirmSasVerification(tx) },
                onCancel = { tx ->
                    session.cancelSasVerification(tx)
                    onDismiss()
                },
                onCloseDone = {
                    session.clearSasState()
                    onDismiss()
                }
            )

            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun SasVerificationBody(
    sas: MatrixSasState?,
    isBroadcast: Boolean,
    onStart: () -> Unit,
    onConfirm: (String) -> Unit,
    onCancel: (String) -> Unit,
    onCloseDone: () -> Unit
) {
    if (sas == null) {
        Text(
            if (isBroadcast) {
                "Send a verification request to your other signed-in Matrix devices (such as Element X or Ward Desktop) and compare 7 emojis to cross-sign and sync encryption keys."
            } else {
                "Compare 7 emojis with the other device to verify its identity keys and cross-sign it."
            },
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center
        )
        Button(onClick = onStart) {
            Text(if (isBroadcast) "Verify With Another Device" else "Start Emoji Verification")
        }
        return
    }

    if (sas.phase == "INCOMING_REQUEST") {
        Text(
            "Device ${sas.deviceId} (${sas.userId}) is asking to verify this session. Accept to compare 7 emojis and sync cross-signing & encryption keys.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { onCancel(sas.transactionId) }) {
                Icon(Icons.Default.Close, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("Decline")
            }
            Button(onClick = { onConfirm(sas.transactionId) }) {
                Icon(Icons.Default.Check, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("Accept")
            }
        }
        return
    }

    if (sas.phase == "DONE") {
        Icon(
            Icons.Default.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(44.dp)
        )
        Text(
            "Verification complete! Device is now verified and cross-signed.",
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center
        )
        Button(onClick = onCloseDone) { Text("Done") }
        return
    }

    if (sas.phase == "ERROR") {
        Text(
            sas.error.ifBlank { "Verification failed." },
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onCloseDone) { Text("Close") }
            Button(onClick = onStart) { Text("Retry") }
        }
        return
    }

    if (sas.phase == "CANCELLED") {
        Text("Verification was cancelled.", color = MaterialTheme.colorScheme.error)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onCloseDone) { Text("Close") }
            Button(onClick = onStart) { Text("Retry") }
        }
        return
    }

    val hasSas = sas.emojis.isNotEmpty() || sas.decimals.isNotEmpty()
    if (sas.emojis.isNotEmpty()) {
        Text(
            "Confirm that these 7 emojis match on the other device:",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 190.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(sas.emojis) { (emoji, name) ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(emoji, style = MaterialTheme.typography.headlineMedium)
                    Text(name, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                }
            }
        }
        if (sas.decimals.isNotEmpty()) {
            Text(
                sas.decimals.joinToString("  ·  "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    } else if (sas.decimals.isNotEmpty()) {
        Text(
            sas.decimals.joinToString(" - "),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
    } else {
        CircularProgressIndicator(modifier = Modifier.size(28.dp))
        Text(
            if (sas.phase == "STARTED") "Exchanging ephemeral keys with peer device…"
            else "Waiting for the other device to accept…",
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center
        )
    }

    if (sas.phase == "CONFIRMED") {
        CircularProgressIndicator(modifier = Modifier.size(22.dp))
        Text("Confirmed! Waiting for the other device to tap 'They match'…", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { onCancel(sas.transactionId) }) {
                Icon(Icons.Default.Close, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text(if (hasSas) "They don't match" else "Cancel")
            }
            Button(onClick = { onConfirm(sas.transactionId) }, enabled = hasSas) {
                Icon(Icons.Default.Check, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("They match")
            }
        }
    }
}
