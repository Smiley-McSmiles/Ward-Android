package org.ward.android.ui

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ward.android.BuildConfig
import org.ward.android.ConnectionState
import org.ward.android.data.*
import org.ward.android.updates.UpdateCheck
import org.ward.android.updates.UpdateInfo
import org.ward.android.util.SecretStore
import java.io.File

private fun connectionLabel(state: ConnectionState?): String = when (state?.state) {
    "online" -> "Online"
    "connecting" -> "Connecting…"
    "auth_error" -> "Session expired — sign in again"
    "error" -> state.error.ifBlank { "Connection error" }
    else -> "Offline"
}

@Composable
fun SettingsTab(vm: AppViewModel, accounts: List<AccountEntity>, states: Map<Long, ConnectionState>,
                pad: PaddingValues, onAddAccount: () -> Unit, onBack: (() -> Unit)? = null,
                onSwipeBack: (() -> Unit)? = null,
                initialPage: String? = null,
                onOpenServerAdmin: (Long) -> Unit = {}) {
    var page by remember(initialPage) { mutableStateOf(initialPage) }
    var search by remember { mutableStateOf("") }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    BackHandler(enabled = onBack != null) { onBack?.invoke() }
    // Keep the settings list composed underneath a subpage so a right-swipe reveals the list
    // progressively instead of flashing it into existence at the end of the gesture.
    val mainPage: @Composable () -> Unit = {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().padding(pad).statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) WardBackButton(onBack)
                Text("Settings", style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = if (onBack == null) 16.dp else 0.dp))
            }
            OutlinedTextField(search, { search = it },
                placeholder = { Text("Search settings",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal)) },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = if (search.isBlank()) null else ({
                    IconButton(onClick = { search = "" }) { Icon(Icons.Filled.Close, "Clear search") }
                }),
                textStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                singleLine = true, shape = MaterialTheme.shapes.extraLarge)
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = 36.dp)) {
                if (search.isNotBlank()) {
                    val results = SettingsSchema.specs.filter {
                        it.title.contains(search, true) || it.subtitle.contains(search, true) ||
                            (SettingsSchema.pages.firstOrNull { p -> p.first == it.page }?.second
                                ?.contains(search, true) == true)
                    }
                    item { SettingsSectionLabel("Results", "${results.size} matching setting${if (results.size == 1) "" else "s"}") }
                    item {
                        SettingsGroup {
                            if (results.isEmpty()) {
                                PanelListItem(headlineContent = { Text("No matching settings") },
                                    supportingContent = { Text("Try a different word, like “TURN”, “theme” or “notifications”.") },
                                    leadingContent = { Icon(Icons.Filled.SearchOff, null) })
                            } else {
                                results.forEachIndexed { index, spec ->
                                    if (index > 0) SettingsDivider()
                                    PanelListItem(
                                        headlineContent = { Text(spec.title, style = MaterialTheme.typography.titleMedium) },
                                        supportingContent = {
                                            Text(SettingsSchema.pages.firstOrNull { it.first == spec.page }?.second ?: spec.page)
                                        },
                                        leadingContent = { SettingsIconTile(pageIcon(spec.page), pageIconColor(spec.page)) },
                                        trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                                        modifier = Modifier.clickable {
                                            search = ""
                                            page = spec.page
                                        })
                                }
                            }
                        }
                    }
                } else {
                    item {
                        SettingsGroup {
                            if (accounts.isEmpty()) {
                                PanelListItem(headlineContent = { Text("No accounts yet", style = MaterialTheme.typography.titleMedium) },
                                    supportingContent = { Text("Add an XMPP or Matrix account to start messaging.") },
                                    leadingContent = { SettingsIconTile(Icons.Filled.PersonAdd, WardIconColors.green) },
                                    modifier = Modifier.clickable { onAddAccount() })
                            } else {
                                accounts.forEachIndexed { index, acc ->
                                    if (index > 0) SettingsDivider()
                                    val conn = states[acc.id]
                                    PanelListItem(
                                        headlineContent = { Text(acc.displayName, style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        supportingContent = {
                                            Text(acc.jid + " · " + connectionLabel(conn), maxLines = 1,
                                                overflow = TextOverflow.Ellipsis)
                                        },
                                        leadingContent = {
                                            Avatar(acc.displayName, 40, acc.color, photo = acc.avatar,
                                                show = if (conn?.state == "online") "available" else "offline")
                                        },
                                        trailingContent = {
                                            if (conn?.state == "online") {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(Icons.Filled.CheckCircle, null, Modifier.size(16.dp),
                                                        tint = MaterialTheme.colorScheme.primary)
                                                    Spacer(Modifier.width(5.dp))
                                                    Text("Online", style = MaterialTheme.typography.labelLarge,
                                                        color = MaterialTheme.colorScheme.primary)
                                                    Icon(Icons.Filled.ChevronRight, null)
                                                }
                                            } else {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    FilledTonalButton(onClick = {
                                                        scope.launch {
                                                            vm.connect(acc)
                                                            snackbar.showSnackbar("Connecting ${acc.displayName}…")
                                                        }
                                                    }) { Text("Connect") }
                                                    Icon(Icons.Filled.ChevronRight, null)
                                                }
                                            }
                                        },
                                        modifier = Modifier.clickable { page = "account:${acc.id}" })
                                }
                                SettingsDivider()
                                PanelListItem(headlineContent = { Text("Add account", style = MaterialTheme.typography.titleMedium) },
                                    leadingContent = { SettingsIconTile(Icons.Filled.PersonAdd, WardIconColors.green) },
                                    trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                                    modifier = Modifier.clickable { onAddAccount() })
                            }
                        }
                    }

                    val preferenceGroups = listOf(
                        listOf("general", "appearance"),
                        listOf("chats", "calls", "attachments"),
                        listOf("notifications", "encryption", "privacy", "security"),
                        listOf("storage", "advanced")
                    )
                    for (group in preferenceGroups) {
                        item {
                            SettingsGroup {
                                group.forEachIndexed { index, key ->
                                    val title = SettingsSchema.pages.firstOrNull { it.first == key }?.second ?: key
                                    if (index > 0) SettingsDivider()
                                    PanelListItem(
                                        headlineContent = { Text(title, style = MaterialTheme.typography.titleMedium) },
                                        supportingContent = pageSubtitle(key)?.let { subtitle -> { Text(subtitle) } },
                                        leadingContent = { SettingsIconTile(pageIcon(key), pageIconColor(key)) },
                                        trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                                        modifier = Modifier.clickable { page = key })
                                }
                            }
                        }
                    }
                    item {
                        SettingsGroup {
                            PanelListItem(headlineContent = { Text("About Ward", style = MaterialTheme.typography.titleMedium) },
                                supportingContent = { Text("Version, licences and project links") },
                                leadingContent = { SettingsIconTile(Icons.Filled.Info, WardIconColors.blue) },
                                trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                                modifier = Modifier.clickable { page = "about" })
                            SettingsDivider()
                            PanelListItem(headlineContent = { Text("Donate", style = MaterialTheme.typography.titleMedium) },
                                supportingContent = { Text("Support Ward’s development") },
                                leadingContent = { SettingsIconTile(Icons.Filled.Favorite, WardIconColors.pink) },
                                trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                                modifier = Modifier.clickable { page = "donate" })
                        }
                    }
                    item {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 20.dp)) {
                            Text("Ward ${BuildConfig.VERSION_NAME} for Android", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("XMPP · Matrix · OMEMO · Megolm · Markdown", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        WardSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    }
    Box(Modifier.fillMaxSize()) {
        val swipeBack = onSwipeBack ?: onBack
        if (swipeBack != null) {
            SwipeBack(onBack = swipeBack) { mainPage() }
        } else {
            mainPage()
        }
        val currentPage = page
        if (currentPage != null) {
            key(currentPage) {
                SwipeBack(onBack = { page = null }, enterFromRight = true) {
                    SettingsPage(vm, currentPage, accounts, states, onBack = { page = null },
                        onNavigate = { page = it }, onAddAccount = onAddAccount, onOpenServerAdmin = onOpenServerAdmin)
                }
            }
        }
    }
}

private fun pageSubtitle(key: String): String? = when (key) {
    "general" -> "Background, startup and battery"
    "appearance" -> "Theme, text, messages and chat list"
    "chats" -> "Writing, reactions and sharing"
    "calls" -> "Audio, relay servers and ringtones"
    "attachments" -> "Compression and automatic downloads"
    "notifications" -> "Content, highlighting, quiet hours and sounds"
    "encryption" -> "OMEMO, Megolm, OpenPGP, devices and keys"
    "privacy" -> "Photo metadata and messages from strangers"
    "security" -> "App lock, screen privacy and failed-attempt protection"
    "accounts" -> "Accounts, photos and status"
    "storage" -> "Cache size and downloaded files"
    "advanced" -> "Connection timings and diagnostics"
    else -> null
}

@Composable
fun SettingsSectionLabel(title: String, subtitle: String? = null) {
    Column(Modifier.padding(start = 26.dp, end = 26.dp, top = 14.dp, bottom = 4.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun pageIcon(key: String) = when (key) {
    "general" -> Icons.Filled.Tune
    "appearance" -> Icons.Filled.Palette
    "chats" -> Icons.AutoMirrored.Filled.Chat
    "calls" -> Icons.Filled.Call
    "attachments" -> Icons.Filled.AttachFile
    "notifications" -> Icons.Filled.Notifications
    "accounts" -> Icons.Filled.People
    "security" -> Icons.Filled.Lock
    "encryption" -> Icons.Filled.Security
    "privacy" -> Icons.Filled.VisibilityOff
    "storage" -> Icons.Filled.Storage
    "advanced" -> Icons.Filled.Tune
    else -> Icons.Filled.Settings
}

fun pageIconColor(key: String): Color = when (key) {
    "general" -> WardIconColors.blue
    "appearance" -> WardIconColors.orange
    "chats" -> WardIconColors.green
    "calls" -> WardIconColors.cyan
    "attachments" -> WardIconColors.yellow
    "notifications" -> WardIconColors.pink
    "encryption" -> WardIconColors.purple
    "privacy" -> WardIconColors.teal
    "security" -> WardIconColors.green
    "accounts" -> WardIconColors.blue
    "storage" -> WardIconColors.yellow
    "advanced" -> WardIconColors.grey
    "about" -> WardIconColors.blue
    "donate" -> WardIconColors.pink
    else -> WardIconColors.blue
}

@Composable
internal fun ActionRow(icon: ImageVector, title: String, subtitle: String? = null,
                      trailing: String? = null, enabled: Boolean = true,
                      showChevron: Boolean = true,
                      iconColor: Color = WardIconColors.blue, onClick: () -> Unit) {
    PanelListItem(
        headlineContent = { Text(title, style = MaterialTheme.typography.titleMedium) },
        supportingContent = if (subtitle == null) null else ({ Text(subtitle) }),
        leadingContent = { SettingsIconTile(icon, iconColor) },
        trailingContent = if (trailing != null || showChevron) ({
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (trailing != null) Text(trailing, style = MaterialTheme.typography.labelLarge)
                if (showChevron) Icon(Icons.Filled.ChevronRight, null)
            }
        }) else null,
        modifier = if (enabled) Modifier.clickable(onClick = onClick) else Modifier
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsPage(vm: AppViewModel, key: String, accounts: List<AccountEntity>, states: Map<Long, ConnectionState>,
                 onBack: () -> Unit, onNavigate: (String) -> Unit, onAddAccount: () -> Unit = {},
                 onOpenServerAdmin: (Long) -> Unit = {}) {
    BackHandler { onBack() }
    if (key.startsWith("account:")) {
        val accountId = key.substringAfter(':').toLongOrNull()
        if (accountId == null) { LaunchedEffect(Unit) { onBack() }; return }
        AccountSettingsPage(vm, accountId, accounts, states, onBack, onOpenServerAdmin)
        return
    }
    if (key == "about") { AboutPage(onBack, onDonate = { onNavigate("donate") }); return }
    if (key == "donate") { DonatePage(onBack); return }
    if (key == "security") { SecurityPage(vm, onBack); return }
    if (key == "xml") { XmlConsolePage(vm, onBack); return }
    if (key == "disco") { DiscoPage(vm, onBack); return }
    if (key == "storage") { StoragePage(vm, onBack); return }

    val state by vm.settings.state.collectAsState()
    val specs = SettingsSchema.specs.filter { it.page == key }
    val groups = specs.groupBy { it.group }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var repairing by remember { mutableStateOf(false) }
    var repairingPq by remember { mutableStateOf(false) }
    var cleaning by remember { mutableStateOf(false) }
    var diagRunning by remember { mutableStateOf(false) }
    var diagReport by remember { mutableStateOf<String?>(null) }
    var matrixActionKind by remember { mutableStateOf<String?>(null) } // verify | recovery | export | import
    var matrixActionAccount by remember { mutableStateOf<AccountEntity?>(null) }
    var matrixPickerAction by remember { mutableStateOf<String?>(null) }
    val matrixAccounts = remember(accounts) { accounts.filter { it.isMatrix } }
    val hasXmppAccounts = remember(accounts) { accounts.isEmpty() || accounts.any { !it.isMatrix } }
    val filteredGroups = remember(key, groups, hasXmppAccounts) {
        if (key == "encryption" && !hasXmppAccounts) {
            emptyMap()
        } else {
            groups
        }
    }
    fun launchMatrixAction(kind: String) {
        when {
            matrixAccounts.isEmpty() -> scope.launch { snackbar.showSnackbar("Add a Matrix account first") }
            matrixAccounts.size == 1 -> {
                matrixActionAccount = matrixAccounts.first()
                matrixActionKind = kind
            }
            else -> matrixPickerAction = kind
        }
    }
    var devicesAccount by remember { mutableStateOf<AccountEntity?>(null) }
    val context = LocalContext.current
    val title = SettingsSchema.pages.firstOrNull { it.first == key }?.second ?: key

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { WardSnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
                navigationIcon = { WardBackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(bottom = 34.dp)) {
            item { PageIntro(key) }
            for ((group, list) in filteredGroups) {
                item { SettingsSectionLabel(group) }
                item {
                    SettingsGroup {
                        list.forEachIndexed { index, spec ->
                            if (index > 0) SettingsDivider()
                            SettingRow(vm, spec, state[spec.key] ?: spec.default.toString())
                        }
                    }
                }
            }
            when (key) {
                "calls" -> {
                    item {
                        SettingsGroup {
                            ActionRow(Icons.Filled.PhoneInTalk, "Call diagnostics",
                                "Connection timeout, relay candidates and ICE errors are written to the XML console.",
                                iconColor = WardIconColors.cyan)
                            { onNavigate("xml") }
                        }
                    }
                }
                "general" -> {
                    item { SettingsSectionLabel("Battery") }
                    item { BatteryGroup() }
                    item { SettingsSectionLabel("Info") }
                    item {
                        SettingsGroup {
                            ActionRow(Icons.Filled.Info, "About Ward", "Version, licences and project links",
                                iconColor = WardIconColors.blue) { onNavigate("about") }
                            SettingsDivider()
                            ActionRow(Icons.Filled.Favorite, "Donate", "Support Ward’s development",
                                iconColor = WardIconColors.pink) { onNavigate("donate") }
                        }
                    }
                }
                "encryption" -> {
                    item {
                        SettingsSectionLabel("Your devices", "Tap an account to view fingerprints, verify devices, or back up keys")
                    }
                    item {
                        SettingsGroup {
                            if (accounts.isEmpty()) {
                                ActionRow(Icons.Filled.Devices, "Add an account",
                                    "Sign in to manage devices and encryption keys",
                                    iconColor = WardIconColors.teal) { onAddAccount() }
                            } else {
                                accounts.forEachIndexed { idx, acc ->
                                    if (idx > 0) SettingsDivider()
                                    ActionRow(Icons.Filled.Devices, acc.displayName,
                                        acc.jid,
                                        iconColor = WardIconColors.teal) {
                                        devicesAccount = acc
                                    }
                                }
                            }
                        }
                    }
                    if (matrixAccounts.isNotEmpty()) {
                        item { SettingsSectionLabel("Matrix E2EE", "Verify sessions, manage recovery keys, and back up room keys") }
                        item {
                            SettingsGroup {
                                ActionRow(Icons.Filled.VerifiedUser, "SAS / QR Verification",
                                    "Verify your own Matrix devices or another user’s session",
                                    iconColor = WardIconColors.green) { launchMatrixAction("verify") }
                                SettingsDivider()
                                ActionRow(Icons.Filled.Key, "Recovery Key & Backup",
                                    "Unlock Secret Storage (SSSS) or set up a Matrix recovery key",
                                    iconColor = WardIconColors.purple) { launchMatrixAction("recovery") }
                                SettingsDivider()
                                ActionRow(Icons.Filled.UploadFile, "Export Matrix room keys",
                                    "Save an encrypted Megolm key backup file",
                                    iconColor = WardIconColors.blue) { launchMatrixAction("export") }
                                SettingsDivider()
                                ActionRow(Icons.Filled.Download, "Import Matrix room keys",
                                    "Restore Megolm room keys from an exported backup file",
                                    iconColor = WardIconColors.teal) { launchMatrixAction("import") }
                            }
                        }
                    }
                    item { SettingsSectionLabel("Maintenance") }
                    item {
                        SettingsGroup {
                            if (hasXmppAccounts) {
                                ActionRow(Icons.Filled.Shield, if (repairingPq) "Repairing Ward PQ…" else "Repair Ward PQ",
                                    "Rotate prekeys, clear stale PQ sessions and publish a fresh bundle",
                                    iconColor = WardIconColors.blue, enabled = !repairingPq) {
                                    repairingPq = true
                                    vm.repairPq { result ->
                                        repairingPq = false
                                        scope.launch { snackbar.showSnackbar(result, withDismissAction = true,
                                            duration = SnackbarDuration.Long) }
                                    }
                                }
                                SettingsDivider()
                                ActionRow(Icons.Filled.Build, if (repairing) "Repairing OMEMO 2…" else "Repair OMEMO 2",
                                    "Rebuild this device’s OMEMO 2 keys and publish a fresh bundle",
                                    iconColor = WardIconColors.orange, enabled = !repairing) {
                                    repairing = true
                                    vm.repairOmemo2 { result ->
                                        repairing = false
                                        scope.launch { snackbar.showSnackbar(result, withDismissAction = true,
                                            duration = SnackbarDuration.Long) }
                                    }
                                }
                                SettingsDivider()
                            }
                            ActionRow(Icons.Filled.BugReport, if (diagRunning) "Running diagnostics…" else "Encryption diagnostics",
                                "Check PQ, OMEMO 2, legacy OMEMO, and Matrix E2EE health, prekeys, and status",
                                iconColor = WardIconColors.teal, enabled = !diagRunning) {
                                diagRunning = true
                                vm.encryptionDiagnostics { report ->
                                    diagRunning = false
                                    diagReport = report
                                }
                            }
                            SettingsDivider()
                            ActionRow(Icons.Filled.DeleteSweep, if (cleaning) "Cleaning up…" else "Clean up old keys and devices",
                                "Fetch the server’s device list, republish this device and remove stale local keys",
                                iconColor = WardIconColors.red, enabled = !cleaning) {
                                cleaning = true
                                vm.cleanUpKeys { result ->
                                    cleaning = false
                                    scope.launch { snackbar.showSnackbar(result, withDismissAction = true,
                                        duration = SnackbarDuration.Long) }
                                }
                            }
                            if (repairingPq || repairing || cleaning || diagRunning) {
                                SettingsDivider()
                                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                    Spacer(Modifier.height(8.dp))
                                    val statusText = when {
                                        repairingPq -> "Rotating and publishing Ward PQ prekeys…"
                                        repairing -> "Generating and publishing OMEMO 2 keys…"
                                        diagRunning -> "Checking encryption keys and server PEP status…"
                                        else -> "Comparing local keys with the server…"
                                    }
                                    Text(statusText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                "advanced" -> {
                    item { SettingsSectionLabel("Diagnostics") }
                    item {
                        SettingsGroup {
                            ActionRow(Icons.Filled.BugReport, if (diagRunning) "Running diagnostics…" else "Encryption diagnostics",
                                "Inspect PQ, OMEMO 2, and legacy OMEMO health and recent decrypt errors",
                                iconColor = WardIconColors.purple, enabled = !diagRunning) {
                                diagRunning = true
                                vm.encryptionDiagnostics { report ->
                                    diagRunning = false
                                    diagReport = report
                                }
                            }
                            SettingsDivider()
                            ActionRow(Icons.Filled.Code, "Protocol console", "Watch, search and send raw XMPP stanzas or Matrix state events",
                                iconColor = WardIconColors.blue) { onNavigate("xml") }
                            SettingsDivider()
                            ActionRow(Icons.Filled.Dns, "Service discovery", "Browse server features and discovery metadata",
                                iconColor = WardIconColors.teal) { onNavigate("disco") }
                        }
                    }
                }
                "accounts" -> {
                    item {
                        SettingsGroup {
                            if (accounts.isEmpty()) {
                                ActionRow(Icons.Filled.PersonAdd, "Add account", "Sign in to an XMPP or Matrix server",
                                    iconColor = WardIconColors.green) { onAddAccount() }
                            } else {
                                accounts.forEachIndexed { index, acc ->
                                    if (index > 0) SettingsDivider()
                                    val conn = states[acc.id]
                                    ActionRow(Icons.Filled.AccountCircle, acc.displayName,
                                        acc.jid + " · " + connectionLabel(conn),
                                        trailing = when (conn?.state) {
                                            "online" -> "Online"
                                            "auth_error" -> "Sign in"
                                            else -> "Connect"
                                        },
                                        showChevron = false) {
                                        onNavigate("account:${acc.id}")
                                    }
                                }
                                SettingsDivider()
                                ActionRow(Icons.Filled.PersonAdd, "Add account", "Sign in to another XMPP or Matrix server",
                                    iconColor = WardIconColors.green) { onAddAccount() }
                            }
                        }
                    }
                }
            }
        }
    }
    val devAcc = devicesAccount
    if (devAcc != null) {
        DevicesSheet(vm, devAcc.id, devAcc.jid, own = true) { devicesAccount = null }
    }
    matrixPickerAction?.let { kind ->
        AlertDialog(
            onDismissRequest = { matrixPickerAction = null },
            title = { Text("Choose Matrix account") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    matrixAccounts.forEach { acc ->
                        Surface(
                            onClick = {
                                matrixPickerAction = null
                                matrixActionAccount = acc
                                matrixActionKind = kind
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = wardPanelColor(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Avatar(acc.displayName, 36, acc.color, photo = acc.avatar)
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(acc.displayName, fontWeight = FontWeight.Medium)
                                    Text(acc.jid, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { matrixPickerAction = null }) { Text("Cancel") } }
        )
    }
    val mxAcc = matrixActionAccount
    val mxKind = matrixActionKind
    if (mxAcc != null && mxKind != null) {
        val mxSession = vm.core.matrixSession(mxAcc.id)
        if (mxSession == null) {
            LaunchedEffect(mxAcc.id, mxKind) {
                matrixActionKind = null
                matrixActionAccount = null
                snackbar.showSnackbar("Connect ${mxAcc.displayName} first")
            }
        } else {
            when (mxKind) {
                "verify" -> MatrixVerifySheet(mxSession, mxAcc.jid, "*") {
                    matrixActionKind = null; matrixActionAccount = null
                }
                "recovery" -> MatrixRecoverySheet(mxSession) {
                    matrixActionKind = null; matrixActionAccount = null
                }
                "export", "import" -> MatrixKeyBackupFileDialog(
                    isExport = mxKind == "export",
                    session = mxSession,
                    onDone = { msg ->
                        matrixActionKind = null; matrixActionAccount = null
                        scope.launch { snackbar.showSnackbar(msg) }
                    },
                    onDismiss = { matrixActionKind = null; matrixActionAccount = null }
                )
            }
        }
    }
    val report = diagReport
    if (report != null) {
        AlertDialog(
            onDismissRequest = { diagReport = null },
            title = { Text("Encryption diagnostics") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        report,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val cb = context.getSystemService(android.content.ClipboardManager::class.java)
                    cb?.setPrimaryClip(android.content.ClipData.newPlainText("Ward Encryption Diagnostics", report))
                    diagReport = null
                    scope.launch { snackbar.showSnackbar("Copied diagnostic report") }
                }) { Text("Copy report") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        diagReport = null
                        diagRunning = true
                        vm.encryptionDiagnostics { fresh ->
                            diagRunning = false
                            diagReport = fresh
                        }
                    }) { Text("Re-run") }
                    TextButton(onClick = { diagReport = null }) { Text("Close") }
                }
            },
        )
    }
}

@Composable
fun PageIntro(key: String) {
    val (icon, title, body) = when (key) {
        "calls" -> Triple(Icons.Filled.Call, "Audio and video calls",
            "XMPP calls use Jingle signalling with WebRTC media; Matrix uses VoIP v1 and MatrixRTC/LiveKit when available.")
        "encryption" -> Triple(Icons.Filled.Security, "Private by default",
            "XMPP prefers Ward PQ (post-quantum) and OMEMO; Matrix uses Olm/Megolm E2EE with cross-signing and secret storage.")
        "privacy" -> Triple(Icons.Filled.VisibilityOff, "Control what leaves this device",
            "Strip metadata from photos and decide how Ward handles messages from people you have not added.")
        "notifications" -> Triple(Icons.Filled.Notifications, "Stay reachable, not interrupted",
            "Choose what a notification reveals, when it stays quiet, and which words should always get through.")
        "appearance" -> Triple(Icons.Filled.Palette, "Make Ward yours",
            "Every colour role follows the accent you pick, including cards, sheets, sliders and dialogs.")
        "chats" -> Triple(Icons.AutoMirrored.Filled.Chat, "Conversations",
            "Writing behaviour, reactions and the receipts and markers you share with other people.")
        "attachments" -> Triple(Icons.Filled.AttachFile, "Photos, videos and files",
            "Reduce upload sizes without giving up control over what downloads automatically.")
        "general" -> Triple(Icons.Filled.Tune, "Everyday behaviour",
            "Keep Ward connected in the background and choose how it starts after a reboot.")
        "storage" -> Triple(Icons.Filled.Storage, "Space on this phone",
            "See what downloaded media and thumbnails are using, and clear them safely.")
        "advanced" -> Triple(Icons.Filled.Tune, "For troubleshooting",
            "Connection timings and the raw protocol tools used to diagnose a server.")
        "accounts" -> Triple(Icons.Filled.People, "Accounts on this device",
            "Manage your XMPP and Matrix accounts, each with its own profile, encryption identity and settings.")
        "security" -> Triple(Icons.Filled.Lock, "Lock Ward",
            "A PIN, password or pattern keeps local messages and encryption keys private. You can also block screenshots and the recent-apps preview.")
        else -> Triple(Icons.Filled.Settings, "Preferences", "")
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
        SettingsIconTile(icon, pageIconColor(key), 44)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            if (body.isNotBlank()) Text(body, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp))
        }
    }
}

@Composable
private fun BatteryGroup() {
    val context = LocalContext.current
    val power = context.getSystemService(PowerManager::class.java)
    val ignoring = power?.isIgnoringBatteryOptimizations(context.packageName) == true
    ActionRow(Icons.Filled.BatterySaver, "Battery optimisation",
        if (ignoring) "Ward is exempt; Android will not stop it in the background."
        else "Android may pause Ward in the background. Allow it to run without restrictions.",
        trailing = if (ignoring) "Exempt" else "Optimised", showChevron = false,
        iconColor = WardIconColors.green) {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        runCatching { context.startActivity(intent) }.onFailure {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")))
        }
    }
}

@Composable
private fun ColorPickerDialog(spec: SettingSpec, current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    val initial = runCatching { android.graphics.Color.parseColor(current) }
        .getOrElse { android.graphics.Color.parseColor(spec.default.toString()) }
    var r by remember { mutableIntStateOf(android.graphics.Color.red(initial)) }
    var g by remember { mutableIntStateOf(android.graphics.Color.green(initial)) }
    var b by remember { mutableIntStateOf(android.graphics.Color.blue(initial)) }
    var hexText by remember { mutableStateOf(String.format("#%02X%02X%02X", r, g, b)) }
    val presets = listOf("#E01B24", "#3A944A", "#3584E4", "#2190A4", "#C88800", "#ED5B00", "#D56199", "#9141AC", "#6F8396")
    fun syncFromRgb(nr: Int, ng: Int, nb: Int) {
        r = nr; g = ng; b = nb
        hexText = String.format("#%02X%02X%02X", nr, ng, nb)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(spec.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape)
                            .background(Color(r / 255f, g / 255f, b / 255f))
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                    )
                    OutlinedTextField(
                        value = hexText,
                        onValueChange = { txt ->
                            hexText = txt
                            if (Regex("^#[0-9A-Fa-f]{6}$").matches(txt.trim())) {
                                val c = android.graphics.Color.parseColor(txt.trim())
                                r = android.graphics.Color.red(c)
                                g = android.graphics.Color.green(c)
                                b = android.graphics.Color.blue(c)
                            }
                        },
                        singleLine = true,
                        label = { Text("Hex colour") },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (p in presets) {
                        val pc = parseColor(p)
                        Box(
                            Modifier.size(26.dp).clip(CircleShape).background(pc)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                .clickable {
                                    val c = android.graphics.Color.parseColor(p)
                                    syncFromRgb(android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c))
                                }
                        )
                    }
                }
                Text("Red: $r", style = MaterialTheme.typography.labelMedium)
                Slider(value = r.toFloat(), onValueChange = { syncFromRgb(it.toInt(), g, b) }, valueRange = 0f..255f)
                Text("Green: $g", style = MaterialTheme.typography.labelMedium)
                Slider(value = g.toFloat(), onValueChange = { syncFromRgb(r, it.toInt(), b) }, valueRange = 0f..255f)
                Text("Blue: $b", style = MaterialTheme.typography.labelMedium)
                Slider(value = b.toFloat(), onValueChange = { syncFromRgb(r, g, it.toInt()) }, valueRange = 0f..255f)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(String.format("#%02X%02X%02X", r, g, b)) }) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onSave(spec.default.toString()) }) { Text("Reset") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@Composable
fun SettingRow(vm: AppViewModel, spec: SettingSpec, value: String) {
    when (spec.type) {
        SettingType.BOOL -> {
            val enabled = value.toBoolean()
            if (spec.key == "chats.remote_locate") {
                val context = LocalContext.current
                val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
                var permTick by remember { mutableIntStateOf(0) }
                DisposableEffect(lifecycleOwner) {
                    val obs = androidx.lifecycle.LifecycleEventObserver { _, ev ->
                        if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME) permTick++
                    }
                    lifecycleOwner.lifecycle.addObserver(obs)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
                }
                val fineGranted = remember(permTick) {
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        context, android.Manifest.permission.ACCESS_FINE_LOCATION
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                }
                val bgGranted = remember(permTick) {
                    android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q ||
                        androidx.core.content.ContextCompat.checkSelfPermission(
                            context, android.Manifest.permission.ACCESS_BACKGROUND_LOCATION
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                }
                val permLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { permTick++ }
                fun openAppLocationSettings() {
                    val intent = android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", context.packageName, null)
                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                }
                Column {
                    PanelListItem(
                        headlineContent = { Text(spec.title, style = MaterialTheme.typography.titleMedium) },
                        supportingContent = if (spec.subtitle.isBlank()) null else ({ Text(spec.subtitle) }),
                        trailingContent = {
                            Switch(checked = enabled, onCheckedChange = { on ->
                                vm.settings.set(spec.key, on)
                                if (on && !fineGranted) {
                                    permLauncher.launch(arrayOf(
                                        android.Manifest.permission.ACCESS_FINE_LOCATION,
                                        android.Manifest.permission.ACCESS_COARSE_LOCATION
                                    ))
                                }
                            })
                        }
                    )
                    if (enabled && (!fineGranted || !bgGranted)) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    if (!fineGranted) "Grant Location permission so /locate can read GPS."
                                    else "Set Location permission to \"Allow all the time\" so /locate works in the background.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    if (!fineGranted) {
                                        permLauncher.launch(arrayOf(
                                            android.Manifest.permission.ACCESS_FINE_LOCATION,
                                            android.Manifest.permission.ACCESS_COARSE_LOCATION
                                        ))
                                    } else {
                                        openAppLocationSettings()
                                    }
                                }) {
                                    Text(if (!fineGranted) "Grant" else "Settings")
                                }
                            }
                        }
                    }
                }
            } else {
                PanelListItem(
                    headlineContent = { Text(spec.title, style = MaterialTheme.typography.titleMedium) },
                    supportingContent = if (spec.subtitle.isBlank()) null else ({ Text(spec.subtitle) }),
                    trailingContent = {
                        Switch(checked = enabled, onCheckedChange = { vm.settings.set(spec.key, it) })
                    })
            }
        }
        SettingType.CHOICE -> {
            var open by remember { mutableStateOf(false) }
            val label = spec.choices.firstOrNull { it.value.toString() == value }?.label ?: value
            PanelListItem(
                headlineContent = { Text(spec.title, style = MaterialTheme.typography.titleMedium) },
                supportingContent = if (spec.subtitle.isBlank()) null else ({ Text(spec.subtitle) }),
                trailingContent = {
                    Box {
                        TextButton(onClick = { open = true }) {
                            Text(label)
                            Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(18.dp))
                        }
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            for (ch in spec.choices) DropdownMenuItem(
                                text = { Text(ch.label) },
                                trailingIcon = if (ch.value.toString() == value) ({
                                    Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary)
                                }) else null,
                                onClick = { vm.settings.set(spec.key, ch.value); open = false })
                        }
                    }
                })
        }
        SettingType.INT -> {
            if ((spec.max ?: 100) - (spec.min ?: 0) > 1000) {
                var dialog by remember { mutableStateOf(false) }
                PanelListItem(headlineContent = { Text(spec.title, style = MaterialTheme.typography.titleMedium) },
                    supportingContent = { Text(if (spec.subtitle.isBlank()) "$value${spec.unit}" else "${spec.subtitle} · $value${spec.unit}") },
                    trailingContent = { Icon(Icons.Filled.Edit, null) },
                    modifier = Modifier.clickable { dialog = true })
                if (dialog) NumberDialog(spec, value, onDismiss = { dialog = false }) {
                    vm.settings.set(spec.key, it); dialog = false
                }
            } else {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(spec.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Surface(shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.secondaryContainer) {
                            Text("$value${spec.unit}", modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Slider(value = value.toFloatOrNull() ?: 0f,
                        onValueChange = { vm.settings.set(spec.key, it.toInt()) },
                        valueRange = (spec.min ?: 0).toFloat()..(spec.max ?: 100).toFloat(),
                        steps = (((spec.max ?: 100) - (spec.min ?: 0)) / spec.step.coerceAtLeast(1) - 1).coerceAtLeast(0))
                    if (spec.subtitle.isNotBlank()) Text(spec.subtitle, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        SettingType.COLOR -> {
            var dialog by remember { mutableStateOf(false) }
            val hex = value.ifBlank { spec.default.toString() }
            val swatch = parseColor(hex)
            PanelListItem(
                headlineContent = { Text(spec.title, style = MaterialTheme.typography.titleMedium) },
                supportingContent = { Text(if (spec.subtitle.isBlank()) hex else "${spec.subtitle} · $hex") },
                trailingContent = {
                    Box(
                        Modifier.size(28.dp).clip(CircleShape).background(swatch)
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                    )
                },
                modifier = Modifier.clickable { dialog = true })
            if (dialog) ColorPickerDialog(spec, hex, onDismiss = { dialog = false }) { chosen ->
                vm.settings.set(spec.key, chosen); dialog = false
            }
        }
        SettingType.TEXT, SettingType.LIST, SettingType.TIME_RANGE -> {
            var dialog by remember { mutableStateOf(false) }
            if (spec.key == "chats.remote_locate_contacts") {
                val selectedCount = value.split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }.size
                val summary = if (selectedCount == 0) spec.subtitle
                    else "$selectedCount trusted contact${if (selectedCount == 1) "" else "s"} selected"
                PanelListItem(
                    headlineContent = { Text(spec.title, style = MaterialTheme.typography.titleMedium) },
                    supportingContent = { Text(summary, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    trailingContent = { Icon(Icons.Filled.People, null) },
                    modifier = Modifier.clickable { dialog = true })
                if (dialog) {
                    TrustedLocateContactsDialog(vm, value, onDismiss = { dialog = false }) { chosen ->
                        vm.settings.set(spec.key, chosen); dialog = false
                    }
                }
            } else {
                PanelListItem(
                    headlineContent = { Text(spec.title, style = MaterialTheme.typography.titleMedium) },
                    supportingContent = {
                        Text(if (value.isBlank()) (spec.subtitle.ifBlank { "Default" }) else value.take(90),
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    },
                    trailingContent = { Icon(Icons.Filled.Edit, null) },
                    modifier = Modifier.clickable { dialog = true })
                if (dialog) {
                    TextValueDialog(spec, value, onDismiss = { dialog = false }) {
                        vm.settings.set(spec.key, it); dialog = false
                    }
                }
            }
        }
    }
}

@Composable
private fun TrustedLocateContactsDialog(
    vm: AppViewModel,
    value: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    val contacts by vm.contacts.collectAsState()
    val chats by vm.chats.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val ownJids = remember(accounts) { accounts.map { it.jid.lowercase() }.toSet() }
    var selected by remember(value) {
        mutableStateOf(
            value.split('\n', ',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        )
    }
    var filter by remember { mutableStateOf("") }

    data class PickerEntry(val jid: String, val name: String, val avatar: String)
    val allEntries = remember(contacts, chats, ownJids, selected) {
        val map = linkedMapOf<String, PickerEntry>()
        contacts.forEach { c ->
            val key = c.jid.trim().lowercase()
            if (key.isNotEmpty() && key !in ownJids) {
                map[key] = PickerEntry(key, c.name.ifBlank { key }, c.avatar)
            }
        }
        chats.filter { !it.isGroup }.forEach { ch ->
            val key = ch.jid.trim().lowercase()
            if (key.isNotEmpty() && key !in ownJids && key !in map) {
                map[key] = PickerEntry(key, ch.displayName.ifBlank { key }, ch.avatar)
            }
        }
        selected.forEach { key ->
            if (key !in map) map[key] = PickerEntry(key, key, "")
        }
        map.values.sortedWith(compareByDescending<PickerEntry> { it.jid in selected }.thenBy { it.name.lowercase() })
    }
    val q = filter.trim().lowercase()
    val shown = if (q.isEmpty()) allEntries else allEntries.filter {
        it.name.lowercase().contains(q) || it.jid.contains(q)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Trusted contacts for /locate") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "Selected contacts can send /locate in a direct chat to request this phone's one-time location.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    placeholder = { Text("Search contacts or enter JID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = if (q.contains('@') && q !in selected) ({
                        IconButton(onClick = {
                            selected = selected + q
                            filter = ""
                        }) { Icon(Icons.Filled.Add, "Add address") }
                    }) else null
                )
                Spacer(Modifier.height(8.dp))
                if (shown.isEmpty()) {
                    Text(
                        "No matching contacts. Type a full XMPP address above to add one.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(shown, key = { it.jid }) { entry ->
                            val isChecked = entry.jid in selected
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selected = if (isChecked) selected - entry.jid else selected + entry.jid
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        selected = if (checked) selected + entry.jid else selected - entry.jid
                                    }
                                )
                                Spacer(Modifier.width(6.dp))
                                Avatar(entry.name, 32, photo = entry.avatar)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(entry.name, style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (entry.name != entry.jid) {
                                        Text(entry.jid, style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(selected.sorted().joinToString("\n")) }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun TextValueDialog(spec: SettingSpec, value: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(value) }
    var error by remember { mutableStateOf("") }
    val isPassword = spec.key.contains("password") || spec.key.contains("secret")
    val isList = spec.type == SettingType.LIST
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(spec.title) },
        text = {
            Column {
                if (spec.subtitle.isNotBlank()) {
                    Text(spec.subtitle, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; error = "" },
                    minLines = if (isList) 5 else 1,
                    maxLines = if (isList) 10 else 5,
                    label = { Text(if (isList) "One per line" else "Value") },
                    placeholder = if (spec.type == SettingType.TIME_RANGE) ({ Text("22:00-07:00") }) else null,
                    visualTransformation = if (isPassword) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    keyboardOptions = if (isPassword) KeyboardOptions(keyboardType = KeyboardType.Password)
                        else KeyboardOptions.Default,
                    modifier = Modifier.fillMaxWidth(),
                    isError = error.isNotBlank(),
                    supportingText = if (error.isNotBlank()) ({ Text(error) }) else null
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (spec.type == SettingType.TIME_RANGE && text.isNotBlank() && !Regex("^\\d{1,2}:\\d{2}\\s*-\\s*\\d{1,2}:\\d{2}$").matches(text.trim())) {
                    error = "Use a range like 22:00-07:00"
                } else {
                    onSave(text.trim())
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun NumberDialog(spec: SettingSpec, value: String, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    var text by remember { mutableStateOf(value) }
    var error by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(spec.title) },
        text = {
            Column {
                if (spec.subtitle.isNotBlank()) Text(spec.subtitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(text, { text = it.filter { c -> c.isDigit() }; error = "" },
                    label = { Text("Value${if (spec.unit.isNotBlank()) " in ${spec.unit}" else ""}") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = error.isNotBlank(),
                    supportingText = if (error.isNotBlank()) ({ Text(error) }) else null)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val n = text.toIntOrNull()
                if (n == null || n < (spec.min ?: 0) || n > (spec.max ?: Int.MAX_VALUE)) {
                    error = "Enter a number between ${spec.min} and ${spec.max}"
                } else onSave(n)
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountSettingsPage(vm: AppViewModel, id: Long, accounts: List<AccountEntity>, states: Map<Long, ConnectionState>,
                        onBack: () -> Unit, onOpenServerAdmin: (Long) -> Unit = {}) {
    val acc = accounts.firstOrNull { it.id == id }
    var nick by remember { mutableStateOf(acc?.nickname ?: "") }
    var password by remember { mutableStateOf("") }
    var oldPassword by remember { mutableStateOf("") }
    var confirmRemove by remember { mutableStateOf(false) }
    var logoutOnRemove by remember { mutableStateOf(true) }
    var showDevices by remember { mutableStateOf(false) }
    var qrOpen by remember { mutableStateOf(false) }
    var pgpFingerprint by remember { mutableStateOf("") }
    var pgpBusy by remember { mutableStateOf(false) }
    var savingName by remember { mutableStateOf(false) }
    var changingPassword by remember { mutableStateOf(false) }
    var showMatrixVerify by remember { mutableStateOf(false) }
    var showMatrixRecovery by remember { mutableStateOf(false) }
    var matrixKeyBackupExport by remember { mutableStateOf<Boolean?>(null) }
    var showActiveSessions by remember { mutableStateOf(false) }
    var showIgnoredUsers by remember { mutableStateOf(false) }
    var showPushRules by remember { mutableStateOf(false) }
    var show3pids by remember { mutableStateOf(false) }
    var showDeactivateConfirm by remember { mutableStateOf(false) }
    var deviceName by remember(acc?.id) { mutableStateOf("") }
    var oidcUrl by remember(acc?.id) { mutableStateOf("") }
    var syncMode by remember(acc?.id) { mutableStateOf("sliding") }
    var encryptNewRooms by remember(acc?.id) { mutableStateOf(true) }
    var privateReceipts by remember(acc?.id) { mutableStateOf(false) }
    var blockUnverified by remember(acc?.id) { mutableStateOf(false) }
    var preferMatrixRtc by remember(acc?.id) { mutableStateOf(true) }
    var autoBackup by remember(acc?.id) { mutableStateOf(true) }
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    if (acc == null) { LaunchedEffect(Unit) { onBack() }; return }
    val matrixSession = if (acc.isMatrix) vm.core.matrixSession(acc.id) else null
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        org.ward.android.util.AppLockStore.endExternalActivity()
        if (uri != null) {
            scope.launch {
                val result = runCatching {
                    val file = File(context.filesDir, "profile-${acc.id}-${System.currentTimeMillis()}.jpg")
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } }
                    }
                    val bytes = withContext(Dispatchers.IO) { file.readBytes() }
                    val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                    val current = vm.core.account(acc.id) ?: acc
                    vm.core.updateAccount(current.copy(avatar = Uri.fromFile(file).toString()))
                    vm.core.setAccountOption(current, "avatar_dirty", "true")
                    if (acc.isMatrix) {
                        matrixSession?.updateProfile(nick, file.absolutePath, mime)?.getOrThrow()
                    } else {
                        vm.core.xmppSession(acc.id)?.publishAvatar(bytes, mime)
                    }
                }
                val online = vm.core.isOnline(acc.id)
                snackbar.showSnackbar(result.fold({
                    if (online) "Profile photo saved and published" else "Profile photo saved; it will publish when connected"
                }, {
                    "Could not save the photo: ${it.message ?: "unknown error"}"
                }))
            }
        }
    }
    LaunchedEffect(acc.id) {
        if (acc.isMatrix) {
            deviceName = vm.core.accountOption(acc, "device_name").ifBlank { "Ward Android" }
            oidcUrl = vm.core.accountOption(acc, "oidc_account_mgmt_url")
            syncMode = vm.core.accountOption(acc, "sync_mode").ifBlank { vm.settings.string("matrix.sync_mode", "sliding") }
            encryptNewRooms = vm.core.accountOption(acc, "encrypt_new_rooms").ifBlank { vm.settings.string("matrix.encrypt_new_rooms", "true") }.toBoolean()
            privateReceipts = vm.core.accountOption(acc, "private_read_receipts").ifBlank { vm.settings.string("matrix.private_read_receipts", "false") }.toBoolean()
            blockUnverified = vm.core.accountOption(acc, "block_unverified").ifBlank { vm.settings.string("matrix.block_unverified", "false") }.toBoolean()
            preferMatrixRtc = vm.core.accountOption(acc, "prefer_matrix_rtc").ifBlank { vm.settings.string("matrix.prefer_matrix_rtc", "true") }.toBoolean()
            autoBackup = vm.core.accountOption(acc, "auto_backup").ifBlank { vm.settings.string("matrix.auto_backup", "true") }.toBoolean()
        } else {
            pgpFingerprint = vm.core.accountOption(acc, "pgp_key")
        }
    }
    val state = states[acc.id]
    var matrixReauthOpen by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { WardSnackbarHost(snackbar) },
        topBar = {
            TopAppBar(title = { Text(acc.displayName, style = MaterialTheme.typography.headlineSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { WardBackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background))
        }
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(bottom = 34.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(acc.displayName, 72, acc.color, photo = acc.avatar)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(acc.jid, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(connectionLabel(state), style = MaterialTheme.typography.bodySmall,
                            color = if (state?.state == "online") MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item { SettingsSectionLabel("Connection") }
            item {
                SettingsGroup {
                    PanelListItem(
                        headlineContent = { Text(if (state?.state == "online") "Connected" else "Not connected",
                            style = MaterialTheme.typography.titleMedium) },
                        supportingContent = {
                            Text(state?.error?.takeIf { it.isNotBlank() } ?: if (state?.state == "online")
                                "Messages and calls are arriving on this device." else "Ward reconnects automatically when it can.")
                        },
                        leadingContent = { Icon(if (state?.state == "online") Icons.Filled.CloudDone else Icons.Filled.CloudOff, null) }
                    )
                    SettingsDivider()
                    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state?.state == "online") {
                            OutlinedButton(onClick = {
                                vm.disconnect(acc)
                                scope.launch { snackbar.showSnackbar("Disconnected ${acc.displayName}") }
                            }) { Text("Disconnect") }
                        } else if (acc.isMatrix && state?.state == "auth_error") {
                            Button(onClick = { matrixReauthOpen = true }) { Text("Sign in again") }
                        } else {
                            Button(onClick = {
                                vm.connect(acc)
                                scope.launch { snackbar.showSnackbar("Connecting ${acc.displayName}…") }
                            }) { Text("Connect") }
                            if (acc.isMatrix) {
                                OutlinedButton(onClick = { matrixReauthOpen = true }) { Text("Sign in again") }
                            }
                        }
                        OutlinedButton(onClick = { qrOpen = true }) {
                            Icon(Icons.Filled.QrCode2, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share address")
                        }
                    }
                }
            }

            item { SettingsSectionLabel("Profile") }
            item {
                SettingsGroup {
                    PanelListItem(
                        headlineContent = { Text("Profile photo", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text(if (acc.isMatrix) "Uploaded to your Matrix homeserver (MXC) so contacts see it" else "Published with your XMPP profile so contacts see it") },
                        leadingContent = { Avatar(acc.displayName, 40, acc.color, photo = acc.avatar) },
                        trailingContent = {
                            OutlinedButton(onClick = {
                                org.ward.android.util.AppLockStore.beginExternalActivity()
                                runCatching { pickPhoto.launch("image/*") }
                                    .onFailure { org.ward.android.util.AppLockStore.endExternalActivity() }
                            }) { Text(if (acc.avatar.isBlank()) "Choose" else "Change") }
                        })
                    SettingsDivider()
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        OutlinedTextField(nick, { nick = it }, label = { Text(if (acc.isMatrix) "Display name" else "Nickname") },
                            modifier = Modifier.fillMaxWidth(), singleLine = true)
                        Spacer(Modifier.height(10.dp))
                        Button(enabled = !savingName, onClick = {
                            savingName = true
                            scope.launch {
                                val res = runCatching {
                                    vm.core.updateAccount(acc.copy(nickname = nick))
                                    if (acc.isMatrix) {
                                        matrixSession?.updateProfile(nick)?.getOrThrow()
                                    } else {
                                        vm.core.xmppSession(acc.id)?.publishNick(nick)
                                    }
                                }
                                savingName = false
                                snackbar.showSnackbar(res.fold({
                                    if (nick.isBlank()) "Name cleared" else "Display name saved"
                                }, { "Saved locally; server update failed: ${it.message}" }))
                            }
                        }) { Text(if (savingName) "Saving…" else "Save name") }
                    }
                }
            }

            item { SettingsSectionLabel("Security") }
            item {
                SettingsGroup {
                    if (acc.isMatrix && oidcUrl.isNotBlank()) {
                        ActionRow(Icons.Filled.OpenInBrowser, "Manage account in browser (OIDC / MAS)",
                            oidcUrl, iconColor = WardIconColors.blue) {
                            runCatching {
                                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(oidcUrl)))
                            }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            if (acc.isMatrix) {
                                OutlinedTextField(oldPassword, { oldPassword = it }, label = { Text("Current password") },
                                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                                    singleLine = true)
                                Spacer(Modifier.height(8.dp))
                            }
                            OutlinedTextField(password, { password = it }, label = { Text("New password") },
                                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                                singleLine = true, supportingText = { Text("At least six characters. Changes the password on the server.") })
                            Spacer(Modifier.height(10.dp))
                            Button(enabled = password.length >= 6 && !changingPassword && (!acc.isMatrix || oldPassword.isNotBlank()), onClick = {
                                changingPassword = true
                                scope.launch {
                                    try {
                                        if (acc.isMatrix) {
                                            val ms = matrixSession ?: run {
                                                snackbar.showSnackbar("Connect this Matrix account first")
                                                return@launch
                                            }
                                            ms.changePassword(oldPassword, password, logoutDevices = false)
                                                .onSuccess {
                                                    password = ""
                                                    oldPassword = ""
                                                    snackbar.showSnackbar("Matrix password changed")
                                                }
                                                .onFailure {
                                                    snackbar.showSnackbar("Could not change password: ${it.message}")
                                                }
                                        } else {
                                            val serverResult = runCatching {
                                                withContext(Dispatchers.IO) {
                                                    val conn = vm.core.xmppSession(acc.id)?.connection ?: error("Connect this account first")
                                                    org.jivesoftware.smackx.iqregister.AccountManager.getInstance(conn).changePassword(password)
                                                }
                                            }
                                            if (serverResult.isFailure) {
                                                snackbar.showSnackbar("Could not change the password: ${serverResult.exceptionOrNull()?.message ?: "unknown error"}")
                                                return@launch
                                            }
                                            val encrypted = SecretStore.encryptOrNull(password)
                                            val msg = if (encrypted != null) {
                                                vm.core.updateAccount(acc.copy(encryptedPassword = encrypted))
                                                "Password changed"
                                            } else {
                                                "Password changed on server, but could not save locally"
                                            }
                                            password = ""
                                            snackbar.showSnackbar(msg)
                                        }
                                    } finally {
                                        changingPassword = false
                                    }
                                }
                            }) { Text(if (changingPassword) "Changing…" else "Change password") }
                        }
                    }
                    SettingsDivider()
                    ActionRow(Icons.Filled.Devices, "Devices and keys",
                        if (acc.isMatrix) "Olm/Megolm device keys and verification status"
                        else "Fingerprints, trust and encrypted backups for your own OMEMO devices") { showDevices = true }
                }
            }

            if (acc.isMatrix) {
                item { SettingsSectionLabel("Matrix Connection & Device") }
                item {
                    SettingsGroup {
                        PanelListItem(
                            headlineContent = { Text("Homeserver URL", style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text(acc.homeserverUrl.ifBlank { "https://${acc.domain}" }) },
                            leadingContent = { SettingsIconTile(Icons.Filled.Dns, WardIconColors.blue) }
                        )
                        SettingsDivider()
                        PanelListItem(
                            headlineContent = { Text("Device ID", style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text(acc.matrixDeviceId.ifBlank { "Not assigned yet" }, fontFamily = FontFamily.Monospace) },
                            leadingContent = { SettingsIconTile(Icons.Filled.PermDeviceInformation, WardIconColors.teal) }
                        )
                        SettingsDivider()
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            OutlinedTextField(deviceName, { deviceName = it }, label = { Text("Device display name") },
                                singleLine = true, modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(8.dp))
                            Button(enabled = deviceName.isNotBlank() && acc.matrixDeviceId.isNotBlank(), onClick = {
                                scope.launch {
                                    vm.core.setAccountOption(acc, "device_name", deviceName.trim())
                                    matrixSession?.renameDevice(acc.matrixDeviceId, deviceName.trim())
                                        ?.onSuccess { snackbar.showSnackbar("Device renamed") }
                                        ?.onFailure { snackbar.showSnackbar("Rename failed: ${it.message}") }
                                }
                            }) { Text("Save device name") }
                        }
                        SettingsDivider()
                        val upEndpoint = org.ward.android.matrix.MatrixPushRegistrar.savedEndpoint(context)
                        ActionRow(Icons.Filled.NotificationsActive, "UnifiedPush",
                            if (upEndpoint.isNotBlank()) "Registered: $upEndpoint" else "Not registered (using background sync)",
                            trailing = "Re-register", showChevron = false) {
                            if (upEndpoint.isNotBlank() && matrixSession != null) {
                                matrixSession.registerUnifiedPush(upEndpoint)
                                scope.launch { snackbar.showSnackbar("Re-registered UnifiedPush pusher") }
                            } else {
                                scope.launch { snackbar.showSnackbar("No UnifiedPush distributor endpoint available") }
                            }
                        }
                    }
                }

                item { SettingsSectionLabel("Matrix Behaviour & E2EE") }
                item {
                    SettingsGroup {
                        PanelListItem(
                            headlineContent = { Text("Sync mode", style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text(if (syncMode == "sliding") "Sliding Sync (MSC4186)" else "Classic Sync v3") },
                            trailingContent = {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    FilterChip(selected = syncMode == "sliding", onClick = {
                                        syncMode = "sliding"
                                        scope.launch { vm.core.setAccountOption(acc, "sync_mode", "sliding") }
                                    }, label = { Text("Sliding") })
                                    FilterChip(selected = syncMode == "v3", onClick = {
                                        syncMode = "v3"
                                        scope.launch { vm.core.setAccountOption(acc, "sync_mode", "v3") }
                                    }, label = { Text("v3") })
                                }
                            }
                        )
                        SettingsDivider()
                        SwitchListItem("Encrypt new rooms", "Enable Megolm E2EE for new private rooms & DMs", encryptNewRooms) {
                            encryptNewRooms = it
                            scope.launch { vm.core.setAccountOption(acc, "encrypt_new_rooms", it.toString()) }
                        }
                        SettingsDivider()
                        SwitchListItem("Private read receipts", "Send MSC2285 private read receipts", privateReceipts) {
                            privateReceipts = it
                            scope.launch { vm.core.setAccountOption(acc, "private_read_receipts", it.toString()) }
                        }
                        SettingsDivider()
                        SwitchListItem("Block unverified devices", "Refuse to encrypt for unverified Matrix devices", blockUnverified) {
                            blockUnverified = it
                            scope.launch { vm.core.setAccountOption(acc, "block_unverified", it.toString()) }
                        }
                        SettingsDivider()
                        SwitchListItem("Prefer MatrixRTC", "Use MatrixRTC / LiveKit SFU for group calls", preferMatrixRtc) {
                            preferMatrixRtc = it
                            scope.launch { vm.core.setAccountOption(acc, "prefer_matrix_rtc", it.toString()) }
                        }
                        SettingsDivider()
                        SwitchListItem("Automatic key backup", "Back up room keys to Secret Storage", autoBackup) {
                            autoBackup = it
                            scope.launch { vm.core.setAccountOption(acc, "auto_backup", it.toString()) }
                        }
                    }
                }

                item { SettingsSectionLabel("Matrix Sessions, Keys & Moderation") }
                item {
                    SettingsGroup {
                        ActionRow(Icons.Filled.DevicesOther, "Active sessions",
                            "View all signed-in Matrix devices and sign out remotely",
                            iconColor = WardIconColors.blue) { showActiveSessions = true }
                        SettingsDivider()
                        ActionRow(Icons.Filled.Block, "Ignored users",
                            "Manage Matrix users muted across all rooms",
                            iconColor = WardIconColors.orange) { showIgnoredUsers = true }
                        SettingsDivider()
                        ActionRow(Icons.Filled.VerifiedUser, "SAS / QR Verification",
                            "Verify this device or another session",
                            iconColor = WardIconColors.green) { showMatrixVerify = true }
                        SettingsDivider()
                        ActionRow(Icons.Filled.Key, "Recovery Key & Backup",
                            "Unlock Secret Storage (SSSS) or create a recovery key",
                            iconColor = WardIconColors.purple) { showMatrixRecovery = true }
                        SettingsDivider()
                        ActionRow(Icons.Filled.UploadFile, "Export room keys",
                            "Save an encrypted Megolm key backup file",
                            iconColor = WardIconColors.teal) { matrixKeyBackupExport = true }
                        SettingsDivider()
                        ActionRow(Icons.Filled.Download, "Import room keys",
                            "Restore Megolm keys from a backup file",
                            iconColor = WardIconColors.blue) { matrixKeyBackupExport = false }
                        SettingsDivider()
                        ActionRow(Icons.Filled.AdminPanelSettings, "Server administration",
                            "Manage Synapse / Conduwuit / CS API server tools",
                            iconColor = WardIconColors.purple) { onOpenServerAdmin(acc.id) }
                        SettingsDivider()
                        ActionRow(Icons.Filled.NotificationsActive, "Push rules & keywords",
                            "Manage keyword notifications and Matrix push rules",
                            iconColor = WardIconColors.orange) { showPushRules = true }
                        SettingsDivider()
                        ActionRow(Icons.Filled.Email, "Email addresses (3PIDs)",
                            "Bind or remove email addresses on your Matrix account",
                            iconColor = WardIconColors.blue) { show3pids = true }
                        SettingsDivider()
                        ActionRow(Icons.Filled.CloudUpload, "Upload room keys to backup",
                            "Upload Megolm session keys to your server key backup",
                            iconColor = WardIconColors.teal) {
                            scope.launch {
                                val res = matrixSession?.uploadRoomKeysToBackup()
                                snackbar.showSnackbar(res?.fold({ "Uploaded keys to backup" }, { it.message ?: "Backup upload failed" }) ?: "Not connected")
                            }
                        }
                        SettingsDivider()
                        ActionRow(Icons.Filled.Key, "Request missing E2EE secrets",
                            "Gossip cross-signing & backup secrets from your other verified devices",
                            iconColor = WardIconColors.green) {
                            scope.launch {
                                val res = matrixSession?.requestMissingSecrets()
                                snackbar.showSnackbar(res?.fold({ "Requested missing secrets from other devices" }, { it.message ?: "Secret request failed" }) ?: "Not connected")
                            }
                        }
                    }
                }
            } else {
                item { SettingsSectionLabel("OpenPGP") }
                item {
                    SettingsGroup {
                        ActionRow(Icons.Filled.VpnKey, if (pgpFingerprint.isBlank()) "Generate OpenPGP key" else "OpenPGP key",
                            if (pgpFingerprint.isBlank()) "No key yet; one is generated the first time you use OpenPGP"
                            else formatFingerprint(pgpFingerprint),
                            trailing = if (pgpBusy) "Working…" else if (pgpFingerprint.isBlank()) "Generate" else "Republish",
                            showChevron = false, enabled = !pgpBusy) {
                            pgpBusy = true
                            scope.launch {
                                val result = runCatching {
                                    withContext(Dispatchers.IO) {
                                        val secret = org.ward.android.xmpp.OpenPgp.ensureKey(vm.core, acc)
                                        val fp = org.ward.android.xmpp.OpenPgp.fingerprint(secret)
                                        vm.core.setAccountOption(acc, "pgp_key", fp)
                                        vm.core.dao.insertPgpKey(PgpKeyEntity(acc.id, acc.jid, fp,
                                            org.ward.android.xmpp.OpenPgp.publicArmor(secret), name = acc.displayName, trust = "verified"))
                                        fp
                                    }
                                }
                                pgpBusy = false
                                result.onSuccess {
                                    pgpFingerprint = it
                                    vm.core.xmppSession(acc.id)?.ensurePgp()
                                }
                                snackbar.showSnackbar(result.fold({ "OpenPGP key published" }, {
                                    "Could not create the key: ${it.message ?: "unknown error"}"
                                }))
                            }
                        }
                    }
                }
            }

            item { SettingsSectionLabel("Remove") }
            item {
                SettingsGroup {
                    PanelListItem(headlineContent = { Text("Remove account from Ward…",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text("The account stays on the server; local history and keys are deleted.") },
                        leadingContent = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) },
                        modifier = Modifier.clickable { confirmRemove = true })
                    if (acc.isMatrix) {
                        SettingsDivider()
                        PanelListItem(headlineContent = { Text("Deactivate Matrix account permanently…",
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text("Permanently deactivates this account on the homeserver.") },
                            leadingContent = { Icon(Icons.Filled.PersonOff, null, tint = MaterialTheme.colorScheme.error) },
                            modifier = Modifier.clickable { showDeactivateConfirm = true })
                    }
                }
            }
        }
    }
    if (showDevices) DevicesSheet(vm, acc.id, acc.jid, own = true, onDismiss = { showDevices = false })
    if (qrOpen) {
        val qrContent = if (acc.isMatrix) "https://matrix.to/#/${acc.jid}" else "xmpp:${acc.jid}"
        QrCodeDialog("Scan to add ${acc.displayName}", qrContent, onDismiss = { qrOpen = false })
    }
    if (showMatrixVerify && matrixSession != null) {
        MatrixVerifySheet(matrixSession, acc.jid, "*") { showMatrixVerify = false }
    }
    if (showMatrixRecovery && matrixSession != null) {
        MatrixRecoverySheet(matrixSession) { showMatrixRecovery = false }
    }
    if (showPushRules && matrixSession != null) {
        MatrixPushRulesDialog(matrixSession) { showPushRules = false }
    }
    if (show3pids && matrixSession != null) {
        Matrix3pidsDialog(matrixSession) { show3pids = false }
    }
    if (showDeactivateConfirm && matrixSession != null) {
        var eraseData by remember { mutableStateOf(false) }
        var authPass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showDeactivateConfirm = false },
            title = { Text("Deactivate Matrix Account") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This permanently deactivates ${acc.jid} on the server and cannot be undone.")
                    OutlinedTextField(authPass, { authPass = it }, label = { Text("Password (if required)") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = eraseData, onCheckedChange = { eraseData = it })
                        Text("Erase account data on server")
                    }
                }
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        val authJson = if (authPass.isNotBlank()) {
                            com.google.gson.Gson().toJson(mapOf("type" to "m.login.password", "user" to acc.jid, "password" to authPass))
                        } else ""
                        scope.launch {
                            val res = matrixSession.deactivateAccount(eraseData, authJson)
                            showDeactivateConfirm = false
                            res.onSuccess {
                                vm.deleteAccount(acc)
                                onBack()
                            }.onFailure {
                                snackbar.showSnackbar(it.message ?: "Deactivation failed")
                            }
                        }
                    }
                ) { Text("Deactivate") }
            },
            dismissButton = { TextButton(onClick = { showDeactivateConfirm = false }) { Text("Cancel") } }
        )
    }
    matrixKeyBackupExport?.let { isExport ->
        if (matrixSession != null) {
            MatrixKeyBackupFileDialog(
                isExport = isExport,
                session = matrixSession,
                onDone = { msg ->
                    matrixKeyBackupExport = null
                    scope.launch { snackbar.showSnackbar(msg) }
                },
                onDismiss = { matrixKeyBackupExport = null }
            )
        }
    }
    if (showActiveSessions && matrixSession != null) {
        MatrixActiveSessionsDialog(acc, matrixSession, onMessage = { msg ->
            scope.launch { snackbar.showSnackbar(msg) }
        }) { showActiveSessions = false }
    }
    if (matrixReauthOpen && acc.isMatrix) {
        MatrixReauthDialog(
            account = acc,
            vm = vm,
            onDismiss = { matrixReauthOpen = false },
            onReauthenticated = {
                scope.launch { snackbar.showSnackbar("Matrix session refreshed (E2EE keys preserved)") }
            }
        )
    }
    if (showIgnoredUsers && matrixSession != null) {
        MatrixIgnoredUsersDialog(matrixSession, onMessage = { msg ->
            scope.launch { snackbar.showSnackbar(msg) }
        }) { showIgnoredUsers = false }
    }
    if (confirmRemove) AlertDialog(
        onDismissRequest = { confirmRemove = false },
        title = { Text("Remove ${acc.jid}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Ward forgets this account and its local history. The account itself keeps existing on the server.")
                if (acc.isMatrix) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(logoutOnRemove, { logoutOnRemove = it })
                        Text("Also sign out this device on server")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                confirmRemove = false
                scope.launch {
                    if (acc.isMatrix && logoutOnRemove) {
                        matrixSession?.logoutDevice(false)
                    }
                    vm.deleteAccount(acc)
                    onBack()
                }
            }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } }
    )
}

@Composable
private fun SwitchListItem(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    PanelListItem(
        headlineContent = { Text(title, style = MaterialTheme.typography.titleMedium) },
        supportingContent = { Text(subtitle) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onCheckedChange) }
    )
}

@Composable
internal fun MatrixKeyBackupFileDialog(
    isExport: Boolean,
    session: org.ward.android.matrix.MatrixSession,
    onDone: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var path by remember {
        mutableStateOf(File(context.filesDir, "matrix-keys-backup.txt").absolutePath)
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isExport) "Export Matrix room keys" else "Import Matrix room keys") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(path, { path = it }, label = { Text("Backup file path") }, singleLine = true)
                OutlinedTextField(passphrase, { passphrase = it }, label = { Text("Backup passphrase") },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = passphrase.isNotBlank() && path.isNotBlank() && !busy, onClick = {
                busy = true
                scope.launch {
                    if (isExport) {
                        session.exportRoomKeys(passphrase, path.trim())
                            .onSuccess { onDone("Exported Matrix room keys to $path") }
                            .onFailure { busy = false; error = it.message ?: "Export failed" }
                    } else {
                        session.importRoomKeys(passphrase, path.trim())
                            .onSuccess { count -> onDone("Imported $count Matrix room keys") }
                            .onFailure { busy = false; error = it.message ?: "Import failed" }
                    }
                }
            }) { Text(if (busy) "Working…" else if (isExport) "Export" else "Import") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun MatrixActiveSessionsDialog(
    acc: AccountEntity,
    session: org.ward.android.matrix.MatrixSession,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<com.google.gson.JsonObject>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var passwordPromptFor by remember { mutableStateOf<String?>(null) }
    var password by remember { mutableStateOf("") }

    suspend fun load() {
        loading = true
        session.listOwnDevices().onSuccess { devices = it }
        loading = false
    }
    LaunchedEffect(acc.id) { load() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Active Matrix sessions") },
        text = {
            Column(Modifier.heightIn(max = 360.dp)) {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn {
                    items(devices.size) { idx ->
                        val d = devices[idx]
                        val devId = d.get("device_id")?.asString ?: return@items
                        val dName = d.get("display_name")?.asString?.takeIf { it.isNotBlank() } ?: devId
                        val isCurrent = devId == acc.matrixDeviceId
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(dName + if (isCurrent) " (this device)" else "", fontWeight = FontWeight.Medium)
                                Text(devId, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (!isCurrent) {
                                IconButton(onClick = { passwordPromptFor = devId }) {
                                    Icon(Icons.AutoMirrored.Filled.Logout, "Sign out", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )

    passwordPromptFor?.let { targetDevId ->
        AlertDialog(
            onDismissRequest = { passwordPromptFor = null },
            title = { Text("Sign out $targetDevId?") },
            text = {
                OutlinedTextField(password, { password = it }, label = { Text("Account password (UIAA)") },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    val pw = password
                    password = ""
                    passwordPromptFor = null
                    scope.launch {
                        session.deleteDevices(listOf(targetDevId), pw)
                            .onSuccess { onMessage("Signed out $targetDevId"); load() }
                            .onFailure { onMessage("Sign out failed: ${it.message}") }
                    }
                }) { Text("Sign out", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { passwordPromptFor = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun MatrixIgnoredUsersDialog(
    session: org.ward.android.matrix.MatrixSession,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var ignored by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var newUser by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        session.getIgnoredUsers().onSuccess { ignored = it }
        loading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ignored Matrix users") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(newUser, { newUser = it }, label = { Text("@user:server") },
                        singleLine = true, modifier = Modifier.weight(1f))
                    Button(enabled = newUser.startsWith("@") && ':' in newUser, onClick = {
                        val updated = (ignored + newUser.trim()).distinct()
                        newUser = ""
                        scope.launch {
                            session.setIgnoredUsers(updated)
                                .onSuccess { ignored = updated; onMessage("Updated ignored users") }
                                .onFailure { onMessage("Failed: ${it.message}") }
                        }
                    }) { Text("Ignore") }
                }
                LazyColumn(Modifier.heightIn(max = 220.dp)) {
                    items(ignored) { uid ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(uid, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            IconButton(onClick = {
                                val updated = ignored - uid
                                scope.launch {
                                    session.setIgnoredUsers(updated)
                                        .onSuccess { ignored = updated; onMessage("Unignored $uid") }
                                        .onFailure { onMessage("Failed: ${it.message}") }
                                }
                            }) { Icon(Icons.Filled.Close, "Unignore") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StoragePage(vm: AppViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var cacheBytes by remember { mutableStateOf(0L) }
    var fileCount by remember { mutableStateOf(0) }
    var refreshing by remember { mutableStateOf(true) }
    var refreshKey by remember { mutableStateOf(0) }
    LaunchedEffect(refreshKey) {
        refreshing = true
        val (bytes, count) = withContext(Dispatchers.IO) {
            val root = File(context.cacheDir, "files")
            val files = if (root.exists()) root.walkTopDown().filter { it.isFile }.toList() else emptyList()
            files.sumOf { it.length() } to files.size
        }
        cacheBytes = bytes
        fileCount = count
        refreshing = false
    }
    fun sizeLabel(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
        bytes >= 1_000L -> "%.0f KB".format(bytes / 1_000.0)
        else -> "$bytes bytes"
    }
    BackHandler { onBack() }
    Scaffold(containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { WardSnackbarHost(snackbar) },
        topBar = { TopAppBar(title = { Text("Storage", style = MaterialTheme.typography.headlineSmall) },
            navigationIcon = { WardBackButton(onBack) },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
                scrolledContainerColor = MaterialTheme.colorScheme.background)) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())) {
            PageIntro("storage")
            SettingsSectionLabel("Cache")
            SettingsGroup {
                PanelListItem(headlineContent = { Text("Downloaded media and thumbnails", style = MaterialTheme.typography.titleMedium) },
                    supportingContent = { Text(if (refreshing) "Calculating…" else "$fileCount files · ${sizeLabel(cacheBytes)}") },
                    leadingContent = { SettingsIconTile(Icons.Filled.Folder, WardIconColors.yellow) },
                    trailingContent = if (refreshing) ({ CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }) else null)
                SettingsDivider()
                PanelListItem(headlineContent = { Text("Clear cached files", style = MaterialTheme.typography.titleMedium) },
                    supportingContent = { Text("Downloads and thumbnails will be fetched again when you open a chat.") },
                    leadingContent = { SettingsIconTile(Icons.Filled.CleaningServices, WardIconColors.pink) },
                    modifier = Modifier.clickable(enabled = cacheBytes > 0 || !refreshing) {
                        scope.launch {
                            val freed = withContext(Dispatchers.IO) {
                                val before = cacheBytes
                                File(context.cacheDir, "files").listFiles()?.forEach { it.deleteRecursively() }
                                before
                            }
                            refreshKey++
                            snackbar.showSnackbar(if (freed > 0) "Cleared ${sizeLabel(freed)}" else "Cache is already empty")
                        }
                    })
            }
            SettingsSectionLabel("Diagnostics")
            SettingsGroup {
                PanelListItem(headlineContent = { Text("Clear the XML console", style = MaterialTheme.typography.titleMedium) },
                    supportingContent = { Text("Diagnostic stanzas kept in memory for this session") },
                    leadingContent = { SettingsIconTile(Icons.Filled.Code, WardIconColors.cyan) },
                    modifier = Modifier.clickable {
                        vm.core.clearXml()
                        scope.launch { snackbar.showSnackbar("XML console cleared") }
                    })
                SettingsDivider()
                PanelListItem(headlineContent = { Text("Refresh size", style = MaterialTheme.typography.titleMedium) },
                    supportingContent = { Text("Recalculate the cache after downloading files") },
                    leadingContent = { SettingsIconTile(Icons.Filled.Refresh, WardIconColors.grey) },
                    modifier = Modifier.clickable { refreshKey++ })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DonatePage(onBack: () -> Unit) {
    val context = LocalContext.current
    fun copy(label: String, value: String) {
        context.copyText(value)
        android.widget.Toast.makeText(context, "$label copied", android.widget.Toast.LENGTH_SHORT).show()
    }
    Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = {
        TopAppBar(title = { Text("Donate", style = MaterialTheme.typography.headlineSmall) }, navigationIcon = {
            WardBackButton(onBack)
        }, colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.background))
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer) {
                    Icon(Icons.Filled.Favorite, null, Modifier.padding(10.dp).size(24.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("Keep Ward independent", style = MaterialTheme.typography.titleMedium)
                    Text("Ward is free and open source. Donations pay for development and the servers behind it.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            SettingsSectionLabel("Crypto")
            SettingsGroup {
                DonationRow(Icons.Filled.CurrencyBitcoin, "Bitcoin (BTC)", "bc1qy2gtdhnfxp9dcs6v9jda748npmsjx3jgwp99mx", WardIconColors.orange) { copy("Bitcoin address", it) }
                SettingsDivider()
                DonationRow(Icons.Filled.CurrencyExchange, "Monero (XMR)", "82xtMVSmesuLjPtgHfBCEhM5Fpqh1SLLNf9pzHRRNPqQZsvrnmoM1ZGC7AiLyPfsufdyrMWHrWYV2hsC8jc5rEBVLMHWTLy", WardIconColors.orange) { copy("Monero address", it) }
            }
            SettingsSectionLabel("Other")
            SettingsGroup {
                DonationRow(Icons.Filled.Payments, "Cash App", "\$SmileyMcSmiles", WardIconColors.green) { copy("Cash App tag", it) }
            }
            Text("Tap an address to copy it to the clipboard.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 28.dp, vertical = 16.dp))
        }
    }
}

@Composable
private fun DonationRow(icon: ImageVector, label: String, value: String, iconColor: Color,
                        onCopy: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        SettingsIconTile(icon, iconColor)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(3.dp))
            Text(value, fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = { onCopy(value) }) { Icon(Icons.Filled.ContentCopy, "Copy $label") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutPage(onBack: () -> Unit, onDonate: () -> Unit = {}) {
    val context = LocalContext.current
    var checking by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<UpdateInfo?>(null) }
    val scope = rememberCoroutineScope()
    Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = {
        TopAppBar(title = { Text("About Ward", style = MaterialTheme.typography.headlineSmall) }, navigationIcon = {
            WardBackButton(onBack)
        }, colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.background))
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(bottom = 34.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(24.dp))
            Avatar("Ward", 96, "#3584e4")
            Spacer(Modifier.height(16.dp))
            Text("Ward", style = MaterialTheme.typography.headlineMedium)
            Text("${BuildConfig.VERSION_NAME} for Android", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(18.dp))
            Text("Private messaging on the open XMPP and Matrix networks, end-to-end encrypted by default. Markdown messages, groups and spaces, calls, files, and native server administration consoles for Prosody, ejabberd, Synapse, and Continuwuity.",
                style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 28.dp))
            Spacer(Modifier.height(22.dp))
            SettingsGroup {
                ActionRow(Icons.Filled.Public, "Project website", "sonder.guru",
                    iconColor = WardIconColors.blue) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://sonder.guru"))) }
                }
                SettingsDivider()
                ActionRow(Icons.Filled.Code, "Source code", "github.com/Smiley-McSmiles/Ward-Android",
                    iconColor = WardIconColors.grey) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Smiley-McSmiles/Ward-Android"))) }
                }
                SettingsDivider()
                ActionRow(Icons.Filled.SystemUpdate, "Check for updates",
                    if (checking) "Checking GitHub…" else "Ward ${BuildConfig.VERSION_NAME} is installed",
                    iconColor = WardIconColors.green, showChevron = false) {
                    if (!checking) {
                        checking = true
                        scope.launch {
                            val info = withContext(Dispatchers.IO) { UpdateCheck.latest() }
                            checking = false
                            when {
                                info == null -> android.widget.Toast.makeText(context,
                                    "Could not reach GitHub", android.widget.Toast.LENGTH_SHORT).show()
                                UpdateCheck.isNewer(info.version, BuildConfig.VERSION_NAME) -> found = info
                                else -> android.widget.Toast.makeText(context,
                                    "Ward is up to date", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                SettingsDivider()
                ActionRow(Icons.Filled.Favorite, "Donate", "Support Ward’s development",
                    iconColor = WardIconColors.pink) { onDonate() }
            }
            Spacer(Modifier.height(18.dp))
            Text("MIT licensed. OMEMO uses the Signal protocol. Adapted from Ward for GTK by Smiley McSmiles.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 28.dp))
        }
    }
    found?.let { info -> UpdateAvailableDialog(info) { found = null } }
}

@Composable
private fun MatrixPushRulesDialog(
    session: org.ward.android.matrix.MatrixSession,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var keyword by remember { mutableStateOf("") }
    var highlight by remember { mutableStateOf(true) }
    var rulesSummary by remember { mutableStateOf("Loading push rules…") }
    var status by remember { mutableStateOf("") }

    fun reload() {
        scope.launch {
            session.getPushRules().onSuccess { obj ->
                val global = obj.getAsJsonObject("global")
                val content = global?.getAsJsonArray("content")?.mapNotNull { it.asJsonObject.get("pattern")?.asString } ?: emptyList()
                rulesSummary = if (content.isEmpty()) "No custom keyword rules." else "Keywords: ${content.joinToString(", ")}"
            }.onFailure { rulesSummary = it.message ?: "Failed to load push rules" }
        }
    }
    LaunchedEffect(Unit) { reload() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Matrix Push Rules") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(rulesSummary, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(keyword, { keyword = it }, label = { Text("Keyword") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = highlight, onCheckedChange = { highlight = it })
                    Text("Highlight message")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = keyword.isNotBlank(), onClick = {
                        scope.launch {
                            session.setKeywordPushRule(keyword.trim(), notify = true, highlight = highlight)
                                .onSuccess { status = "Added '${keyword.trim()}'"; keyword = ""; reload() }
                                .onFailure { status = it.message ?: "Failed" }
                        }
                    }) { Text("Add") }
                    OutlinedButton(enabled = keyword.isNotBlank(), onClick = {
                        scope.launch {
                            session.deleteKeywordPushRule(keyword.trim())
                                .onSuccess { status = "Removed '${keyword.trim()}'"; keyword = ""; reload() }
                                .onFailure { status = it.message ?: "Failed" }
                        }
                    }) { Text("Remove") }
                }
                if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun Matrix3pidsDialog(
    session: org.ward.android.matrix.MatrixSession,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var threepids by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var email by remember { mutableStateOf("") }
    var sid by remember { mutableStateOf("") }
    val clientSecret = remember { java.util.UUID.randomUUID().toString() }
    var status by remember { mutableStateOf("") }

    fun reload() {
        scope.launch {
            session.list3pids().onSuccess { list ->
                threepids = list.map { (it.get("medium")?.asString ?: "") to (it.get("address")?.asString ?: "") }
            }.onFailure { status = it.message ?: "Failed to load 3PIDs" }
        }
    }
    LaunchedEffect(Unit) { reload() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Email Addresses (3PIDs)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (threepids.isEmpty()) {
                    Text("No 3PIDs bound.", style = MaterialTheme.typography.bodySmall)
                } else {
                    threepids.forEach { (medium, addr) ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("$medium: $addr", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = {
                                scope.launch {
                                    session.delete3pid(medium, addr)
                                        .onSuccess { status = "Removed $addr"; reload() }
                                        .onFailure { status = it.message ?: "Failed" }
                                }
                            }) { Text("Remove") }
                        }
                    }
                }
                OutlinedTextField(email, { email = it }, label = { Text("Add email address") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = email.contains("@"), onClick = {
                        scope.launch {
                            session.requestEmailToken(clientSecret, email.trim())
                                .onSuccess { newSid -> sid = newSid; status = "Verification email sent. Click the link, then tap Bind." }
                                .onFailure { status = it.message ?: "Failed" }
                        }
                    }) { Text("Send Email") }
                    if (sid.isNotBlank()) {
                        OutlinedButton(onClick = {
                            scope.launch {
                                session.add3pid(clientSecret, sid)
                                    .onSuccess { status = "Email bound!"; sid = ""; email = ""; reload() }
                                    .onFailure { status = it.message ?: "Verification pending or failed" }
                            }
                        }) { Text("Bind") }
                    }
                }
                if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
