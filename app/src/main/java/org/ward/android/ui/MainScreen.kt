package org.ward.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.ward.android.matrix.MatrixBridge
import org.ward.android.matrix.MatrixSession
import org.ward.android.matrix.MatrixUnverifiedDeviceAlert
import org.ward.android.data.*
import org.ward.android.ConnectionState
import org.ward.android.util.JidUtil
import org.ward.android.util.TimeUtil
import org.ward.android.xmpp.contactJidFromQr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: AppViewModel, onAddAccount: () -> Unit) {
    val accounts by vm.accounts.collectAsState()
    val chats by vm.chats.collectAsState()
    val contacts by vm.contacts.collectAsState()
    val requests by vm.requests.collectAsState()
    val states by vm.states.collectAsState()
    val typing by vm.typing.collectAsState()
    val selected by vm.selectedChat.collectAsState()
    var screen by remember { mutableStateOf("chats") }
    var skipNextScreenTransition by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var searchMode by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("all") }
    var showArchived by remember { mutableStateOf(false) }
    var accountMenu by remember { mutableStateOf(false) }
    var overflowMenu by remember { mutableStateOf(false) }
    var addSheet by remember { mutableStateOf(false) }
    var settingsPage by remember { mutableStateOf<String?>(null) }
    var addAccountScreen by remember { mutableStateOf(false) }
    var accountFilter by remember { mutableStateOf<Long?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()
    var resyncingHistory by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedChatIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var confirmDeleteSelection by remember { mutableStateOf(false) }
    val selectedChats = chats.filter { it.id in selectedChatIds }
    fun clearChatSelection() {
        selectionMode = false
        selectedChatIds = emptySet()
    }
    fun startChatSelection(id: Long) {
        searchMode = false
        search = ""
        selectedChatIds = setOf(id)
        selectionMode = true
    }
    fun toggleChatSelection(id: Long) {
        val next = if (id in selectedChatIds) selectedChatIds - id else selectedChatIds + id
        selectedChatIds = next
        selectionMode = next.isNotEmpty()
    }
    LaunchedEffect(accounts) {
        if (accountFilter != null && accounts.none { it.id == accountFilter }) accountFilter = null
    }
    var addAccountCountBaseline by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(addAccountScreen, accounts.size) {
        if (!addAccountScreen) {
            addAccountCountBaseline = null
        } else if (addAccountCountBaseline == null) {
            addAccountCountBaseline = accounts.size
        } else if (accounts.size > addAccountCountBaseline!!) {
            addAccountScreen = false
        }
    }
    val currentChat by vm.selectedChatEntity.collectAsState()
    if (addAccountScreen) { WelcomeScreen(vm, onBack = { addAccountScreen = false }); return }
    val showChat = selected != null && currentChat != null
    val hasAdmin = accounts.any { it.isAdmin }
    var serverAccountId by remember { mutableStateOf<Long?>(null) }
    BackHandler(enabled = screen != "chats" && !showChat) { screen = "chats" }
    BackHandler(enabled = searchMode) { searchMode = false; search = "" }
    BackHandler(enabled = selectionMode) { clearChatSelection() }
    LaunchedEffect(filter, showArchived, accountFilter) {
        if (selectionMode) clearChatSelection()
    }
    // The chat list stays composed underneath settings/server so a swipe can reveal it.
    val chatListContent: @Composable () -> Unit = {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { WardSnackbarHost(snackbar) },
            topBar = {
                if (selectionMode) {
                    SelectionTopBar(
                        count = selectedChatIds.size,
                        archivedView = showArchived,
                        onClose = { clearChatSelection() },
                        onArchive = {
                            val targets = selectedChats
                            val archive = !showArchived
                            vm.setArchivedAll(targets, archive) {
                                clearChatSelection()
                                uiScope.launch {
                                    snackbar.showSnackbar(
                                        (if (archive) "Archived " else "Unarchived ") + chatCount(targets.size))
                                }
                            }
                        },
                        onRead = {
                            val targets = selectedChats
                            vm.markReadAll(targets) {
                                clearChatSelection()
                                uiScope.launch { snackbar.showSnackbar("Marked ${chatCount(targets.size)} as read") }
                            }
                        },
                        onDelete = { confirmDeleteSelection = true }
                    )
                } else {
                TopAppBar(colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background), title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            TextButton(onClick = { accountMenu = true }) {
                                val active = accounts.firstOrNull { it.id == accountFilter } ?: accounts.firstOrNull()
                                Avatar(active?.displayName ?: "Ward", 30,
                                    active?.color ?: "",
                                    photo = active?.avatar ?: "")
                            }
                            DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                                DropdownMenuItem(text = { Text("All accounts") },
                                    leadingIcon = { if (accountFilter == null) Icon(Icons.Filled.Check, null) else Spacer(Modifier.size(24.dp)) },
                                    onClick = { accountFilter = null; accountMenu = false })
                                for (acc in accounts) {
                                    DropdownMenuItem(text = {
                                        Column { Text(acc.displayName, fontWeight = FontWeight.Medium); Text(acc.jid, style = MaterialTheme.typography.bodySmall) }
                                    }, leadingIcon = {
                                        if (accountFilter == acc.id) Icon(Icons.Filled.Check, null)
                                        else Avatar(acc.displayName, 32, acc.color,
                                            show = states[acc.id]?.state?.let { if (it == "online") "available" else "offline" },
                                            photo = acc.avatar)
                                    },
                                        onClick = { accountFilter = acc.id; accountMenu = false })
                                }
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text("Account settings") },
                                    leadingIcon = { Icon(Icons.Filled.ManageAccounts, null) },
                                    onClick = {
                                        val id = accountFilter ?: accounts.firstOrNull()?.id
                                        accountMenu = false
                                        if (id != null) { settingsPage = "account:$id"; screen = "settings" }
                                    })
                                DropdownMenuItem(text = { Text("Manage accounts") },
                                    leadingIcon = { Icon(Icons.Filled.People, null) },
                                    onClick = { accountMenu = false; settingsPage = "accounts"; screen = "settings" })
                                DropdownMenuItem(text = { Text("Add account") }, leadingIcon = { Icon(Icons.Filled.Add, null) },
                                    onClick = { accountMenu = false; addAccountScreen = true })
                                HorizontalDivider()
                                for ((show, label) in listOf("available" to "Available", "away" to "Away", "dnd" to "Busy", "xa" to "Away for a while", "offline" to "Offline")) {
                                    DropdownMenuItem(text = { Text(label) }, leadingIcon = { PresenceDot(show) },
                                        onClick = { accountMenu = false; vm.setPresence(show) })
                                }
                            }
                        }
                        Text("Ward", fontWeight = FontWeight.Bold)
                    }
                }, actions = {
                    IconButton(
                        enabled = !resyncingHistory,
                        onClick = {
                            resyncingHistory = true
                            vm.resyncHistory(accountFilter) { result ->
                                resyncingHistory = false
                                uiScope.launch {
                                    snackbar.showSnackbar(result, withDismissAction = true,
                                        duration = SnackbarDuration.Long)
                                }
                            }
                        }
                    ) {
                        if (resyncingHistory) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.Refresh, "Re-sync chat history from the server")
                        }
                    }
                    IconButton(onClick = { searchMode = true }) { Icon(Icons.Filled.Search, "Search") }
                    Box {
                        IconButton(onClick = { overflowMenu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(expanded = overflowMenu, onDismissRequest = { overflowMenu = false }) {
                            DropdownMenuItem(text = { Text("Saved Messages") }, leadingIcon = { Icon(Icons.Filled.Bookmark, null) },
                                onClick = { overflowMenu = false; vm.openSavedMessages(accountFilter) })
                            DropdownMenuItem(text = { Text("Settings") }, leadingIcon = { Icon(Icons.Filled.Settings, null) },
                                onClick = { overflowMenu = false; settingsPage = null; screen = "settings" })
                            DropdownMenuItem(text = { Text("New group") }, leadingIcon = { Icon(Icons.Filled.GroupAdd, null) },
                                onClick = { overflowMenu = false; dialog = "group" })
                            DropdownMenuItem(text = { Text("Join group") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Login, null) },
                                onClick = { overflowMenu = false; dialog = "join" })
                            if (hasAdmin) DropdownMenuItem(text = { Text("Server administration") },
                                leadingIcon = { Icon(Icons.Filled.Dns, null) },
                                onClick = { overflowMenu = false; screen = "server" })
                        }
                    }
                })
                }
            }
        ) { pad ->
            Box(Modifier.fillMaxSize()) {
                ChatsTab(vm, chats, requests, typing, states, search, { search = it }, filter, { filter = it },
                    showArchived, { showArchived = it }, accountFilter, pad, searchMode,
                    onCloseSearch = { searchMode = false; search = "" }, onNewChat = { dialog = "new" },
                    selectionMode = selectionMode, selectedChatIds = selectedChatIds,
                    onToggleSelect = { toggleChatSelection(it) },
                    onLongSelect = { startChatSelection(it) })
                if (!selectionMode) {
                    if (hasAdmin) {
                        SmallFloatingActionButton(onClick = { screen = "server" }, shape = CircleShape,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(18.dp)) {
                            Icon(Icons.Filled.Dns, "Server administration")
                        }
                    }
                    FloatingActionButton(onClick = { addSheet = true }, shape = CircleShape,
                        modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(18.dp)) {
                        Icon(Icons.Filled.Add, "New message or contact")
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    // Always compose the chat list beneath overlays so settings swipes reveal real content.
    chatListContent()
    LaunchedEffect(screen) {
        if (skipNextScreenTransition) skipNextScreenTransition = false
    }
    AnimatedContent(targetState = screen,
        transitionSpec = {
            if (skipNextScreenTransition) {
                // The settings page has already been swiped fully off-screen; another entrance
                // animation would make the destination pop in twice.
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                // Pure horizontal push. The default AnimatedContent size transform makes the
                // incoming page grow from a corner while its measured size changes.
                (slideInHorizontally(animationSpec = tween(240)) { it } togetherWith
                    slideOutHorizontally(animationSpec = tween(240)) { -it / 3 }).using(null)
            }
        },
        label = "main") { current ->
        when (current) {
            "settings" -> SettingsTab(vm, accounts, states, PaddingValues(0.dp),
                onAddAccount = { addAccountScreen = true },
                onBack = { screen = "chats"; settingsPage = null },
                onSwipeBack = {
                    skipNextScreenTransition = true
                    screen = "chats"
                    settingsPage = null
                },
                initialPage = settingsPage,
                onOpenServerAdmin = { accId ->
                    serverAccountId = accId
                    settingsPage = null
                    screen = "server"
                })
            "server" -> ServerTab(vm, accounts, states, PaddingValues(0.dp),
                initialAccountId = serverAccountId,
                onBack = { screen = "chats"; serverAccountId = null },
                onSwipeBack = {
                    skipNextScreenTransition = true
                    screen = "chats"
                    serverAccountId = null
                })
            else -> Unit
        }
    }
    if (confirmDeleteSelection) {
        val count = selectedChatIds.size
        AlertDialog(
            onDismissRequest = { confirmDeleteSelection = false },
            title = { Text("Delete ${chatCount(count)}?") },
            text = { Text("This clears local history and removes the selected chats from the list. " +
                "They will reappear if someone sends a new message. Messages on the server are not deleted.") },
            confirmButton = {
                TextButton(enabled = count > 0, onClick = {
                    val targets = selectedChats
                    confirmDeleteSelection = false
                    vm.deleteChats(targets) {
                        clearChatSelection()
                        uiScope.launch { snackbar.showSnackbar("Deleted ${chatCount(targets.size)}") }
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteSelection = false }) { Text("Cancel") } })
    }
    AnimatedVisibility(visible = showChat,
        enter = slideInHorizontally(animationSpec = tween(170)) { it / 4 } + fadeIn(tween(120)),
        exit = ExitTransition.None, label = "chat") {
        Box(Modifier.fillMaxSize()) { ChatScreen(vm) }
    }
    }
    if (!showChat) when (dialog) {
        "new" -> NewChatDialog(vm, accountFilter, onDismiss = { dialog = null })
        "contact" -> AddContactDialog(vm, accountFilter, onDismiss = { dialog = null })
        "group" -> NewGroupDialog(vm, accountFilter, onDismiss = { dialog = null })
        "join" -> JoinGroupDialog(vm, accountFilter, onDismiss = { dialog = null })
    }
    if (addSheet) {
        ModalBottomSheet(onDismissRequest = { addSheet = false }, dragHandle = { BottomSheetDefaults.DragHandle() }) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                AddAction(
                    icon = Icons.Outlined.PersonAdd,
                    label = "Add Contact",
                    modifier = Modifier.weight(1f)
                ) {
                    addSheet = false
                    dialog = "contact"
                }
                AddAction(
                    icon = Icons.Outlined.ChatBubbleOutline,
                    label = "New Message",
                    modifier = Modifier.weight(1f)
                ) {
                    addSheet = false
                    dialog = "new"
                }
                AddAction(
                    icon = Icons.Outlined.BookmarkBorder,
                    label = "Saved Messages",
                    modifier = Modifier.weight(1f)
                ) {
                    addSheet = false
                    vm.openSavedMessages(accountFilter)
                }
            }
        }
    }
}

@Composable
private fun AddAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String,
                      modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(34.dp),
        color = wardPanelColor(), tonalElevation = 0.dp,
        modifier = modifier.aspectRatio(1f)) {
        Column(Modifier.fillMaxSize().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Icon(icon, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(12.dp))
            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable
fun ChatsTab(vm: AppViewModel, chats: List<ChatEntity>, requests: List<RequestEntity>, typing: Map<Long, String>,
             states: Map<Long, ConnectionState>, search: String, setSearch: (String) -> Unit,
             filter: String, setFilter: (String) -> Unit, archived: Boolean, setArchived: (Boolean) -> Unit,
             accountFilter: Long?, pad: PaddingValues, searchMode: Boolean, onCloseSearch: () -> Unit,
             onNewChat: () -> Unit, selectionMode: Boolean = false, selectedChatIds: Set<Long> = emptySet(),
             onToggleSelect: (Long) -> Unit = {}, onLongSelect: (Long) -> Unit = {}) {
    val accounts by vm.accounts.collectAsState()
    val contacts by vm.contacts.collectAsState()
    val settings by vm.settings.state.collectAsState()
    val allMatrixRooms by vm.allMatrixRooms().collectAsState(emptyList())
    val matrixRoomMap = remember(allMatrixRooms) {
        allMatrixRooms.associateBy { it.accountId to it.roomId }
    }
    var messageResults by remember { mutableStateOf<List<org.ward.android.data.MessageEntity>>(emptyList()) }
    LaunchedEffect(search) {
        if (search.length >= 2) { kotlinx.coroutines.delay(250); messageResults = vm.core.dao.searchAll(search) }
        else messageResults = emptyList()
    }
    val visible = remember(chats, matrixRoomMap, archived, accountFilter, filter, search) {
        chats.filter { c ->
            val mr = matrixRoomMap[c.accountId to c.jid]
            val isUnread = c.unread > 0 || (mr?.markedUnread == true)
            val isPerson = if (mr != null) (mr.isDirect || !c.isGroup) else !c.isGroup
            c.open && !c.isRequest && c.archived == archived &&
                (accountFilter == null || c.accountId == accountFilter) &&
                (filter == "all" || (filter == "unread" && isUnread) || (filter == "people" && isPerson) || (filter == "groups" && !isPerson)) &&
                (search.isBlank() || c.displayName.contains(search, true) || c.jid.contains(search, true))
        }.sortedWith(compareByDescending<ChatEntity> { c ->
            val mr = matrixRoomMap[c.accountId to c.jid]
            c.pinned || (mr?.tagsJson?.contains("m.favourite") == true)
        }.thenBy { c ->
            val mr = matrixRoomMap[c.accountId to c.jid]
            mr?.tagsJson?.contains("m.lowpriority") == true
        }.thenByDescending { it.lastActivity }.thenByDescending { it.id })
    }
    val offlineAccount = accounts.firstOrNull {
        (accountFilter == null || it.id == accountFilter) && states[it.id]?.state != "online"
    }
    Column(Modifier.fillMaxSize().padding(pad).background(MaterialTheme.colorScheme.background)) {
        AnimatedVisibility(visible = searchMode, enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()) {
            Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 12.dp, vertical = 6.dp)) {
                OutlinedTextField(search, setSearch, placeholder = { Text("Search chats") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = { IconButton(onClick = onCloseSearch) { Icon(Icons.Filled.Close, "Close search") } },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, shape = CircleShape)
            }
        }
        var selectedSpaceKey by remember { mutableStateOf<Pair<Long, String>?>(null) }
        val hasMatrix = accounts.any { it.isMatrix }
        val hasXmpp = accounts.any { !it.isMatrix }
        val showProtocolBadges = hasMatrix && hasXmpp
        val allSpaceChildren by vm.allMatrixSpaceChildren().collectAsState(emptyList())
        val matrixAccountIds = remember(accounts, accountFilter) {
            accounts.filter { it.isMatrix && (accountFilter == null || it.id == accountFilter) }.map { it.id }.toSet()
        }
        val matrixRooms = remember(allMatrixRooms, matrixAccountIds) {
            allMatrixRooms.filter { it.accountId in matrixAccountIds }
        }
        val spaceChildren = remember(allSpaceChildren, matrixAccountIds) {
            allSpaceChildren.filter { it.accountId in matrixAccountIds }
        }
        val spaces = remember(matrixRooms) { matrixRooms.filter { it.roomType == "m.space" } }

        LaunchedEffect(filter) {
            if (filter != "groups") selectedSpaceKey = null
        }

        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val groupsLabel = if (hasMatrix) "Groups & Spaces" else "Groups"
            for ((k, l) in listOf("all" to "All", "unread" to "Unread", "people" to "People", "groups" to groupsLabel)) {
                FilterChip(selected = filter == k, onClick = { setFilter(k) }, label = { Text(l) })
            }
            Spacer(Modifier.weight(1f))
            IconToggleButton(checked = archived, onCheckedChange = setArchived) { Icon(Icons.Filled.Folder, "Archived") }
        }
        if (filter == "groups" && hasMatrix) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = selectedSpaceKey == null,
                    onClick = { selectedSpaceKey = null },
                    label = { Text("All Spaces") }
                )
                for (sp in spaces) {
                    val key = sp.accountId to sp.roomId
                    val accBadge = if (matrixAccountIds.size > 1) {
                        accounts.firstOrNull { it.id == sp.accountId }?.displayName?.let { " ($it)" } ?: ""
                    } else ""
                    val spLabel = vm.matrixSession(sp.accountId)?.spaceName(sp.roomId)
                        ?: sp.canonicalAlias.ifBlank { sp.roomId.take(14) }
                    FilterChip(
                        selected = selectedSpaceKey == key,
                        onClick = { selectedSpaceKey = if (selectedSpaceKey == key) null else key },
                        label = { Text(spLabel + accBadge) }
                    )
                }
                if (spaces.isEmpty()) {
                    Text("No Matrix Spaces yet", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val shownRequests = requests.filter { accountFilter == null || it.accountId == accountFilter }
        val matrixSessions = remember(accounts, states, accountFilter) {
            accounts.filter { it.isMatrix && (accountFilter == null || it.id == accountFilter) }
                .mapNotNull { vm.matrixSession(it.id) }
        }
        var activeUnverifiedAlert: Pair<MatrixSession, MatrixUnverifiedDeviceAlert>? = null
        for (ms in matrixSessions) {
            val a by ms.unverifiedLoginAlert.collectAsState()
            if (a != null && activeUnverifiedAlert == null) {
                activeUnverifiedAlert = ms to a!!
            }
        }
        var verifyLoginTarget by remember { mutableStateOf<Pair<MatrixSession, MatrixUnverifiedDeviceAlert>?>(null) }
        var signOutLoginTarget by remember { mutableStateOf<Pair<MatrixSession, MatrixUnverifiedDeviceAlert>?>(null) }

        activeUnverifiedAlert?.let { (alertSession, alert) ->
            val timeStr = remember(alert.lastSeenTs) {
                if (alert.lastSeenTs > 0L) {
                    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(alert.lastSeenTs))
                } else ""
            }
            val metaLine = buildList {
                add("Unverified")
                if (timeStr.isNotEmpty()) add("Last activity $timeStr")
                if (alert.lastSeenIp.isNotBlank()) add(alert.lastSeenIp)
                add(alert.deviceId)
            }.joinToString(" · ")
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = wardPanelColor()),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Error, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Text(
                            "New login. Was this you?",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { alertSession.dismissUnverifiedLoginAlert(alert.deviceId) },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Dismiss", modifier = Modifier.size(18.dp))
                        }
                    }
                    Text(
                        buildString {
                            append(alert.displayName)
                            append("\n")
                            append(metaLine)
                            if (alert.totalUnverified > 1) {
                                append("\n(+${alert.totalUnverified - 1} more unverified session${if (alert.totalUnverified - 1 == 1) "" else "s"})")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { signOutLoginTarget = alertSession to alert },
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Text("No")
                        }
                        Button(onClick = { verifyLoginTarget = alertSession to alert }) {
                            Text("Yes, it was me")
                        }
                    }
                }
            }
        }
        verifyLoginTarget?.let { (vSess, vAlert) ->
            MatrixVerifySheet(
                session = vSess,
                userId = vAlert.userId,
                deviceId = vAlert.deviceId,
                autoStart = true,
                onDismiss = { verifyLoginTarget = null }
            )
        }
        signOutLoginTarget?.let { (sSess, sAlert) ->
            val signOutScope = rememberCoroutineScope()
            var pw by remember(sAlert.deviceId) { mutableStateOf("") }
            var busy by remember(sAlert.deviceId) { mutableStateOf(false) }
            var errMsg by remember(sAlert.deviceId) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { if (!busy) signOutLoginTarget = null },
                title = { Text("Sign out unrecognized device?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "${sAlert.displayName}\nDevice ID: ${sAlert.deviceId}" +
                                if (sAlert.lastSeenIp.isNotBlank()) "\nIP: ${sAlert.lastSeenIp}" else "",
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            value = pw,
                            onValueChange = { pw = it },
                            label = { Text("Matrix password (if required)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (errMsg.isNotBlank()) {
                            Text(errMsg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                confirmButton = {
                    Button(
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        onClick = {
                            busy = true
                            errMsg = ""
                            signOutScope.launch {
                                val res = sSess.deleteDevices(listOf(sAlert.deviceId), pw)
                                res.onSuccess {
                                    signOutLoginTarget = null
                                }.onFailure {
                                    errMsg = it.message ?: "Could not sign out device"
                                }
                                busy = false
                            }
                        }
                    ) { Text("Sign Out Device") }
                },
                dismissButton = {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            sSess.dismissUnverifiedLoginAlert(sAlert.deviceId)
                            signOutLoginTarget = null
                        }
                    ) { Text("Just Dismiss") }
                }
            )
        }
        if (shownRequests.isNotEmpty()) {
            Card(onClick = { vm.selectChat(shownRequests.first().chatId) }, shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = wardPanelColor()),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.MarkEmailUnread, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text("${shownRequests.size} message request${if (shownRequests.size == 1) "" else "s"}", modifier = Modifier.weight(1f))
                    Text("Review", color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        var reauthMatrixAccount by remember { mutableStateOf<AccountEntity?>(null) }
        if (offlineAccount != null && states[offlineAccount.id]?.state != "connecting") {
            val offState = states[offlineAccount.id]
            val needsMatrixReauth = offlineAccount.isMatrix && offState?.state == "auth_error"
            Surface(color = if (needsMatrixReauth) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (needsMatrixReauth) Icons.Filled.Lock else Icons.Filled.WifiOff, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(offState?.error?.ifBlank { "You are offline. Messages you write are sent when you are back online." }
                        ?: "You are offline. Messages you write are sent when you are back online.",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    if (needsMatrixReauth) {
                        TextButton(onClick = { reauthMatrixAccount = offlineAccount }) { Text("Sign in again") }
                    } else if (offState?.state == "error" || offState?.state == "offline") {
                        TextButton(onClick = { vm.connect(offlineAccount) }) { Text("Connect") }
                    }
                }
            }
        }
        reauthMatrixAccount?.let { acc ->
            MatrixReauthDialog(
                account = acc,
                vm = vm,
                onDismiss = { reauthMatrixAccount = null }
            )
        }
        val spaceRoomKeys = remember(selectedSpaceKey, spaceChildren) {
            selectedSpaceKey?.let { (accId, sid) ->
                spaceChildren.filter { it.accountId == accId && it.spaceId == sid }
                    .map { accId to it.childRoomId }.toSet()
            }
        }
        val displayedChats = if (spaceRoomKeys != null) {
            visible.filter { (it.accountId to it.jid) in spaceRoomKeys }
        } else visible
        if (displayedChats.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.ChatBubbleOutline, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    Text(if (archived) "No archived chats" else "No chats", style = MaterialTheme.typography.titleMedium)
                    Text("Start a chat or join a group with the + button", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            val currentSelectionMode by rememberUpdatedState(selectionMode)
            val currentArchived by rememberUpdatedState(archived)
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 92.dp)) {
                if (messageResults.isNotEmpty()) {
                    item { Text("Messages", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
                    items(messageResults.distinctBy { it.id }.take(30), key = { "m" + it.id }) { m ->
                        val chat = chats.firstOrNull { it.id == m.chatId }
                        PanelListItem(headlineContent = { Text(chat?.displayName ?: m.senderName, maxLines = 1) },
                            supportingContent = { Text(m.body.ifBlank { "[attachment]" }, maxLines = 2) },
                            leadingContent = { Icon(Icons.Filled.ChatBubble, null) },
                            modifier = Modifier.clickable { vm.selectChat(m.chatId) })
                    }
                    item { HorizontalDivider() }
                }
                items(displayedChats.distinctBy { it.id }, key = { it.id }) { chat ->
                    val dismiss = rememberSwipeToDismissBoxState(
                        confirmValueChange = { value ->
                            if (currentSelectionMode) false
                            else if (value == SwipeToDismissBoxValue.EndToStart) {
                                vm.setArchived(chat, !currentArchived)
                                true
                            } else false
                        }
                    )
                    SwipeToDismissBox(
                        state = dismiss,
                        enableDismissFromStartToEnd = false,
                        enableDismissFromEndToStart = !selectionMode,
                        gesturesEnabled = !selectionMode,
                        backgroundContent = {
                            Box(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 3.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                                contentAlignment = Alignment.CenterEnd) {
                                Icon(if (archived) Icons.Filled.Unarchive else Icons.Filled.Archive,
                                    if (archived) "Unarchive" else "Archive", Modifier.padding(end = 24.dp),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer)
                            }
                        }
                    ) {
                        val mxSess = vm.matrixSession(chat.accountId)
                        val dmPeerId = mxSess?.peerUserIdForRoom(chat.jid)
                        val contactPhoto = contacts.firstOrNull {
                            it.accountId == chat.accountId && (it.jid == chat.jid || (dmPeerId != null && it.jid == dmPeerId))
                        }?.avatar.orEmpty()
                        val peerPhoto = dmPeerId?.let { mxSess.memberAvatar(it) }.orEmpty()
                        val avatarMode = settings["appearance.avatars"] ?: "always"
                        val isSelected = chat.id in selectedChatIds
                        val badge = if (showProtocolBadges) {
                            if (accounts.firstOrNull { it.id == chat.accountId }?.isMatrix == true) "Matrix" else "XMPP"
                        } else ""
                        ChatRow(chat, typing[chat.id] ?: "", onClick = {
                            if (selectionMode) onToggleSelect(chat.id) else vm.selectChat(chat.id)
                        },
                            modifier = Modifier,
                            photo = chat.avatar.ifBlank { contactPhoto.ifBlank { peerPhoto } },
                            showPreview = settings["appearance.list_previews"] != "false",
                            compact = settings["appearance.list_density"] == "compact",
                            showAvatar = avatarMode == "always" || (avatarMode == "groups" && chat.isGroup),
                            selectionMode = selectionMode,
                            selected = isSelected,
                            onLongClick = {
                                if (selectionMode) onToggleSelect(chat.id) else onLongSelect(chat.id)
                            },
                            protocolBadge = badge)
                    }
                }
            }
        }
    }
}

@Composable
fun ContactsTab(vm: AppViewModel, contacts: List<ContactEntity>, pad: PaddingValues, onAdd: () -> Unit,
                onNewGroup: () -> Unit, onJoin: () -> Unit) {
    var search by remember { mutableStateOf("") }
    val shown = contacts.filter { it.inRoster && (search.isBlank() || it.name.contains(search, true) || it.jid.contains(search, true)) }
        .sortedWith(compareBy({ it.presence == "offline" }, { it.name.lowercase() }))
    Column(Modifier.fillMaxSize().padding(pad)) {
        OutlinedTextField(search, { search = it }, placeholder = { Text("Search contacts") }, leadingIcon = { Icon(Icons.Filled.Search, null) },
            modifier = Modifier.fillMaxWidth().padding(12.dp), singleLine = true, shape = CircleShape)
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(onClick = onAdd, label = { Text("Add contact") }, leadingIcon = { Icon(Icons.Filled.PersonAdd, null) })
            AssistChip(onClick = onNewGroup, label = { Text("New group") }, leadingIcon = { Icon(Icons.Filled.GroupAdd, null) })
            AssistChip(onClick = onJoin, label = { Text("Join") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Login, null) })
        }
        if (shown.isEmpty()) EmptyState(Icons.Outlined.People, "No contacts", "Add someone with their XMPP or Matrix address") else
            LazyColumn { items(shown, key = { it.accountId.toString() + it.jid }) { c ->
                ContactRow(c) { vm.openChat(c.accountId, c.jid) }
            } }
    }
}

private val commonXmppServers = listOf(
    "jabber.org",
    "xmpp.jp",
    "conversation.im",
    "disroot.org",
    "chinwag.im",
    "jabber.de",
)

@Composable
private fun JidSuggestions(value: String, accountId: Long, accounts: List<AccountEntity>, onPick: (String) -> Unit) {
    val at = value.indexOf('@')
    val local = (if (at >= 0) value.substring(0, at) else value).trim()
    if (local.isBlank() || local.any { it.isWhitespace() }) return
    val domainPart = if (at >= 0) value.substring(at + 1).trim() else ""
    val domains = linkedSetOf<String>()
    accounts.firstOrNull { it.id == accountId }?.domain?.takeIf { it.isNotBlank() }?.let { domains.add(it) }
    accounts.map { it.domain }.filter { it.isNotBlank() }.forEach { domains.add(it) }
    domains.addAll(commonXmppServers)
    val suggestions = domains
        .filter { domainPart.isBlank() || it.startsWith(domainPart, ignoreCase = true) }
        .map { "$local@$it" }
        .filter { !it.equals(value.trim(), ignoreCase = true) }
        .take(6)
    if (suggestions.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        suggestions.forEach { suggestion ->
            SuggestionChip(onClick = { onPick(suggestion) }, label = { Text(suggestion) })
        }
    }
}

private fun parseMatrixTarget(raw: String): String {
    val t = raw.trim()
    val fromMatrixTo = when {
        t.contains("matrix.to/#/") -> t.substringAfter("matrix.to/#/").substringBefore('?')
        t.startsWith("matrix:u/") -> "@" + t.removePrefix("matrix:u/").substringBefore('?')
        t.startsWith("matrix:r/") -> "#" + t.removePrefix("matrix:r/").substringBefore('?')
        t.startsWith("matrix:roomid/") -> "!" + t.removePrefix("matrix:roomid/").substringBefore('?')
        else -> t
    }
    val decoded = android.net.Uri.decode(fromMatrixTo).trim()
    return if (
        decoded.isNotEmpty() &&
        !decoded.startsWith("@") &&
        !decoded.startsWith("#") &&
        !decoded.startsWith("!") &&
        !decoded.startsWith("http://", ignoreCase = true) &&
        !decoded.startsWith("https://", ignoreCase = true) &&
        ':' in decoded &&
        !decoded.any { it.isWhitespace() }
    ) {
        "@$decoded"
    } else decoded
}

private fun isValidMatrixUser(s: String): Boolean =
    s.startsWith("@") && ':' in s && s.indexOf(':') in 2 until s.length - 1 && !s.any { it.isWhitespace() }

private fun isValidMatrixRoomOrAlias(s: String): Boolean =
    (s.startsWith("#") || s.startsWith("!")) && ':' in s && s.indexOf(':') in 2 until s.length - 1 && !s.any { it.isWhitespace() }

@Composable
private fun DialogAccountChips(
    accounts: List<AccountEntity>,
    accountId: Long,
    onSelect: (Long) -> Unit
) {
    if (accounts.size <= 1) return
    val showProtocolBadges = accounts.any { it.isMatrix } && accounts.any { !it.isMatrix }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (a in accounts) {
            val badge = if (showProtocolBadges) if (a.isMatrix) " · Matrix" else " · XMPP" else ""
            FilterChip(
                selected = accountId == a.id,
                onClick = { onSelect(a.id) },
                label = { Text("${a.displayName}$badge") },
                leadingIcon = if (accountId == a.id) ({ Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) }) else null
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewChatDialog(vm: AppViewModel, initialAccountId: Long? = null, onDismiss: () -> Unit) {
    val accounts by vm.accounts.collectAsState()
    val contacts by vm.contacts.collectAsState()
    val scope = rememberCoroutineScope()
    var jid by remember { mutableStateOf("") }
    var accountId by remember(initialAccountId, accounts.map { it.id }) {
        mutableStateOf(initialAccountId?.takeIf { id -> accounts.any { it.id == id } } ?: accounts.firstOrNull()?.id ?: 0L)
    }
    val selectedAccount = accounts.firstOrNull { it.id == accountId }
    val isMatrix = selectedAccount?.isMatrix == true
    val parsedTarget = remember(jid, isMatrix) { if (isMatrix) parseMatrixTarget(jid) else JidUtil.bare(jid) }
    val valid = accountId != 0L && if (isMatrix) isValidMatrixUser(parsedTarget) else JidUtil.valid(parsedTarget)

    var directoryResults by remember { mutableStateOf<List<Triple<String, String, String>>>(emptyList()) }
    var searchingDir by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }

    LaunchedEffect(accountId, jid, isMatrix) {
        directoryResults = emptyList()
        createError = ""
        if (isMatrix && jid.trim().length >= 2) {
            kotlinx.coroutines.delay(250)
            val ms = vm.core.matrixSession(accountId) ?: return@LaunchedEffect
            searchingDir = true
            directoryResults = ms.searchUserDirectory(jid.trim())
            searchingDir = false
        }
    }

    val shownContacts = contacts
        .filter { it.inRoster && (accountId == 0L || it.accountId == accountId) }
        .sortedWith(compareBy({ it.presence == "offline" }, { it.name.lowercase() }))

    ModalBottomSheet(onDismissRequest = onDismiss, dragHandle = { BottomSheetDefaults.DragHandle() }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text("New chat", style = MaterialTheme.typography.headlineSmall)
            Text(
                if (isMatrix) "Start an encrypted direct message with a @user:server or matrix.to link."
                else "Start a conversation with an XMPP address or a contact.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (accounts.size > 1) {
                Spacer(Modifier.height(12.dp))
                DialogAccountChips(accounts, accountId) {
                    accountId = it
                    directoryResults = emptyList()
                    createError = ""
                }
            }
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                jid,
                { jid = it },
                placeholder = { Text(if (isMatrix) "@alice:matrix.org or matrix.to/..." else "alex@example.org") },
                leadingIcon = { Icon(Icons.Filled.AlternateEmail, null) },
                trailingIcon = {
                    if (jid.isNotBlank()) IconButton(onClick = { jid = "" }) { Icon(Icons.Filled.Close, "Clear") }
                },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            )
            if (jid.isNotBlank() && !valid) {
                Text(
                    if (isMatrix) "Enter a full Matrix ID like @user:server (or search below)"
                    else "Enter a full address, like name@example.org",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                )
            }
            if (createError.isNotBlank()) {
                Text(createError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp))
            }
            if (!isMatrix) {
                JidSuggestions(jid, accountId, accounts) { jid = it }
            }
            if (isMatrix && (searchingDir || directoryResults.isNotEmpty())) {
                Spacer(Modifier.height(12.dp))
                Text("Matrix User Directory", style = MaterialTheme.typography.titleSmall)
                if (searchingDir) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(directoryResults.distinctBy { it.first }, key = { it.first }) { (uid, dname, avatar) ->
                        Surface(
                            onClick = { jid = uid },
                            shape = RoundedCornerShape(18.dp),
                            color = wardPanelColor(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Avatar(dname.ifBlank { uid }, 38, photo = avatar)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(dname.ifBlank { uid }, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(uid, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (parsedTarget == uid) Icon(Icons.Filled.Check, "Selected", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("Contacts", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            if (shownContacts.isEmpty()) {
                Text("No contacts yet", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(shownContacts.take(50), key = { it.accountId.toString() + it.jid }) { c ->
                        Surface(onClick = { jid = c.jid }, shape = RoundedCornerShape(18.dp),
                            color = wardPanelColor(),
                            modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Avatar(c.name, 38, photo = c.avatar, show = c.presence)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(c.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(c.jid, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis)
                                }
                                if (parsedTarget == c.jid) Icon(Icons.Filled.Check, "Selected",
                                    tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Cancel") }
                Button(enabled = valid && !creating, onClick = {
                    if (isMatrix) {
                        val ms = vm.core.matrixSession(accountId)
                        if (ms == null) {
                            createError = "Connect this Matrix account first"
                            return@Button
                        }
                        creating = true
                        scope.launch {
                            ms.createDm(parsedTarget)
                                .onSuccess { roomId ->
                                    vm.openChat(accountId, roomId, "chat")
                                    onDismiss()
                                }
                                .onFailure {
                                    creating = false
                                    createError = it.message ?: "Could not start DM"
                                }
                        }
                    } else {
                        vm.openChat(accountId, parsedTarget)
                        onDismiss()
                    }
                }, modifier = Modifier.weight(1f)) { Text(if (creating) "Starting…" else "Start chat") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddContactDialog(vm: AppViewModel, initialAccountId: Long? = null, onDismiss: () -> Unit) {
    val accounts by vm.accounts.collectAsState()
    val scope = rememberCoroutineScope()
    var jid by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var accountId by remember(initialAccountId, accounts.map { it.id }) {
        mutableStateOf(initialAccountId?.takeIf { id -> accounts.any { it.id == id } } ?: accounts.firstOrNull()?.id ?: 0L)
    }
    val selectedAccount = accounts.firstOrNull { it.id == accountId }
    val isMatrix = selectedAccount?.isMatrix == true
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        org.ward.android.util.AppLockStore.endExternalActivity()
        val scanned = result.contents
        if (scanned != null) {
            val mx = parseMatrixTarget(scanned)
            if (isMatrix && isValidMatrixUser(mx)) {
                jid = mx; error = ""
            } else {
                val address = contactJidFromQr(scanned)
                if (address != null) { jid = address; error = "" }
                else if (isValidMatrixUser(mx)) { jid = mx; error = "" }
                else error = if (isMatrix) "That QR code does not contain a valid Matrix ID" else "That QR code does not contain a valid XMPP address"
            }
        }
    }
    val parsedTarget = remember(jid, isMatrix) { if (isMatrix) parseMatrixTarget(jid) else JidUtil.bare(jid) }
    val valid = accountId != 0L && if (isMatrix) isValidMatrixUser(parsedTarget) else JidUtil.valid(parsedTarget)
    ModalBottomSheet(onDismissRequest = onDismiss, dragHandle = { BottomSheetDefaults.DragHandle() }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text("Add contact", style = MaterialTheme.typography.headlineSmall)
            Text(
                if (isMatrix) "Matrix uses direct message invites instead of presence subscriptions. Adding starts an encrypted DM."
                else "Send someone a request to share their presence with you.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (accounts.size > 1) {
                Spacer(Modifier.height(12.dp))
                DialogAccountChips(accounts, accountId) { accountId = it; error = "" }
            }
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                jid,
                { jid = it },
                placeholder = { Text(if (isMatrix) "@alice:matrix.org" else "alex@example.org") },
                leadingIcon = { Icon(Icons.Filled.AlternateEmail, null) },
                trailingIcon = {
                    if (jid.isNotBlank()) IconButton(onClick = { jid = "" }) { Icon(Icons.Filled.Close, "Clear") }
                },
                singleLine = true, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = {
                org.ward.android.util.AppLockStore.beginExternalActivity()
                runCatching {
                    scan.launch(ScanOptions().apply {
                        setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                        setPrompt("Scan a contact QR code")
                        setBeepEnabled(false)
                        setOrientationLocked(false)
                    })
                }.onFailure { org.ward.android.util.AppLockStore.endExternalActivity() }
            }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.QrCodeScanner, null)
                Spacer(Modifier.width(8.dp))
                Text("Scan QR code")
            }
            if (error.isNotBlank()) {
                Text(error, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
            } else if (jid.isNotBlank() && !valid) {
                Text(
                    if (isMatrix) "Enter a full Matrix ID like @user:server"
                    else "Enter a full address, like name@example.org",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                )
            }
            if (!isMatrix) JidSuggestions(jid, accountId, accounts) { jid = it }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(name, { name = it }, placeholder = { Text("Name (optional)") },
                leadingIcon = { Icon(Icons.Filled.Person, null) },
                singleLine = true, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth())
            if (valid) {
                Spacer(Modifier.height(16.dp))
                Surface(shape = RoundedCornerShape(22.dp), color = wardPanelColor(),
                    modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(name.ifBlank { parsedTarget }, 46)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name.ifBlank { parsedTarget }, fontWeight = FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(parsedTarget, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(Icons.Filled.PersonAdd, "Add contact", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Cancel") }
                Button(enabled = valid && !busy, onClick = {
                    if (isMatrix) {
                        val ms = vm.core.matrixSession(accountId)
                        if (ms == null) {
                            error = "Connect this Matrix account first"
                            return@Button
                        }
                        busy = true
                        scope.launch {
                            ms.createDm(parsedTarget)
                                .onSuccess { roomId ->
                                    vm.addContact(accountId, parsedTarget, name)
                                    vm.openChat(accountId, roomId, "chat")
                                    onDismiss()
                                }
                                .onFailure {
                                    busy = false
                                    error = it.message ?: "Could not invite user"
                                }
                        }
                    } else {
                        vm.addContactAndOpen(accountId, parsedTarget, name)
                        onDismiss()
                    }
                }, modifier = Modifier.weight(1f)) { Text(if (busy) "Adding…" else if (isMatrix) "Start DM" else "Add contact") }
            }
        }
    }
}

@Composable
fun NewGroupDialog(vm: AppViewModel, initialAccountId: Long? = null, onDismiss: () -> Unit) {
    val accounts by vm.accounts.collectAsState()
    val contacts by vm.contacts.collectAsState()
    val scope = rememberCoroutineScope()
    var invitees by remember { mutableStateOf<Set<String>>(emptySet()) }
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var private by remember { mutableStateOf(true) }
    var isSpace by remember { mutableStateOf(false) }
    var parentSpaceId by remember { mutableStateOf<String?>(null) }
    var accountId by remember(initialAccountId, accounts.map { it.id }) {
        mutableStateOf(initialAccountId?.takeIf { id -> accounts.any { it.id == id } } ?: accounts.firstOrNull()?.id ?: 0L)
    }
    val selectedAccount = accounts.firstOrNull { it.id == accountId }
    val isMatrix = selectedAccount?.isMatrix == true
    val matrixRooms by vm.matrixRooms(accountId).collectAsState(emptyList())
    val availableSpaces = remember(matrixRooms, isMatrix) {
        if (isMatrix) matrixRooms.filter { it.roomType == "m.space" } else emptyList()
    }
    var address by remember { mutableStateOf("") }
    var addressEdited by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    val accountDomain = selectedAccount?.domain.orEmpty()
    val suggestedRoom = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
    LaunchedEffect(name, accountDomain, isMatrix) {
        if (!addressEdited) {
            address = if (suggestedRoom.isBlank() || accountDomain.isBlank()) ""
            else if (isMatrix) "#$suggestedRoom:$accountDomain"
            else "$suggestedRoom@conference.$accountDomain"
        }
    }
    val titleText = when {
        isMatrix && isSpace -> "New Matrix Space"
        isMatrix -> "New Matrix Room"
        else -> "New group"
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(titleText) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (accounts.size > 1) {
                Text("Account", style = MaterialTheme.typography.labelMedium)
                DialogAccountChips(accounts, accountId) { newId ->
                    accountId = newId
                    invitees = emptySet()
                    parentSpaceId = null
                    addressEdited = false
                    createError = ""
                    if (accounts.firstOrNull { it.id == newId }?.isMatrix != true) isSpace = false
                }
                Spacer(Modifier.height(8.dp))
            }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(description, { description = it }, label = { Text("Topic / description (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            if (isMatrix) {
                Text("Type", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = !isSpace && private, onClick = { isSpace = false; private = true }, label = { Text("Private room") })
                    FilterChip(selected = !isSpace && !private, onClick = { isSpace = false; private = false }, label = { Text("Public room") })
                    FilterChip(selected = isSpace, onClick = { isSpace = true }, label = { Text("Matrix Space") })
                }
                if (isSpace) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(!private, { private = !it })
                        Text("Public Space (visible in directory)")
                    }
                }
                Text(
                    when {
                        isSpace && private -> "Private Space to organize your rooms and sub-spaces"
                        isSpace -> "Public Space anyone can find and join"
                        private -> "Private encrypted room (Megolm E2EE); invite-only"
                        else -> "Public unencrypted room; anyone can find and join"
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!isSpace && availableSpaces.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Parent Space (optional)", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = parentSpaceId == null, onClick = { parentSpaceId = null }, label = { Text("None") })
                        availableSpaces.forEach { sp ->
                            val spLabel = vm.matrixSession(sp.accountId)?.spaceName(sp.roomId)
                                ?: sp.canonicalAlias.ifBlank { sp.roomId.take(14) }
                            FilterChip(
                                selected = parentSpaceId == sp.roomId,
                                onClick = { parentSpaceId = sp.roomId },
                                label = { Text(spLabel) }
                            )
                        }
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(private, { private = it }); Text("Private group") }
                Text(
                    if (private) "Only invited members; messages can be end-to-end encrypted"
                    else "Anyone can find and join; not encrypted",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (private || isMatrix) {
                val choices = contacts.filter {
                    it.inRoster && it.accountId == accountId && it.jid != selectedAccount?.jid
                }
                if (choices.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Invite members", style = MaterialTheme.typography.labelMedium)
                    LazyColumn(Modifier.heightIn(max = 150.dp)) {
                        items(choices.distinctBy { "${it.accountId}:${it.jid}" }, key = { "${it.accountId}:${it.jid}" }) { c ->
                            Row(Modifier.fillMaxWidth().clickable {
                                invitees = if (c.jid in invitees) invitees - c.jid else invitees + c.jid
                            }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(c.jid in invitees, onCheckedChange = {
                                    invitees = if (it) invitees + c.jid else invitees - c.jid
                                })
                                Column { Text(c.name, style = MaterialTheme.typography.bodyMedium); Text(c.jid, style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                address,
                { address = it; addressEdited = it.isNotBlank() },
                label = { Text(if (isMatrix) "Local alias (optional)" else "Address (optional)") },
                placeholder = { Text(if (isMatrix) "#my-room:$accountDomain" else "room@conference.$accountDomain") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (createError.isNotBlank()) {
                Text(createError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp))
            }
        }
    }, confirmButton = {
        TextButton(enabled = name.isNotBlank() && accountId != 0L && !creating, onClick = {
            if (isMatrix) {
                val ms = vm.core.matrixSession(accountId)
                if (ms == null) {
                    createError = "Connect this Matrix account first"
                    return@TextButton
                }
                creating = true
                scope.launch {
                    ms.createMatrixRoomOrSpace(
                        name = name.trim(),
                        topic = description.trim(),
                        isSpace = isSpace,
                        isPublic = !private,
                        localAlias = address,
                        parentSpaceId = if (!isSpace) parentSpaceId else null,
                        invitees = invitees.toList()
                    ).onSuccess { roomId ->
                        if (!isSpace) vm.openChat(accountId, roomId, "groupchat")
                        onDismiss()
                    }.onFailure {
                        creating = false
                        createError = it.message ?: "Failed to create"
                    }
                }
            } else {
                val room = address.ifBlank {
                    val domain = selectedAccount?.domain ?: return@TextButton
                    "$suggestedRoom@conference.$domain"
                }
                vm.createGroup(accountId, room, name, private, description, if (private) invitees.toList() else emptyList())
                onDismiss()
            }
        }) { Text(if (creating) "Creating…" else "Create") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
fun JoinGroupDialog(vm: AppViewModel, initialAccountId: Long? = null, onDismiss: () -> Unit) {
    val accounts by vm.accounts.collectAsState()
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var accountId by remember(initialAccountId, accounts.map { it.id }) {
        mutableStateOf(initialAccountId?.takeIf { id -> accounts.any { it.id == id } } ?: accounts.firstOrNull()?.id ?: 0L)
    }
    val selectedAccount = accounts.firstOrNull { it.id == accountId }
    val isMatrix = selectedAccount?.isMatrix == true
    val parsedTarget = remember(address, isMatrix) {
        if (isMatrix) {
            val p = parseMatrixTarget(address)
            if (p.isNotEmpty() && !p.startsWith("@") && !p.startsWith("#") && !p.startsWith("!") && !p.any { it.isWhitespace() } && ':' in p) {
                val host = p.substringAfter(':')
                if ('.' in host || host == "localhost") "#$p" else p
            } else p
        } else JidUtil.bare(address)
    }
    val valid = accountId != 0L && if (isMatrix) isValidMatrixRoomOrAlias(parsedTarget) else JidUtil.valid(parsedTarget)

    var publicRooms by remember { mutableStateOf<List<Triple<String, String, String>>>(emptyList()) }
    var searchingRooms by remember { mutableStateOf(false) }
    var joinError by remember { mutableStateOf("") }
    var joining by remember { mutableStateOf(false) }

    LaunchedEffect(accountId, address, isMatrix) {
        publicRooms = emptyList()
        joinError = ""
        if (isMatrix) {
            kotlinx.coroutines.delay(250)
            val ms = vm.core.matrixSession(accountId) ?: return@LaunchedEffect
            val raw = address.trim()
            val (searchTerm, server) = if (':' in raw && !raw.startsWith("http")) {
                val left = raw.substringBefore(':').removePrefix("#").removePrefix("!")
                val right = raw.substringAfter(':')
                left to right
            } else {
                raw to ""
            }
            searchingRooms = true
            publicRooms = ms.listPublicRooms(server = server, search = searchTerm, limit = 25)
            searchingRooms = false
        }
    }

    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (isMatrix) "Join Matrix room or Space" else "Join group or channel") }, text = {
        Column {
            if (accounts.size > 1) {
                Text("Account", style = MaterialTheme.typography.labelMedium)
                DialogAccountChips(accounts, accountId) {
                    accountId = it
                    publicRooms = emptyList()
                    joinError = ""
                }
                Spacer(Modifier.height(8.dp))
            }
            OutlinedTextField(
                address,
                { address = it },
                label = { Text(if (isMatrix) "Room alias, ID, or search" else "Address") },
                placeholder = { Text(if (isMatrix) "#room:matrix.org or !id:server" else "team@groups.example.org") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                if (isMatrix) "Enter #alias:server, !room_id:server, matrix.to link, or pick a public room below."
                else "Enter the group's address, like team@groups.example.org",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (joinError.isNotBlank()) {
                Text(joinError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp))
            }
            if (isMatrix && (searchingRooms || publicRooms.isNotEmpty())) {
                Spacer(Modifier.height(8.dp))
                Text("Public Room Directory", style = MaterialTheme.typography.labelMedium)
                if (searchingRooms) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
                LazyColumn(Modifier.heightIn(max = 200.dp)) {
                    items(publicRooms.distinctBy { it.first }, key = { it.first }) { (rid, rname, topic) ->
                        Surface(
                            onClick = { address = rid },
                            shape = RoundedCornerShape(12.dp),
                            color = wardPanelColor(),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                        ) {
                            Column(Modifier.padding(10.dp)) {
                                Text(rname, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(rid, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (topic.isNotBlank()) {
                                    Text(topic, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }, confirmButton = {
        TextButton(enabled = valid && !joining, onClick = {
            if (isMatrix) {
                val ms = vm.core.matrixSession(accountId)
                if (ms == null) {
                    joinError = "Connect this Matrix account first"
                    return@TextButton
                }
                joining = true
                scope.launch {
                    ms.adminCall { MatrixBridge.joinRoom(it, parsedTarget) }
                        .onSuccess { obj ->
                            val resolvedId = obj.get("room_id")?.asString ?: parsedTarget
                            vm.openChat(accountId, resolvedId, "groupchat")
                            onDismiss()
                        }
                        .onFailure {
                            joining = false
                            joinError = it.message ?: "Could not join room"
                        }
                }
            } else {
                vm.openChat(accountId, parsedTarget, "groupchat")
                onDismiss()
            }
        }) { Text(if (joining) "Joining…" else "Join") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}


private fun chatCount(count: Int): String = if (count == 1) "1 chat" else "$count chats"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionTopBar(
    count: Int,
    archivedView: Boolean,
    onClose: () -> Unit,
    onArchive: () -> Unit,
    onRead: () -> Unit,
    onDelete: () -> Unit
) {
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.background),
        navigationIcon = {
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Exit selection") }
        },
        title = { Text("$count selected", style = MaterialTheme.typography.titleLarge) },
        actions = {
            IconButton(enabled = count > 0, onClick = onArchive) {
                Icon(if (archivedView) Icons.Filled.Unarchive else Icons.Filled.Archive,
                    if (archivedView) "Unarchive selected chats" else "Archive selected chats")
            }
            IconButton(enabled = count > 0, onClick = onRead) {
                Icon(Icons.Outlined.Visibility, "Mark selected chats as read")
            }
            IconButton(enabled = count > 0, onClick = onDelete) {
                Icon(Icons.Filled.Delete, "Delete selected chats", tint = MaterialTheme.colorScheme.error)
            }
        }
    )
}
