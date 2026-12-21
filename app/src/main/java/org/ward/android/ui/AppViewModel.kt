package org.ward.android.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.ward.android.WardCore
import org.ward.android.data.*
import org.ward.android.xmpp.OmemoBackup
import org.ward.android.util.JidUtil

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(app: Application) : AndroidViewModel(app) {
    data class ChatTimelineState(
        val chatId: Long? = null,
        val reversedMessages: List<MessageEntity> = emptyList(),
        val totalCount: Int = 0,
        val windowLimit: Int = INITIAL_MATRIX_WINDOW,
        val loaded: Boolean = false
    ) {
        companion object {
            const val INITIAL_MATRIX_WINDOW = 60
            const val MATRIX_WINDOW_STEP = 60
            const val INITIAL_XMPP_WINDOW = 400
            const val XMPP_WINDOW_STEP = 400
        }
    }

    val core = WardCore.get()
    val settings = core.settings
    val accounts: StateFlow<List<AccountEntity>> = core.dao.accounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val chats: StateFlow<List<ChatEntity>> = core.dao.chats().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val contacts: StateFlow<List<ContactEntity>> = core.dao.contacts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val requests: StateFlow<List<RequestEntity>> = core.dao.requests().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val states = core.states
    val typing = core.typing
    val xml = core.xml

    private val _selectedChat = MutableStateFlow<Long?>(null)
    val selectedChat: StateFlow<Long?> = _selectedChat
    private val _messageWindowLimit = MutableStateFlow(ChatTimelineState.INITIAL_MATRIX_WINDOW)
    val selectedChatEntity: StateFlow<ChatEntity?> = _selectedChat.flatMapLatest { id ->
        if (id == null) flowOf(null) else core.dao.chatFlow(id)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val timeline: StateFlow<ChatTimelineState> = _selectedChat.flatMapLatest { id ->
        if (id == null) {
            flowOf(ChatTimelineState())
        } else {
            val rowsFlow = _messageWindowLimit.flatMapLatest { lim ->
                core.dao.messagesLatest(id, lim).map { rows -> rows to lim }
            }
            combine(rowsFlow, core.dao.messageCount(id)) { (rows, lim), count ->
                ChatTimelineState(
                    chatId = id,
                    reversedMessages = rows.distinctBy { it.id },
                    totalCount = count,
                    windowLimit = lim,
                    loaded = true
                )
            }.onStart {
                emit(ChatTimelineState(chatId = id, windowLimit = _messageWindowLimit.value, loaded = false))
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ChatTimelineState())

    init {
        viewModelScope.launch {
            core.dao.chats().collect { list ->
                if (_selectedChat.value != null && list.none { it.id == _selectedChat.value }) selectChat(null)
            }
        }
    }

    private suspend fun activeChatOrLoad(): ChatEntity? =
        selectedChatEntity.value ?: _selectedChat.value?.let { core.dao.chat(it) }

    fun selectChat(id: Long?) {
        if (id != _selectedChat.value) {
            val isMatrixChat = if (id == null) true else {
                val chat = chats.value.firstOrNull { it.id == id }
                val acc = chat?.let { c -> accounts.value.firstOrNull { it.id == c.accountId } }
                acc?.isMatrix ?: true
            }
            _messageWindowLimit.value = if (isMatrixChat) {
                ChatTimelineState.INITIAL_MATRIX_WINDOW
            } else {
                ChatTimelineState.INITIAL_XMPP_WINDOW
            }
        }
        _selectedChat.value = id
        core.setActiveChat(id)
        if (id != null) viewModelScope.launch {
            core.dao.chat(id)?.let { core.markRead(it) }
        }
    }

    fun expandMessageWindow(step: Int) {
        _messageWindowLimit.update { (it + step.coerceAtLeast(1)).coerceAtMost(50_000) }
    }

    fun ensureMessageWindow(minLimit: Int) {
        _messageWindowLimit.update { maxOf(it, minLimit).coerceAtMost(50_000) }
    }

    suspend fun searchChatMessages(chatId: Long, query: String): List<MessageEntity> =
        withContext(Dispatchers.IO) { core.dao.search(chatId, query) }

    suspend fun findMessageAndExpandWindow(chatId: Long, ref: String): MessageEntity? =
        withContext(Dispatchers.IO) {
            val msg = core.dao.findByRef(chatId, ref) ?: return@withContext null
            val after = core.dao.countMessagesAfter(chatId, msg.timestamp, msg.id)
            ensureMessageWindow(after + 40)
            msg
        }

    fun selectChatById(id: Long) = selectChat(id)

    fun openChat(accountId: Long, jid: String, type: String = "chat") = viewModelScope.launch {
        val chat = core.openChatWith(accountId, jid, type)
        selectChat(chat.id)
    }

    fun openSavedMessages(accountId: Long? = null) = viewModelScope.launch {
        val list = accounts.value
        val acc = (if (accountId != null) list.firstOrNull { it.id == accountId } else null)
            ?: list.firstOrNull { it.enabled } ?: list.firstOrNull() ?: return@launch
        val chat = core.openSavedMessages(acc.id) ?: return@launch
        selectChat(chat.id)
    }

    fun send(text: String, replyTo: MessageEntity? = null, silent: Boolean = false) {
        if (text.isBlank()) return
        viewModelScope.launch {
            val chat = activeChatOrLoad() ?: return@launch
            runCatching {
                core.sendText(chat, text.trimEnd(), replyTo, silent = silent)
                core.dao.setDraft(chat.id, "")
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun sendFile(uri: Uri, caption: String = "") {
        viewModelScope.launch {
            val chat = activeChatOrLoad() ?: return@launch
            runCatching { core.sendFile(chat, uri, caption) }
        }
    }

    /** Upload several picked files in order, attaching any caption to the first file. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun sendFiles(uris: List<Uri>, caption: String = "") {
        val cap = caption.trim()
        viewModelScope.launch {
            val chat = activeChatOrLoad() ?: return@launch
            uris.forEachIndexed { idx, uri ->
                runCatching { core.sendFile(chat, uri, if (idx == 0) cap else "") }
            }
        }
    }

    fun forward(target: ChatEntity, message: MessageEntity) {
        viewModelScope.launch { runCatching { core.forward(target, message) } }
    }

    fun setDraft(text: String) {
        viewModelScope.launch {
            val chat = activeChatOrLoad() ?: return@launch
            runCatching { core.setDraft(chat, text) }
        }
    }

    fun typing(state: String) {
        val chat = selectedChatEntity.value ?: return
        core.session(chat.accountId)?.sendTyping(chat, state)
    }

    fun react(msg: MessageEntity, emoji: String) {
        viewModelScope.launch {
            val chat = activeChatOrLoad() ?: return@launch
            runCatching { core.react(chat, msg, emoji) }
        }
    }
    fun edit(msg: MessageEntity, text: String) {
        viewModelScope.launch {
            val chat = activeChatOrLoad() ?: return@launch
            runCatching { core.edit(chat, msg, text) }
        }
    }
    fun toggleTask(msg: MessageEntity, taskIndex: Int) {
        viewModelScope.launch {
            val chat = activeChatOrLoad() ?: return@launch
            runCatching { core.toggleTask(chat, msg, taskIndex) }
        }
    }
    fun retract(msg: MessageEntity, everyone: Boolean) {
        viewModelScope.launch {
            val chat = activeChatOrLoad() ?: return@launch
            runCatching { core.retract(chat, msg, everyone) }
        }
    }
    fun markRead() {
        viewModelScope.launch {
            val chat = activeChatOrLoad() ?: return@launch
            runCatching { core.markRead(chat) }
        }
    }

    fun addAccount(jid: String, password: String, remember: Boolean, options: Map<String, String> = emptyMap(),
                   backup: ByteArray? = null, backupPassphrase: String = "",
                   onError: (String) -> Unit = {}) = viewModelScope.launch {
        try {
            // Keep the account disabled while the backup is installed. Otherwise the
            // foreground service can auto-connect it and generate a fresh OMEMO identity
            // before the imported keys are in place.
            val acc = core.addAccount(jid, password, remember, options, enabled = backup == null)
            if (backup != null) {
                try {
                    withContext(Dispatchers.IO) {
                        OmemoBackup.importDevice(core, acc, backup, backupPassphrase)
                    }
                } catch (e: Exception) {
                    runCatching { core.deleteAccount(acc) }
                    onError(e.message ?: "Could not import the device backup")
                    return@launch
                }
                // Connect explicitly first, then enable the account so the service sees an
                // existing session and does not race us with another connection.
                core.connectAccount(acc, password)
                core.updateAccount(acc.copy(enabled = true))
            } else {
                core.connectAccount(acc, password)
            }
        } catch (e: Exception) {
            onError(e.message ?: "Could not add the account")
        }
    }

    fun addMatrixAccount(
        userId: String,
        homeserverUrl: String,
        deviceId: String,
        accessToken: String,
        refreshToken: String = "",
        expiresInMs: Long = 0L,
        oidcTokenEndpoint: String = "",
        oidcClientId: String = "",
        onError: (String) -> Unit = {}
    ) = viewModelScope.launch {
        try {
            val acc = core.addMatrixAccount(
                userId,
                homeserverUrl,
                deviceId,
                accessToken,
                remember = true,
                refreshToken = refreshToken,
                expiresInMs = expiresInMs,
                oidcTokenEndpoint = oidcTokenEndpoint,
                oidcClientId = oidcClientId
            )
            core.connectAccount(acc, accessToken)
        } catch (e: Exception) {
            onError(e.message ?: "Could not add Matrix account")
        }
    }

    fun reauthMatrixAccount(
        accountId: Long,
        accessToken: String,
        refreshToken: String = "",
        expiresInMs: Long = 0L,
        deviceId: String = "",
        homeserverUrl: String = "",
        oidcTokenEndpoint: String = "",
        oidcClientId: String = "",
        onResult: (Result<Unit>) -> Unit = {}
    ) = viewModelScope.launch {
        val res = runCatching {
            core.reauthMatrixAccount(
                accountId = accountId,
                accessToken = accessToken,
                refreshToken = refreshToken,
                expiresInMs = expiresInMs,
                deviceId = deviceId,
                homeserverUrl = homeserverUrl,
                oidcTokenEndpoint = oidcTokenEndpoint,
                oidcClientId = oidcClientId
            )
        }.map { }
        onResult(res)
    }

    fun loadOlder(chat: ChatEntity, limit: Int = 50, onLoaded: (Int) -> Unit = {}) = viewModelScope.launch {
        val count = withContext(Dispatchers.IO) { core.loadOlder(chat, limit) }
        onLoaded(count)
    }

    fun allMatrixRooms() = core.dao.allMatrixRooms()
    fun allMatrixSpaceChildren() = core.dao.allMatrixSpaceChildren()
    fun matrixRooms(accountId: Long) = core.dao.matrixRooms(accountId)
    fun matrixSpaceChildren(accountId: Long) = core.dao.matrixSpaceChildren(accountId)
    fun matrixDevices(accountId: Long, userId: String) = core.dao.matrixDevices(accountId, userId)
    fun matrixReadReceipts(accountId: Long, roomId: String) = core.dao.matrixReadReceipts(accountId, roomId)
    fun matrixPollVotes(accountId: Long, roomId: String) = core.dao.matrixPollVotesForRoom(accountId, roomId)
    fun matrixSession(accountId: Long): org.ward.android.matrix.MatrixSession? =
        core.session(accountId) as? org.ward.android.matrix.MatrixSession

    fun connect(acc: AccountEntity, password: String? = null) = viewModelScope.launch {
        core.connectAccount(acc, password ?: core.passwordOf(acc))
    }
    fun disconnect(acc: AccountEntity) = core.disconnect(acc.id)
    fun deleteAccount(acc: AccountEntity) = viewModelScope.launch { core.deleteAccount(acc) }

    fun addContact(accountId: Long, jid: String, name: String) {
        core.session(accountId)?.addContact(jid, name)
        val acc = accounts.value.firstOrNull { it.id == accountId }
        if (acc?.isMatrix != true) {
            viewModelScope.launch { core.ensureChat(accountId, jid) }
        }
    }
    fun addContactAndOpen(accountId: Long, jid: String, name: String) = viewModelScope.launch {
        core.session(accountId)?.addContact(jid, name)
        val chat = core.openChatWith(accountId, jid)
        selectChat(chat.id)
    }

    fun setPresence(show: String, status: String = "") {
        accounts.value.forEach { core.session(it.id)?.setPresence(show, status) }
    }

    fun leaveGroup(chat: ChatEntity) = viewModelScope.launch {
        core.session(chat.accountId)?.leaveRoom(chat)
        selectChat(null)
    }
    fun setSubject(chat: ChatEntity, subject: String) = viewModelScope.launch {
        core.session(chat.accountId)?.setSubject(chat, subject)
    }
    fun setPinned(chat: ChatEntity, pinned: Boolean) = viewModelScope.launch { core.setPinned(chat, pinned) }
    fun renameChat(chat: ChatEntity, name: String) = viewModelScope.launch { core.dao.updateChat(chat.copy(name = name.trim())) }
    fun setMuted(chat: ChatEntity, until: Long) = viewModelScope.launch { core.setMuted(chat, until) }
    fun setArchived(chat: ChatEntity, archived: Boolean) = viewModelScope.launch { core.setArchived(chat, archived) }
    fun setArchivedAll(chats: List<ChatEntity>, archived: Boolean, onDone: () -> Unit = {}) = viewModelScope.launch {
        chats.forEach { core.setArchived(it, archived) }
        onDone()
    }
    fun markReadAll(chats: List<ChatEntity>, onDone: () -> Unit = {}) = viewModelScope.launch {
        chats.forEach { core.markRead(it, force = true) }
        onDone()
    }
    fun deleteChats(chats: List<ChatEntity>, onDone: () -> Unit = {}) = viewModelScope.launch {
        chats.forEach { core.deleteChat(it) }
        if (chats.any { it.id == _selectedChat.value }) selectChat(null)
        onDone()
    }
    fun setEncryption(chat: ChatEntity, value: String) = viewModelScope.launch(Dispatchers.IO) {
        runCatching { core.setEncryption(chat, value) }
    }
    fun setNotify(chat: ChatEntity, value: String) = viewModelScope.launch { core.setNotify(chat, value) }
    fun clearHistory(chat: ChatEntity) = viewModelScope.launch { core.clearHistory(chat) }
    fun closeChat(chat: ChatEntity) = viewModelScope.launch { core.closeChat(chat); selectChat(null) }

    fun acceptRequest(req: RequestEntity) = viewModelScope.launch {
        core.acceptRequest(req.accountId, req.jid)
        core.ensureChat(req.accountId, req.jid)
    }
    fun declineRequest(req: RequestEntity, block: Boolean = false) = viewModelScope.launch {
        core.declineRequest(req.accountId, req.jid, block)
    }
    fun block(accountId: Long, jid: String, block: Boolean) = viewModelScope.launch {
        core.blockContact(accountId, jid, block)
    }
    fun removeContact(accountId: Long, jid: String) = viewModelScope.launch {
        core.session(accountId)?.removeContact(jid)
    }
    fun forgetDevice(accountId: Long, jid: String, deviceId: Long, protocol: String) {
        core.session(accountId)?.forgetDevice(jid, deviceId, protocol)
    }
    fun repairOmemo2(onResult: (String) -> Unit) = viewModelScope.launch {
        val result = withContext(Dispatchers.IO) {
            runCatching { core.repairOmemo2() }.getOrElse { it.message ?: "OMEMO 2 repair failed" }
        }
        onResult(result)
    }

    fun repairPq(onResult: (String) -> Unit) = viewModelScope.launch {
        val result = withContext(Dispatchers.IO) {
            runCatching { core.repairPq() }.getOrElse { it.message ?: "Ward PQ repair failed" }
        }
        onResult(result)
    }

    fun encryptionDiagnostics(onResult: (String) -> Unit) = viewModelScope.launch {
        val result = withContext(Dispatchers.IO) {
            runCatching { core.encryptionDiagnostics() }.getOrElse { it.message ?: "Diagnostics failed" }
        }
        onResult(result)
    }

    fun resyncHistory(accountId: Long?, onResult: (String) -> Unit) = viewModelScope.launch {
        val result = withContext(Dispatchers.IO) {
            runCatching { core.resyncHistory(accountId) }.getOrElse { it.message ?: "History re-sync failed" }
        }
        onResult(result)
    }

    fun resyncChat(chat: ChatEntity, onResult: (String) -> Unit) = viewModelScope.launch {
        val result = withContext(Dispatchers.IO) {
            runCatching { core.resyncChat(chat) }.getOrElse { it.message ?: "Chat re-sync failed" }
        }
        onResult(result)
    }

    fun cleanUpKeys(onResult: (String) -> Unit) = viewModelScope.launch {
        val result = withContext(Dispatchers.IO) {
            runCatching { core.cleanUpKeys() }.getOrElse { it.message ?: "Key cleanup failed" }
        }
        onResult(result)
    }
    fun removeOwnDevice(accountId: Long, deviceId: Long, protocol: String, onResult: (String) -> Unit) =
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { core.session(accountId)?.removeOwnDevice(deviceId, protocol) ?: "Not connected" }
                    .getOrElse { it.message ?: "Could not remove device" }
            }
            onResult(result)
        }
    fun createGroup(accountId: Long, room: String, name: String, private: Boolean, description: String, invitees: List<String>) = viewModelScope.launch {
        val chat = core.ensureChat(accountId, room, "groupchat", name)
        val acc = accounts.value.firstOrNull { it.id == accountId }
        val updated = chat.copy(name = name, ourNick = acc?.nickname?.ifBlank { acc.localpart } ?: "")
        core.dao.updateChat(updated)
        core.session(accountId)?.createGroup(updated, name, if (private) "private" else "public", invitees, description)
        selectChat(updated.id)
    }
    fun loadDevices(accountId: Long, jid: String) = viewModelScope.launch(Dispatchers.IO) {
        core.session(accountId)?.loadDevices(jid)
    }
    fun trustDevice(accountId: Long, jid: String, deviceId: Long, fingerprint: String, trusted: Boolean, protocol: String = "omemo") =
        viewModelScope.launch(Dispatchers.IO) {
            core.session(accountId)?.trustDevice(jid, deviceId, fingerprint, trusted, protocol)
        }
    fun renameContact(accountId: Long, jid: String, name: String) = viewModelScope.launch {
        core.session(accountId)?.renameContact(jid, name)
    }
}
