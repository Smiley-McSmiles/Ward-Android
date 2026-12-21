package org.ward.android.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.gson.Gson
import com.google.gson.JsonObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatrixPowerLevelsSheet(
    roomId: String,
    currentPowerLevelsJson: String,
    currentJoinRule: String,
    currentHistoryVisibility: String,
    currentGuestAccess: String,
    currentAlias: String,
    onSavePowerLevels: (patchJson: String) -> Unit,
    onSaveRoomSettings: (joinRule: String, historyVisibility: String, guestAccess: String, canonicalAlias: String, roomAvatarMxc: String) -> Unit,
    onSaveServerAcl: (allow: List<String>, deny: List<String>, allowIpLiterals: Boolean) -> Unit,
    onUnbanUser: ((String) -> Unit)? = null,
    bannedMembers: List<String> = emptyList(),
    knockingMembers: List<String> = emptyList(),
    onAcceptKnock: ((String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val gson = remember { Gson() }
    val pl = remember(currentPowerLevelsJson) {
        runCatching { gson.fromJson(currentPowerLevelsJson, JsonObject::class.java) }.getOrNull() ?: JsonObject()
    }
    var usersDefault by remember { mutableStateOf((pl.get("users_default")?.asInt ?: 0).toString()) }
    var eventsDefault by remember { mutableStateOf((pl.get("events_default")?.asInt ?: 0).toString()) }
    var stateDefault by remember { mutableStateOf((pl.get("state_default")?.asInt ?: 50).toString()) }
    var inviteLevel by remember { mutableStateOf((pl.get("invite")?.asInt ?: 0).toString()) }
    var kickLevel by remember { mutableStateOf((pl.get("kick")?.asInt ?: 50).toString()) }
    var banLevel by remember { mutableStateOf((pl.get("ban")?.asInt ?: 50).toString()) }
    var redactLevel by remember { mutableStateOf((pl.get("redact")?.asInt ?: 50).toString()) }

    var joinRule by remember { mutableStateOf(currentJoinRule.ifBlank { "invite" }) }
    var historyVisibility by remember { mutableStateOf(currentHistoryVisibility.ifBlank { "shared" }) }
    var guestAccess by remember { mutableStateOf(currentGuestAccess.ifBlank { "forbidden" }) }
    var canonicalAlias by remember { mutableStateOf(currentAlias) }
    var avatarMxc by remember { mutableStateOf("") }
    var aclAllow by remember { mutableStateOf("*") }
    var aclDeny by remember { mutableStateOf("") }
    var aclIpLiterals by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Matrix Room Settings & Power Levels", style = MaterialTheme.typography.titleLarge)
            Text(roomId, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            HorizontalDivider()
            Text("Access & Visibility", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("public", "invite", "knock", "restricted").forEach { jr ->
                    FilterChip(selected = joinRule == jr, onClick = { joinRule = jr }, label = { Text(jr) })
                }
            }
            Text("History Visibility", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("world_readable", "shared", "invited", "joined").forEach { hv ->
                    FilterChip(selected = historyVisibility == hv, onClick = { historyVisibility = hv }, label = { Text(hv) })
                }
            }
            Text("Guest Access", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("can_join", "forbidden").forEach { ga ->
                    FilterChip(selected = guestAccess == ga, onClick = { guestAccess = ga }, label = { Text(ga) })
                }
            }
            OutlinedTextField(canonicalAlias, { canonicalAlias = it }, label = { Text("Canonical Alias (#room:server)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(avatarMxc, { avatarMxc = it }, label = { Text("Room Avatar MXC URL (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                onSaveRoomSettings(joinRule, historyVisibility, guestAccess, canonicalAlias.trim(), avatarMxc.trim())
            }, modifier = Modifier.fillMaxWidth()) {
                Text("Apply Room Settings")
            }

            HorizontalDivider()
            Text("Power Levels (RMW Patch)", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(usersDefault, { usersDefault = it }, label = { Text("Default") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(eventsDefault, { eventsDefault = it }, label = { Text("Send") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(stateDefault, { stateDefault = it }, label = { Text("State") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(inviteLevel, { inviteLevel = it }, label = { Text("Invite") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(kickLevel, { kickLevel = it }, label = { Text("Kick") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(banLevel, { banLevel = it }, label = { Text("Ban") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(redactLevel, { redactLevel = it }, label = { Text("Redact") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Button(onClick = {
                val patch = mapOf(
                    "users_default" to (usersDefault.toIntOrNull() ?: 0),
                    "events_default" to (eventsDefault.toIntOrNull() ?: 0),
                    "state_default" to (stateDefault.toIntOrNull() ?: 50),
                    "invite" to (inviteLevel.toIntOrNull() ?: 0),
                    "kick" to (kickLevel.toIntOrNull() ?: 50),
                    "ban" to (banLevel.toIntOrNull() ?: 50),
                    "redact" to (redactLevel.toIntOrNull() ?: 50)
                )
                onSavePowerLevels(gson.toJson(patch))
            }, modifier = Modifier.fillMaxWidth()) {
                Text("Update Power Levels")
            }

            HorizontalDivider()
            Text("Server ACL", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(aclAllow, { aclAllow = it }, label = { Text("Allow servers (comma-separated)") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(aclDeny, { aclDeny = it }, label = { Text("Deny servers (comma-separated)") }, modifier = Modifier.fillMaxWidth())
            Row {
                Checkbox(checked = aclIpLiterals, onCheckedChange = { aclIpLiterals = it })
                Text("Allow IP literals", modifier = Modifier.padding(top = 12.dp))
            }
            OutlinedButton(onClick = {
                val allowList = aclAllow.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val denyList = aclDeny.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                onSaveServerAcl(allowList, denyList, aclIpLiterals)
            }, modifier = Modifier.fillMaxWidth()) {
                Text("Apply Server ACL")
            }

            if (bannedMembers.isNotEmpty()) {
                HorizontalDivider()
                Text("Banned Members", style = MaterialTheme.typography.titleMedium)
                bannedMembers.forEach { uid ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(uid, modifier = Modifier.weight(1f))
                        if (onUnbanUser != null) {
                            TextButton(onClick = { onUnbanUser(uid) }) { Text("Unban") }
                        }
                    }
                }
            }

            if (knockingMembers.isNotEmpty()) {
                HorizontalDivider()
                Text("Knocking Members", style = MaterialTheme.typography.titleMedium)
                knockingMembers.forEach { uid ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(uid, modifier = Modifier.weight(1f))
                        if (onAcceptKnock != null) {
                            TextButton(onClick = { onAcceptKnock(uid) }) { Text("Invite") }
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("Close") }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
