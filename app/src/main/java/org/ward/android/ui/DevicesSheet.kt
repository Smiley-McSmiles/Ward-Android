package org.ward.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ward.android.data.AccountEntity
import org.ward.android.data.DeviceEntity
import org.ward.android.util.AppLockStore
import org.ward.android.xmpp.OmemoBackup

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesSheet(vm: AppViewModel, accountId: Long, jid: String, own: Boolean = false, onDismiss: () -> Unit) {
    val devices by vm.core.dao.devices(accountId, jid).collectAsState(initial = emptyList())
    val matrixDevices by vm.matrixDevices(accountId, jid).collectAsState(initial = emptyList())
    var verifyTarget by remember { mutableStateOf<org.ward.android.data.MatrixDeviceEntity?>(null) }
    var showRecoverySheet by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf<DeviceEntity?>(null) }
    var remove by remember { mutableStateOf<DeviceEntity?>(null) }
    var account by remember { mutableStateOf<AccountEntity?>(null) }
    var dialogKind by remember { mutableStateOf<String?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var pendingBlob by remember { mutableStateOf<ByteArray?>(null) }
    var pendingExportPass by remember { mutableStateOf("") }
    var pendingImportTrust by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var cleanConfirm by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(jid) { vm.loadDevices(accountId, jid) }
    LaunchedEffect(accountId) { account = vm.core.account(accountId) }

    fun finishFile(uri: android.net.Uri?, kind: String) {
        AppLockStore.endExternalActivity()
        if (uri == null) return
        val pass = pendingExportPass
        pendingExportPass = ""
        if (pass.isBlank()) return
        busy = true
        message = ""
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val blob = if (kind == "device") {
                        val acc = account ?: error("Account is not loaded")
                        OmemoBackup.exportDevice(vm.core, acc, pass)
                    } else {
                        OmemoBackup.exportTrust(vm.core, pass)
                    }
                    context.contentResolver.openOutputStream(uri)?.use { it.write(blob) }
                        ?: error("Could not open the selected file")
                }
            }
            busy = false
            message = result.fold({ "Exported" }, { it.message ?: "Could not export" })
        }
    }

    val exportDevice = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        finishFile(it, "device")
    }
    val exportTrust = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        finishFile(it, "trust")
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        AppLockStore.endExternalActivity()
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        message = ""
        scope.launch {
            val blob = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("Could not read the selected file")
                }
            }.getOrNull()
            busy = false
            if (blob == null) {
                message = "Could not read the selected file"
            } else {
                pendingBlob = blob
                dialogKind = if (pendingImportTrust) "import-trust" else "import-device"
            }
        }
    }

    val pqDevices = remember(devices) {
        devices.filter { it.protocol == "pq" }.sortedByDescending { it.thisDevice }
    }
    val omemo2Devices = remember(devices) {
        devices.filter { it.protocol == "omemo2" }.sortedByDescending { it.thisDevice }
    }
    val legacyDevices = remember(devices) {
        devices.filter { it.protocol != "pq" && it.protocol != "omemo2" }.sortedByDescending { it.thisDevice }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (own) "Your devices" else "Encryption keys",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        jid,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 1.dp)
                    )
                }
                IconButton(enabled = !busy, onClick = {
                    busy = true
                    message = "Refreshing device lists from server…"
                    scope.launch {
                        try {
                            if (account?.isMatrix == true) {
                                withContext(Dispatchers.IO) { vm.core.matrixSession(accountId)?.loadDevices(jid) }
                                message = "Matrix devices refreshed."
                            } else {
                                val s = vm.core.xmppSession(accountId)
                                message = if (s == null) {
                                    "Account is not connected"
                                } else {
                                    runCatching { s.refreshAllDevices(jid) }
                                        .getOrElse { "Refresh failed: ${it.message ?: "unknown error"}" }
                                }
                            }
                        } finally {
                            busy = false
                        }
                    }
                }) { Icon(Icons.Filled.Refresh, "Refresh device list") }
            }

            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp))
            }
            if (message.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.inverseSurface,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Info, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.inversePrimary)
                        Spacer(Modifier.width(10.dp))
                        Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.inverseOnSurface)
                    }
                }
            }

            if (account?.isMatrix == true) {
                val mSess = vm.core.matrixSession(accountId)
                var backupExport by remember { mutableStateOf<Boolean?>(null) }
                if (mSess != null) {
                    SettingsSectionLabel("Matrix E2EE & Keys")
                    SettingsGroup {
                        if (own && account?.matrixDeviceId?.isNotBlank() == true) {
                            PanelListItem(
                                headlineContent = { Text("This device", style = MaterialTheme.typography.titleMedium) },
                                supportingContent = { Text(account!!.matrixDeviceId, fontFamily = FontFamily.Monospace) },
                                leadingContent = { Icon(Icons.Filled.Smartphone, null) },
                                trailingContent = {
                                    TextButton(onClick = {
                                        verifyTarget = org.ward.android.data.MatrixDeviceEntity(
                                            accountId = accountId,
                                            userId = jid,
                                            deviceId = account!!.matrixDeviceId,
                                            displayName = "This device",
                                            curve25519Key = "",
                                            ed25519Key = "",
                                            trust = "verified"
                                        )
                                    }) { Text("Verify / QR") }
                                }
                            )
                            SettingsDivider()
                        }
                        PanelListItem(
                            headlineContent = { Text("Recovery Key & Backup", style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text("Unlock Secret Storage (SSSS) or create a recovery key") },
                            leadingContent = { Icon(Icons.Filled.Lock, null) },
                            modifier = Modifier.clickable { showRecoverySheet = true }
                        )
                        SettingsDivider()
                        PanelListItem(
                            headlineContent = { Text("Export room keys…", style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text("Save an encrypted Megolm key backup file") },
                            leadingContent = { Icon(Icons.Filled.Download, null) },
                            modifier = Modifier.clickable { backupExport = true }
                        )
                        SettingsDivider()
                        PanelListItem(
                            headlineContent = { Text("Import room keys…", style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text("Restore Megolm room keys from a backup file") },
                            leadingContent = { Icon(Icons.Filled.Upload, null) },
                            modifier = Modifier.clickable { backupExport = false }
                        )
                    }
                }
                SettingsSectionLabel("Matrix Devices", "Olm/Megolm devices for $jid")
                SettingsGroup {
                    if (matrixDevices.isEmpty()) {
                        PanelListItem(
                            headlineContent = { Text("No Matrix devices cached yet", style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text("Tap refresh to query /keys/query.") },
                            leadingContent = { Icon(Icons.Filled.Devices, null) }
                        )
                    } else {
                        matrixDevices.forEachIndexed { idx, md ->
                            if (idx > 0) SettingsDivider()
                            PanelListItem(
                                headlineContent = { Text(md.displayName.ifBlank { md.deviceId }, style = MaterialTheme.typography.titleMedium) },
                                supportingContent = { Text("${md.deviceId} • ${md.trust}\nEd25519: ${md.ed25519Key.take(24)}…") },
                                leadingContent = { Icon(Icons.Filled.VerifiedUser, null) },
                                trailingContent = {
                                    if (mSess != null) {
                                        TextButton(onClick = { verifyTarget = md }) { Text("Verify") }
                                    }
                                }
                            )
                        }
                    }
                }
                verifyTarget?.let { target ->
                    if (mSess != null) {
                        MatrixVerifySheet(mSess, target.userId, target.deviceId) { verifyTarget = null }
                    }
                }
                if (showRecoverySheet && mSess != null) {
                    MatrixRecoverySheet(mSess) { showRecoverySheet = false }
                }
                backupExport?.let { isExport ->
                    if (mSess != null) {
                        MatrixKeyBackupFileDialog(
                            isExport = isExport,
                            session = mSess,
                            onDone = { msg -> backupExport = null; message = msg },
                            onDismiss = { backupExport = null }
                        )
                    }
                }
                return@Column
            }

            if (devices.isEmpty()) {
                SettingsSectionLabel("Devices")
                SettingsGroup {
                    PanelListItem(
                        headlineContent = { Text("No published devices", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text("No encryption keys have been published for this address yet.") },
                        leadingContent = { Icon(Icons.Filled.Devices, null) }
                    )
                }
            } else {
                if (pqDevices.isNotEmpty()) {
                    SettingsSectionLabel("Ward PQ (Post-Quantum)", "PQXDH + SPQR encrypted devices")
                    SettingsGroup {
                        pqDevices.forEachIndexed { index, device ->
                            if (index > 0) SettingsDivider()
                            DeviceRow(vm, accountId, jid, device, onForget = { forget = device }, onRemove = { remove = device })
                        }
                    }
                }
                if (omemo2Devices.isNotEmpty()) {
                    SettingsSectionLabel("OMEMO 2", "Modern OMEMO devices")
                    SettingsGroup {
                        omemo2Devices.forEachIndexed { index, device ->
                            if (index > 0) SettingsDivider()
                            DeviceRow(vm, accountId, jid, device, onForget = { forget = device }, onRemove = { remove = device })
                        }
                    }
                }
                if (legacyDevices.isNotEmpty()) {
                    SettingsSectionLabel("Legacy OMEMO", "Compatible with Conversations, Gajim, Monal and Dino")
                    SettingsGroup {
                        legacyDevices.forEachIndexed { index, device ->
                            if (index > 0) SettingsDivider()
                            DeviceRow(vm, accountId, jid, device, onForget = { forget = device }, onRemove = { remove = device })
                        }
                    }
                }
            }

            if (own && account != null) {
                SettingsSectionLabel("Manage")
                SettingsGroup {
                    PanelListItem(
                        headlineContent = { Text("Clean up old keys & devices", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text("Remove stale local keys and republish this device") },
                        leadingContent = { Icon(Icons.Filled.DeleteSweep, null) },
                        modifier = Modifier.clickable(enabled = !busy) { cleanConfirm = true }
                    )
                    SettingsDivider()
                    PanelListItem(
                        headlineContent = { Text("Backup & restore keys", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text("Passphrase-protected files compatible with Ward GTK") },
                        leadingContent = { Icon(Icons.Filled.Download, null) },
                        trailingContent = {
                            Icon(if (showBackup) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
                        },
                        modifier = Modifier.clickable { showBackup = !showBackup }
                    )
                    if (showBackup) {
                        SettingsDivider()
                        PanelListItem(
                            headlineContent = { Text("Export this device…", style = MaterialTheme.typography.bodyLarge) },
                            supportingContent = { Text("OMEMO identity, pre-keys and sessions") },
                            leadingContent = { Icon(Icons.Filled.Download, null, Modifier.size(20.dp)) },
                            modifier = Modifier.clickable { dialogKind = "export-device"; passphrase = "" }
                        )
                        SettingsDivider()
                        PanelListItem(
                            headlineContent = { Text("Import a device…", style = MaterialTheme.typography.bodyLarge) },
                            supportingContent = { Text("Restore a device backup (use one copy at a time)") },
                            leadingContent = { Icon(Icons.Filled.Upload, null, Modifier.size(20.dp)) },
                            modifier = Modifier.clickable {
                                pendingImportTrust = false
                                AppLockStore.beginExternalActivity()
                                importFile.launch(arrayOf("application/octet-stream", "*/*"))
                            }
                        )
                        SettingsDivider()
                        PanelListItem(
                            headlineContent = { Text("Export trust decisions…", style = MaterialTheme.typography.bodyLarge) },
                            supportingContent = { Text("Verified and distrusted keys for all accounts") },
                            leadingContent = { Icon(Icons.Filled.Download, null, Modifier.size(20.dp)) },
                            modifier = Modifier.clickable { dialogKind = "export-trust"; passphrase = "" }
                        )
                        SettingsDivider()
                        PanelListItem(
                            headlineContent = { Text("Import trust decisions…", style = MaterialTheme.typography.bodyLarge) },
                            supportingContent = { Text("Restore verification choices") },
                            leadingContent = { Icon(Icons.Filled.Upload, null, Modifier.size(20.dp)) },
                            modifier = Modifier.clickable {
                                pendingImportTrust = true
                                AppLockStore.beginExternalActivity()
                                importFile.launch(arrayOf("application/octet-stream", "*/*"))
                            }
                        )
                    }
                }
            }
        }
    }

    if (cleanConfirm) {
        AlertDialog(
            onDismissRequest = { cleanConfirm = false },
            title = { Text("Clean up old keys and devices?") },
            text = {
                Text("Ward reads the published device lists from the server first. Legacy OMEMO is republished " +
                    "with only this phone, while OMEMO 2 keeps other active devices and removes orphaned bundles " +
                    "plus local keys for devices that are gone.")
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    cleanConfirm = false
                    busy = true
                    message = ""
                    scope.launch {
                        val result = runCatching {
                            withContext(Dispatchers.IO) { vm.core.session(accountId)?.cleanUpDevices() ?: "Not connected" }
                        }.getOrElse { it.message ?: "Could not clean up devices" }
                        busy = false
                        message = result
                        vm.loadDevices(accountId, jid)
                    }
                }) { Text("Clean up") }
            },
            dismissButton = { TextButton(onClick = { cleanConfirm = false }) { Text("Cancel") } }
        )
    }
    if (forget != null) {
        val d = forget!!
        AlertDialog(
            onDismissRequest = { forget = null },
            title = { Text("Forget device ${d.deviceId}?") },
            text = { Text("Removes the stored identity, trust, and encrypted session for this device. It will be added again if it sends a new key exchange.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.forgetDevice(accountId, jid, d.deviceId, d.protocol); forget = null
                }) { Text("Forget") }
            },
            dismissButton = { TextButton(onClick = { forget = null }) { Text("Cancel") } }
        )
    }
    if (remove != null) {
        val d = remove!!
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text("Remove device ${d.deviceId}?") },
            text = { Text("It stops getting new messages. If it is still in use, it adds itself again when it goes online.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    remove = null
                    busy = true
                    message = ""
                    scope.launch {
                        vm.removeOwnDevice(accountId, d.deviceId, d.protocol) { result ->
                            busy = false
                            message = result
                        }
                    }
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Cancel") } }
        )
    }

    val kind = dialogKind
    if (kind != null) {
        AlertDialog(
            onDismissRequest = { dialogKind = null; pendingBlob = null },
            title = { Text(if (kind.startsWith("export")) "Choose a passphrase" else "Enter the file's passphrase") },
            text = {
                Column {
                    Text(
                        if (kind.startsWith("export")) "You will need this passphrase to restore the file."
                        else "Enter the passphrase used when the file was exported.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        passphrase, { passphrase = it }, label = { Text("Passphrase") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = passphrase.isNotBlank() && !busy, onClick = {
                    val pass = passphrase
                    passphrase = ""
                    val current = kind
                    dialogKind = null
                    if (current.startsWith("export")) {
                        pendingExportPass = pass
                        AppLockStore.beginExternalActivity()
                        if (current == "export-device") exportDevice.launch(OmemoBackup.defaultDeviceFileName())
                        else exportTrust.launch(OmemoBackup.defaultTrustFileName())
                    } else {
                        val blob = pendingBlob
                        pendingBlob = null
                        val acc = account
                        if (blob == null || (current == "import-device" && acc == null)) {
                            message = "The selected file is not available"
                            return@TextButton
                        }
                        busy = true
                        message = ""
                        scope.launch {
                            val result = runCatching {
                                withContext(Dispatchers.IO) {
                                    if (current == "import-device") {
                                        OmemoBackup.importDevice(vm.core, acc!!, blob, pass)
                                    } else {
                                        "Imported ${OmemoBackup.importTrust(vm.core, blob, pass)} trust decisions"
                                    }
                                }
                            }
                            busy = false
                            message = result.getOrElse { it.message ?: "Could not import" }
                            vm.loadDevices(accountId, jid)
                        }
                    }
                }) { Text(if (kind.startsWith("export")) "Export" else "Import") }
            },
            dismissButton = { TextButton(onClick = { dialogKind = null; pendingBlob = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun DeviceRow(
    vm: AppViewModel,
    accountId: Long,
    jid: String,
    d: DeviceEntity,
    onForget: () -> Unit,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val formatted = remember(d.fingerprint) { formatFingerprint(d.fingerprint) }
    val protocolColor = when (d.protocol) {
        "pq" -> Color(0xFF3584E4)
        "omemo2" -> Color(0xFF3A944A)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (d.thisDevice) Icons.Filled.Smartphone
                else if (d.protocol == "pq") Icons.Filled.Shield
                else Icons.Filled.Lock,
                contentDescription = null,
                tint = protocolColor,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (d.thisDevice) "This device (${d.deviceId})"
                    else if (d.label.isNotBlank()) "${d.label} (${d.deviceId})"
                    else "Device ${d.deviceId}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            val trustBg = when (d.trust) {
                "verified" -> Color(0xFF3A944A).copy(alpha = 0.16f)
                "trusted" -> MaterialTheme.colorScheme.primaryContainer
                "distrusted" -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.surfaceContainerHighest
            }
            val trustFg = when (d.trust) {
                "verified" -> Color(0xFF2EC27E)
                "trusted" -> MaterialTheme.colorScheme.onPrimaryContainer
                "distrusted" -> MaterialTheme.colorScheme.onErrorContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(shape = CircleShape, color = trustBg) {
                Text(
                    d.trust.replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = trustFg,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                .clickable {
                    context.copyText(formatted)
                    android.widget.Toast.makeText(context, "Fingerprint copied", android.widget.Toast.LENGTH_SHORT).show()
                }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                formatted,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.Filled.ContentCopy,
                contentDescription = "Copy fingerprint",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
        }
        if (!d.thisDevice) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (d.trust != "verified") {
                    AssistChip(
                        onClick = { vm.trustDevice(accountId, jid, d.deviceId, d.fingerprint, true, d.protocol) },
                        label = { Text("Verify") },
                        leadingIcon = { Icon(Icons.Filled.VerifiedUser, null, Modifier.size(16.dp)) }
                    )
                }
                if (d.trust != "distrusted") {
                    AssistChip(
                        onClick = { vm.trustDevice(accountId, jid, d.deviceId, d.fingerprint, false, d.protocol) },
                        label = { Text("Distrust") },
                        leadingIcon = { Icon(Icons.Filled.Block, null, Modifier.size(16.dp)) }
                    )
                }
                if (!d.own) {
                    AssistChip(
                        onClick = onForget,
                        label = { Text("Forget") },
                        leadingIcon = { Icon(Icons.Filled.DeleteOutline, null, Modifier.size(16.dp)) }
                    )
                } else if (d.protocol == "omemo2" || d.protocol == "pq") {
                    AssistChip(
                        onClick = onRemove,
                        label = { Text("Remove", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(Icons.Filled.DeleteOutline, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                        }
                    )
                }
            }
        }
    }
}

fun formatFingerprint(fp: String): String {
    val clean = fp.replace(" ", "").replace(":", "")
    return clean.chunked(8).joinToString(" ")
}
