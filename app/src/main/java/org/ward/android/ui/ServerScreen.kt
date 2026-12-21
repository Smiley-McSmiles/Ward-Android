package org.ward.android.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Announcement
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.gson.Gson
import com.google.gson.JsonObject
import org.ward.android.ConnectionState
import org.ward.android.data.AccountEntity
import org.ward.android.matrix.MatrixBridge
import org.ward.android.matrix.MatrixSession
import org.ward.android.util.AppLockStore
import org.ward.android.xmpp.AdminCommand
import org.ward.android.xmpp.AdminField
import org.ward.android.xmpp.AdminStep
import org.ward.android.xmpp.AdminNodes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerTab(
    vm: AppViewModel,
    accounts: List<AccountEntity>,
    states: Map<Long, ConnectionState>,
    pad: PaddingValues,
    initialAccountId: Long? = null,
    onBack: () -> Unit = {},
    onSwipeBack: (() -> Unit)? = null
) {
    val commands by vm.core.adminCommands.collectAsState()
    var accountId by remember(initialAccountId, accounts.map { it.id }) {
        mutableStateOf(
            initialAccountId?.takeIf { id -> accounts.any { it.id == id } }
                ?: accounts.firstOrNull { it.isAdmin || it.isMatrix }?.id
                ?: accounts.firstOrNull()?.id
                ?: 0L
        )
    }
    var stats by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var users by remember { mutableStateOf<Pair<List<String>, String>>(emptyList<String>() to "") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var command by remember { mutableStateOf<AdminCommand?>(null) }
    var invite by remember { mutableStateOf<String?>(null) }
    var xml by remember { mutableStateOf(false) }
    var disco by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val acc = accounts.firstOrNull { it.id == accountId }
    val session = vm.core.xmppSession(accountId)
    val matrixSession = vm.core.matrixSession(accountId)
    val showProtocolBadges = accounts.any { it.isMatrix } && accounts.any { !it.isMatrix }
    val list = commands[accountId] ?: emptyList()
    suspend fun load() {
        if (acc?.isMatrix == true) return
        val svc = session?.admin ?: return
        loading = true; error = ""
        try {
            withContext(Dispatchers.IO) {
                stats = svc.stats()
                users = svc.users()
            }
        } catch (e: Exception) { error = adminError(e) }
        finally { loading = false }
    }
    LaunchedEffect(accountId, refresh, states[accountId]?.state) {
        if (states[accountId]?.state == "online") load()
    }
    BackHandler(enabled = command == null && !xml && !disco) { onBack() }
    // The admin list stays composed under command/XML/discovery pages so swiping back reveals it.
    val serverPage: @Composable () -> Unit = {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .padding(pad).statusBarsPadding().navigationBarsPadding()) {
            if (accounts.size > 1) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    accounts.forEach { a ->
                        val badge = if (showProtocolBadges) if (a.isMatrix) " · Matrix" else " · XMPP" else ""
                        FilterChip(selected = a.id == accountId, onClick = { accountId = a.id },
                            label = { Text("${a.domain}$badge") })
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                WardBackButton(onBack)
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(acc?.domain ?: "Server", style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text(if (acc?.isMatrix == true) "Matrix Administration" else "Administration",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                ServerActionButton(Icons.Filled.Refresh, "Refresh", enabled = !loading) { refresh++ }
                ServerActionButton(Icons.Filled.Dns, if (acc?.isMatrix == true) "Server discovery" else "Service discovery") { disco = true }
                ServerActionButton(Icons.Filled.Code, "Protocol console") { xml = true }
            }

            if (states[accountId]?.state != "online") {
                Spacer(Modifier.height(8.dp))
                SettingsGroup {
                    PanelListItem(
                        headlineContent = { Text("Connect to manage this server", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text(states[accountId]?.error?.takeIf { it.isNotBlank() }
                            ?: "This account is offline. Connect it to load administration commands.") },
                        leadingContent = { SettingsIconTile(Icons.Filled.CloudOff, WardIconColors.orange) })
                    SettingsDivider()
                    Row(Modifier.fillMaxWidth().padding(16.dp)) {
                        if (acc != null) Button(onClick = { vm.connect(acc) }) { Text("Connect") }
                    }
                }
                return@Column
            }

            if (acc?.isMatrix == true && matrixSession != null) {
                MatrixServerAdminContent(acc, matrixSession, refresh)
                return@Column
            }

            if (loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
            }

            LazyColumn(Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 4.dp, bottom = 34.dp)) {
                if (error.isNotBlank()) {
                    item {
                        SettingsGroup {
                            PanelListItem(
                                headlineContent = { Text("Could not load administration", style = MaterialTheme.typography.titleMedium) },
                                supportingContent = { Text(error) },
                                leadingContent = { SettingsIconTile(Icons.Filled.ErrorOutline, WardIconColors.red) })
                        }
                    }
                }

                if (stats.isNotEmpty() || !loading) {
                item { SettingsSectionLabel("Overview", "Server statistics published to administrators") }
                item {
                    SettingsGroup {
                        if (stats.isEmpty() && !loading) {
                            PanelListItem(
                                headlineContent = { Text("No statistics", style = MaterialTheme.typography.titleMedium) },
                                supportingContent = { Text("The server shares no numbers, or this account is not an admin.") },
                                leadingContent = { SettingsIconTile(Icons.Filled.Analytics, WardIconColors.grey) })
                        } else {
                            stats.entries.toList().forEachIndexed { index, (key, value) ->
                                if (index > 0) SettingsDivider()
                                PanelListItem(
                                    headlineContent = { Text(statLabel(key), style = MaterialTheme.typography.titleMedium) },
                                    leadingContent = { SettingsIconTile(statIcon(key), statColor(key)) },
                                    trailingContent = {
                                        Text(value, style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.primary)
                                    })
                            }
                        }
                    }
                }
                }

                item { SettingsSectionLabel("Invites") }
                item {
                    SettingsGroup {
                        PanelListItem(
                            headlineContent = { Text("Create account invite", style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text("Generate a one-time link for a new account on this server") },
                            leadingContent = { SettingsIconTile(Icons.Filled.AddLink, WardIconColors.green) },
                            trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                            modifier = Modifier.clickable(enabled = !loading) {
                                scope.launch {
                                    try {
                                        val link = withContext(Dispatchers.IO) { session?.admin?.createInvite(false) ?: "" }
                                        if (link.isNotBlank()) invite = link
                                    } catch (e: Exception) { error = adminError(e) }
                                }
                            })
                        SettingsDivider()
                        PanelListItem(
                            headlineContent = { Text("How invites work", style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text("Invite links let someone create an account on this server. Each link works once.") },
                            leadingContent = { SettingsIconTile(Icons.Filled.Link, WardIconColors.blue) })
                    }
                }

                if (users.first.isNotEmpty()) {
                    item { SettingsSectionLabel(if (users.second == "online") "Online now" else "Users") }
                    item {
                        SettingsGroup {
                            users.first.take(200).forEachIndexed { index, user ->
                                if (index > 0) SettingsDivider()
                                PanelListItem(
                                    headlineContent = { Text(user, style = MaterialTheme.typography.titleMedium) },
                                    leadingContent = { Avatar(user, 36) })
                            }
                        }
                    }
                }

                if (list.isNotEmpty() || !loading) {
                item { SettingsSectionLabel("Commands", "Everything the server lets administrators do") }
                item {
                    SettingsGroup {
                        if (list.isEmpty() && !loading) {
                            PanelListItem(
                                headlineContent = { Text("No commands available", style = MaterialTheme.typography.titleMedium) },
                                supportingContent = { Text("Prosody and ejabberd expose their administration here when this account is an admin.") },
                                leadingContent = { SettingsIconTile(Icons.Filled.Terminal, WardIconColors.grey) })
                        } else {
                            list.forEachIndexed { index, cmd ->
                                if (index > 0) SettingsDivider()
                                val prosody = cmd.node.contains("prosody")
                                PanelListItem(
                                    headlineContent = { Text(cmd.name, style = MaterialTheme.typography.titleMedium) },
                                    supportingContent = { Text(cmd.node, maxLines = 2) },
                                    leadingContent = {
                                        SettingsIconTile(if (prosody) Icons.Filled.Extension else Icons.Filled.Terminal,
                                            if (prosody) WardIconColors.purple else WardIconColors.blue)
                                    },
                                    trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                                    modifier = Modifier.clickable { command = cmd })
                            }
                        }
                    }
                }
                }
            }
        }

        if (invite != null) {
            AlertDialog(onDismissRequest = { invite = null }, title = { Text("Invite") },
                text = { Column { Text("Send this link to the person you invite. It works once."); Spacer(Modifier.height(8.dp))
                    SelectionContainer { Text(invite!!, fontFamily = FontFamily.Monospace) } } },
                confirmButton = { TextButton(onClick = {
                    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Invite", invite))
                    invite = null
                }) { Text("Copy") } },
                dismissButton = { TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, invite) }
                    context.startActivity(Intent.createChooser(send, "Share invite"))
                }) { Text("Share") } })
        }
    }
    Box(Modifier.fillMaxSize()) {
        SwipeBack(onBack = onSwipeBack ?: onBack) { serverPage() }
        val activeCommand = command
        when {
            xml -> key("xml") {
                SwipeBack(onBack = { xml = false }, enterFromRight = true) {
                    if (acc?.isMatrix == true && matrixSession != null) {
                        MatrixProtocolConsolePage(acc, matrixSession, onBack = { xml = false })
                    } else {
                        XmlConsolePage(vm, onBack = { xml = false })
                    }
                }
            }
            disco -> key("disco") {
                SwipeBack(onBack = { disco = false }, enterFromRight = true) {
                    if (acc?.isMatrix == true) {
                        MatrixDiscoPage(acc, matrixSession, onBack = { disco = false })
                    } else {
                        DiscoPage(vm, onBack = { disco = false })
                    }
                }
            }
            activeCommand != null -> key(activeCommand) {
                SwipeBack(onBack = { command = null; refresh++ }, enterFromRight = true) {
                    AdminCommandScreen(vm, accountId, activeCommand,
                        onBack = { command = null; refresh++ })
                }
            }
        }
    }
}

@Composable
private fun ServerActionButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String,
                               enabled: Boolean = true, onClick: () -> Unit) {
    FilledIconButton(onClick = onClick, enabled = enabled, shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = wardPanelColor(),
            contentColor = MaterialTheme.colorScheme.onSurface),
        modifier = Modifier.padding(start = 6.dp)) {
        Icon(icon, label)
    }
}

private fun statLabel(key: String): String = when (key) {
    "registeredusersnum" -> "Registered users"
    "onlineusersnum" -> "Online users"
    "activeusersnum" -> "Active users"
    "uptime" -> "Uptime"
    else -> key
}

private fun statIcon(key: String): androidx.compose.ui.graphics.vector.ImageVector = when (key) {
    "registeredusersnum" -> Icons.Filled.People
    "onlineusersnum" -> Icons.Filled.Person
    "activeusersnum" -> Icons.Filled.Bolt
    "uptime" -> Icons.Filled.Schedule
    else -> Icons.Filled.Analytics
}

private fun statColor(key: String): androidx.compose.ui.graphics.Color = when (key) {
    "registeredusersnum" -> WardIconColors.blue
    "onlineusersnum" -> WardIconColors.green
    "activeusersnum" -> WardIconColors.cyan
    "uptime" -> WardIconColors.orange
    else -> WardIconColors.grey
}

private fun adminError(e: Throwable): String {
    val raw = e.message.orEmpty()
    return when {
        raw.contains("no longer connected", true) || e is org.jivesoftware.smack.SmackException.NotConnectedException ->
            "The connection dropped while loading server information. Reconnect and try again."
        raw.contains("service-unavailable", true) ->
            "This server does not provide that administration feature."
        raw.contains("No response", true) || e is org.jivesoftware.smack.SmackException.NoResponseException ->
            "The server did not answer the administration request. Try again."
        e is org.jivesoftware.smack.XMPPException.XMPPErrorException -> {
            val condition = runCatching { e.stanzaError.condition.toString() }.getOrNull().orEmpty()
            "The server rejected the administration request" + if (condition.isBlank()) "." else " ($condition)."
        }
        raw.isBlank() -> "The server administration request failed."
        else -> raw.lineSequence().firstOrNull()?.take(220) ?: "The server administration request failed."
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminCommandScreen(vm: AppViewModel, accountId: Long, command: AdminCommand, onBack: () -> Unit) {
    BackHandler { onBack() }
    var step by remember { mutableStateOf<AdminStep?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var values by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    val scope = rememberCoroutineScope()
    val svc = vm.core.xmppSession(accountId)?.admin
    fun apply(s: AdminStep) {
        step = s
        values = s.fields.associate { it.varName to it.values }
    }
    LaunchedEffect(command) {
        busy = true
        try { withContext(Dispatchers.IO) { apply(svc?.execute(command.jid, command.node) ?: error("Not connected")) } }
        catch (e: Exception) { error = adminError(e) }
        finally { busy = false }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(command.name, style = MaterialTheme.typography.headlineSmall,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                navigationIcon = {
                    FilledIconButton(onClick = { step?.let { svc?.cancel(it) }; onBack() }, shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = wardPanelColor(),
                            contentColor = MaterialTheme.colorScheme.onSurface)) {
                        Icon(Icons.Filled.Close, "Cancel")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
            .navigationBarsPadding().padding(bottom = 30.dp)) {
            SettingsSectionLabel("Command")
            SettingsGroup {
                PanelListItem(
                    headlineContent = { Text(command.name, style = MaterialTheme.typography.titleMedium) },
                    supportingContent = { Text(command.node, maxLines = 2) },
                    leadingContent = { SettingsIconTile(Icons.Filled.Terminal, WardIconColors.purple) })
            }
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
            }
            if (error.isNotBlank()) {
                SettingsGroup {
                    PanelListItem(
                        headlineContent = { Text("Command failed", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text(error) },
                        leadingContent = { SettingsIconTile(Icons.Filled.ErrorOutline, WardIconColors.red) })
                }
            }

            val s = step
            if (s != null) {
                if (s.title.isNotBlank() || s.instructions.isNotEmpty() || s.notes.isNotEmpty()) {
                    SettingsSectionLabel("Details")
                    SettingsGroup {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            if (s.title.isNotBlank()) {
                                Text(s.title, style = MaterialTheme.typography.titleLarge)
                                Spacer(Modifier.height(4.dp))
                            }
                            s.instructions.forEach { instruction ->
                                Text(instruction, style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 2.dp))
                            }
                            s.notes.forEach { note ->
                                Spacer(Modifier.height(8.dp))
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = if (note.type == "error") MaterialTheme.colorScheme.errorContainer
                                    else MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(note.text, style = MaterialTheme.typography.bodyMedium,
                                        color = if (note.type == "error") MaterialTheme.colorScheme.onErrorContainer
                                        else MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(12.dp))
                                }
                            }
                        }
                    }
                }

                val visible = s.fields.filter { it.type != "hidden" }
                if (visible.isNotEmpty()) {
                    SettingsSectionLabel("Fields")
                    SettingsGroup {
                        visible.forEachIndexed { index, field ->
                            if (index > 0) SettingsDivider()
                            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                                AdminFieldView(field, values[field.varName] ?: emptyList()) { value ->
                                    values = values + (field.varName to value)
                                }
                            }
                        }
                    }
                }

                if (s.reported.isNotEmpty() && s.items.isNotEmpty()) {
                    SettingsSectionLabel("Results")
                    SettingsGroup {
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                                s.reported.forEach { column ->
                                    Text(column.label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            SettingsDivider()
                            s.items.forEach { row ->
                                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                                    row.forEach { cell ->
                                        Text(cell, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
                if (!s.finished) {
                    SettingsGroup {
                        Row(Modifier.fillMaxWidth().padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if ("prev" in s.actions) {
                                OutlinedButton(onClick = {
                                    scope.launch {
                                        busy = true
                                        runCatching {
                                            val activeSvc = svc ?: error("Not connected")
                                            apply(activeSvc.advance(s, "prev"))
                                        }.onFailure { error = it.message ?: "Failed" }
                                        busy = false
                                    }
                                }) { Text("Back") }
                            }
                            Button(onClick = {
                                val act = s.defaultAction.ifBlank { if ("next" in s.actions) "next" else "complete" }
                                scope.launch {
                                    busy = true; error = ""
                                    try {
                                        val activeSvc = svc ?: error("Not connected")
                                        withContext(Dispatchers.IO) { apply(activeSvc.advance(s, act, values)) }
                                    }
                                    catch (e: Exception) { error = adminError(e) }
                                    busy = false
                                }
                            }, enabled = !busy) {
                                Text(when (s.defaultAction) { "next" -> "Next"; "complete" -> "Finish"; "execute" -> "Run"; else -> "Finish" })
                            }
                            TextButton(onClick = {
                                scope.launch { busy = true; runCatching { svc?.cancel(s) }; busy = false; onBack() }
                            }) { Text("Cancel") }
                        }
                    }
                } else {
                    SettingsGroup {
                        Button(onClick = onBack, modifier = Modifier.fillMaxWidth().padding(16.dp)) { Text("Done") }
                    }
                }
            }
        }
    }
}

@Composable
fun AdminFieldView(f: AdminField, values: List<String>, onChange: (List<String>) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(f.label + if (f.required) " *" else "", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.labelLarge)
        if (f.desc.isNotBlank()) Text(f.desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (f.media.isNotBlank()) {
            val bmp = remember(f.media) {
                runCatching {
                    val data = if (f.media.contains(",")) f.media.substringAfter(',') else f.media
                    BitmapFactory.decodeByteArray(Base64.decode(data, Base64.DEFAULT), 0, Base64.decode(data, Base64.DEFAULT).size)
                }.getOrNull()
            }
            if (bmp != null) Image(bmp.asImageBitmap(), "CAPTCHA", Modifier.padding(vertical = 6.dp).heightIn(max = 100.dp))
        }
        when (f.type) {
            "boolean" -> Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = values.firstOrNull() == "1" || values.firstOrNull() == "true",
                    onCheckedChange = { onChange(listOf(if (it) "1" else "0")) })
            }
            "list-single" -> {
                var open by remember { mutableStateOf(false) }
                val label = f.options.firstOrNull { it.first == values.firstOrNull() }?.second ?: values.firstOrNull() ?: "Choose"
                Box { OutlinedButton(onClick = { open = true }) { Text(label) }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        f.options.forEach { (v, l) -> DropdownMenuItem(text = { Text(l) }, onClick = { onChange(listOf(v)); open = false }) }
                    }
                }
            }
            "list-multi" -> Column { f.options.forEach { (v, l) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = v in values, onCheckedChange = { c -> onChange(if (c) values + v else values - v) })
                    Text(l)
                }
            } }
            "text-multi", "jid-multi" -> OutlinedTextField(values.joinToString("\n"), { onChange(it.split('\n')) },
                modifier = Modifier.fillMaxWidth(), minLines = 3, label = { Text(if (f.type == "jid-multi") "One per line" else "Value") })
            "text-private" -> OutlinedTextField(values.firstOrNull() ?: "", { onChange(listOf(it)) },
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), singleLine = true)
            "fixed" -> Text(f.label, style = MaterialTheme.typography.bodyMedium)
            else -> OutlinedTextField(values.firstOrNull() ?: "", { onChange(listOf(it)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun XmlConsolePage(vm: AppViewModel, onBack: () -> Unit) {
    BackHandler { onBack() }
    val log by vm.xml.collectAsState()
    val accounts by vm.accounts.collectAsState()
    var accountId by remember { mutableStateOf(accounts.firstOrNull { vm.core.isOnline(it.id) }?.id ?: accounts.firstOrNull()?.id ?: 0L) }
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var paused by remember { mutableStateOf(false) }
    var frozen by remember { mutableStateOf<List<org.ward.android.XmlLogEntry>>(emptyList()) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val filteredLog = remember(log, frozen, paused, accountId) {
        (if (paused) frozen else log)
            .filter { it.accountId == accountId }
            .distinctBy { if (it.id != 0L) it.id else System.identityHashCode(it).toLong() }
    }
    val saveLog = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        AppLockStore.endExternalActivity()
        if (uri == null) {
            scope.launch(Dispatchers.IO) { java.io.File(context.cacheDir, "xml-console-export.txt").delete() }
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    val source = java.io.File(context.cacheDir, "xml-console-export.txt")
                    if (!source.exists()) error("Nothing to save")
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        source.inputStream().use { it.copyTo(out) }
                    } ?: error("Could not open the selected file")
                    source.delete()
                }
            }.isSuccess
            android.widget.Toast.makeText(context, if (ok) "XML console saved" else "Could not save XML console",
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(filteredLog.size, accountId, paused) {
        if (!paused && filteredLog.isNotEmpty()) {
            runCatching { listState.scrollToItem(filteredLog.lastIndex) }
        }
    }
    val selectedAcc = accounts.firstOrNull { it.id == accountId }
    val isMatrixAcc = selectedAcc?.isMatrix == true
    Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = { TopAppBar(title = { Text("Protocol console", style = MaterialTheme.typography.headlineSmall) }, navigationIcon = { WardBackButton(onBack) },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.background),
        actions = {
            IconButton(onClick = {
                paused = !paused
                frozen = if (paused) log else emptyList()
            }) { Icon(if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (paused) "Resume" else "Pause") }
            IconButton(onClick = {
                if (filteredLog.isEmpty()) {
                    android.widget.Toast.makeText(context, "Nothing to save", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    val exportText = filteredLog.joinToString("\n\n") { (if (it.incoming) "← " else "→ ") + it.text }
                    scope.launch {
                        // The document picker can recreate the activity. Keep the data in a cache
                        // file so the result callback still has the log after recreation.
                        withContext(Dispatchers.IO) {
                            java.io.File(context.cacheDir, "xml-console-export.txt").writeText(exportText)
                        }
                        AppLockStore.beginExternalActivity()
                        runCatching {
                            saveLog.launch("ward-xml-${System.currentTimeMillis()}.txt")
                        }.onFailure { AppLockStore.endExternalActivity() }
                    }
                }
            }) { Icon(Icons.Filled.Save, "Save as") }
            IconButton(onClick = {
                vm.core.clearXml()
                frozen = emptyList()
            }) { Icon(Icons.Filled.DeleteSweep, "Clear") }
        }) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).navigationBarsPadding()) {
            if (accounts.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                accounts.forEach { a -> FilterChip(selected = accountId == a.id, onClick = { accountId = a.id }, label = { Text(a.domain) }) }
            }
            LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                itemsIndexed(filteredLog, key = { i, e -> if (e.id != 0L) e.id else "$i:${e.time}:${e.text.hashCode()}" }) { _, e ->
                    Text((if (e.incoming) "← " else "→ ") + e.text, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                        color = if (e.incoming) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).clickable {
                            context.copyText(e.text)
                            android.widget.Toast.makeText(context, "Stanza copied", android.widget.Toast.LENGTH_SHORT).show()
                        })
                }
            }
            SettingsGroup {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    OutlinedTextField(
                        text,
                        { text = it },
                        label = {
                            Text(if (isMatrixAcc) "Matrix event (!roomId:server event.type {\"key\":\"val\"})" else "Raw stanza XML")
                        },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = {
                            if (isMatrixAcc) {
                                val parts = text.trim().split(Regex("\\s+"), limit = 3)
                                val ms = vm.matrixSession(accountId)
                                if (ms == null || parts.size < 3 || !parts[0].startsWith("!")) {
                                    error = "Format: !roomId:server m.room.message {\"msgtype\":\"m.text\",\"body\":\"hi\"}"
                                } else {
                                    error = ""
                                    ms.sendTimelineRoomEvent(parts[0], parts[1], parts[2])
                                    vm.core.addXmlLog(accountId, false, "${parts[1]} -> ${parts[0]}: ${parts[2]}")
                                    text = ""
                                }
                            } else {
                                error = if (vm.core.sendRawXml(accountId, text)) "" else "Could not send the stanza"
                                if (error.isBlank()) text = ""
                            }
                        }) { Text("Send") }
                        if (error.isNotBlank()) {
                            Text(error, color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(start = 10.dp))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoPage(vm: AppViewModel, onBack: () -> Unit) {
    BackHandler { onBack() }
    val accounts by vm.accounts.collectAsState()
    var accountId by remember { mutableStateOf(accounts.firstOrNull()?.id ?: 0L) }
    val selectedAcc = accounts.firstOrNull { it.id == accountId }
    val isMatrixAcc = selectedAcc?.isMatrix == true
    var jid by remember(accountId) { mutableStateOf(selectedAcc?.domain ?: "") }
    var info by remember { mutableStateOf<org.jivesoftware.smackx.disco.packet.DiscoverInfo?>(null) }
    var items by remember { mutableStateOf<org.jivesoftware.smackx.disco.packet.DiscoverItems?>(null) }
    var matrixDiscovery by remember { mutableStateOf<org.ward.android.matrix.MatrixServerDiscovery?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun query() {
        if (isMatrixAcc) {
            busy = true; error = ""; info = null; items = null
            scope.launch {
                try {
                    val disc = withContext(Dispatchers.IO) {
                        org.ward.android.matrix.MatrixAuth.discoverServer(jid.ifBlank { selectedAcc?.jid ?: "matrix.org" })
                    }
                    matrixDiscovery = disc
                    if (!disc.error.isNullOrBlank()) error = disc.error
                } catch (e: Exception) {
                    error = e.message ?: "Could not discover Matrix server"
                } finally {
                    busy = false
                }
            }
            return
        }
        val s = vm.core.xmppSession(accountId) ?: return
        busy = true; error = ""; matrixDiscovery = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { info = s.discoverInfo(jid); items = s.discoverItems(jid) }
            } catch (e: Exception) { error = e.message ?: "Could not query the service" }
            finally { busy = false }
        }
    }
    LaunchedEffect(accountId) { query() }
    Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = {
        TopAppBar(title = { Text("Service discovery", style = MaterialTheme.typography.headlineSmall) },
            navigationIcon = { WardBackButton(onBack) },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
                scrolledContainerColor = MaterialTheme.colorScheme.background))
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
            .navigationBarsPadding().padding(bottom = 30.dp)) {
            if (accounts.size > 1) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    accounts.forEach { a ->
                        FilterChip(
                            selected = accountId == a.id,
                            onClick = { accountId = a.id },
                            label = { Text("${a.domain} · ${if (a.isMatrix) "Matrix" else "XMPP"}") }
                        )
                    }
                }
            }
            SettingsSectionLabel("Query")
            SettingsGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    OutlinedTextField(jid, { jid = it }, label = { Text(if (isMatrixAcc) "Matrix domain or ID" else "Address") },
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = { query() }, enabled = !busy) { Text("Query") }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
            matrixDiscovery?.let { md ->
                SettingsSectionLabel("Matrix Homeserver Discovery")
                SettingsGroup {
                    PanelListItem(
                        headlineContent = { Text("Homeserver URL", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text(md.homeserverUrl) },
                        leadingContent = { SettingsIconTile(Icons.Filled.Dns, WardIconColors.blue) }
                    )
                    SettingsDivider()
                    PanelListItem(
                        headlineContent = { Text("Authentication Flows", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = {
                            val flows = buildList {
                                if (md.supportsPassword) add("Password")
                                if (md.supportsOidc) add("OIDC / MAS")
                                if (md.supportsSso) add("SSO")
                            }.ifEmpty { listOf("Standard Matrix CS Auth") }
                            Text(flows.joinToString(" · "))
                        },
                        leadingContent = { SettingsIconTile(Icons.Filled.VerifiedUser, WardIconColors.green) }
                    )
                    if (md.rtcFociUrls.isNotEmpty()) {
                        SettingsDivider()
                        PanelListItem(
                            headlineContent = { Text("MatrixRTC LiveKit Foci", style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text(md.rtcFociUrls.joinToString("\n")) },
                            leadingContent = { SettingsIconTile(Icons.Filled.PhoneInTalk, WardIconColors.teal) }
                        )
                    }
                }
            }
            if (error.isNotBlank()) {
                SettingsGroup {
                    PanelListItem(
                        headlineContent = { Text("Could not query the service", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text(error) },
                        leadingContent = { SettingsIconTile(Icons.Filled.ErrorOutline, WardIconColors.red) })
                }
            }
            val discoverInfo: org.jivesoftware.smackx.disco.packet.DiscoverInfo? = info
            if (discoverInfo != null) {
                SettingsSectionLabel("Identities")
                SettingsGroup {
                    val identities = discoverInfo.identities
                    if (identities.isEmpty()) {
                        PanelListItem(
                            headlineContent = { Text("No identities reported", style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text("The server did not describe what this address is.") },
                            leadingContent = { SettingsIconTile(Icons.Filled.Info, WardIconColors.grey) })
                    } else {
                        identities.forEachIndexed { index, identity ->
                            if (index > 0) SettingsDivider()
                            PanelListItem(
                                headlineContent = { Text("${identity.category} / ${identity.type}",
                                    style = MaterialTheme.typography.titleMedium) },
                                supportingContent = if (identity.name.isNotBlank()) ({
                                    Text(identity.name)
                                }) else null,
                                leadingContent = { SettingsIconTile(Icons.Filled.Info, WardIconColors.blue) })
                        }
                    }
                }

                SettingsSectionLabel("Features")
                SettingsGroup {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        val features = discoverInfo.features.map { it.getVar() }.sorted()
                        if (features.isEmpty()) {
                            Text("No features reported", style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            features.forEach { feature ->
                                Text(feature, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(vertical = 3.dp))
                            }
                        }
                    }
                }
            }
            items?.let { itemsResult ->
                SettingsSectionLabel("Items")
                SettingsGroup {
                    if (itemsResult.items.isEmpty()) {
                        PanelListItem(
                            headlineContent = { Text("No items reported", style = MaterialTheme.typography.titleMedium) },
                            leadingContent = { SettingsIconTile(Icons.Filled.Dns, WardIconColors.grey) })
                    } else {
                        itemsResult.items.forEachIndexed { index, item ->
                            if (index > 0) SettingsDivider()
                            PanelListItem(
                                headlineContent = { Text(item.entityID.toString(), style = MaterialTheme.typography.titleMedium) },
                                supportingContent = item.node?.let { node -> { Text(node) } },
                                leadingContent = { SettingsIconTile(Icons.Filled.Dns, WardIconColors.teal) },
                                trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                                modifier = Modifier.clickable {
                                    jid = item.entityID.toString()
                                    query()
                                })
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MatrixServerAdminContent(
    acc: AccountEntity,
    session: MatrixSession,
    refresh: Int
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var caps by remember { mutableStateOf<JsonObject?>(null) }
    var tokens by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var users by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var userSearch by remember { mutableStateOf("") }
    var rooms by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var roomSearch by remember { mutableStateOf("") }
    var fedDestinations by remember { mutableStateOf<List<JsonObject>>(emptyList()) }

    // Dialog / sheet states
    var showCreateToken by remember { mutableStateOf(false) }
    var selectedUser by remember { mutableStateOf<JsonObject?>(null) }
    var whoisUserText by remember { mutableStateOf("") }
    var showUpsertUser by remember { mutableStateOf(false) }
    var showWhoisLookup by remember { mutableStateOf(false) }
    var selectedRoom by remember { mutableStateOf<JsonObject?>(null) }
    var showServerNotice by remember { mutableStateOf(false) }
    var showPurgeMedia by remember { mutableStateOf(false) }
    var showFedSheet by remember { mutableStateOf(false) }
    var adminRoomInput by remember { mutableStateOf("") }
    var adminCmdInput by remember { mutableStateOf("") }
    var adminCmdOutput by remember { mutableStateOf("") }
    var statusBanner by remember { mutableStateOf("") }

    suspend fun loadAll() {
        loading = true
        error = ""
        val capRes = session.adminCall { MatrixBridge.adminDetectCapabilities(it) }
        capRes.onSuccess { c ->
            caps = c
            val roomId = c.get("admin_room_id")?.asString.orEmpty()
            if (roomId.isNotBlank() && adminRoomInput.isBlank()) adminRoomInput = roomId
            val isSynapse = c.get("synapse_admin")?.asBoolean ?: false
            if (isSynapse) {
                session.adminCall { MatrixBridge.adminListRegistrationTokens(it, false) }
                    .onSuccess { tokens = it.getAsJsonArray("registration_tokens")?.map { e -> e.asJsonObject } ?: emptyList() }
                session.adminCall { MatrixBridge.adminListUsers(it, userSearch, 25, "") }
                    .onSuccess { users = it.getAsJsonArray("users")?.map { e -> e.asJsonObject } ?: emptyList() }
                session.adminCall { MatrixBridge.adminListRooms(it, roomSearch, 25, "") }
                    .onSuccess { rooms = it.getAsJsonArray("rooms")?.map { e -> e.asJsonObject } ?: emptyList() }
            }
        }.onFailure {
            error = it.message ?: "Could not inspect Matrix server capabilities"
        }
        loading = false
    }

    LaunchedEffect(acc.id, refresh) { loadAll() }

    if (loading) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = 34.dp)) {
        if (error.isNotBlank()) {
            item {
                SettingsGroup {
                    PanelListItem(
                        headlineContent = { Text("Could not load Matrix administration", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text(error) },
                        leadingContent = { SettingsIconTile(Icons.Filled.ErrorOutline, WardIconColors.red) }
                    )
                }
            }
        }
        if (statusBanner.isNotBlank()) {
            item {
                SettingsGroup {
                    PanelListItem(
                        headlineContent = { Text(statusBanner, style = MaterialTheme.typography.bodyMedium) },
                        leadingContent = { SettingsIconTile(Icons.Filled.CheckCircle, WardIconColors.green) },
                        trailingContent = {
                            IconButton(onClick = { statusBanner = "" }) { Icon(Icons.Filled.Close, "Dismiss") }
                        }
                    )
                }
            }
        }

        val c = caps
        val isSynapse = c?.get("synapse_admin")?.asBoolean ?: false
        val serverVersion = c?.get("server_version")?.asString.orEmpty()
        val versions = c?.getAsJsonArray("versions")?.mapNotNull { it.asString } ?: emptyList()
        val capabilitiesObj = c?.getAsJsonObject("capabilities")

        // 1. Server Version & Capabilities (Synapse + CS API fallback)
        item { SettingsSectionLabel("Overview", "Homeserver version, CS API versions, and capabilities") }
        item {
            SettingsGroup {
                PanelListItem(
                    headlineContent = { Text("Homeserver", style = MaterialTheme.typography.titleMedium) },
                    supportingContent = { Text(acc.homeserverUrl.ifBlank { acc.domain }) },
                    leadingContent = { SettingsIconTile(Icons.Filled.Dns, WardIconColors.blue) }
                )
                if (serverVersion.isNotBlank()) {
                    SettingsDivider()
                    PanelListItem(
                        headlineContent = { Text("Server version", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text(serverVersion) },
                        leadingContent = { SettingsIconTile(Icons.Filled.Info, WardIconColors.teal) }
                    )
                }
                if (versions.isNotEmpty()) {
                    SettingsDivider()
                    PanelListItem(
                        headlineContent = { Text("Matrix spec versions", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = { Text(versions.joinToString(", ")) },
                        leadingContent = { SettingsIconTile(Icons.Filled.Verified, WardIconColors.purple) }
                    )
                }
                if (capabilitiesObj != null && capabilitiesObj.size() > 0) {
                    SettingsDivider()
                    PanelListItem(
                        headlineContent = { Text("Server capabilities", style = MaterialTheme.typography.titleMedium) },
                        supportingContent = {
                            Text(capabilitiesObj.entrySet().joinToString("\n") { "${it.key}: ${it.value}" })
                        },
                        leadingContent = { SettingsIconTile(Icons.Filled.Tune, WardIconColors.orange) }
                    )
                }
            }
        }

        // 2. Synapse Admin API Sections
        if (isSynapse) {
            item { SettingsSectionLabel("Registration tokens", "Create and revoke Synapse registration invite tokens") }
            item {
                SettingsGroup {
                    ActionRow(Icons.Filled.ConfirmationNumber, "Create registration token",
                        "Generate a single-use or multi-use signup token",
                        iconColor = WardIconColors.green) { showCreateToken = true }
                    tokens.forEach { tok ->
                        val tokenStr = tok.get("token")?.asString ?: return@forEach
                        val uses = tok.get("completed")?.asInt ?: 0
                        val maxUses = tok.get("uses_allowed")?.takeIf { !it.isJsonNull }?.asInt
                        SettingsDivider()
                        PanelListItem(
                            headlineContent = { Text(tokenStr, fontFamily = FontFamily.Monospace) },
                            supportingContent = { Text("Uses: $uses" + (maxUses?.let { " / $it" } ?: " (unlimited)")) },
                            leadingContent = { SettingsIconTile(Icons.Filled.VpnKey, WardIconColors.blue) },
                            trailingContent = {
                                Row {
                                    IconButton(onClick = {
                                        val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("Registration Token", tokenStr))
                                        statusBanner = "Copied token $tokenStr"
                                    }) { Icon(Icons.Filled.ContentCopy, "Copy") }
                                    IconButton(onClick = {
                                        scope.launch {
                                            session.adminCall { MatrixBridge.adminDeleteRegistrationToken(it, tokenStr) }
                                                .onSuccess {
                                                    statusBanner = "Deleted token $tokenStr"
                                                    loadAll()
                                                }.onFailure { error = it.message ?: "Delete failed" }
                                        }
                                    }) { Icon(Icons.Filled.Delete, "Revoke", tint = MaterialTheme.colorScheme.error) }
                                }
                            }
                        )
                    }
                }
            }

            item { SettingsSectionLabel("Users", "Search, inspect, reset password, or deactivate users") }
            item {
                SettingsGroup {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = userSearch,
                            onValueChange = { userSearch = it },
                            placeholder = { Text("Search users…") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = {
                            scope.launch {
                                session.adminCall { MatrixBridge.adminListUsers(it, userSearch, 25, "") }
                                    .onSuccess { users = it.getAsJsonArray("users")?.map { e -> e.asJsonObject } ?: emptyList() }
                                    .onFailure { error = it.message ?: "User search failed" }
                            }
                        }) { Text("Search") }
                    }
                    SettingsDivider()
                    ActionRow(Icons.Filled.PersonAdd, "Create or update user",
                        "Provision a local user or grant admin privileges",
                        iconColor = WardIconColors.green) { showUpsertUser = true }
                    users.forEach { u ->
                        val uid = u.get("name")?.asString ?: return@forEach
                        val dname = u.get("displayname")?.asString?.takeIf { it.isNotBlank() } ?: uid
                        val isDeactivated = u.get("deactivated")?.asBoolean ?: false
                        val isAdminUser = u.get("admin")?.asBoolean ?: false
                        SettingsDivider()
                        PanelListItem(
                            headlineContent = { Text(dname, style = MaterialTheme.typography.titleMedium) },
                            supportingContent = {
                                Text(uid + (if (isAdminUser) " · Admin" else "") + (if (isDeactivated) " · Deactivated" else ""))
                            },
                            leadingContent = { SettingsIconTile(Icons.Filled.Person, if (isAdminUser) WardIconColors.purple else WardIconColors.teal) },
                            trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                            modifier = Modifier.clickable {
                                selectedUser = u
                                whoisUserText = ""
                                scope.launch {
                                    session.adminCall { MatrixBridge.adminWhoisUser(it, uid) }
                                        .onSuccess { whoisUserText = Gson().toJson(it) }
                                }
                            }
                        )
                    }
                }
            }

            item { SettingsSectionLabel("Rooms", "Search rooms, grant room admin, or delete rooms") }
            item {
                SettingsGroup {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = roomSearch,
                            onValueChange = { roomSearch = it },
                            placeholder = { Text("Search rooms…") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = {
                            scope.launch {
                                session.adminCall { MatrixBridge.adminListRooms(it, roomSearch, 25, "") }
                                    .onSuccess { rooms = it.getAsJsonArray("rooms")?.map { e -> e.asJsonObject } ?: emptyList() }
                                    .onFailure { error = it.message ?: "Room search failed" }
                            }
                        }) { Text("Search") }
                    }
                    rooms.forEach { r ->
                        val rid = r.get("room_id")?.asString ?: return@forEach
                        val rname = r.get("name")?.asString?.takeIf { it.isNotBlank() } ?: rid
                        val joined = r.get("joined_members")?.asInt ?: 0
                        SettingsDivider()
                        PanelListItem(
                            headlineContent = { Text(rname, style = MaterialTheme.typography.titleMedium) },
                            supportingContent = { Text("$rid · $joined members") },
                            leadingContent = { SettingsIconTile(Icons.Filled.Forum, WardIconColors.blue) },
                            trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                            modifier = Modifier.clickable { selectedRoom = r }
                        )
                    }
                }
            }

            item { SettingsSectionLabel("Maintenance & Federation") }
            item {
                SettingsGroup {
                    ActionRow(Icons.AutoMirrored.Filled.Announcement, "Send server notice",
                        "Deliver an official notice to a user on this homeserver",
                        iconColor = WardIconColors.blue) { showServerNotice = true }
                    SettingsDivider()
                    ActionRow(Icons.Filled.CleaningServices, "Purge remote media cache",
                        "Delete cached remote media older than N days",
                        iconColor = WardIconColors.orange) { showPurgeMedia = true }
                    SettingsDivider()
                    ActionRow(Icons.Filled.Public, "Federation destinations",
                        "Inspect remote homeserver federation status and retry timings",
                        iconColor = WardIconColors.teal) {
                        scope.launch {
                            session.adminCall { MatrixBridge.adminListFederationDestinations(it, 50, "") }
                                .onSuccess {
                                    fedDestinations = it.getAsJsonArray("destinations")?.map { e -> e.asJsonObject } ?: emptyList()
                                    showFedSheet = true
                                }
                                .onFailure { error = it.message ?: "Could not load federation destinations" }
                        }
                    }
                }
            }
        } else {
            // CS API fallback: /whois lookup
            item { SettingsSectionLabel("Client-Server Admin", "Standard CS API admin tools") }
            item {
                SettingsGroup {
                    ActionRow(Icons.Filled.PersonSearch, "Whois user lookup",
                        "Inspect active sessions and IP addresses via /_matrix/client/v3/admin/whois",
                        iconColor = WardIconColors.blue) { showWhoisLookup = true }
                }
            }
        }

        // 3. Conduwuit / Tuwunel #admins: Room Commands
        item { SettingsSectionLabel("Admin Room (#admins:)", "Conduwuit / Tuwunel / Conduit admin room commands") }
        item {
            SettingsGroup {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = adminRoomInput,
                        onValueChange = { adminRoomInput = it },
                        label = { Text("Admin room ID or #admins:${acc.domain}") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("--help", "server uptime", "users list-users", "rooms list-rooms", "registration-tokens list").forEach { quick ->
                            AssistChip(
                                onClick = {
                                    adminCmdInput = quick
                                    if (adminRoomInput.isNotBlank()) {
                                        scope.launch {
                                            session.adminCall { MatrixBridge.adminSendRoomCommand(it, adminRoomInput.trim(), quick) }
                                                .onSuccess { adminCmdOutput = it.get("response")?.asString ?: Gson().toJson(it) }
                                                .onFailure { adminCmdOutput = "Error: ${it.message}" }
                                        }
                                    }
                                },
                                label = { Text(quick) }
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = adminCmdInput,
                            onValueChange = { adminCmdInput = it },
                            label = { Text("!admin command") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(enabled = adminRoomInput.isNotBlank() && adminCmdInput.isNotBlank(), onClick = {
                            scope.launch {
                                session.adminCall { MatrixBridge.adminSendRoomCommand(it, adminRoomInput.trim(), adminCmdInput.trim()) }
                                    .onSuccess { adminCmdOutput = it.get("response")?.asString ?: Gson().toJson(it) }
                                    .onFailure { adminCmdOutput = "Error: ${it.message}" }
                            }
                        }) { Text("Run") }
                    }
                    if (adminCmdOutput.isNotBlank()) {
                        Surface(color = wardPanelColor(), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                            SelectionContainer {
                                Text(adminCmdOutput, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                                    modifier = Modifier.padding(10.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    // Create Registration Token Dialog
    if (showCreateToken) {
        var usesAllowed by remember { mutableStateOf("1") }
        var validDays by remember { mutableStateOf("7") }
        AlertDialog(
            onDismissRequest = { showCreateToken = false },
            title = { Text("Create registration token") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(usesAllowed, { usesAllowed = it }, label = { Text("Uses allowed (blank = unlimited)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                    OutlinedTextField(validDays, { validDays = it }, label = { Text("Expires in days (blank = never)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showCreateToken = false
                    scope.launch {
                        val req = mutableMapOf<String, Any>()
                        usesAllowed.toIntOrNull()?.let { req["uses_allowed"] = it }
                        validDays.toLongOrNull()?.let { req["expiry_time"] = System.currentTimeMillis() + it * 86_400_000L }
                        session.adminCall { MatrixBridge.adminCreateRegistrationToken(it, Gson().toJson(req)) }
                            .onSuccess {
                                statusBanner = "Created token: ${it.get("token")?.asString.orEmpty()}"
                                loadAll()
                            }
                            .onFailure { error = it.message ?: "Failed to create token" }
                    }
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreateToken = false }) { Text("Cancel") } }
        )
    }

    // Manage User Dialog
    selectedUser?.let { u ->
        val uid = u.get("name")?.asString.orEmpty()
        var newPw by remember { mutableStateOf("") }
        var eraseMedia by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { selectedUser = null },
            title = { Text(uid) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (whoisUserText.isNotBlank()) {
                        Text("Whois:", style = MaterialTheme.typography.labelMedium)
                        Text(whoisUserText, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                    OutlinedTextField(newPw, { newPw = it }, label = { Text("Reset password") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    Button(enabled = newPw.length >= 6, onClick = {
                        scope.launch {
                            session.adminCall { MatrixBridge.adminResetPassword(it, uid, newPw, true) }
                                .onSuccess { statusBanner = "Password reset for $uid"; selectedUser = null }
                                .onFailure { error = it.message ?: "Password reset failed" }
                        }
                    }) { Text("Set password") }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(eraseMedia, { eraseMedia = it })
                        Text("Erase user data on deactivate")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        session.adminCall { MatrixBridge.adminDeactivateUser(it, uid, eraseMedia) }
                            .onSuccess { statusBanner = "Deactivated $uid"; selectedUser = null; loadAll() }
                            .onFailure { error = it.message ?: "Deactivate failed" }
                    }
                }) { Text("Deactivate", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { selectedUser = null }) { Text("Close") } }
        )
    }

    // Upsert User Dialog
    if (showUpsertUser) {
        var uid by remember { mutableStateOf("@newuser:${acc.domain}") }
        var pw by remember { mutableStateOf("") }
        var makeAdmin by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showUpsertUser = false },
            title = { Text("Create or update user") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(uid, { uid = it }, label = { Text("User ID (@user:server)") }, singleLine = true)
                    OutlinedTextField(pw, { pw = it }, label = { Text("Password (optional)") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(makeAdmin, { makeAdmin = it })
                        Text("Server administrator")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showUpsertUser = false
                    scope.launch {
                        val req = mutableMapOf<String, Any>("admin" to makeAdmin)
                        if (pw.isNotBlank()) req["password"] = pw
                        session.adminCall { MatrixBridge.adminUpsertUser(it, uid.trim(), Gson().toJson(req)) }
                            .onSuccess { statusBanner = "Updated $uid"; loadAll() }
                            .onFailure { error = it.message ?: "User update failed" }
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showUpsertUser = false }) { Text("Cancel") } }
        )
    }

    // CS API Whois Lookup Dialog
    if (showWhoisLookup) {
        var targetUid by remember { mutableStateOf(acc.jid) }
        var whoisResult by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showWhoisLookup = false },
            title = { Text("Whois user") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(targetUid, { targetUid = it }, label = { Text("@user:server") }, singleLine = true)
                    if (whoisResult.isNotBlank()) {
                        Text(whoisResult, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        session.adminCall { MatrixBridge.adminWhoisUser(it, targetUid.trim()) }
                            .onSuccess { whoisResult = Gson().toJson(it) }
                            .onFailure { whoisResult = "Error: ${it.message}" }
                    }
                }) { Text("Lookup") }
            },
            dismissButton = { TextButton(onClick = { showWhoisLookup = false }) { Text("Close") } }
        )
    }

    // Manage Room Dialog
    selectedRoom?.let { r ->
        val rid = r.get("room_id")?.asString.orEmpty()
        var purge by remember { mutableStateOf(true) }
        var block by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { selectedRoom = null },
            title = { Text(r.get("name")?.asString?.takeIf { it.isNotBlank() } ?: rid) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(rid, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    Button(onClick = {
                        scope.launch {
                            session.adminCall { MatrixBridge.adminMakeRoomAdmin(it, rid, acc.jid) }
                                .onSuccess { statusBanner = "Granted room admin in $rid"; selectedRoom = null }
                                .onFailure { error = it.message ?: "Failed to grant room admin" }
                        }
                    }) { Text("Make me room admin") }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(purge, { purge = it }); Text("Purge room history") }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(block, { block = it }); Text("Block future joins") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val req = mapOf("purge" to purge, "block" to block)
                        session.adminCall { MatrixBridge.adminDeleteRoom(it, rid, Gson().toJson(req)) }
                            .onSuccess { statusBanner = "Deleted room $rid"; selectedRoom = null; loadAll() }
                            .onFailure { error = it.message ?: "Delete room failed" }
                    }
                }) { Text("Delete room", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { selectedRoom = null }) { Text("Close") } }
        )
    }

    // Server Notice Dialog
    if (showServerNotice) {
        var targetUid by remember { mutableStateOf("") }
        var body by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showServerNotice = false },
            title = { Text("Send server notice") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(targetUid, { targetUid = it }, label = { Text("Target @user:${acc.domain}") }, singleLine = true)
                    OutlinedTextField(body, { body = it }, label = { Text("Notice message") })
                }
            },
            confirmButton = {
                TextButton(enabled = targetUid.isNotBlank() && body.isNotBlank(), onClick = {
                    showServerNotice = false
                    scope.launch {
                        session.adminCall { MatrixBridge.adminSendServerNotice(it, targetUid.trim(), body.trim()) }
                            .onSuccess { statusBanner = "Sent server notice to $targetUid" }
                            .onFailure { error = it.message ?: "Failed to send server notice" }
                    }
                }) { Text("Send") }
            },
            dismissButton = { TextButton(onClick = { showServerNotice = false }) { Text("Cancel") } }
        )
    }

    // Purge Media Cache Dialog
    if (showPurgeMedia) {
        var days by remember { mutableStateOf("30") }
        AlertDialog(
            onDismissRequest = { showPurgeMedia = false },
            title = { Text("Purge remote media cache") },
            text = {
                OutlinedTextField(days, { days = it }, label = { Text("Delete cached media older than (days)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    showPurgeMedia = false
                    val d = days.toLongOrNull() ?: 30L
                    val beforeMs = System.currentTimeMillis() - d * 86_400_000L
                    scope.launch {
                        session.adminCall { MatrixBridge.adminPurgeMediaCache(it, beforeMs) }
                            .onSuccess { statusBanner = "Purged ${it.get("deleted")?.asInt ?: 0} remote media items" }
                            .onFailure { error = it.message ?: "Purge failed" }
                    }
                }) { Text("Purge") }
            },
            dismissButton = { TextButton(onClick = { showPurgeMedia = false }) { Text("Cancel") } }
        )
    }

    // Federation Destinations Dialog
    if (showFedSheet) {
        AlertDialog(
            onDismissRequest = { showFedSheet = false },
            title = { Text("Federation destinations") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(fedDestinations) { d ->
                        val dest = d.get("destination")?.asString ?: "unknown"
                        val failTs = d.get("failure_ts")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Text(dest, fontWeight = FontWeight.Medium)
                            Text(if (failTs > 0L) "Last failure: $failTs" else "Healthy",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (failTs > 0L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showFedSheet = false }) { Text("Close") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MatrixDiscoPage(acc: AccountEntity, session: MatrixSession?, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var serverName by remember { mutableStateOf(acc.domain) }
    var busy by remember { mutableStateOf(false) }
    var resultText by remember { mutableStateOf("") }
    BackHandler { onBack() }

    fun query() {
        if (serverName.isBlank()) return
        busy = true
        scope.launch {
            val disc = withContext(Dispatchers.IO) { MatrixBridge.discoverServer(serverName.trim()) }
            val caps = session?.adminCall { MatrixBridge.adminDetectCapabilities(it) }?.getOrNull()
            resultText = buildString {
                appendLine("Discovery (.well-known):")
                appendLine(disc)
                if (caps != null) {
                    appendLine("\nCapabilities & Versions:")
                    appendLine(Gson().toJson(caps))
                }
            }
            busy = false
        }
    }

    LaunchedEffect(acc.id) { query() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Matrix server discovery", style = MaterialTheme.typography.headlineSmall) },
                navigationIcon = { WardBackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .navigationBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(serverName, { serverName = it }, label = { Text("Server domain") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(onClick = { query() }, enabled = !busy) { Text("Discover") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (resultText.isNotBlank()) {
                Surface(color = wardPanelColor(), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    SelectionContainer {
                        Text(resultText, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                            modifier = Modifier.padding(14.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MatrixProtocolConsolePage(acc: AccountEntity, session: MatrixSession, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var diagnostics by remember { mutableStateOf(session.encryptionDiagnostics()) }
    var roomId by remember { mutableStateOf("") }
    var eventType by remember { mutableStateOf("m.room.topic") }
    var contentJson by remember { mutableStateOf("""{"topic":""}""") }
    var output by remember { mutableStateOf("") }
    BackHandler { onBack() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Matrix protocol console", style = MaterialTheme.typography.headlineSmall) },
                navigationIcon = { WardBackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .navigationBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SettingsSectionLabel("Session & Crypto Diagnostics")
            Surface(color = wardPanelColor(), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                SelectionContainer {
                    Text(diagnostics, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                        modifier = Modifier.padding(14.dp))
                }
            }
            OutlinedButton(onClick = { diagnostics = session.encryptionDiagnostics() }) { Text("Refresh diagnostics") }

            SettingsSectionLabel("Send State Event")
            OutlinedTextField(roomId, { roomId = it }, label = { Text("Room ID (!room:server)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(eventType, { eventType = it }, label = { Text("Event type") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(contentJson, { contentJson = it }, label = { Text("Content JSON") },
                modifier = Modifier.fillMaxWidth())
            Button(enabled = roomId.isNotBlank() && eventType.isNotBlank(), onClick = {
                scope.launch {
                    session.adminCall { MatrixBridge.sendStateEvent(it, roomId.trim(), eventType.trim(), "", contentJson) }
                        .onSuccess { output = Gson().toJson(it) }
                        .onFailure { output = "Error: ${it.message}" }
                }
            }) { Text("Send state event") }
            if (output.isNotBlank()) {
                Text(output, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        }
    }
}
