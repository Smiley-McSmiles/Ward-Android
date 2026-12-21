package org.ward.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.Transformer
import android.provider.OpenableColumns
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.ward.android.data.*
import org.ward.android.matrix.MatrixBridge
import org.ward.android.matrix.MatrixSession
import org.ward.android.protocol.AccountBackend
import org.ward.android.util.Colors
import org.ward.android.util.JidUtil
import org.ward.android.util.SecretStore
import org.ward.android.xmpp.*
import java.io.File
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

data class ConnectionState(val state: String = "offline", val step: String = "", val error: String = "")

class WardCore private constructor(val context: Context) {
    val db = WardDatabase.get(context)
    val dao = db.dao()
    val settings = SettingsStore(context)
    val gson = Gson()
    private val exceptionHandler = CoroutineExceptionHandler { _, e ->
        android.util.Log.e("WardCore", "Uncaught coroutine exception", e)
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val sessions = ConcurrentHashMap<Long, AccountBackend>()
    private val downloadJobs = ConcurrentHashMap<String, Deferred<File?>>()
    private val completedCacheIndex = ConcurrentHashMap<String, File>()
    private val mxcDownloadSemaphore = Semaphore(6)
    private val _states = MutableStateFlow<Map<Long, ConnectionState>>(emptyMap())
    val states: StateFlow<Map<Long, ConnectionState>> = _states
    private val _typing = MutableStateFlow<Map<Long, String>>(emptyMap())
    val typing: StateFlow<Map<Long, String>> = _typing
    private val _activeChat = MutableStateFlow<Long?>(null)
    val activeChat: StateFlow<Long?> = _activeChat
    @Volatile private var appForeground = false
    private val _adminCommands = MutableStateFlow<Map<Long, List<AdminCommand>>>(emptyMap())
    val adminCommands: StateFlow<Map<Long, List<AdminCommand>>> = _adminCommands
    private val _unread = MutableStateFlow(0)
    val unread: StateFlow<Int> = _unread
    var notificationSink: ((MessageEntity, ChatEntity, AccountEntity) -> Unit)? = null
    var notificationDismissSink: ((Long) -> Unit)? = null
    var accountList: List<AccountEntity> = emptyList()

    init {
        initExtensionProviders()
        JingleIqs.registerProvider()
        scope.launch { sweepStalePendingFiles() }
        scope.launch { dao.accounts().collect { accountList = it; recalcUnread() } }
        scope.launch { dao.chats().collect { c -> _unread.value = c.sumOf { it.unread } } }
    }

    private suspend fun sweepStalePendingFiles() {
        runCatching {
            val stale = dao.pendingOutgoingFiles()
            for (msg in stale) {
                if (!msg.attachmentsJson.contains("\"pending\"")) continue
                val listType = object : com.google.gson.reflect.TypeToken<List<Map<String, Any?>>>() {}.type
                val atts: List<Map<String, Any?>> = runCatching {
                    gson.fromJson<List<Map<String, Any?>>>(msg.attachmentsJson, listType)
                }.getOrNull() ?: emptyList()
                val cleaned = atts.map { att ->
                    val local = att["local"]?.toString()
                    if (!local.isNullOrBlank()) {
                        val f = File(local)
                        if (f.exists() && f.absolutePath.startsWith(context.cacheDir.absolutePath)) {
                            runCatching { f.delete() }
                        }
                    }
                    att - "pending"
                }
                dao.updateMessage(msg.copy(
                    status = -1,
                    error = "Upload interrupted",
                    attachmentsJson = gson.toJson(cleaned),
                ))
            }
        }
    }

    private suspend fun recalcUnread() {
        runCatching {
            val chats = dao.chatsNow()
            _unread.value = chats.sumOf { it.unread }
        }
    }

    fun state(accountId: Long): ConnectionState = _states.value[accountId] ?: ConnectionState()
    private fun setState(accountId: Long, s: ConnectionState) {
        _states.update { it + (accountId to s) }
    }
    fun setActiveChat(id: Long?) { _activeChat.value = id }
    fun setAppForeground(value: Boolean) { appForeground = value }
    /** True only while the activity is visible and this chat is the one on screen. */
    fun isChatActive(chatId: Long): Boolean = appForeground && _activeChat.value == chatId
    fun setTyping(chatId: Long, who: String) {
        _typing.update { if (who.isBlank()) it - chatId else it + (chatId to who) }
    }

    suspend fun addAccount(jid: String, password: String, remember: Boolean = true, options: Map<String, String> = emptyMap(),
                           enabled: Boolean = true): AccountEntity {
        val bare = JidUtil.bare(jid)
        val existing = dao.accountsNow()
        if (existing.any { it.jid.equals(bare, ignoreCase = true) }) {
            throw IllegalStateException("This account is already added.")
        }
        val color = listOf("#3584e4", "#9141ac", "#26a269", "#e66100", "#c88800", "#2190a4")[existing.size % 6]
        val encryptedPassword = if (remember) {
            SecretStore.encryptOrNull(password)
                ?: throw IllegalStateException("Android secure storage is unavailable, so the password could not be saved.")
        } else ""
        val acc = AccountEntity(jid = bare, encryptedPassword = encryptedPassword,
            color = color, optionsJson = gson.toJson(options), nickname = existing.firstOrNull()?.nickname ?: "",
            enabled = enabled)
        val id = dao.insertAccount(acc)
        return acc.copy(id = id)
    }

    suspend fun addMatrixAccount(
        userId: String,
        homeserverUrl: String,
        deviceId: String,
        accessToken: String,
        remember: Boolean = true,
        refreshToken: String = "",
        expiresInMs: Long = 0L,
        oidcTokenEndpoint: String = "",
        oidcClientId: String = ""
    ): AccountEntity {
        val cleanId = userId.trim()
        val existing = dao.accountsNow()
        if (existing.any { it.jid.equals(cleanId, ignoreCase = true) && it.isMatrix }) {
            throw IllegalStateException("This Matrix account is already added.")
        }
        val color = listOf("#3584e4", "#9141ac", "#26a269", "#e66100", "#c88800", "#2190a4")[existing.size % 6]
        val encryptedToken = if (remember) {
            SecretStore.encryptOrNull(accessToken)
                ?: throw IllegalStateException("Android secure storage is unavailable, so the token could not be saved.")
        } else ""
        val encryptedRefresh = if (remember && refreshToken.isNotBlank()) {
            SecretStore.encryptOrNull(refreshToken) ?: ""
        } else ""
        val expiresAt = if (expiresInMs > 0L) System.currentTimeMillis() + expiresInMs else 0L
        val opts = mutableMapOf<String, String>()
        if (oidcTokenEndpoint.isNotBlank()) opts["matrix_oidc_token_endpoint"] = oidcTokenEndpoint.trim()
        if (oidcClientId.isNotBlank()) opts["matrix_oidc_client_id"] = oidcClientId.trim()
        val acc = AccountEntity(
            jid = cleanId,
            encryptedPassword = encryptedToken,
            color = color,
            optionsJson = if (opts.isEmpty()) "{}" else gson.toJson(opts),
            protocol = "matrix",
            homeserverUrl = homeserverUrl.trimEnd('/'),
            matrixDeviceId = deviceId,
            nickname = cleanId.removePrefix("@").substringBefore(':'),
            matrixRefreshToken = encryptedRefresh,
            tokenExpiresAt = expiresAt
        )
        val id = dao.insertAccount(acc)
        return acc.copy(id = id)
    }

    /**
     * Re-authenticates an existing Matrix account in-place, preserving its Room chats,
     * messages, and local E2EE crypto store (`matrix/<accountId>/matrix_crypto.db`).
     */
    suspend fun reauthMatrixAccount(
        accountId: Long,
        accessToken: String,
        refreshToken: String = "",
        expiresInMs: Long = 0L,
        deviceId: String = "",
        homeserverUrl: String = "",
        oidcTokenEndpoint: String = "",
        oidcClientId: String = ""
    ): AccountEntity {
        val acc = dao.account(accountId) ?: throw IllegalStateException("Matrix account not found.")
        val encryptedToken = SecretStore.encryptOrNull(accessToken)
            ?: throw IllegalStateException("Android secure storage is unavailable, so the token could not be saved.")
        val encryptedRefresh = if (refreshToken.isNotBlank()) {
            SecretStore.encryptOrNull(refreshToken) ?: ""
        } else ""
        val expiresAt = if (expiresInMs > 0L) System.currentTimeMillis() + expiresInMs else 0L
        val map = runCatching {
            gson.fromJson<Map<String, String>>(acc.optionsJson, object : TypeToken<Map<String, String>>() {}.type)
        }.getOrNull()?.toMutableMap() ?: mutableMapOf()
        if (oidcTokenEndpoint.isNotBlank() && oidcClientId.isNotBlank()) {
            map["matrix_oidc_token_endpoint"] = oidcTokenEndpoint.trim()
            map["matrix_oidc_client_id"] = oidcClientId.trim()
        } else {
            map.remove("matrix_oidc_token_endpoint")
            map.remove("matrix_oidc_client_id")
        }
        val updated = acc.copy(
            encryptedPassword = encryptedToken,
            matrixRefreshToken = encryptedRefresh,
            tokenExpiresAt = expiresAt,
            matrixDeviceId = deviceId.trim().ifBlank { acc.matrixDeviceId },
            homeserverUrl = homeserverUrl.trim().trimEnd('/').ifBlank { acc.homeserverUrl },
            optionsJson = if (map.isEmpty()) "{}" else gson.toJson(map),
            enabled = true
        )
        dao.updateAccount(updated)
        accountList = dao.accountsNow()
        connectAccount(updated, accessToken)
        return updated
    }

    fun refreshTokenOf(acc: AccountEntity): String =
        if (acc.matrixRefreshToken.isBlank()) "" else SecretStore.decrypt(acc.matrixRefreshToken)

    suspend fun updateMatrixTokens(
        accountId: Long,
        accessToken: String,
        refreshToken: String,
        expiresInMs: Long
    ) {
        val acc = dao.account(accountId) ?: return
        val encAccess = if (accessToken.isNotBlank()) SecretStore.encryptOrNull(accessToken) ?: acc.encryptedPassword else acc.encryptedPassword
        val encRefresh = if (refreshToken.isNotBlank()) SecretStore.encryptOrNull(refreshToken) ?: acc.matrixRefreshToken else acc.matrixRefreshToken
        val expiresAt = if (expiresInMs > 0L) System.currentTimeMillis() + expiresInMs else 0L
        dao.setAccountMatrixTokens(accountId, encAccess, encRefresh, expiresAt)
    }

    suspend fun updateAccount(acc: AccountEntity) = dao.updateAccount(acc)

    suspend fun setAccountOption(acc: AccountEntity, key: String, value: String): AccountEntity {
        val map = runCatching { gson.fromJson<Map<String, String>>(acc.optionsJson, object : TypeToken<Map<String, String>>() {}.type) }
            .getOrNull()?.toMutableMap() ?: mutableMapOf()
        map[key] = value
        val updated = acc.copy(optionsJson = gson.toJson(map))
        dao.updateAccount(updated)
        accountList = dao.accountsNow()
        return updated
    }
    fun accountOption(acc: AccountEntity, key: String): String =
        runCatching { gson.fromJson<Map<String, String>>(acc.optionsJson, object : TypeToken<Map<String, String>>() {}.type) }
            .getOrNull()?.get(key) ?: ""
    suspend fun deleteAccount(acc: AccountEntity) {
        disconnect(acc.id)
        dao.deleteAccount(acc.id)
    }
    suspend fun account(id: Long): AccountEntity? = dao.account(id)
    suspend fun accounts(): List<AccountEntity> = dao.accountsNow()

    fun passwordOf(acc: AccountEntity): String {
        val plain = SecretStore.decrypt(acc.encryptedPassword)
        // Upgrade credentials written by older builds, which could contain Base64 or bare
        // plaintext when the keystore was unavailable. This only writes after a successful
        // encryption, so a failing keystore never rewrites or loses the password.
        if (plain.isNotBlank() && !acc.encryptedPassword.startsWith("enc:")) {
            SecretStore.encryptOrNull(plain)?.let { stored ->
                scope.launch { dao.setAccountPassword(acc.id, stored) }
            }
        }
        return plain
    }

    suspend fun connectAccount(acc: AccountEntity, password: String = passwordOf(acc)) {
        if (password.isBlank()) {
            setState(acc.id, ConnectionState("locked", "", "Enter your password to connect."))
            return
        }
        disconnect(acc.id)
        val session: AccountBackend = if (acc.isMatrix) {
            MatrixSession(this, acc, password)
        } else {
            XmppSession(this, acc, password)
        }
        sessions[acc.id] = session
        session.start()
    }

    fun disconnect(accountId: Long) {
        sessions.remove(accountId)?.stop()
        setState(accountId, ConnectionState("offline"))
    }
    fun session(accountId: Long): AccountBackend? = sessions[accountId]
    fun xmppSession(accountId: Long): XmppSession? = sessions[accountId] as? XmppSession
    fun matrixSession(accountId: Long): MatrixSession? = sessions[accountId] as? MatrixSession
    fun allSessions(): List<AccountBackend> = sessions.values.toList()
    fun isOnline(accountId: Long): Boolean = sessions[accountId]?.online == true

    /**
     * Security wipe after the configured number of failed app-lock attempts. Removes local
     * encryption keys and message history, but keeps accounts, contacts and chat shells so the
     * user can sign in again and start a new conversation.
     */
    suspend fun wipeEncryptionAndHistory() = withContext(Dispatchers.IO) {
        allSessions().forEach { runCatching { it.stop() } }
        sessions.clear()
        dao.clearAllMessages()
        dao.clearAllReceipts()
        dao.clearAllDevices()
        dao.clearAllPgpKeys()
        dao.clearAllMatrixDevices()
        dao.clearAllMatrixRooms()
        dao.clearAllMatrixSpaceChildren()
        dao.clearAllMatrixReactionEvents()
        dao.clearAllMatrixReadReceipts()
        dao.clearAllMatrixPollVotes()
        dao.clearAllAccountSyncTokens()
        dao.resetAllChats()
        runCatching { File(context.filesDir, "omemo").deleteRecursively() }
        runCatching { File(context.filesDir, "omemo2").deleteRecursively() }
        runCatching { File(context.filesDir, "pgp").deleteRecursively() }
        runCatching { File(context.filesDir, "matrix").deleteRecursively() }
        runCatching { context.filesDir.listFiles { f -> f.name.startsWith("omemo2-") }?.forEach { it.delete() } }
        runCatching { File(context.filesDir, "reset-legacy-omemo").delete() }
        recalcUnread()
    }

    fun repairOmemo2(): String {
        val all = allSessions().filterIsInstance<XmppSession>()
        if (all.isEmpty()) return "No connected XMPP accounts. Connect an account and try again."
        return all.joinToString("\n") { s -> s.repairOmemo2() ?: "${s.account.jid}: not connected" }
    }

    fun repairPq(): String {
        val all = allSessions().filterIsInstance<XmppSession>()
        if (all.isEmpty()) return "No connected XMPP accounts. Connect an account and try again."
        return all.joinToString("\n") { s -> s.repairPq() ?: "${s.account.jid}: not connected" }
    }

    fun encryptionDiagnostics(): String {
        val all = allSessions()
        if (all.isEmpty()) return "No connected accounts. Connect an account and try again."
        return all.joinToString("\n\n") { s -> s.encryptionDiagnostics() }
    }

    /**
     * Force a fresh connection for one account and wait for it to come online. The old session is
     * torn down, so a stream that Smack still reports as connected cannot hold the sync hostage.
     */
    suspend fun forceReconnect(accountId: Long, timeoutMs: Long = 60_000L): Boolean {
        val acc = dao.account(accountId) ?: return false
        connectAccount(acc)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isOnline(accountId)) return true
            kotlinx.coroutines.delay(500)
        }
        return isOnline(accountId)
    }

    /**
     * Re-sync every open chat from the server archive, optionally for one account. Each account is
     * reconnected first, so the sync runs on a fresh stream rather than a stale one.
     */
    suspend fun resyncHistory(accountFilter: Long? = null): String {
        val accounts = dao.accountsNow().filter { accountFilter == null || it.id == accountFilter }
        if (accounts.isEmpty()) return "No accounts to re-sync."
        val lines = mutableListOf<String>()
        for (acc in accounts) {
            if (acc.isMatrix) {
                if (!isOnline(acc.id)) {
                    connectAccount(acc)
                    val deadline = System.currentTimeMillis() + 8_000L
                    while (System.currentTimeMillis() < deadline) {
                        val ms = matrixSession(acc.id)
                        if (ms != null && ms.nativeHandle != 0L && isOnline(acc.id)) break
                        kotlinx.coroutines.delay(250)
                    }
                }
                val s = session(acc.id)
                if (s != null) lines += s.resyncAllChats()
                else lines += "${acc.jid}: Matrix session not started."
            } else {
                val online = forceReconnect(acc.id)
                if (!online) {
                    lines += "${acc.jid}: could not reconnect, so nothing was synced."
                    continue
                }
                session(acc.id)?.let { lines += it.resyncAllChats() }
            }
        }
        return lines.joinToString("\n")
    }

    suspend fun resyncChat(chat: ChatEntity): String {
        val acc = dao.account(chat.accountId) ?: return "Account not found."
        if (!isOnline(acc.id)) {
            if (acc.isMatrix) {
                connectAccount(acc)
                val deadline = System.currentTimeMillis() + 8_000L
                while (System.currentTimeMillis() < deadline) {
                    val ms = matrixSession(acc.id)
                    if (ms != null && ms.nativeHandle != 0L && isOnline(acc.id)) break
                    kotlinx.coroutines.delay(250)
                }
            } else {
                if (!forceReconnect(acc.id)) return "${acc.jid}: could not reconnect."
            }
        }
        val s = session(acc.id) ?: return "${acc.jid}: not connected."
        return s.resyncChat(chat)
    }

    suspend fun loadOlder(chat: ChatEntity, limit: Int = 50): Int =
        sessions[chat.accountId]?.loadOlder(chat, limit) ?: 0

    suspend fun cleanUpKeys(): String {
        val all = allSessions()
        if (all.isEmpty()) return "No connected accounts. Connect an account and try again."
        val lines = mutableListOf<String>()
        for (session in all) {
            lines += session.cleanUpDevices()
            runCatching { session.loadDevices(session.account.jid) }
        }
        return lines.joinToString("\n")
    }

    internal fun onState(accountId: Long, state: ConnectionState) { setState(accountId, state) }
    internal fun onAdmin(accountId: Long, commands: List<AdminCommand>) {
        _adminCommands.update { it + (accountId to commands) }
        scope.launch { dao.setAdmin(accountId, commands.any { it.node.startsWith(NsAdmin.ADMIN) }) }
    }

    suspend fun ensureChat(accountId: Long, jid: String, type: String = "chat", name: String = ""): ChatEntity {
        val acc = dao.account(accountId)
        var bare = JidUtil.bare(jid)
        var effectiveType = type
        if (acc?.isMatrix == true) {
            val ms = matrixSession(accountId)
            if (bare.startsWith("@") && ms != null) {
                val createdRoom = ms.createDm(bare).getOrNull()
                if (!createdRoom.isNullOrBlank()) {
                    bare = createdRoom
                    effectiveType = "chat"
                }
            } else if (bare.startsWith("#") && ms != null) {
                val joinedRoom = ms.joinRoomOrAlias(bare).getOrNull()
                if (!joinedRoom.isNullOrBlank()) {
                    bare = joinedRoom
                    effectiveType = "groupchat"
                }
            }
        }
        val existing = dao.chat(accountId, bare)
        val existingContact = dao.contact(accountId, bare)
        if (existing != null) {
            val avatar = existingContact?.avatar.orEmpty()
            val upgradedType = if (acc?.isMatrix == true && effectiveType == "chat" && existing.type != "chat") "chat" else existing.type
            if ((existing.avatar.isBlank() && avatar.isNotBlank()) || upgradedType != existing.type) {
                val updated = existing.copy(
                    avatar = existing.avatar.ifBlank { avatar },
                    type = upgradedType
                )
                dao.updateChat(updated)
                return updated
            }
            return existing
        }
        val contact = existingContact
        val display = name.ifBlank {
            contact?.name ?: if (bare.startsWith("!")) bare else JidUtil.nick(bare)
        }
        val defaultEnc = acc?.let { accountEncryptionDefault(it) } ?: "default"
        val encryption = when {
            acc?.isMatrix == true && effectiveType == "chat" -> "matrix_e2ee"
            acc?.isMatrix == true -> "off"
            defaultEnc != "default" -> defaultEnc
            else -> "default"
        }
        val id = dao.insertChat(ChatEntity(accountId = accountId, jid = bare, type = effectiveType, name = display,
            encryption = encryption, avatar = contact?.avatar ?: ""))
        return dao.chat(id) ?: dao.chat(accountId, bare)!!
    }

    private fun accountEncryptionDefault(acc: AccountEntity): String {
        val opts = runCatching { gson.fromJson<Map<String, String>>(acc.optionsJson, object : TypeToken<Map<String, String>>() {}.type) }.getOrNull() ?: emptyMap()
        return opts["encryption"] ?: "default"
    }

    fun refreshPeerCapabilities(chat: ChatEntity) {
        if (!chat.isGroup) sessions[chat.accountId]?.probePeerCapabilities(chat.jid)
    }

    fun effectiveEncryption(chat: ChatEntity, acc: AccountEntity? = null): String {
        val resolvedAcc = acc ?: sessions[chat.accountId]?.account
        if (resolvedAcc?.isMatrix == true || chat.encryption == "matrix_e2ee") {
            return if (chat.encryption == "matrix_e2ee") "matrix_e2ee" else "off"
        }
        if (chat.encryption in listOf("off", "plain")) return "off"
        if (chat.encryption in listOf("pq", "pqxdh", "spqr")) return "pq"
        if (chat.encryption == "omemo2") return "omemo"
        if (chat.encryption != "default" && chat.encryption.isNotBlank()) return chat.encryption
        val perAccount = acc?.let { accountEncryptionDefault(it) } ?: "default"
        if (perAccount in listOf("off", "plain")) return "off"
        if (perAccount in listOf("pq", "pqxdh", "spqr")) return "pq"
        if (perAccount !in listOf("default", "", "always", "available")) return perAccount
        val def = settings.string("encryption.default", "always")
        if (def == "off" && perAccount != "always") return "off"
        val pref = settings.string("encryption.protocol", "pq")
        if (pref == "pq" && !chat.isGroup) {
            val sess = xmppSession(chat.accountId)
            val pqSvc = sess?.pq
            if (pqSvc != null && (pqSvc.hasPeerDevices(chat.jid) || sess.isWardPeer(chat.jid))) {
                return "pq"
            }
        }
        return "omemo"
    }

    suspend fun sendText(chat: ChatEntity, text: String, replyTo: MessageEntity? = null,
                         silent: Boolean = false): MessageEntity {
        val acc = dao.account(chat.accountId) ?: error("No account")
        val id = JidUtil.randomId()
        val initialEnc = effectiveEncryption(chat, acc).let { if (it == "off") "" else it }
        val msg = MessageEntity(chatId = chat.id, stanzaId = id, originId = id, msgId = id,
            sender = acc.jid, senderJid = acc.jid, senderName = acc.displayName, direction = 1,
            timestamp = System.currentTimeMillis(), body = text, kind = if (text.startsWith("/me ")) "me" else "text",
            encryption = initialEnc,
            replyTo = replyTo?.stanzaId ?: "",
            replyPreview = replyTo?.let { if (it.kind == "me") it.body.removePrefix("/me ").trimStart() else it.body } ?: "",
            replyAuthor = replyTo?.senderName ?: "",
            status = 0,
            rawJson = if (silent) "{\"silent\":true}" else "")
        val localId = dao.insertMessage(msg)
        val stored = msg.copy(id = localId)
        touchChat(chat, stored, outgoing = true)
        val session = sessions[chat.accountId]
        if (session != null && session.online) {
            session.sendChat(chat, stored)
        }
        return stored
    }

    /**
     * Forward a message to another chat. Text is copied as-is; attachments are re-sent as proper
     * file/image messages (using the cached/downloaded decrypted file) rather than raw aesgcm links.
     */
    suspend fun forward(target: ChatEntity, message: MessageEntity) {
        val type = object : TypeToken<List<Map<String, Any>>>() {}.type
        val parsedAtts: List<Map<String, Any>> = runCatching { gson.fromJson<List<Map<String, Any>>>(message.attachmentsJson, type) }
            .getOrNull() ?: emptyList()
        val srcChat = dao.chat(message.chatId)
        val atts = if (parsedAtts.isNotEmpty()) {
            parsedAtts
        } else if (message.rawJson.isNotBlank() && (message.kind == "file" || message.kind == "sticker")) {
            org.ward.android.matrix.extractMatrixAttachmentsFromEventJson(message.rawJson, srcChat?.accountId ?: 0L)
        } else {
            emptyList()
        }
        val names = atts.mapNotNull { it["name"]?.toString() }.toSet()
        val urls = atts.mapNotNull { it["url"]?.toString()?.trim() }.toSet()
        val body = message.body.trim()
        if (body.isNotBlank() && body !in names && body !in urls) {
            sendText(target, message.body)
        }
        val fallbackUrls = mutableListOf<String>()
        for (a in atts) {
            val url = a["url"]?.toString()?.takeIf { it.isNotBlank() } ?: ""
            val name = a["name"]?.toString()?.takeIf { it.isNotBlank() } ?: "file"
            val mime = a["mime"]?.toString() ?: org.ward.android.xmpp.guessMime(name)
            val matrixAccId = (a["matrixAccountId"] as? Number)?.toLong() ?: (srcChat?.accountId ?: 0L)
            val matrixFileJson = a["matrixFile"]?.toString().orEmpty()
            val localPath = a["local"]?.toString()?.takeIf { it.isNotBlank() }
            val existing = localPath?.let { File(it) }?.takeIf { it.isFile }
            val file = existing ?: (if (url.isNotBlank()) localFile(url, name, mime, matrixAccId, matrixFileJson) else null)
            if (file != null && file.isFile) {
                sendFile(target, Uri.fromFile(file))
            } else if (url.startsWith("https://") || url.startsWith("http://")) {
                fallbackUrls.add(url)
            }
        }
        if (fallbackUrls.isNotEmpty()) sendText(target, fallbackUrls.joinToString("\n\n"))
    }

    suspend fun touchChat(
        chat: ChatEntity,
        msg: MessageEntity,
        outgoing: Boolean = false,
        notify: Boolean = true,
        isHistory: Boolean = false
    ) {
        val cur = dao.chat(chat.id) ?: chat
        val active = isChatActive(cur.id)
        val mentions = msg.mentionsMe
        val newUnread = if (!outgoing && !active && !isHistory) cur.unread + 1 else cur.unread
        val newMentions = if (!outgoing && !active && !isHistory && mentions) cur.mentions + 1 else cur.mentions
        val candidatePreview = when {
            msg.retracted > 0 -> "Message deleted"
            msg.kind == "me" && msg.body.isNotBlank() ->
                msg.body.removePrefix("/me ").trimStart().lineSequence().firstOrNull() ?: ""
            msg.body.isNotBlank() -> msg.body.lineSequence().firstOrNull() ?: ""
            msg.attachmentsJson != "[]" -> "📎 Attachment"
            else -> cur.preview
        }
        val shouldAdvancePreview = shouldUpdateChatPreview(cur.lastActivity, cur.preview, msg.timestamp)
        val nextLastActivity = when {
            cur.lastActivity == 0L -> msg.timestamp
            shouldAdvancePreview -> maxOf(cur.lastActivity, msg.timestamp)
            else -> cur.lastActivity
        }
        val nextPreview = if (shouldAdvancePreview) candidatePreview else cur.preview
        val nextPreviewSender = if (shouldAdvancePreview) (if (outgoing) "You" else msg.senderName.ifBlank { msg.sender }) else cur.previewSender
        val updated = cur.copy(
            lastActivity = nextLastActivity,
            preview = nextPreview,
            previewSender = nextPreviewSender,
            unread = newUnread,
            mentions = newMentions
        )
        dao.updateChatActivity(cur.id, nextLastActivity, nextPreview, nextPreviewSender, newUnread, newMentions)
        if (!outgoing && notify && !isHistory && !active && !msg.rawJson.contains("\"silent\":true")) {
            if (settings.bool("notify.enabled")) {
                dao.account(cur.accountId)?.let { notificationSink?.invoke(msg, updated, it) }
            }
        }
    }

    suspend fun markRead(chat: ChatEntity, force: Boolean = false) {
        if (!force && !isChatActive(chat.id)) return
        notificationDismissSink?.invoke(chat.id)
        val msgs = dao.messagesNow(chat.id, 50)
        val lastIn = msgs.firstOrNull { it.direction == 0 }
        dao.markChatRead(chat.id, lastIn?.id ?: chat.lastReadId)
        if (lastIn != null && settings.bool("chats.send_markers")) sessions[chat.accountId]?.sendDisplayed(chat, lastIn)
    }

    suspend fun setDraft(chat: ChatEntity, draft: String) {
        dao.setDraft(chat.id, draft)
    }

    suspend fun updateMessage(m: MessageEntity) = dao.updateMessage(m)
    suspend fun message(id: Long) = dao.message(id)

    @Volatile private var lastLocateReplyAt = 0L

    suspend fun maybeRespondToRemoteLocate(chat: ChatEntity, account: AccountEntity, msg: MessageEntity) {
        if (!settings.bool("chats.remote_locate")) return
        if (chat.isGroup) return
        val isSelf = chat.jid.equals(account.jid, ignoreCase = true) ||
            (account.isMatrix && chat.name == "Saved Messages" && msg.senderJid.equals(account.jid, ignoreCase = true))
        if (!isSelf) {
            // Only respond to incoming /locate from explicitly allowlisted contacts in direct chats.
            if (msg.direction != 0) return
            val allowed = settings.list("chats.remote_locate_contacts").map { it.lowercase(java.util.Locale.US) }.toSet()
            val candidatePeer = if (account.isMatrix) {
                msg.senderJid.ifBlank { matrixSession(account.id)?.peerUserIdForRoom(chat.jid).orEmpty() }
            } else {
                chat.jid
            }
            if (candidatePeer.lowercase(java.util.Locale.US) !in allowed && chat.jid.lowercase(java.util.Locale.US) !in allowed) return
        }
        val cmd = msg.body.trim().lowercase(java.util.Locale.US)
        if (cmd != "/locate" && cmd != "!locate") return
        val now = System.currentTimeMillis()
        // Only respond to live recent requests (never MAM history) and rate-limit to once per 10s.
        if (now - msg.timestamp > 120_000L) return
        if (now - lastLocateReplyAt < 10_000L) return
        lastLocateReplyAt = now

        val model = android.os.Build.MODEL.ifBlank { "Android device" }
        val bm = context.getSystemService(android.os.BatteryManager::class.java)
        val pct = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val batteryText = if (pct in 0..100) " (Battery: $pct%)" else ""

        val fine = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarse = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val replySilent = msg.rawJson.contains("\"silent\":true")
        if (!fine && !coarse) {
            sendText(chat, "📍 $model$batteryText — Location permission is not granted to Ward on this device.", silent = replySilent)
            return
        }

        val loc = readOneTimeLocation(fine)
        val bgGranted = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val reply = if (loc != null) {
            val lat = String.format(java.util.Locale.US, "%.6f", loc.latitude)
            val lon = String.format(java.util.Locale.US, "%.6f", loc.longitude)
            val acc = if (loc.hasAccuracy()) " (±${loc.accuracy.toInt()}m)" else ""
            "📍 $model$batteryText$acc\nOne-time location: https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=17/$lat/$lon\ngeo:$lat,$lon"
        } else if (!bgGranted) {
            "📍 $model$batteryText — Location blocked in background. Set Ward's Location permission to \"Allow all the time\" in Android Settings."
        } else {
            "📍 $model$batteryText — Could not obtain a GPS/network location fix right now."
        }
        sendText(chat, reply, silent = replySilent)
    }

    private suspend fun readOneTimeLocation(fine: Boolean): android.location.Location? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            val manager = context.getSystemService(android.location.LocationManager::class.java)
                ?: return@withContext null
            val allProviders = buildList {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    add(android.location.LocationManager.FUSED_PROVIDER)
                }
                if (fine) add(android.location.LocationManager.GPS_PROVIDER)
                add(android.location.LocationManager.NETWORK_PROVIDER)
                add(android.location.LocationManager.PASSIVE_PROVIDER)
            }
            val last = allProviders.mapNotNull {
                runCatching { manager.getLastKnownLocation(it) }.getOrNull()
            }.maxByOrNull { it.time }
            if (last != null && System.currentTimeMillis() - last.time < 2 * 60_000L) {
                return@withContext last
            }
            // Android 11+ (API 30+): getCurrentLocation with FUSED_PROVIDER (API 31+) or NETWORK/GPS
            // locks quickly indoors using Wi-Fi + cell + GPS.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val activeProviders = buildList {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                        runCatching { manager.hasProvider(android.location.LocationManager.FUSED_PROVIDER) }.getOrDefault(false)
                    ) {
                        add(android.location.LocationManager.FUSED_PROVIDER)
                    }
                    if (runCatching { manager.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
                        add(android.location.LocationManager.NETWORK_PROVIDER)
                    }
                    if (fine && runCatching { manager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
                        add(android.location.LocationManager.GPS_PROVIDER)
                    }
                }
                for (provider in activeProviders) {
                    val got = kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                        kotlinx.coroutines.suspendCancellableCoroutine<android.location.Location?> { cont ->
                            val cancel = android.os.CancellationSignal()
                            cont.invokeOnCancellation { cancel.cancel() }
                            runCatching {
                                manager.getCurrentLocation(provider, cancel, context.mainExecutor) { loc ->
                                    if (cont.isActive) cont.resumeWith(Result.success(loc))
                                }
                            }.onFailure {
                                if (cont.isActive) cont.resumeWith(Result.success(null))
                            }
                        }
                    }
                    if (got != null) return@withContext got
                }
                return@withContext last
            }
            val provider = allProviders.firstOrNull {
                it != android.location.LocationManager.PASSIVE_PROVIDER &&
                    runCatching { manager.isProviderEnabled(it) }.getOrDefault(false)
            } ?: return@withContext last
            val fresh = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                kotlinx.coroutines.suspendCancellableCoroutine<android.location.Location?> { cont ->
                    val listener = object : android.location.LocationListener {
                        override fun onLocationChanged(location: android.location.Location) {
                            manager.removeUpdates(this)
                            if (cont.isActive) cont.resumeWith(Result.success(location))
                        }
                        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
                        override fun onProviderEnabled(provider: String) {}
                        override fun onProviderDisabled(provider: String) {}
                    }
                    @Suppress("DEPRECATION")
                    runCatching {
                        manager.requestSingleUpdate(provider, listener, android.os.Looper.getMainLooper())
                    }.onFailure {
                        manager.removeUpdates(listener)
                        if (cont.isActive) cont.resumeWith(Result.success(last))
                    }
                    cont.invokeOnCancellation { manager.removeUpdates(listener) }
                }
            }
            fresh ?: last
        }
    suspend fun findRef(chatId: Long, ref: String) = dao.findByRef(chatId, ref)

    suspend fun setPinned(chat: ChatEntity, pinned: Boolean) {
        dao.updateChat(chat.copy(pinned = pinned))
        matrixSession(chat.accountId)?.let { ms ->
            if (pinned) ms.putRoomTag(chat.jid, "m.favourite", 0.5)
            else ms.deleteRoomTag(chat.jid, "m.favourite")
        }
    }
    suspend fun setMuted(chat: ChatEntity, until: Long) = dao.updateChat(chat.copy(mutedUntil = until))
    suspend fun setArchived(chat: ChatEntity, archived: Boolean) = dao.updateChat(chat.copy(archived = archived))
    suspend fun setEncryption(chat: ChatEntity, encryption: String) {
        dao.setChatEncryption(chat.id, encryption)
        // A mode switch is a good moment to discard a stale OMEMO device list so both the
        // contact's current devices and our own published device are picked up.
        sessions[chat.accountId]?.refreshDevices(chat.jid)
    }
    suspend fun setNotify(chat: ChatEntity, notify: String) = dao.updateChat(chat.copy(notify = notify))
    suspend fun clearHistory(chat: ChatEntity) {
        dao.clearMessages(chat.id)
        dao.updateChat(chat.copy(clearedAt = System.currentTimeMillis(), lastActivity = System.currentTimeMillis(),
            preview = "", previewSender = "", unread = 0, mentions = 0, lastReadId = 0))
    }
    suspend fun closeChat(chat: ChatEntity) {
        dao.clearMessages(chat.id)
        dao.updateChat(chat.copy(open = false, clearedAt = System.currentTimeMillis(), lastActivity = System.currentTimeMillis(),
            preview = "", previewSender = "", unread = 0, mentions = 0, lastReadId = 0))
    }

    /** Remove selected chats from the local list while keeping contacts, groups and server history. */
    suspend fun deleteChat(chat: ChatEntity) {
        notificationDismissSink?.invoke(chat.id)
        dao.clearMessages(chat.id)
        if (chat.isRequest) dao.deleteRequest(chat.accountId, chat.jid)
        dao.updateChat(chat.copy(open = false, archived = false, pinned = false, isRequest = false,
            draft = "", preview = "", previewSender = "", unread = 0, mentions = 0,
            lastActivity = System.currentTimeMillis(), lastReadId = 0, clearedAt = System.currentTimeMillis()))
    }

    suspend fun setContactPresence(accountId: Long, jid: String, presence: String, status: String) {
        val c = dao.contact(accountId, jid) ?: ContactEntity(accountId, JidUtil.bare(jid))
        dao.insertContact(c.copy(presence = presence, status = status))
    }

    suspend fun blockContact(accountId: Long, jid: String, block: Boolean) {
        session(accountId)?.setBlocked(jid, block)
        if (!jid.startsWith("!")) {
            val c = dao.contact(accountId, jid) ?: ContactEntity(accountId, JidUtil.bare(jid))
            dao.insertContact(c.copy(blocked = block))
        }
    }

    suspend fun acceptRequest(accountId: Long, jid: String) {
        session(accountId)?.acceptSubscription(jid)
        dao.deleteRequest(accountId, jid)
        dao.chat(accountId, jid)?.let { dao.updateChat(it.copy(isRequest = false, open = true)) }
    }
    suspend fun declineRequest(accountId: Long, jid: String, block: Boolean = false) {
        session(accountId)?.declineSubscription(jid)
        if (block) blockContact(accountId, jid, true)
        dao.deleteRequest(accountId, jid)
        dao.chat(accountId, jid)?.let { dao.updateChat(it.copy(isRequest = false, open = false)) }
    }

    suspend fun openChatWith(accountId: Long, jid: String, type: String = "chat"): ChatEntity {
        var chat = ensureChat(accountId, jid, type)
        val request = dao.request(accountId, jid)
        // A chat can be hidden by open=false (closed) independently of archived. Opening it from a
        // contact or notification is an explicit request to bring it back. If it still carries
        // isRequest but the request row is gone, that stale flag would hide it from both the normal
        // list and the request banner forever; clear it.
        if (!chat.open || (chat.isRequest && request == null)) {
            chat = chat.copy(open = true, isRequest = if (request == null) false else chat.isRequest)
            dao.updateChat(chat)
        }
        return chat
    }

    suspend fun openSavedMessages(accountId: Long): ChatEntity? {
        val acc = dao.account(accountId) ?: return null
        val targetJid = if (acc.isMatrix) {
            val ms = matrixSession(accountId) ?: return null
            ms.getOrCreateSavedMessagesRoom().getOrNull() ?: return null
        } else {
            acc.jid
        }
        val existed = dao.chat(accountId, targetJid) != null
        var chat = openChatWith(accountId, targetJid, "chat")
        val wantName = if (chat.name.isBlank() || chat.name == targetJid) "Saved Messages" else chat.name
        val wantPinned = if (!existed) true else chat.pinned
        dao.deleteRequest(accountId, targetJid)
        val wantEnc = if (acc.isMatrix) "matrix_e2ee" else chat.encryption
        if (chat.name != wantName || chat.pinned != wantPinned || chat.archived || chat.isRequest || chat.encryption != wantEnc) {
            chat = chat.copy(name = wantName, pinned = wantPinned, archived = false, isRequest = false, encryption = wantEnc)
            dao.updateChat(chat)
        }
        return chat
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun sendFile(chat: ChatEntity, uri: Uri, caption: String = ""): MessageEntity? {
        val session = sessions[chat.accountId] ?: return null
        if (session is MatrixSession) {
            // Prepare file then delegate to MatrixSession
        }
        var name = queryName(uri) ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "file"
        var mime = context.contentResolver.getType(uri) ?: org.ward.android.xmpp.guessMime(name)
        val safeTmpName = name.replace(Regex("[\\\\/\\u0000]"), "_").take(120)
        var tmp = File(context.cacheDir, "upload-${System.currentTimeMillis()}-$safeTmpName")
        withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
        }
        if (mime.startsWith("image/") && mime != "image/gif") {
            withContext(Dispatchers.IO) {
                val setting = settings.string("attachments.image_compression", "large")
                val stripMetadata = settings.bool("privacy.strip_metadata")
                if (setting != "off" || stripMetadata) {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(tmp.absolutePath, options)
                    val large = tmp.length() > 1_000_000L || options.outWidth > 2000 || options.outHeight > 2000
                    if (setting == "always" || large || stripMetadata) {
                        runCatching {
                            val bounds = BitmapFactory.Options().apply { inSampleSize = 1 }
                            while (options.outWidth / bounds.inSampleSize > 2400 || options.outHeight / bounds.inSampleSize > 2400) {
                                bounds.inSampleSize *= 2
                            }
                            val decoded = BitmapFactory.decodeFile(tmp.absolutePath, bounds) ?: return@runCatching
                            val exif = androidx.exifinterface.media.ExifInterface(tmp)
                            val orientation = exif.getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                                androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL)
                            val matrix = Matrix()
                            when (orientation) {
                                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                            }
                            val bitmap = if (orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL) decoded
                                else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                            val format = when {
                                mime == "image/png" -> Bitmap.CompressFormat.PNG
                                mime == "image/webp" -> if (android.os.Build.VERSION.SDK_INT >= 30) {
                                    Bitmap.CompressFormat.WEBP_LOSSY
                                } else {
                                    @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                                }
                                else -> Bitmap.CompressFormat.JPEG
                            }
                            val compressed = File(context.cacheDir, "compressed-${tmp.name}")
                            compressed.outputStream().use { out ->
                                bitmap.compress(format, if (format == Bitmap.CompressFormat.PNG) 100 else 85, out)
                            }
                            if (compressed.length() > 0 && (setting == "always" || compressed.length() < tmp.length() || stripMetadata)) {
                                tmp.delete()
                                compressed.renameTo(tmp)
                                if (format == Bitmap.CompressFormat.JPEG) mime = "image/jpeg"
                            } else compressed.delete()
                        }
                    }
                }
            }
        }
        if (mime.startsWith("video/")) {
            val quality = settings.string("attachments.video_quality", "medium")
            if (quality != "original") {
                withContext(Dispatchers.IO) {
                    val height = when (quality) { "low" -> 240; "high" -> 720; else -> 360 }
                    runCatching {
                        val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(tmp)))
                            .setEffects(Effects(emptyList(), listOf(Presentation.createForHeight(height))))
                            .build()
                        val out = File(context.cacheDir, "video-${System.currentTimeMillis()}.mp4")
                        val latch = java.util.concurrent.CountDownLatch(1)
                        val result = java.util.concurrent.atomic.AtomicReference<File?>()
                        val transformerRef = java.util.concurrent.atomic.AtomicReference<Transformer?>()
                        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                        mainHandler.post {
                            runCatching {
                                val transformer = Transformer.Builder(context)
                                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                                    .build()
                                transformerRef.set(transformer)
                                transformer.addListener(object : Transformer.Listener {
                                    override fun onTransformationCompleted(inputMediaItem: MediaItem) {
                                        result.set(out); latch.countDown()
                                    }
                                    override fun onTransformationError(inputMediaItem: MediaItem, exception: Exception) {
                                        latch.countDown()
                                    }
                                })
                                transformer.start(item, out.absolutePath)
                            }.onFailure { latch.countDown() }
                        }
                        val completed = latch.await(180, java.util.concurrent.TimeUnit.SECONDS)
                        if (!completed) {
                            mainHandler.post { runCatching { transformerRef.get()?.cancel() } }
                        }
                        if (result.get() == null) out.delete()
                        if (completed && out.exists() && out.length() > 0 && out.length() < tmp.length()) {
                            tmp.delete()
                            out.renameTo(tmp)
                            mime = "video/mp4"
                            name = name.substringBeforeLast('.', name) + ".mp4"
                        } else out.delete()
                    }
                }
            }
        }
        val acc = dao.account(chat.accountId) ?: return null
        val id = JidUtil.randomId()
        val placeholderAttachments = listOf(mapOf(
            "url" to "local://${tmp.absolutePath}", "local" to tmp.absolutePath,
            "name" to name, "mime" to mime, "size" to tmp.length(), "pending" to true
        ))
        val cleanCaption = caption.trim()
        val placeholder = MessageEntity(chatId = chat.id, stanzaId = id, originId = id, msgId = id,
            sender = acc.jid, senderJid = acc.jid, senderName = acc.displayName, direction = 1,
            timestamp = System.currentTimeMillis(), body = cleanCaption, kind = "file",
            attachmentsJson = gson.toJson(placeholderAttachments), status = 0)
        val localId = dao.insertMessage(placeholder)
        if (localId < 0) return null
        val stored = placeholder.copy(id = localId)
        touchChat(chat, stored, outgoing = true)

        suspend fun fail(reason: String): MessageEntity {
            val failedAttachments = placeholderAttachments.map { it - "pending" }
            val failed = stored.copy(status = -1, error = reason,
                attachmentsJson = gson.toJson(failedAttachments))
            dao.updateMessage(failed)
            return failed
        }

        val encryptedChat = effectiveEncryption(chat, acc) != "off"
        val mimeExtension = android.webkit.MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(mime)?.takeIf { it.isNotBlank() }
        val uploadName = if (name.substringAfterLast('.', "").isBlank() && mimeExtension != null) {
            "$name.$mimeExtension"
        } else name
        if (session is MatrixSession) {
            session.sendMediaFile(chat, stored, tmp, uploadName, mime)
            return stored
        }
        val xmpp = session as? XmppSession ?: return fail("Unsupported backend")
        var link = ""
        var fileEncrypted = false
        if (encryptedChat) {
            val enc = File(context.cacheDir, tmp.name + ".aesgcm")
            try {
                val keys = withContext(Dispatchers.IO) {
                    runCatching { org.ward.android.util.FileCrypto.encrypt(tmp, enc) }.getOrNull()
                } ?: return fail("Could not encrypt file")
                val https = withContext(Dispatchers.IO) {
                    // Keep the original extension in the upload URL. Cheogram/Conversations infer the
                    // decrypted file type from that extension; an ".enc" suffix makes a photo look
                    // like an unknown file and leaves the receiver with no app to open it.
                    runCatching { xmpp.upload(enc, uploadName, "application/octet-stream") }.getOrNull()
                } ?: return fail("Upload failed")
                link = org.ward.android.util.FileCrypto.aesgcmUrl(https, keys.second, keys.first)
                fileEncrypted = true
            } finally {
                enc.delete()
            }
        } else {
            link = withContext(Dispatchers.IO) {
                runCatching { xmpp.upload(tmp, uploadName, mime) }.getOrNull()
            } ?: return fail("Upload failed")
        }
        val attachments = listOf(mapOf(
            "url" to link, "local" to tmp.absolutePath, "name" to name, "mime" to mime,
            "size" to tmp.length(), "encrypted" to fileEncrypted
        ))
        val updated = stored.copy(attachmentsJson = gson.toJson(attachments), status = 0)
        dao.updateMessage(updated)
        session.sendFile(chat, updated, link, name, mime, tmp.length(), fileEncrypted)
        return updated
    }

    /** A finished download that is already in the cache, without starting a transfer. */
    fun cachedFile(url: String): File? {
        if (url.isBlank()) return null
        completedCacheIndex[url]?.takeIf { it.isFile && it.length() > 0L }?.let { return it }
        return cachedFileForUrl(File(context.cacheDir, "files"), url)
    }

    private fun cachedFileForUrl(cache: File, url: String): File? {
        if (url.isBlank()) return null
        completedCacheIndex[url]?.takeIf { it.isFile && it.length() > 0L }?.let { return it }
        val directAvatar = File(cache, org.ward.android.util.FileCrypto.cacheName(url, "avatar.png"))
        if (directAvatar.isFile && directAvatar.length() > 0L) {
            completedCacheIndex[url] = directAvatar
            return directAvatar
        }
        val hit = cache.listFiles()?.firstOrNull {
            it.isFile && org.ward.android.util.FileCrypto.isCompleteCacheFile(it.name, url, it.length())
        }
        if (hit != null) {
            completedCacheIndex[url] = hit
        }
        return hit
    }

    suspend fun localFile(
        url: String,
        name: String,
        mime: String,
        matrixAccountId: Long = 0L,
        matrixFileJson: String = "",
        trackProgress: Boolean = true
    ): File? {
        val cache = withContext(Dispatchers.IO) {
            File(context.cacheDir, "files").apply { mkdirs() }.also { dir ->
                val noMedia = File(dir, ".nomedia")
                if (settings.bool("attachments.hide_gallery")) noMedia.createNewFile() else noMedia.delete()
            }
        }

        // The same attachment can be composed more than once (for example after a carbon copy or
        // when a LazyColumn item is recreated). Join the in-flight download instead of starting a
        // second transfer that writes the same temp file and makes the progress bar flicker.
        // In-flight first: a file that is still being written must never be handed out.
        downloadJobs[url]?.takeIf { !it.isCompleted }?.let { return it.await() }
        cachedFileForUrl(cache, url)?.let { return it }
        val job = downloadJobs.compute(url) { _, current ->
            if (current != null && !current.isCompleted) {
                current
            } else {
                scope.async(Dispatchers.IO) {
                    downloadToCache(cache, url, name, matrixAccountId, matrixFileJson, trackProgress)
                }
            }
        } ?: return cachedFileForUrl(cache, url)
        if (job.isCompleted) downloadJobs.remove(url, job)
        else job.invokeOnCompletion { downloadJobs.remove(url, job) }
        return job.await()
    }

    private suspend fun downloadToCache(
        cache: File,
        url: String,
        name: String,
        matrixAccountId: Long = 0L,
        matrixFileJson: String = "",
        trackProgress: Boolean = true
    ): File? {
        // Close the race where another caller finished between our initial lookup and starting
        // this job: reuse the completed file instead of downloading it again.
        cachedFileForUrl(cache, url)?.let { return it }
        val out = File(cache, org.ward.android.util.FileCrypto.cacheName(url, name))
        if (url.startsWith("mxc://")) {
            if (trackProgress) downloadProgress.update { it + (url to 0f) }
            return try {
                withContext(Dispatchers.IO) {
                    var session = (sessions[matrixAccountId] as? MatrixSession)
                        ?: sessions.values.filterIsInstance<MatrixSession>().firstOrNull { it.nativeHandle != 0L }
                    var waited = 0
                    while ((session == null || session.nativeHandle == 0L) && waited < 8000) {
                        delay(200)
                        waited += 200
                        session = (sessions[matrixAccountId] as? MatrixSession)
                            ?: sessions.values.filterIsInstance<MatrixSession>().firstOrNull { it.nativeHandle != 0L }
                    }
                    val h = session?.nativeHandle ?: 0L
                    if (h == 0L || !MatrixBridge.isAvailable) return@withContext null
                    val part = File(cache, out.name + ".part")
                    val resRaw = mxcDownloadSemaphore.withPermit {
                        part.delete()
                        MatrixBridge.downloadMedia(h, url, part.absolutePath, matrixFileJson)
                    }
                    val resObj = runCatching {
                        gson.fromJson(resRaw, com.google.gson.JsonObject::class.java)
                    }.getOrNull()
                    val err = resObj?.get("error")?.asString
                    if (!err.isNullOrBlank() || !part.isFile || part.length() <= 0L) {
                        part.delete()
                        return@withContext null
                    }
                    out.delete()
                    if (!part.renameTo(out)) {
                        part.copyTo(out, overwrite = true)
                        part.delete()
                    }
                    completedCacheIndex[url] = out
                    if (trackProgress) downloadProgress.update { it + (url to 1f) }
                    out
                }
            } catch (_: Exception) {
                null
            } finally {
                if (trackProgress) downloadProgress.update { it - url }
            }
        }
        val link = org.ward.android.util.FileCrypto.parse(url)
        // Keep a partial transfer around so a large file that drops near the end resumes with a
        // Range request instead of downloading the whole thing again.
        val raw = File(cache, out.name + ".download")
        downloadProgress.update { it + (url to 0f) }
        return try {
            withContext(Dispatchers.IO) {
                val source = if (link != null) link.httpsUrl else url
                var existing = if (raw.isFile) raw.length() else 0L
                val connection = (URL(source).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                }
                try {
                    if (existing > 0L) connection.setRequestProperty("Range", "bytes=$existing-")
                    val code = connection.responseCode
                    if (code == 416) {
                        // The server no longer has the bytes we kept: start over instead of failing
                        // forever on the same stale partial file.
                        raw.delete()
                        throw java.io.IOException("stale partial download for $url")
                    }
                    if (code !in 200..299) {
                        throw java.io.IOException("HTTP $code for $url")
                    }
                    val resumed = existing > 0L && code == java.net.HttpURLConnection.HTTP_PARTIAL
                    if (!resumed) {
                        existing = 0L
                        raw.delete()
                    }
                    val total = if (resumed) existing + connection.contentLengthLong else connection.contentLengthLong
                    var copied = existing
                    var lastUpdate = 0L
                    connection.getInputStream().use { input ->
                        java.io.FileOutputStream(raw, resumed).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                copied += read
                                if (total > 0 && (copied == total || System.currentTimeMillis() - lastUpdate > 100)) {
                                    downloadProgress.update { progress ->
                                        progress + (url to (copied.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                                    }
                                    lastUpdate = System.currentTimeMillis()
                                }
                            }
                        }
                    }
                } finally {
                    connection.disconnect()
                }
                // Publish only a complete file: decrypt (or rename) into .part, then move it into
                // place in one step so no caller can ever see a half-written attachment.
                val part = File(cache, out.name + ".part")
                part.delete()
                if (link != null) {
                    try {
                        org.ward.android.util.FileCrypto.decrypt(raw, part, link.key, link.iv)
                    } catch (t: Throwable) {
                        part.delete()
                        raw.delete()
                        throw t
                    }
                    raw.delete()
                } else if (!raw.renameTo(part)) {
                    raw.copyTo(part, overwrite = true)
                    raw.delete()
                }
                out.delete()
                if (!part.renameTo(out)) {
                    part.copyTo(out, overwrite = true)
                    part.delete()
                }
                completedCacheIndex[url] = out
                downloadProgress.update { it + (url to 1f) }
                out
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            android.util.Log.w("WardCore", "Attachment download failed for $name: ${t.javaClass.simpleName}: ${t.message}")
            null
        } finally {
            downloadProgress.update { it - url }
        }
    }

    private fun queryName(uri: Uri): String? = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (i >= 0 && c.moveToFirst()) c.getString(i) else null
    }

    suspend fun react(chat: ChatEntity, msg: MessageEntity, emoji: String) {
        val reactions = parseReactions(msg.reactionsJson).toMutableList()
        val mine = reactions.firstOrNull { it.mine }
        if (mine != null) {
            val set = mine.emoji.toMutableList()
            if (emoji in set) set.remove(emoji) else set.add(emoji)
            reactions.removeAll { it.mine }
            if (set.isNotEmpty()) reactions.add(ReactionSet(set, "You", true))
        } else {
            reactions.add(ReactionSet(listOf(emoji), "You", true))
        }
        val updated = msg.copy(reactionsJson = gson.toJson(reactions))
        dao.updateMessage(updated)
        sessions[chat.accountId]?.sendReaction(chat, msg, reactions.filter { it.mine }.flatMap { it.emoji })
    }

    suspend fun edit(chat: ChatEntity, msg: MessageEntity, text: String) {
        val updated = msg.copy(body = text, edited = true)
        dao.updateMessage(updated)
        sessions[chat.accountId]?.sendEdit(chat, msg, text)
    }

    suspend fun toggleTask(chat: ChatEntity, msg: MessageEntity, taskIndex: Int) {
        if (msg.retracted != 0) return
        val newBody = org.ward.android.ui.toggleTaskInMarkdown(msg.body, taskIndex) ?: return
        if (msg.direction == 1) {
            edit(chat, msg, newBody)
        } else {
            dao.updateMessage(msg.copy(body = newBody))
        }
    }

    suspend fun retract(chat: ChatEntity, msg: MessageEntity, forEveryone: Boolean) {
        if (forEveryone) {
            val session = sessions[chat.accountId]
            val xmpp = session as? XmppSession
            val mine = msg.direction == 1 ||
                (chat.isGroup && chat.ourNick.isNotBlank() && msg.sender.equals(chat.ourNick, ignoreCase = true))
            if (chat.isGroup && !mine && xmpp?.isModerator(chat) == true && xmpp.supportsModeration(chat)) {
                // Only mark it retracted if the room accepted the moderation request.
                if (xmpp.moderateMessage(chat, msg)) dao.updateMessage(msg.copy(retracted = 1))
            } else {
                session?.sendRetraction(chat, msg)
                dao.updateMessage(msg.copy(retracted = 1))
            }
        } else {
            dao.updateMessage(msg.copy(retracted = 2))
        }
    }

    private val nextXmlId = java.util.concurrent.atomic.AtomicLong(0L)
    fun addXmlLog(accountId: Long, incoming: Boolean, text: String) {
        val entry = XmlLogEntry(System.currentTimeMillis(), accountId, incoming, text, nextXmlId.incrementAndGet())
        _xml.update { (it + entry).takeLast(500) }
    }
    fun clearXml() { _xml.value = emptyList() }
    private val _call = MutableStateFlow<org.ward.android.xmpp.CallUiState?>(null)
    val call: StateFlow<org.ward.android.xmpp.CallUiState?> = _call
    fun setCallState(state: org.ward.android.xmpp.CallUiState?) { _call.value = state }

    private val _xml = MutableStateFlow<List<XmlLogEntry>>(emptyList())
    val xml: StateFlow<List<XmlLogEntry>> = _xml
    val downloadProgress = MutableStateFlow<Map<String, Float>>(emptyMap())

    fun sendRawXml(accountId: Long, xml: String): Boolean = xmppSession(accountId)?.sendRaw(xml) ?: false

    suspend fun shutdown() {
        sessions.values.forEach { it.stop() }
        sessions.clear()
    }

    companion object {
        @Volatile private var instance: WardCore? = null
        fun init(context: Context): WardCore = instance ?: synchronized(this) {
            instance ?: WardCore(context.applicationContext).also { instance = it }
        }
        fun get(): WardCore = instance ?: error("WardCore not initialized")
    }
}

internal fun shouldUpdateChatPreview(curLastActivity: Long, curPreview: String, msgTimestamp: Long): Boolean =
    curLastActivity == 0L || curPreview.isBlank() || msgTimestamp >= curLastActivity

data class XmlLogEntry(val time: Long, val accountId: Long, val incoming: Boolean, val text: String, val id: Long = 0L)
data class ReactionSet(val emoji: List<String>, val who: String, val mine: Boolean)
private val reactionsGson = Gson()
fun parseReactions(json: String): List<ReactionSet> = runCatching {
    reactionsGson.fromJson<List<ReactionSet>>(json, object : TypeToken<List<ReactionSet>>() {}.type)
}.getOrNull() ?: emptyList()

object NsAdmin {
    const val ADMIN = "http://jabber.org/protocol/admin#"
    const val COMMANDS = "http://jabber.org/protocol/commands"
}
