package org.ward.android.matrix

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.room.withTransaction
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.ward.android.ConnectionState
import org.ward.android.MainActivity
import org.ward.android.ReactionSet
import org.ward.android.WardCore
import org.ward.android.data.AccountEntity
import org.ward.android.data.ChatEntity
import org.ward.android.data.ContactEntity
import org.ward.android.data.MatrixDeviceEntity
import org.ward.android.data.MatrixPollVoteEntity
import org.ward.android.data.MatrixReactionEventEntity
import org.ward.android.data.MatrixReadReceiptEntity
import org.ward.android.data.MatrixRoomEntity
import org.ward.android.data.MatrixSpaceChildEntity
import org.ward.android.data.MessageEntity
import org.ward.android.data.RequestEntity
import org.ward.android.parseReactions
import org.ward.android.protocol.AccountBackend
import org.ward.android.xmpp.guessMime
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal fun parseMatrixEventTimestamp(
    ev: JsonObject,
    fallbackTs: Long = 0L,
    isHistory: Boolean = false,
    nowMs: Long = System.currentTimeMillis()
): Long {
    val raw = ev.get("origin_server_ts")
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.asLong
    if (raw != null && raw > 0L) return raw
    return if (isHistory) fallbackTs.coerceAtLeast(0L) else nowMs
}

internal fun isMatrixAuthFailure(err: String): Boolean {
    if (err.isBlank()) return false
    return err.contains("M_UNKNOWN_TOKEN", ignoreCase = true) ||
        err.contains("M_MISSING_TOKEN", ignoreCase = true) ||
        err.contains("Token is not active", ignoreCase = true) ||
        err.contains("(401 ", ignoreCase = true) ||
        err.contains("HTTP 401", ignoreCase = true) ||
        err.contains("Unauthorized", ignoreCase = true) ||
        err.contains("soft_logout", ignoreCase = true)
}

internal fun stripMatrixReplyFallback(body: String): String {
    if (!body.startsWith("> ")) return body
    val lines = body.lines()
    var idx = 0
    while (idx < lines.size && lines[idx].startsWith(">")) idx++
    while (idx < lines.size && lines[idx].isBlank()) idx++
    return if (idx in 1 until lines.size) lines.subList(idx, lines.size).joinToString("\n") else body
}

internal fun parseMatrixReplyFallbackHeader(rawBody: String): Pair<String, String>? {
    if (!rawBody.startsWith("> ")) return null
    val quoteLines = rawBody.lines().takeWhile { it.startsWith(">") }
    if (quoteLines.isEmpty()) return null
    val first = quoteLines.first().removePrefix(">").trim()
    if (first.startsWith("<")) {
        val closeIdx = first.indexOf('>')
        if (closeIdx > 1) {
            val author = first.substring(1, closeIdx).trim()
            val restFirst = first.substring(closeIdx + 1).trim()
            val moreQuotes = quoteLines.drop(1).map { it.removePrefix(">").trim() }.filter { it.isNotEmpty() }
            val preview = (listOfNotNull(restFirst.takeIf { it.isNotEmpty() }) + moreQuotes)
                .joinToString(" ")
                .take(140)
            return author to preview
        }
    }
    val plainPreview = quoteLines.map { it.removePrefix(">").trim() }.filter { it.isNotEmpty() }.joinToString(" ").take(140)
    return "" to plainPreview
}

internal fun computeMatrixMentionsMe(
    content: JsonObject,
    body: String,
    ownUserId: String,
    ownDisplayName: String,
    highlightWordsCsv: String
): Boolean {
    val mentionsObj = content.getAsJsonObject("m.mentions")
    if (mentionsObj != null) {
        if (mentionsObj.get("room")?.asBoolean == true) return true
        val uids = mentionsObj.getAsJsonArray("user_ids")
        if (uids != null && uids.any { it.asString == ownUserId }) return true
    }
    if (ownUserId.isNotBlank() && body.contains(ownUserId, ignoreCase = true)) return true
    val localpart = ownUserId.removePrefix("@").substringBefore(':')
    if (localpart.length >= 3 && Regex("\\b${Regex.escape(localpart)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)) {
        return true
    }
    if (ownDisplayName.length >= 3 && body.contains(ownDisplayName, ignoreCase = true)) return true
    if (highlightWordsCsv.isNotBlank()) {
        for (raw in highlightWordsCsv.split(',', '\n')) {
            val w = raw.trim()
            if (w.isNotEmpty() && body.contains(w, ignoreCase = true)) return true
        }
    }
    return false
}

internal fun isStaleMatrixCallEvent(
    eventType: String,
    content: JsonObject,
    originServerTs: Long,
    nowMs: Long = System.currentTimeMillis(),
    isHistory: Boolean = false
): Boolean {
    if (!eventType.startsWith("m.call.")) return false
    if (isHistory) return true
    val maxAgeMs = if (eventType == "m.call.invite") {
        content.get("lifetime")?.asLong?.coerceIn(5_000L, 300_000L) ?: 60_000L
    } else {
        300_000L
    }
    return originServerTs > 0L && (nowMs - originServerTs) > maxAgeMs
}

internal fun extractMatrixAttachments(
    eventType: String,
    content: JsonObject,
    accountId: Long
): List<Map<String, Any>> {
    val msgType = content.get("msgtype")?.asString.orEmpty()
    val isMediaMsg = eventType == "m.sticker" ||
        (eventType == "m.room.message" && msgType in listOf("m.image", "m.video", "m.audio", "m.file"))
    if (!isMediaMsg) return emptyList()

    val fileObj = content.getAsJsonObject("file")
    val mxcUrl = fileObj?.get("url")?.asString?.takeIf { it.startsWith("mxc://") }
        ?: content.get("url")?.asString?.takeIf { it.startsWith("mxc://") }
        ?: return emptyList()

    val info = content.getAsJsonObject("info")
    val body = content.get("body")?.asString.orEmpty()
    val filename = content.get("filename")?.asString?.takeIf { it.isNotBlank() }
        ?: body.takeIf { it.isNotBlank() }
        ?: "attachment"

    val defaultMime = when {
        eventType == "m.sticker" -> "image/png"
        msgType == "m.image" -> "image/jpeg"
        msgType == "m.video" -> "video/mp4"
        msgType == "m.audio" -> "audio/ogg"
        else -> guessMime(filename)
    }
    val mime = info?.get("mimetype")?.asString?.takeIf { it.isNotBlank() }
        ?: guessMime(filename).takeUnless { it == "application/octet-stream" }
        ?: defaultMime
    val size = info?.get("size")?.asLong ?: 0L
    val width = info?.get("w")?.asInt ?: 0
    val height = info?.get("h")?.asInt ?: 0
    val encryptedFileJson = fileObj?.toString().orEmpty()

    val att = linkedMapOf<String, Any>(
        "url" to mxcUrl,
        "name" to filename,
        "mime" to mime,
        "size" to size,
        "encrypted" to (fileObj != null),
        "matrixAccountId" to accountId
    )
    if (width > 0 && height > 0) {
        att["width"] = width
        att["height"] = height
    }
    if (encryptedFileJson.isNotEmpty()) {
        att["matrixFile"] = encryptedFileJson
    }
    return listOf(att)
}

internal fun extractMatrixAttachmentsFromEventJson(rawJson: String, accountId: Long): List<Map<String, Any>> {
    if (rawJson.isBlank()) return emptyList()
    val ev = runCatching { Gson().fromJson(rawJson, JsonObject::class.java) }.getOrNull() ?: return emptyList()
    val type = ev.get("type")?.asString ?: return emptyList()
    val content = ev.getAsJsonObject("content") ?: return emptyList()
    return extractMatrixAttachments(type, content, accountId)
}

data class MatrixSasState(
    val transactionId: String,
    val userId: String,
    val deviceId: String,
    val emojis: List<Pair<String, String>> = emptyList(),
    val decimals: List<Int> = emptyList(),
    val phase: String = "REQUESTED", // INCOMING_REQUEST | REQUESTED | READY | STARTED | EMOJIS_READY | CONFIRMED | DONE | CANCELLED | ERROR
    val error: String = ""
)

/**
 * Matrix protocol session backed by the shared Rust `ward-matrix` crate via [MatrixBridge].
 * Implements [AccountBackend] so [WardCore] can run XMPP and Matrix accounts concurrently.
 */
data class MatrixUnverifiedDeviceAlert(
    val accountId: Long,
    val userId: String,
    val deviceId: String,
    val displayName: String,
    val lastSeenIp: String,
    val lastSeenTs: Long,
    val totalUnverified: Int
)

class MatrixSession(
    internal val core: WardCore,
    override var account: AccountEntity,
    private val accessTokenOrPassword: String
) : AccountBackend {

    private val gson = Gson()
    private val errorHandler = CoroutineExceptionHandler { _, e ->
        core.addXmlLog(account.id, false, "Matrix session error: ${e.message}")
    }
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + errorHandler)

    @Volatile
    private var running = false

    @Volatile
    override var online = false
        private set

    @Volatile
    var nativeHandle: Long = 0L
        private set

    @Volatile
    var rtcFoci: List<String> = emptyList()
        private set

    val call = MatrixCallManager(this, core, scope)

    private val _ongoingRtcRooms = MutableStateFlow<Set<String>>(emptySet())
    val ongoingRtcRooms: StateFlow<Set<String>> = _ongoingRtcRooms

    private val _sasState = MutableStateFlow<MatrixSasState?>(null)
    val sasState: StateFlow<MatrixSasState?> = _sasState

    private val _needsRecoveryUnlock = MutableStateFlow(false)
    val needsRecoveryUnlock: StateFlow<Boolean> = _needsRecoveryUnlock

    private val _unverifiedLoginAlert = MutableStateFlow<MatrixUnverifiedDeviceAlert?>(null)
    val unverifiedLoginAlert: StateFlow<MatrixUnverifiedDeviceAlert?> = _unverifiedLoginAlert

    private val tokenMutex = Mutex()
    private val processMutex = Mutex()
    private val directPeersByRoom = ConcurrentHashMap<String, String>()
    private val spaceNamesByRoom = ConcurrentHashMap<String, String>()
    private val memberAvatarsByUser = ConcurrentHashMap<String, String>()
    private val memberNamesByUser = ConcurrentHashMap<String, String>()
    private val urlPreviewTitleCache = ConcurrentHashMap<String, String>()
    private val _memberProfilesVersion = MutableStateFlow(0L)
    val memberProfilesVersion: StateFlow<Long> = _memberProfilesVersion

    private var syncJob: Job? = null

    fun hasRtcFocus(): Boolean = rtcFoci.isNotEmpty()

    fun peerUserIdForRoom(roomId: String): String? =
        directPeersByRoom[roomId]?.takeIf { it.startsWith("@") }

    fun spaceName(spaceId: String): String? =
        spaceNamesByRoom[spaceId]?.takeIf { it.isNotBlank() && !it.startsWith("!") }

    fun memberDisplayName(userId: String): String? {
        if (userId.isBlank()) return null
        memberNamesByUser[userId]?.takeIf { it.isNotBlank() && !it.equals(userId, ignoreCase = true) }?.let { return it }
        val lower = userId.lowercase()
        return memberNamesByUser.entries.firstOrNull { it.key.lowercase() == lower }
            ?.value?.takeIf { it.isNotBlank() && !it.equals(userId, ignoreCase = true) }
    }

    fun memberAvatar(userId: String): String? {
        if (userId.isBlank()) return null
        memberAvatarsByUser[userId]?.takeIf { it.isNotBlank() }?.let { return it }
        val lower = userId.lowercase()
        return memberAvatarsByUser.entries.firstOrNull { it.key.lowercase() == lower }
            ?.value?.takeIf { it.isNotBlank() }
    }

    fun cachedUrlPreviewTitle(url: String): String? = urlPreviewTitleCache[url]

    private fun recordMemberProfile(userId: String, displayName: String, avatarUrl: String): Boolean {
        if (userId.isBlank()) return false
        var changed = false
        val cleanName = displayName.trim()
        if (cleanName.isNotEmpty() && !cleanName.equals(userId, ignoreCase = true) && !cleanName.startsWith("!")) {
            val prev = memberNamesByUser.put(userId, cleanName)
            if (prev != cleanName) changed = true
        }
        val cleanAv = avatarUrl.trim()
        if (cleanAv.startsWith("mxc://")) {
            val prevAv = memberAvatarsByUser.put(userId, cleanAv)
            if (prevAv != cleanAv) changed = true
        }
        return changed
    }

    private suspend fun backfillChatMemberNames(chatId: Long) {
        if (chatId <= 0L) return
        val unresolvedSenders = core.dao.unresolvedSendersInChat(chatId)
        val unresolvedReplies = core.dao.unresolvedReplyAuthorsInChat(chatId)
        if (unresolvedSenders.isEmpty() && unresolvedReplies.isEmpty()) return
        core.db.withTransaction {
            for (uid in unresolvedSenders) {
                val dn = memberDisplayName(uid) ?: continue
                core.dao.backfillSenderDisplayName(chatId, uid, dn)
                core.dao.backfillReplyAuthorDisplayName(chatId, uid, dn)
            }
            for (uid in unresolvedReplies) {
                val dn = memberDisplayName(uid) ?: continue
                core.dao.backfillReplyAuthorDisplayName(chatId, uid, dn)
            }
        }
    }

    internal fun accountOptionBool(key: String, defaultVal: Boolean): Boolean {
        val raw = account.optionsJson
        if (raw.isBlank() || raw == "{}") return defaultVal
        val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull() ?: return defaultVal
        val el = obj.get(key) ?: return defaultVal
        return runCatching {
            if (el.isJsonPrimitive && el.asJsonPrimitive.isBoolean) el.asBoolean
            else el.asString.equals("true", ignoreCase = true)
        }.getOrDefault(defaultVal)
    }

    internal fun accountOptionString(key: String, defaultVal: String): String {
        val raw = account.optionsJson
        if (raw.isBlank() || raw == "{}") return defaultVal
        val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull() ?: return defaultVal
        return obj.get(key)?.takeIf { !it.isJsonNull }?.asString ?: defaultVal
    }

    override fun isAlive(): Boolean = running && scope.isActive

    override fun start() {
        if (running) return
        if (!scope.isActive) scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + errorHandler)
        running = true
        syncJob = scope.launch { runLoop() }
    }

    override fun stop() {
        running = false
        online = false
        syncJob?.cancel()
        syncJob = null
        runCatching { call.finish() }
        val h = nativeHandle
        nativeHandle = 0L
        if (h != 0L) MatrixBridge.destroyClient(h)
        scope.cancel()
        core.onState(account.id, ConnectionState("offline"))
    }

    private suspend fun runLoop() {
        core.onState(account.id, ConnectionState("connecting", "Initializing Matrix engine..."))
        if (!MatrixBridge.isAvailable) {
            core.onState(
                account.id,
                ConnectionState("error", "", "Matrix native library (libward_matrix_jni.so) not bundled yet.")
            )
            running = false
            return
        }

        val dataDir = File(core.context.filesDir, "matrix/${account.id}").apply { mkdirs() }
        val discovered = runCatching { MatrixAuth.discoverServer(account.jid) }.getOrNull()
        if (discovered != null && discovered.rtcFociUrls.isNotEmpty()) {
            rtcFoci = discovered.rtcFociUrls
        }
        val hs = MatrixAuth.normalizeHomeserverUrl(
            account.homeserverUrl.ifBlank {
                discovered?.homeserverUrl ?: "https://matrix.org"
            }
        )
        val refreshToken = core.refreshTokenOf(account)
        val oidcTokenEndpoint = accountOptionString("matrix_oidc_token_endpoint", "")
        val oidcClientId = accountOptionString("matrix_oidc_client_id", "")
        val preferSliding = accountOptionString(
            "sync_mode",
            core.settings.string("matrix.sync_mode", "sliding")
        ) != "v3"
        val configJson = gson.toJson(
            mapOf(
                "account_id" to account.id,
                "user_id" to account.jid,
                "homeserver_url" to hs,
                "device_id" to account.matrixDeviceId,
                "access_token" to accessTokenOrPassword,
                "refresh_token" to refreshToken,
                "oidc_token_endpoint" to oidcTokenEndpoint,
                "oidc_client_id" to oidcClientId,
                "data_dir" to dataDir.absolutePath,
                "prefer_sliding_sync" to preferSliding
            )
        )
        val handle = MatrixBridge.createClient(configJson)
        if (handle == 0L) {
            core.onState(account.id, ConnectionState("error", "", "Failed to initialize Matrix client"))
            running = false
            return
        }
        nativeHandle = handle

        // Register UnifiedPush if an endpoint is available
        val upEndpoint = MatrixPushRegistrar.savedEndpoint(core.context)
        if (upEndpoint.isNotBlank()) {
            MatrixPushRegistrar.registerPusherForSession(handle, account.matrixDeviceId, upEndpoint)
        } else {
            MatrixPushRegistrar.requestRegistration(core.context)
        }

        var hydratedUnnamed = false
        while (running && scope.isActive) {
            if (account.tokenExpiresAt > 0L && System.currentTimeMillis() >= account.tokenExpiresAt - 60_000L) {
                tryRefreshToken(handle)
            }
            val curSince = tokenMutex.withLock { account.syncToken }
            val syncTimeout = if (!online && curSince.isNotBlank()) 0L else 30_000L
            // Never hold a mutex across the 30s long-poll so manual sync (triggerSyncNow)
            // runs immediately instead of stalling up to 30 seconds.
            val raw = withContext(Dispatchers.IO) {
                MatrixBridge.syncOnce(handle, curSince, syncTimeout)
            }
            val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
            persistRefreshedTokensIfPresent(obj)
            val err = obj?.get("error")?.asString
            if (!err.isNullOrBlank()) {
                if (isMatrixAuthFailure(err)) {
                    if (tryRefreshToken(handle)) {
                        continue
                    }
                    core.addXmlLog(account.id, false, "Matrix auth expired: $err")
                    online = false
                    running = false
                    core.onState(
                        account.id,
                        ConnectionState("auth_error", "", "Matrix session expired. Sign in again to reconnect.")
                    )
                    break
                }
                online = false
                core.onState(account.id, ConnectionState("connecting", "Reconnecting Matrix...", err))
                delay(5_000L)
                continue
            }
            if (!online) {
                online = true
                core.onState(account.id, ConnectionState("online"))
            }
            val nextBatch = obj?.get("next_batch")?.asString
            if (!nextBatch.isNullOrBlank()) {
                tokenMutex.withLock {
                    if (account.syncToken == curSince && nextBatch != curSince) {
                        account = account.copy(syncToken = nextBatch)
                        core.dao.setAccountSyncToken(account.id, nextBatch)
                    }
                }
            }
            if (obj != null) {
                processMutex.withLock { processSyncResponse(obj) }
            }
            if (!hydratedUnnamed) {
                hydratedUnnamed = true
                scope.launch { hydrateRoomsMetadata(handle) }
                scope.launch { refreshUnverifiedLoginAlert() }
            }
        }
    }

    suspend fun triggerSyncNow(): Int {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) return 0
        val curSince = tokenMutex.withLock { account.syncToken }
        val raw = withContext(Dispatchers.IO) { MatrixBridge.syncOnce(h, curSince, 0L) }
        val parsed = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull() ?: return 0
        persistRefreshedTokensIfPresent(parsed)
        val err = parsed.get("error")?.asString
        if (!err.isNullOrBlank()) {
            if (isMatrixAuthFailure(err) && tryRefreshToken(h)) {
                val retryRaw = withContext(Dispatchers.IO) { MatrixBridge.syncOnce(h, curSince, 0L) }
                val retryParsed = runCatching { gson.fromJson(retryRaw, JsonObject::class.java) }.getOrNull() ?: return 0
                persistRefreshedTokensIfPresent(retryParsed)
                if (!retryParsed.get("error")?.asString.isNullOrBlank()) return 0
                val nb = retryParsed.get("next_batch")?.asString
                if (!nb.isNullOrBlank() && nb != curSince) {
                    tokenMutex.withLock {
                        account = account.copy(syncToken = nb)
                        core.dao.setAccountSyncToken(account.id, nb)
                    }
                }
                return processMutex.withLock { processSyncResponse(retryParsed) }
            }
            return 0
        }
        val nextBatch = parsed.get("next_batch")?.asString
        if (!nextBatch.isNullOrBlank() && nextBatch != curSince) {
            tokenMutex.withLock {
                account = account.copy(syncToken = nextBatch)
                core.dao.setAccountSyncToken(account.id, nextBatch)
            }
        }
        return processMutex.withLock { processSyncResponse(parsed) }
    }

    private suspend fun upsertDirectPeerContact(roomId: String, peerId: String, displayName: String, avatarUrl: String) {
        if (!peerId.startsWith("@") || peerId == account.jid) return
        directPeersByRoom[roomId] = peerId
        val cleanName = displayName.takeIf { it.isNotBlank() && !it.startsWith("!") && it != peerId }.orEmpty()
        if (recordMemberProfile(peerId, cleanName, avatarUrl)) {
            _memberProfilesVersion.update { it + 1 }
        }
        val existing = core.dao.contact(account.id, peerId)
        val updated = if (existing == null) {
            ContactEntity(
                accountId = account.id,
                jid = peerId,
                rosterName = cleanName,
                nickname = cleanName,
                subscription = "both",
                inRoster = true,
                avatar = avatarUrl
            )
        } else {
            existing.copy(
                rosterName = cleanName.ifBlank { existing.rosterName },
                nickname = existing.nickname.ifBlank { cleanName },
                avatar = avatarUrl.ifBlank { existing.avatar },
                inRoster = true
            )
        }
        if (updated != existing) core.dao.insertContact(updated)
    }

    private suspend fun processSyncResponse(obj: JsonObject): Int {
        obj.getAsJsonArray("sas_updates")?.forEach { sasEl ->
            val s = sasEl.asJsonObject
            val txId = s.get("transaction_id")?.asString ?: return@forEach
            val uid = s.get("user_id")?.asString ?: _sasState.value?.userId ?: ""
            val did = s.get("device_id")?.asString ?: _sasState.value?.deviceId ?: ""
            val phase = s.get("phase")?.asString ?: "STARTED"
            val emojis = s.getAsJsonArray("emojis")?.mapNotNull { el ->
                val o = el.asJsonObject
                val sym = o.get("symbol")?.asString ?: return@mapNotNull null
                val desc = o.get("description")?.asString ?: ""
                sym to desc
            } ?: _sasState.value?.emojis.orEmpty()
            val decimals = s.getAsJsonArray("decimals")?.mapNotNull { it.asInt }
                ?: _sasState.value?.decimals.orEmpty()
            val mappedPhase = when (phase) {
                "VERIFIED" -> "DONE"
                else -> phase
            }
            _sasState.value = MatrixSasState(txId, uid, did, emojis, decimals, mappedPhase)
            if (mappedPhase == "INCOMING_REQUEST") {
                notifyIncomingVerification(uid, did, txId)
            }
            if (mappedPhase == "DONE" && uid.isNotBlank()) {
                scope.launch {
                    loadDevices(uid)
                    if (uid == account.jid) refreshUnverifiedLoginAlert()
                }
            }
        }
        val changedUsers = obj.getAsJsonArray("device_lists_changed")
        if (changedUsers != null && changedUsers.any { it.asString == account.jid }) {
            scope.launch { refreshUnverifiedLoginAlert() }
        }

        var eventCount = 0
        val rooms = obj.getAsJsonArray("rooms") ?: return 0
        for (roomEl in rooms) {
            val r = roomEl.asJsonObject
            val roomId = r.get("room_id")?.asString ?: continue
            val name = r.get("name")?.asString?.takeIf { it.isNotBlank() } ?: roomId
            val isSpace = r.get("room_type")?.asString == "m.space"
            if (isSpace && !name.startsWith("!")) {
                spaceNamesByRoom[roomId] = name
            }
            val existingRoom = core.dao.matrixRoom(account.id, roomId)
            val existingChat = if (!isSpace) core.dao.chat(account.id, roomId) else null
            val directPeer = r.get("direct_peer")?.asString.orEmpty()
            val isDirect = !isSpace && (
                (r.get("is_direct")?.asBoolean ?: false) ||
                    existingRoom?.isDirect == true ||
                    existingChat?.type == "chat" ||
                    directPeer.startsWith("@")
                )
            val encrypted = (r.get("encrypted")?.asBoolean ?: false) || existingRoom?.encrypted == true
            val prevBatch = r.get("prev_batch")?.asString ?: ""
            val avatar = r.get("avatar_url")?.asString ?: ""
            val memberCount = r.get("member_count")?.asInt ?: 0
            val topic = r.get("topic")?.asString ?: ""

            val pinnedJson = r.getAsJsonArray("pinned_events")?.takeIf { it.size() > 0 }?.toString()
                ?: existingRoom?.pinnedEventIdsJson ?: "[]"
            val tagsJson = r.getAsJsonObject("tags")?.toString() ?: existingRoom?.tagsJson ?: "{}"
            val markedUnread = if (r.has("marked_unread")) r.get("marked_unread").asBoolean else (existingRoom?.markedUnread ?: false)
            val guestAccess = r.get("guest_access")?.asString ?: existingRoom?.guestAccess ?: "forbidden"
            val altAliasesJson = r.getAsJsonArray("alt_aliases")?.takeIf { it.size() > 0 }?.toString()
                ?: existingRoom?.altAliasesJson ?: "[]"
            val tombstoneId = r.get("tombstone_room_id")?.asString?.takeIf { it.isNotBlank() } ?: existingRoom?.tombstoneRoomId ?: ""
            val tombstoneBody = r.get("tombstone_body")?.asString?.takeIf { it.isNotBlank() } ?: existingRoom?.tombstoneBody ?: ""

            core.dao.insertMatrixRoom(
                MatrixRoomEntity(
                    accountId = account.id,
                    roomId = roomId,
                    canonicalAlias = r.get("canonical_alias")?.asString?.takeIf { it.isNotBlank() } ?: existingRoom?.canonicalAlias ?: "",
                    roomVersion = r.get("room_version")?.asString?.takeIf { it.isNotBlank() } ?: existingRoom?.roomVersion ?: "",
                    roomType = if (isSpace) "m.space" else "",
                    isDirect = isDirect,
                    prevBatch = existingRoom?.prevBatch?.takeIf { it.isNotBlank() } ?: prevBatch,
                    encrypted = encrypted,
                    encryptionAlgo = if (encrypted) "m.megolm.v1.aes-sha2" else "",
                    joinRule = r.get("join_rule")?.asString ?: existingRoom?.joinRule ?: "invite",
                    historyVisibility = r.get("history_visibility")?.asString ?: existingRoom?.historyVisibility ?: "shared",
                    powerLevelsJson = r.getAsJsonObject("power_levels")?.toString() ?: existingRoom?.powerLevelsJson ?: "{}",
                    tombstoneRoomId = tombstoneId,
                    tombstoneBody = tombstoneBody,
                    pinnedEventIdsJson = pinnedJson,
                    tagsJson = tagsJson,
                    markedUnread = markedUnread,
                    guestAccess = guestAccess,
                    altAliasesJson = altAliasesJson
                )
            )

            // Read receipts (m.receipt)
            r.getAsJsonArray("receipts")?.forEach { rcEl ->
                val rc = rcEl.asJsonObject
                val rcEventId = rc.get("event_id")?.asString ?: return@forEach
                val rcUserId = rc.get("user_id")?.asString ?: return@forEach
                val rcType = rc.get("receipt_type")?.asString ?: "m.read"
                val rcThread = rc.get("thread_id")?.asString ?: ""
                val rcTs = rc.get("ts")?.asLong ?: 0L
                core.dao.insertMatrixReadReceipt(
                    MatrixReadReceiptEntity(account.id, roomId, rcEventId, rcUserId, rcType, rcThread, rcTs)
                )
            }

            // Space children
            val spaceChildren = r.getAsJsonArray("space_children")
            if (spaceChildren != null) {
                core.dao.clearMatrixSpaceChildren(account.id, roomId)
                for (sc in spaceChildren) {
                    val scObj = sc.asJsonObject
                    core.dao.insertMatrixSpaceChild(
                        MatrixSpaceChildEntity(
                            accountId = account.id,
                            spaceId = roomId,
                            childRoomId = scObj.get("room_id")?.asString ?: continue,
                            orderKey = scObj.get("order")?.asString ?: "",
                            suggested = scObj.get("suggested")?.asBoolean ?: false
                        )
                    )
                }
            }

            if (!isSpace) {
                val membership = r.get("membership")?.asString ?: "join"
                val isInvite = membership == "invite"
                val chat = if (existingChat == null) {
                    val chatEntity = ChatEntity(
                        accountId = account.id,
                        jid = roomId,
                        type = if (isDirect) "chat" else "groupchat",
                        name = name,
                        lastActivity = 0L,
                        encryption = if (encrypted) "matrix_e2ee" else "off",
                        subject = topic,
                        memberCount = memberCount,
                        joined = !isInvite,
                        isRequest = isInvite,
                        avatar = avatar
                    )
                    val id = core.dao.insertChat(chatEntity)
                    core.dao.chat(id) ?: core.dao.chat(account.id, roomId)!!
                } else {
                    val resolvedChatName = if (name.isNotBlank() && !name.startsWith("!")) {
                        name
                    } else {
                        existingChat.name.ifBlank { name }
                    }
                    // Fail-closed: once a Matrix room is encrypted, never downgrade it back to plaintext.
                    val resolvedEncryption = when {
                        encrypted || existingChat.encryption == "matrix_e2ee" -> "matrix_e2ee"
                        else -> "off"
                    }
                    val nextType = if (isDirect) "chat" else "groupchat"
                    val nextSubject = topic.ifBlank { existingChat.subject }
                    val nextCount = if (memberCount > 0) memberCount else existingChat.memberCount
                    val nextJoined = !isInvite
                    val nextRequest = if (isInvite) true else if (membership == "join") false else existingChat.isRequest
                    val nextAvatar = avatar.ifBlank { existingChat.avatar }
                    if (nextType != existingChat.type ||
                        resolvedChatName != existingChat.name ||
                        resolvedEncryption != existingChat.encryption ||
                        nextSubject != existingChat.subject ||
                        nextCount != existingChat.memberCount ||
                        nextJoined != existingChat.joined ||
                        nextRequest != existingChat.isRequest ||
                        nextAvatar != existingChat.avatar
                    ) {
                        core.dao.updateMatrixChatSyncMeta(
                            id = existingChat.id,
                            type = nextType,
                            name = resolvedChatName,
                            encryption = resolvedEncryption,
                            subject = nextSubject,
                            memberCount = nextCount,
                            joined = nextJoined,
                            isRequest = nextRequest,
                            avatar = nextAvatar
                        )
                    }
                    existingChat.copy(
                        type = nextType,
                        name = resolvedChatName,
                        encryption = resolvedEncryption,
                        subject = nextSubject,
                        memberCount = nextCount,
                        joined = nextJoined,
                        isRequest = nextRequest,
                        avatar = nextAvatar
                    )
                }
                if (directPeer.startsWith("@")) {
                    upsertDirectPeerContact(roomId, directPeer, chat.displayName, chat.avatar)
                }
                if (isInvite) {
                    val inviter = r.get("inviter")?.asString?.takeIf { it.isNotBlank() }
                    val reqText = if (isDirect) {
                        "Matrix DM invite" + (inviter?.let { " from $it" } ?: "")
                    } else {
                        "Matrix room invite: $name" + (inviter?.let { " (from $it)" } ?: "")
                    }
                    core.dao.insertRequest(
                        RequestEntity(
                            accountId = account.id,
                            jid = roomId,
                            kind = "invite",
                            text = reqText,
                            chatId = chat.id
                        )
                    )
                }

                // Ephemeral typing indicator
                val typingArr = r.getAsJsonArray("typing_users")
                if (typingArr != null) {
                    val who = typingArr.firstOrNull()?.asString.orEmpty()
                    core.setTyping(chat.id, who)
                }

                // Ongoing MatrixRTC call state
                val hasRtc = r.get("has_active_rtc_call")?.asBoolean ?: false
                _ongoingRtcRooms.update { cur -> if (hasRtc) cur + roomId else cur - roomId }

                // Bridge limited timeline gaps (more than 50 events while offline) by fetching
                // one backward page from this sync's timeline_prev_batch token before opening DB transaction.
                val limited = r.get("limited")?.asBoolean ?: false
                val timelinePrev = r.get("timeline_prev_batch")?.asString.orEmpty()
                val gapEvents = if (limited && timelinePrev.isNotBlank() && nativeHandle != 0L) {
                    val gapRaw = withContext(Dispatchers.IO) {
                        MatrixBridge.backfillRoom(nativeHandle, roomId, timelinePrev, 50)
                    }
                    runCatching {
                        gson.fromJson(gapRaw, JsonObject::class.java)?.getAsJsonArray("chunk")
                    }.getOrNull()
                } else null

                val events = r.getAsJsonArray("events")
                if ((gapEvents != null && gapEvents.size() > 0) || (events != null && events.size() > 0)) {
                    core.db.withTransaction {
                        var lastTs = chat.lastActivity
                        if (gapEvents != null) {
                            for (idx in gapEvents.size() - 1 downTo 0) {
                                val gev = gapEvents[idx].asJsonObject
                                val ts = parseMatrixEventTimestamp(gev, fallbackTs = lastTs, isHistory = true)
                                if (ts > 0L) lastTs = ts
                                if (handleRoomEvent(chat, encrypted, gev, isHistory = true, fallbackTs = lastTs)) {
                                    eventCount++
                                }
                            }
                        }
                        if (events != null) {
                            for (evEl in events) {
                                val ev = evEl.asJsonObject
                                val ts = parseMatrixEventTimestamp(ev, fallbackTs = lastTs, isHistory = false)
                                if (ts > 0L) lastTs = ts
                                if (handleRoomEvent(chat, encrypted, ev, fallbackTs = lastTs)) eventCount++
                            }
                        }
                    }
                }
            }
        }
        // Retroactively re-decrypt any placeholder "[Unable to decrypt...]" messages in rooms
        // that just received Megolm keys via to-device events.
        val keyRooms = obj.getAsJsonArray("new_room_keys")?.mapNotNull { it.asString }?.filter { it.isNotBlank() }.orEmpty()
        if (keyRooms.isNotEmpty()) {
            scope.launch {
                for (rid in keyRooms) {
                    retryUndecryptedInRoom(rid)
                }
            }
        }
        return eventCount
    }

    private suspend fun retryUndecryptedInRoom(roomId: String): Int {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) return 0
        val chat = core.dao.chat(account.id, roomId) ?: return 0
        val recent = core.dao.messagesNow(chat.id, 120)
        val utdMsgs = recent.filter {
            (it.body.startsWith("[Unable to decrypt") || it.body.startsWith("[Encrypted")) &&
                !(it.stanzaId ?: it.originId).isNullOrBlank()
        }
        if (utdMsgs.isEmpty()) return 0
        val raw = withContext(Dispatchers.IO) { MatrixBridge.backfillRoom(h, roomId, "", 100) }
        val events = runCatching {
            gson.fromJson(raw, JsonObject::class.java)?.getAsJsonArray("chunk")
        }.getOrNull() ?: return 0
        var updated = 0
        core.db.withTransaction {
            var lastTs = chat.lastActivity
            for (idx in events.size() - 1 downTo 0) {
                val ev = events[idx].asJsonObject
                val ts = parseMatrixEventTimestamp(ev, fallbackTs = lastTs, isHistory = true)
                if (ts > 0L) lastTs = ts
                if (handleRoomEvent(chat, encrypted = true, ev = ev, isHistory = true, fallbackTs = lastTs)) {
                    updated++
                }
            }
        }
        return updated
    }

    private suspend fun persistRefreshedTokensIfPresent(obj: JsonObject?) {
        val rtObj = obj?.getAsJsonObject("refreshed_tokens") ?: return
        val newAccess = rtObj.get("access_token")?.asString?.takeIf { it.isNotBlank() } ?: return
        val newRefresh = rtObj.get("refresh_token")?.asString.orEmpty()
        val expiresInMs = rtObj.get("expires_in_ms")?.asLong ?: 0L
        core.updateMatrixTokens(account.id, newAccess, newRefresh, expiresInMs)
        account = core.dao.account(account.id) ?: account
    }

    private suspend fun tryRefreshToken(handle: Long): Boolean {
        val rt = core.refreshTokenOf(account)
        if (rt.isBlank() || !MatrixBridge.isAvailable) return false
        val raw = withContext(Dispatchers.IO) { MatrixBridge.refreshAccessToken(handle, rt) }
        val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull() ?: return false
        val newAccess = obj.get("access_token")?.asString?.takeIf { it.isNotBlank() } ?: return false
        val newRefresh = obj.get("refresh_token")?.asString?.takeIf { it.isNotBlank() } ?: rt
        val expiresInMs = obj.get("expires_in_ms")?.asLong ?: 0L
        core.updateMatrixTokens(account.id, newAccess, newRefresh, expiresInMs)
        account = core.dao.account(account.id) ?: account
        return true
    }

    private suspend fun hydrateRoomsMetadata(handle: Long) {
        // Also hydrate spaces lacking names
        val spaces = core.dao.matrixRoomsNow(account.id).filter { it.roomType == "m.space" && spaceNamesByRoom[it.roomId] == null }
        for (sp in spaces.take(15)) {
            if (!running) break
            val raw = withContext(Dispatchers.IO) { MatrixBridge.getRoomMembers(handle, sp.roomId) }
            val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull() ?: continue
            val spName = obj.get("name")?.asString?.trim().orEmpty()
            if (spName.isNotBlank() && !spName.startsWith("!")) {
                spaceNamesByRoom[sp.roomId] = spName
            }
        }

        val allAccountChats = core.dao.chatsNow()
            .filter { it.accountId == account.id && it.joined }
        val priorityChats = allAccountChats.filter {
            it.name.isBlank() ||
                it.name.startsWith("!") ||
                it.memberCount <= 2 ||
                it.type == "chat" ||
                it.avatar.isBlank()
        }
        val recentNamedChats = allAccountChats
            .sortedByDescending { it.lastActivity }
            .filterNot { c -> priorityChats.any { it.id == c.id } }
        val candidates = (priorityChats + recentNamedChats).take(30)
        for (chat in candidates) {
            if (!running) break
            val raw = withContext(Dispatchers.IO) { MatrixBridge.getRoomMembers(handle, chat.jid) }
            val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull() ?: continue
            if (!obj.get("error")?.asString.isNullOrBlank()) continue
            val resolved = obj.get("name")?.asString?.trim().orEmpty()
            val avatarUrl = obj.get("avatar_url")?.asString?.trim().orEmpty()
            val isDirect = (obj.get("is_direct")?.asBoolean ?: false) || chat.type == "chat"
            val directPeer = obj.get("direct_peer")?.asString?.trim().orEmpty()
            val membersArr = obj.getAsJsonArray("members")
            var joinedCount = 0
            var anyProfileChanged = false
            membersArr?.forEach { mEl ->
                val mObj = mEl.asJsonObject
                val uid = mObj.get("user_id")?.asString.orEmpty()
                val dn = mObj.get("display_name")?.asString.orEmpty()
                val av = mObj.get("avatar_url")?.asString.orEmpty()
                val mem = mObj.get("membership")?.asString.orEmpty()
                if (mem == "join") joinedCount++
                if (recordMemberProfile(uid, dn, av)) {
                    anyProfileChanged = true
                }
            }
            if (anyProfileChanged) {
                _memberProfilesVersion.update { it + 1 }
            }
            backfillChatMemberNames(chat.id)
            if (isDirect) {
                core.dao.matrixRoom(account.id, chat.jid)?.let { mr ->
                    if (!mr.isDirect) core.dao.insertMatrixRoom(mr.copy(isDirect = true))
                }
            }
            val fresh = core.dao.chat(chat.id) ?: continue
            val newName = if (resolved.isNotBlank() && !resolved.startsWith("!")) resolved else fresh.name
            val newAvatar = avatarUrl.ifBlank { fresh.avatar }
            val newType = if (isDirect) "chat" else fresh.type
            val newCount = if (joinedCount > 0) joinedCount else fresh.memberCount
            if (newType != fresh.type || newName != fresh.name || newAvatar != fresh.avatar || newCount != fresh.memberCount) {
                core.dao.updateChatMetadata(fresh.id, newType, newName, newAvatar, newCount)
            }
            if (directPeer.startsWith("@")) {
                upsertDirectPeerContact(chat.jid, directPeer, newName.ifBlank { fresh.jid }, newAvatar)
            }
        }
    }

    private suspend fun handleRoomEvent(
        chat: ChatEntity,
        encrypted: Boolean,
        ev: JsonObject,
        isHistory: Boolean = false,
        fallbackTs: Long = 0L
    ): Boolean {
        val eventId = ev.get("event_id")?.asString ?: return false
        val type = ev.get("type")?.asString ?: return false
        val sender = ev.get("sender")?.asString ?: ""
        val rawSenderName = ev.get("sender_name")?.asString.orEmpty()
        val rawSenderAvatar = ev.get("sender_avatar")?.asString.orEmpty()
        if (sender.isNotBlank() && recordMemberProfile(sender, rawSenderName, rawSenderAvatar)) {
            _memberProfilesVersion.update { it + 1 }
            if (!isHistory) {
                val dn = memberDisplayName(sender)
                if (dn != null) {
                    core.dao.backfillSenderDisplayName(chat.id, sender, dn)
                    core.dao.backfillReplyAuthorDisplayName(chat.id, sender, dn)
                }
            }
        }
        val senderName = memberDisplayName(sender)
            ?: rawSenderName.takeIf { it.isNotBlank() && !it.equals(sender, ignoreCase = true) }
            ?: sender
        val ts = parseMatrixEventTimestamp(ev, fallbackTs = fallbackTs, isHistory = isHistory)
        val content = ev.getAsJsonObject("content") ?: JsonObject()

        if (type.startsWith("m.call.")) {
            if (isStaleMatrixCallEvent(type, content, ts, isHistory = isHistory)) {
                return false
            }
            call.handleIncomingCallEvent(chat.jid, sender, type, content, ts)
            return true
        }

        if (type == "m.room.redaction") {
            val targetId = ev.get("redacts")?.asString ?: content.get("redacts")?.asString ?: return false
            val trackedReaction = core.dao.matrixReactionByEventId(account.id, chat.jid, targetId)
            if (trackedReaction != null) {
                core.dao.deleteMatrixReactionByEventId(account.id, chat.jid, targetId)
                core.dao.findByRef(chat.id, trackedReaction.targetEventId)?.let { target ->
                    val list = parseReactions(target.reactionsJson).toMutableList()
                    val mine = sender == account.jid
                    val existing = list.firstOrNull {
                        if (mine) it.mine else !it.mine && (it.who == sender || it.who == senderName)
                    } ?: list.firstOrNull { it.mine == mine && trackedReaction.emoji in it.emoji }
                    if (existing != null) {
                        val updatedEmojis = existing.emoji.filter { it != trackedReaction.emoji }
                        list.remove(existing)
                        if (updatedEmojis.isNotEmpty()) list.add(existing.copy(emoji = updatedEmojis))
                        core.dao.updateMessage(target.copy(reactionsJson = gson.toJson(list)))
                    }
                }
                return true
            }
            core.dao.findByRef(chat.id, targetId)?.let { target ->
                core.dao.updateMessage(target.copy(retracted = 1))
            }
            return true
        }

        if (type == "m.reaction") {
            val rel = content.getAsJsonObject("m.relates_to") ?: return false
            val targetId = rel.get("event_id")?.asString ?: return false
            val key = rel.get("key")?.asString ?: return false
            val mine = sender == account.jid
            val whoLabel = if (mine) "You" else senderName.ifBlank { sender }
            if (mine) {
                core.dao.insertMatrixReactionEvent(
                    MatrixReactionEventEntity(account.id, chat.jid, targetId, key, eventId)
                )
            }
            core.dao.findByRef(chat.id, targetId)?.let { target ->
                val list = parseReactions(target.reactionsJson).toMutableList()
                val existing = if (mine) {
                    list.firstOrNull { it.mine }
                } else {
                    list.firstOrNull { !it.mine && it.who == whoLabel }
                }
                if (existing != null) {
                    if (key !in existing.emoji) {
                        val updated = existing.copy(emoji = existing.emoji + key)
                        val idx = list.indexOf(existing)
                        list[idx] = updated
                    }
                } else {
                    list.add(ReactionSet(listOf(key), whoLabel, mine))
                }
                core.dao.updateMessage(target.copy(reactionsJson = gson.toJson(list)))
            }
            return true
        }

        if (type == "m.room.pinned_events") {
            val pinned = content.getAsJsonArray("pinned")?.toString() ?: "[]"
            core.dao.setMatrixRoomPinnedEvents(account.id, chat.jid, pinned)
            return true
        }

        if (type == "m.room.tombstone") {
            val repRoom = content.get("replacement_room")?.asString ?: ""
            val body = content.get("body")?.asString ?: "This room has been replaced."
            core.dao.matrixRoom(account.id, chat.jid)?.let { r ->
                core.dao.insertMatrixRoom(r.copy(tombstoneRoomId = repRoom, tombstoneBody = body))
            }
            return true
        }

        if (type == "org.matrix.msc3381.poll.response" || type == "m.poll.response") {
            val rel = content.getAsJsonObject("m.relates_to") ?: return false
            val pollId = rel.get("event_id")?.asString ?: return false
            val answers = (content.getAsJsonObject("org.matrix.msc3381.poll.response")
                ?: content.getAsJsonObject("m.poll.response"))
                ?.getAsJsonArray("answers")?.toString() ?: "[]"
            core.dao.insertMatrixPollVote(
                MatrixPollVoteEntity(account.id, chat.jid, pollId, sender, answers, ts)
            )
            return true
        }

        if (type == "org.matrix.msc3381.poll.end" || type == "m.poll.end") {
            val rel = content.getAsJsonObject("m.relates_to") ?: return false
            val pollId = rel.get("event_id")?.asString ?: return false
            core.dao.findByRef(chat.id, pollId)?.let { pollMsg ->
                val obj = runCatching { gson.fromJson(pollMsg.rawJson, JsonObject::class.java) }.getOrNull() ?: JsonObject()
                obj.addProperty("poll_ended", true)
                obj.addProperty("poll_end_text", content.get("body")?.asString ?: "Poll ended")
                core.dao.updateMessage(pollMsg.copy(rawJson = obj.toString()))
            }
            return true
        }

        val rel = content.getAsJsonObject("m.relates_to")
        if (rel?.get("rel_type")?.asString == "m.replace") {
            val targetId = rel.get("event_id")?.asString ?: return false
            val newBody = content.getAsJsonObject("m.new_content")?.get("body")?.asString
                ?: content.get("body")?.asString ?: return false
            core.dao.findByRef(chat.id, targetId)?.let { target ->
                // Security: only the original sender may replace their own message
                if (target.sender == sender || target.senderJid == sender) {
                    core.dao.updateMessage(target.copy(body = newBody, edited = true))
                }
            }
            return true
        }

        if (type == "m.room.message" || type == "m.poll.start" || type == "org.matrix.msc3381.poll.start" || type == "m.sticker" || type == "m.location") {
            val msgType = content.get("msgtype")?.asString ?: "m.text"
            val rawBody = content.get("body")?.asString ?: ""
            val threadRootId = if (rel?.get("rel_type")?.asString == "m.thread") {
                rel.get("event_id")?.asString ?: ""
            } else ""
            val replyTo = rel?.getAsJsonObject("m.in_reply_to")?.get("event_id")?.asString ?: ""
            val existing = core.dao.findByRef(chat.id, eventId)
            if (existing != null) {
                val wasUtd = existing.body.startsWith("[Unable to decrypt") || existing.body.startsWith("[Encrypted")
                val nowPlain = rawBody.isNotBlank() &&
                    !rawBody.startsWith("[Unable to decrypt") &&
                    !rawBody.startsWith("[Encrypted")
                val shouldReconcileTs = existing.direction == 1 &&
                    ts > 0L &&
                    kotlin.math.abs(existing.timestamp - ts) in 1L..300_000L
                val needsRawJson = existing.rawJson.isBlank()
                if (wasUtd && nowPlain) {
                    val clean = if (replyTo.isNotBlank()) stripMatrixReplyFallback(rawBody) else rawBody
                    core.dao.updateMessage(
                        existing.copy(
                            body = clean,
                            timestamp = if (shouldReconcileTs) ts else existing.timestamp,
                            rawJson = ev.toString(),
                            error = ""
                        )
                    )
                    return true
                }
                if (shouldReconcileTs || needsRawJson) {
                    core.dao.updateMessage(
                        existing.copy(
                            timestamp = if (shouldReconcileTs) ts else existing.timestamp,
                            rawJson = if (needsRawJson) ev.toString() else existing.rawJson
                        )
                    )
                    return shouldReconcileTs
                }
                return false
            }
            val body = if (replyTo.isNotBlank()) stripMatrixReplyFallback(rawBody) else rawBody
            val replyTarget = if (replyTo.isNotBlank()) core.dao.findByRef(chat.id, replyTo) else null
            val fallbackQuote = if (replyTarget == null && replyTo.isNotBlank()) {
                parseMatrixReplyFallbackHeader(rawBody)
            } else null
            val rawReplyAuthor = when {
                replyTarget != null -> {
                    memberDisplayName(replyTarget.senderJid)
                        ?: replyTarget.senderName.takeIf { it.isNotBlank() && !it.startsWith("@") }
                        ?: replyTarget.senderName.ifBlank { replyTarget.sender }
                }
                fallbackQuote != null -> fallbackQuote.first
                else -> ""
            }
            val replyAuthor = if (rawReplyAuthor.startsWith("@")) {
                memberDisplayName(rawReplyAuthor) ?: rawReplyAuthor
            } else {
                rawReplyAuthor
            }
            val replyPreview = when {
                replyTarget != null -> stripMatrixReplyFallback(replyTarget.body).take(140)
                fallbackQuote != null -> fallbackQuote.second
                else -> ""
            }
            val mentionsMe = if (sender != account.jid) {
                computeMatrixMentionsMe(
                    content = content,
                    body = body,
                    ownUserId = account.jid,
                    ownDisplayName = account.displayName,
                    highlightWordsCsv = core.settings.string("notify.highlight_words")
                )
            } else false
            val kind = when {
                type == "m.poll.start" || type == "org.matrix.msc3381.poll.start" -> "poll"
                type == "m.sticker" -> "sticker"
                type == "m.location" || msgType == "m.location" -> "location"
                msgType == "m.emote" -> "me"
                msgType in listOf("m.image", "m.video", "m.audio", "m.file") -> "file"
                else -> "text"
            }
            val raw = ev.toString()
            val attachments = extractMatrixAttachments(type, content, account.id)
            val attachmentsJson = if (attachments.isNotEmpty()) gson.toJson(attachments) else "[]"
            val msg = MessageEntity(
                chatId = chat.id,
                stanzaId = eventId,
                originId = eventId,
                msgId = eventId,
                sender = sender,
                senderJid = sender,
                senderName = senderName,
                direction = if (sender == account.jid) 1 else 0,
                timestamp = ts,
                body = body,
                isMarkdown = true,
                kind = kind,
                attachmentsJson = attachmentsJson,
                encryption = if (encrypted) "matrix_e2ee" else "",
                trust = if (encrypted) "verified" else "",
                replyTo = replyTo,
                replyAuthor = replyAuthor,
                replyPreview = replyPreview,
                mentionsMe = mentionsMe,
                status = 1,
                rawJson = raw,
                threadRootId = threadRootId
            )
            val id = core.dao.insertMessage(msg)
            if (id > 0) {
                val stored = msg.copy(id = id)
                core.touchChat(chat, stored, outgoing = sender == account.jid, isHistory = isHistory)
                if (!isHistory && !chat.isGroup && kind == "text") {
                    scope.launch { runCatching { core.maybeRespondToRemoteLocate(chat, account, stored) } }
                }
            }
            return true
        }
        return false
    }

    override fun sendChat(chat: ChatEntity, entity: MessageEntity) {
        scope.launch {
            val h = nativeHandle
            val roomEncrypted = isRoomEncrypted(chat)
            if (h == 0L || !MatrixBridge.isAvailable) {
                // Fail-closed: never downgrade encrypted Matrix rooms
                core.dao.updateMessage(
                    entity.copy(
                        status = -1,
                        error = if (roomEncrypted) "Refused to send unencrypted into encrypted room (native engine unavailable)"
                        else "Matrix engine not connected"
                    )
                )
                return@launch
            }
            val msgType = if (entity.kind == "me") "m.emote" else "m.text"
            val bodyToSend = if (entity.kind == "me") entity.body.removePrefix("/me ").trimStart() else entity.body
            val safeReplyTo = entity.replyTo.trim().takeIf { it.startsWith("$") }.orEmpty()
            val safeThreadRoot = entity.threadRootId.trim().takeIf { it.startsWith("$") }.orEmpty()
            val raw = MatrixBridge.sendMessage(
                handle = h,
                roomId = chat.jid,
                body = bodyToSend,
                htmlBody = "",
                replyToEventId = safeReplyTo,
                threadRootId = safeThreadRoot,
                msgType = msgType
            )
            val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
            val eventId = obj?.get("event_id")?.asString
            val err = obj?.get("error")?.asString
            if (!eventId.isNullOrBlank()) {
                core.dao.updateMessage(entity.copy(stanzaId = eventId, originId = eventId, msgId = eventId, status = 1))
            } else {
                core.dao.updateMessage(entity.copy(status = -1, error = err ?: "Send failed"))
            }
        }
    }

    suspend fun sendMediaFile(chat: ChatEntity, entity: MessageEntity, file: File, name: String, mime: String) {
        val h = nativeHandle
        val encrypted = isRoomEncrypted(chat)
        if (h == 0L || !MatrixBridge.isAvailable) {
            core.dao.updateMessage(
                entity.copy(
                    status = -1,
                    error = if (encrypted) "Refused to send unencrypted media into encrypted room" else "Matrix engine not connected"
                )
            )
            return
        }
        val upRaw = withContext(Dispatchers.IO) {
            MatrixBridge.sendMediaMessage(
                handle = h,
                roomId = chat.jid,
                filePath = file.absolutePath,
                mimeType = mime,
                filename = name,
                caption = entity.body,
                encrypt = encrypted
            )
        }
        val obj = runCatching { gson.fromJson(upRaw, JsonObject::class.java) }.getOrNull()
        val eventId = obj?.get("event_id")?.asString
        val contentUri = obj?.get("content_uri")?.asString.orEmpty()
        val actualEnc = obj?.get("encrypted")?.asBoolean ?: encrypted
        val fileObjJson = obj?.get("file")?.takeIf { !it.isJsonNull }?.toString().orEmpty()
        val err = obj?.get("error")?.asString
        if (!eventId.isNullOrBlank()) {
            val att = linkedMapOf<String, Any>(
                "url" to contentUri.ifBlank { "local://${file.absolutePath}" },
                "local" to file.absolutePath,
                "name" to name,
                "mime" to mime,
                "size" to file.length(),
                "encrypted" to actualEnc,
                "matrixAccountId" to account.id
            )
            if (fileObjJson.isNotEmpty()) att["matrixFile"] = fileObjJson
            core.dao.updateMessage(
                entity.copy(
                    stanzaId = eventId,
                    originId = eventId,
                    msgId = eventId,
                    encryption = if (actualEnc) "matrix_e2ee" else "",
                    attachmentsJson = gson.toJson(listOf(att)),
                    status = 1,
                    error = ""
                )
            )
        } else {
            core.dao.updateMessage(entity.copy(status = -1, error = err ?: "Media upload failed"))
        }
    }

    private suspend fun isRoomEncrypted(chat: ChatEntity): Boolean {
        if (chat.encryption == "matrix_e2ee") return true
        return core.dao.matrixRoom(account.id, chat.jid)?.encrypted == true
    }

    override fun sendReaction(chat: ChatEntity, entity: MessageEntity, emojis: List<String>) {
        val targetId = entity.stanzaId ?: entity.originId.ifBlank { return }
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) return
        scope.launch {
            val tracked = core.dao.matrixReactionEvents(account.id, chat.jid, targetId)
            val trackedEmojis = tracked.map { it.emoji }.toSet()
            val desiredEmojis = emojis.toSet()

            // Add newly toggled-on reactions
            for (emoji in emojis) {
                if (emoji !in trackedEmojis) {
                    val raw = MatrixBridge.sendReaction(h, chat.jid, targetId, emoji)
                    val evId = runCatching {
                        gson.fromJson(raw, JsonObject::class.java)?.get("event_id")?.asString
                    }.getOrNull()
                    if (!evId.isNullOrBlank()) {
                        core.dao.insertMatrixReactionEvent(
                            MatrixReactionEventEntity(account.id, chat.jid, targetId, emoji, evId)
                        )
                    }
                }
            }

            // Redact toggled-off tracked reactions
            val removedTracked = tracked.filter { it.emoji !in desiredEmojis }
            for (row in removedTracked) {
                MatrixBridge.redactEvent(h, chat.jid, row.reactionEventId, "")
                core.dao.deleteMatrixReactionEvent(account.id, chat.jid, targetId, row.emoji)
            }

            // Fallback via getRelations for older reactions that weren't in matrix_reaction_events
            val prevMine = parseReactions(entity.reactionsJson).filter { it.mine }.flatMap { it.emoji }.toSet()
            val missingRemovals = (prevMine - desiredEmojis) - removedTracked.map { it.emoji }.toSet()
            if (missingRemovals.isNotEmpty()) {
                val relRaw = MatrixBridge.getRelations(h, chat.jid, targetId, "m.annotation", "", 50)
                val chunk = runCatching {
                    gson.fromJson(relRaw, JsonObject::class.java)?.getAsJsonArray("chunk")
                }.getOrNull()
                chunk?.forEach { el ->
                    val ev = el.asJsonObject
                    val sender = ev.get("sender")?.asString ?: ""
                    val evId = ev.get("event_id")?.asString ?: return@forEach
                    val key = ev.getAsJsonObject("content")?.getAsJsonObject("m.relates_to")?.get("key")?.asString
                    if (sender == account.jid && key != null && key in missingRemovals) {
                        MatrixBridge.redactEvent(h, chat.jid, evId, "")
                    }
                }
            }
        }
    }

    override fun sendEdit(chat: ChatEntity, entity: MessageEntity, text: String) {
        val targetId = entity.stanzaId ?: entity.originId.ifBlank { return }
        val h = nativeHandle
        scope.launch {
            val roomEncrypted = isRoomEncrypted(chat)
            if (h == 0L || !MatrixBridge.isAvailable) {
                core.dao.updateMessage(
                    entity.copy(
                        status = -1,
                        error = if (roomEncrypted) "Refused to send unencrypted edit into encrypted room" else "Matrix engine not connected"
                    )
                )
                return@launch
            }
            if (!targetId.startsWith("$")) {
                core.dao.updateMessage(entity.copy(status = -1, error = "Wait for message delivery before editing"))
                return@launch
            }
            val raw = MatrixBridge.sendEdit(h, chat.jid, targetId, text, "")
            val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
            val err = obj?.get("error")?.asString
            if (!err.isNullOrBlank()) {
                core.dao.updateMessage(entity.copy(status = -1, error = err))
            }
        }
    }

    override fun sendRetraction(chat: ChatEntity, entity: MessageEntity) {
        val targetId = entity.stanzaId ?: entity.originId.ifBlank { return }
        val h = nativeHandle
        if (h == 0L || !targetId.startsWith("$")) return
        scope.launch {
            MatrixBridge.redactEvent(h, chat.jid, targetId, "")
        }
    }

    override fun sendDisplayed(chat: ChatEntity, entity: MessageEntity) {
        val targetId = entity.stanzaId ?: return
        if (!targetId.startsWith("$")) return
        val h = nativeHandle
        if (h == 0L) return
        val receiptType = if (
            accountOptionBool("private_read_receipts", core.settings.bool("matrix.private_read_receipts"))
        ) "m.read.private" else "m.read"
        scope.launch { MatrixBridge.sendReadReceiptWithType(h, chat.jid, targetId, receiptType) }
    }

    override fun sendTyping(chat: ChatEntity, state: String) {
        if (!core.settings.bool("chats.send_typing")) return
        val h = nativeHandle
        if (h == 0L) return
        scope.launch { MatrixBridge.sendTyping(h, chat.jid, state == "composing", 20_000L) }
    }

    override suspend fun resyncAllChats(): String {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) {
            return "${account.jid}: Matrix session not connected"
        }
        var synced = triggerSyncNow()
        runCatching { hydrateRoomsMetadata(h) }
        var restored = 0
        val raw = withContext(Dispatchers.IO) { MatrixBridge.restoreKeyBackup(h) }
        restored = runCatching {
            gson.fromJson(raw, JsonObject::class.java)?.get("restored")?.asInt ?: 0
        }.getOrDefault(0)
        // Retroactively re-decrypt any undecryptable placeholders in encrypted rooms.
        val encRooms = core.dao.matrixRoomsNow(account.id).filter { it.encrypted }
        for (room in encRooms) {
            synced += retryUndecryptedInRoom(room.roomId)
        }
        return "${account.jid}: synced $synced Matrix events, restored $restored keys"
    }

    override suspend fun resyncChat(chat: ChatEntity): String {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) {
            return "${account.jid}: Matrix session not connected"
        }
        var synced = triggerSyncNow()
        runCatching { getRoomMembersInfo(chat.jid, chat.id) }
        // Fetch latest 100 messages from room head (from="") to fill any missed gap
        val room = core.dao.matrixRoom(account.id, chat.jid)
        val encrypted = room?.encrypted == true || chat.encryption == "matrix_e2ee"
        val headRaw = withContext(Dispatchers.IO) { MatrixBridge.backfillRoom(h, chat.jid, "", 100) }
        val headObj = runCatching { gson.fromJson(headRaw, JsonObject::class.java) }.getOrNull()
        val headEvents = headObj?.getAsJsonArray("chunk")
        if (headEvents != null && headEvents.size() > 0) {
            core.db.withTransaction {
                var lastTs = chat.lastActivity
                for (idx in headEvents.size() - 1 downTo 0) {
                    val ev = headEvents[idx].asJsonObject
                    val ts = parseMatrixEventTimestamp(ev, fallbackTs = lastTs, isHistory = true)
                    if (ts > 0L) lastTs = ts
                    if (handleRoomEvent(chat, encrypted, ev, isHistory = true, fallbackTs = lastTs)) {
                        synced++
                    }
                }
            }
        }
        var restored = 0
        if (encrypted) {
            val bkRaw = withContext(Dispatchers.IO) { MatrixBridge.restoreKeyBackup(h) }
            restored = runCatching {
                gson.fromJson(bkRaw, JsonObject::class.java)?.get("restored")?.asInt ?: 0
            }.getOrDefault(0)
            if (restored > 0) {
                synced += retryUndecryptedInRoom(chat.jid)
            }
        }
        return "Matrix chat synced ($synced events, $restored keys)"
    }

    override suspend fun loadOlder(chat: ChatEntity, limit: Int): Int {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) return -2
        var room = core.dao.matrixRoom(account.id, chat.jid)
        var curToken = room?.prevBatch ?: ""
        val pageLimit = limit.coerceIn(30, 100)
        var totalInserted = 0
        var exhausted = false
        for (page in 0 until 5) {
            val raw = withContext(Dispatchers.IO) {
                MatrixBridge.backfillRoom(h, chat.jid, curToken, pageLimit)
            }
            val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
                ?: return if (totalInserted > 0) totalInserted else -2
            if (!obj.get("error")?.asString.isNullOrBlank()) {
                return if (totalInserted > 0) totalInserted else -2
            }
            val nextToken = obj.get("end")?.asString.orEmpty()
            val events = obj.getAsJsonArray("chunk")
            if (events == null || events.size() == 0) {
                exhausted = true
                break
            }
            val tokenAdvanced = nextToken.isNotBlank() && nextToken != curToken
            var pageInserted = 0
            core.db.withTransaction {
                if (tokenAdvanced) {
                    curToken = nextToken
                    val updated = (room ?: MatrixRoomEntity(accountId = account.id, roomId = chat.jid))
                        .copy(prevBatch = curToken)
                    room = updated
                    core.dao.insertMatrixRoom(updated)
                }
                // Matrix /messages?dir=b returns newest-first; iterate oldest-to-newest so SQLite
                // row ids preserve chronological order on tied origin_server_ts timestamps.
                var lastTs = 0L
                for (idx in events.size() - 1 downTo 0) {
                    val ev = events[idx].asJsonObject
                    val ts = parseMatrixEventTimestamp(ev, fallbackTs = lastTs, isHistory = true)
                    if (ts > 0L) lastTs = ts
                    if (handleRoomEvent(chat, room?.encrypted == true, ev, isHistory = true, fallbackTs = lastTs)) {
                        pageInserted++
                    }
                }
            }
            totalInserted += pageInserted
            if (!tokenAdvanced) {
                exhausted = true
                break
            }
            if (totalInserted > 0) break
        }
        return if (totalInserted == 0 && exhausted) -1 else totalInserted
    }

    override fun probePeerCapabilities(bareJid: String) {
        scope.launch { loadDevices(bareJid) }
    }

    override fun refreshDevices(jid: String) {
        scope.launch { loadDevices(jid) }
    }

    override fun setPresence(show: String, status: String) {
        // Matrix presence is optional; no-op when homeserver disables it
    }

    override fun setBlocked(jid: String, block: Boolean) {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) return
        scope.launch {
            val targetUser = when {
                jid.startsWith("@") -> jid
                jid.startsWith("!") -> peerUserIdForRoom(jid).orEmpty()
                else -> ""
            }
            if (targetUser.startsWith("@")) {
                val curRaw = MatrixBridge.getIgnoredUsers(h)
                val curList = runCatching {
                    gson.fromJson(curRaw, JsonObject::class.java)
                        ?.getAsJsonArray("ignored_users")
                        ?.mapNotNull { it.asString }
                }.getOrNull().orEmpty().toMutableSet()
                if (block) curList.add(targetUser) else curList.remove(targetUser)
                MatrixBridge.setIgnoredUsers(h, gson.toJson(curList.toList()))
                val existing = core.dao.contact(account.id, targetUser)
                if (existing != null) {
                    core.dao.insertContact(existing.copy(blocked = block))
                } else {
                    core.dao.insertContact(ContactEntity(accountId = account.id, jid = targetUser, blocked = block))
                }
            }
        }
    }

    override fun acceptSubscription(jid: String) {
        val h = nativeHandle
        if (h == 0L) return
        scope.launch {
            MatrixBridge.joinRoom(h, jid)
            core.dao.chat(account.id, jid)?.let {
                core.dao.updateChat(it.copy(joined = true, isRequest = false, open = true))
            }
        }
    }

    override fun declineSubscription(jid: String) {
        val h = nativeHandle
        if (h == 0L) return
        scope.launch {
            MatrixBridge.leaveRoom(h, jid)
            core.dao.chat(account.id, jid)?.let {
                core.dao.updateChat(it.copy(joined = false, isRequest = false, open = false))
            }
        }
    }

    override fun addContact(jid: String, name: String) {
        val clean = if (jid.startsWith("@")) jid else if (jid.contains(':')) "@$jid" else return
        scope.launch {
            val existing = core.dao.contact(account.id, clean)
            core.dao.insertContact(
                (existing ?: ContactEntity(accountId = account.id, jid = clean, subscription = "both", inRoster = true))
                    .copy(
                        nickname = name.ifBlank { existing?.nickname.orEmpty() },
                        rosterName = existing?.rosterName?.ifBlank { name } ?: name,
                        inRoster = true
                    )
            )
        }
    }

    override fun removeContact(jid: String) {
        scope.launch { core.dao.deleteContact(account.id, jid) }
    }

    override fun renameContact(jid: String, name: String) {
        scope.launch {
            val existing = core.dao.contact(account.id, jid) ?: ContactEntity(accountId = account.id, jid = jid)
            core.dao.insertContact(existing.copy(nickname = name))
        }
    }

    override fun joinRoom(chat: ChatEntity) {
        val h = nativeHandle
        if (h == 0L) return
        scope.launch { MatrixBridge.joinRoom(h, chat.jid) }
    }

    override fun leaveRoom(chat: ChatEntity) {
        val h = nativeHandle
        if (h == 0L) return
        scope.launch {
            MatrixBridge.leaveRoom(h, chat.jid)
            core.dao.updateChat(chat.copy(joined = false))
        }
    }

    override fun setSubject(chat: ChatEntity, subject: String) {
        val h = nativeHandle
        if (h == 0L) return
        scope.launch {
            MatrixBridge.sendStateEvent(h, chat.jid, "m.room.topic", "", gson.toJson(mapOf("topic" to subject)))
        }
    }

    override fun createGroup(chat: ChatEntity, name: String, preset: String, invitees: List<String>, description: String) {
        val h = nativeHandle
        if (h == 0L) return
        scope.launch {
            val encryptNew = accountOptionBool("encrypt_new_rooms", core.settings.bool("matrix.encrypt_new_rooms"))
            val req = gson.toJson(
                mapOf(
                    "name" to name,
                    "topic" to description,
                    "preset" to if (preset == "public") "public_chat" else "private_chat",
                    "invite" to invitees,
                    "encrypt" to (preset != "public" && encryptNew)
                )
            )
            MatrixBridge.createRoom(h, req)
        }
    }

    override fun invite(chat: ChatEntity, jid: String) {
        val h = nativeHandle
        if (h == 0L) return
        scope.launch { MatrixBridge.inviteUser(h, chat.jid, jid) }
    }

    override suspend fun loadDevices(jid: String) {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) return
        val raw = withContext(Dispatchers.IO) { MatrixBridge.queryDevices(h, jid) }
        val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull() ?: return
        val arr = obj.getAsJsonArray("devices") ?: return
        for (el in arr) {
            val d = el.asJsonObject
            core.dao.insertMatrixDevice(
                MatrixDeviceEntity(
                    accountId = account.id,
                    userId = jid,
                    deviceId = d.get("device_id")?.asString ?: continue,
                    displayName = d.get("display_name")?.asString ?: "",
                    curve25519Key = d.get("curve25519_key")?.asString ?: "",
                    ed25519Key = d.get("ed25519_key")?.asString ?: "",
                    trust = d.get("trust")?.asString ?: "unverified"
                )
            )
        }
    }

    override fun trustDevice(jid: String, deviceId: Long, fingerprint: String, trusted: Boolean, protocol: String) {}
    override fun forgetDevice(jid: String, deviceId: Long, protocol: String) {}
    override suspend fun removeOwnDevice(deviceId: Long, protocol: String): String = "Use Matrix Devices sheet to sign out a session."

    override suspend fun cleanUpDevices(): String {
        loadDevices(account.jid)
        return "Matrix device list refreshed."
    }

    override fun encryptionDiagnostics(): String =
        if (nativeHandle != 0L) MatrixBridge.encryptionDiagnostics(nativeHandle)
        else "${account.jid}: Matrix session not initialized"

    override fun startCall(chat: ChatEntity, video: Boolean) {
        call.start(chat, video)
    }

    fun enableRoomEncryption(roomId: String) {
        val h = nativeHandle
        if (h == 0L) return
        scope.launch {
            MatrixBridge.sendStateEvent(
                h,
                roomId,
                "m.room.encryption",
                "",
                """{"algorithm":"m.megolm.v1.aes-sha2"}"""
            )
            core.dao.chat(account.id, roomId)?.let {
                core.dao.setChatEncryption(it.id, "matrix_e2ee")
            }
        }
    }

    fun sendPollVote(roomId: String, pollEventId: String, answerId: String) {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) return
        scope.launch {
            val answersJson = gson.toJson(listOf(answerId))
            val raw = MatrixBridge.sendPollResponse(h, roomId, pollEventId, answersJson)
            val err = runCatching { gson.fromJson(raw, JsonObject::class.java)?.get("error")?.asString }.getOrNull()
            if (err.isNullOrBlank()) {
                core.dao.insertMatrixPollVote(
                    MatrixPollVoteEntity(
                        account.id,
                        roomId,
                        pollEventId,
                        account.jid,
                        answersJson,
                        System.currentTimeMillis()
                    )
                )
            }
        }
    }

    fun sendTimelineRoomEvent(roomId: String, eventType: String, contentJson: String) {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) return
        scope.launch {
            MatrixBridge.sendTimelineEvent(h, roomId, eventType, contentJson)
        }
    }

    suspend fun getRoomMembersInfo(roomId: String, chatId: Long = 0L): JsonObject? = withContext(Dispatchers.IO) {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) return@withContext null
        val raw = MatrixBridge.getRoomMembers(h, roomId)
        val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull() ?: return@withContext null
        if (obj.get("error")?.asString.isNullOrBlank()) {
            var anyChanged = false
            obj.getAsJsonArray("members")?.forEach { mEl ->
                val mObj = mEl.asJsonObject
                val uid = mObj.get("user_id")?.asString.orEmpty()
                val dn = mObj.get("display_name")?.asString.orEmpty()
                val av = mObj.get("avatar_url")?.asString.orEmpty()
                if (recordMemberProfile(uid, dn, av)) {
                    anyChanged = true
                }
            }
            if (anyChanged) {
                _memberProfilesVersion.update { it + 1 }
            }
            val targetChatId = if (chatId > 0L) chatId else (core.dao.chat(account.id, roomId)?.id ?: 0L)
            if (targetChatId > 0L) {
                backfillChatMemberNames(targetChatId)
            }
        }
        obj
    }

    suspend fun moderateRoomMember(roomId: String, userId: String, action: String, reason: String = ""): Result<Unit> =
        adminCall { h -> MatrixBridge.moderateMember(h, roomId, userId, action, reason) }.map { }

    fun startSasVerification(userId: String, deviceId: String) {
        val h = nativeHandle
        if (h == 0L) return
        scope.launch {
            val raw = MatrixBridge.startSasVerification(h, userId, deviceId)
            val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull() ?: return@launch
            val err = obj.get("error")?.asString
            if (!err.isNullOrBlank()) {
                _sasState.value = MatrixSasState("", userId, deviceId, phase = "ERROR", error = err)
                return@launch
            }
            val txId = obj.get("transaction_id")?.asString ?: return@launch
            val resolvedDev = obj.get("device_id")?.asString?.takeIf { it.isNotBlank() } ?: deviceId
            _sasState.value = MatrixSasState(txId, userId, resolvedDev, phase = "REQUESTED")
        }
    }

    fun confirmSasVerification(transactionId: String) {
        val h = nativeHandle
        if (h == 0L) return
        scope.launch {
            val raw = MatrixBridge.confirmSasVerification(h, transactionId)
            val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
            val err = obj?.get("error")?.asString
            val cur = _sasState.value
            if (!err.isNullOrBlank()) {
                _sasState.value = cur?.copy(phase = "ERROR", error = err)
                return@launch
            }
            val verified = obj?.get("verified")?.asBoolean == true
            val returnedPhase = obj?.get("phase")?.asString.orEmpty()
            val nextPhase = when {
                verified || returnedPhase == "VERIFIED" -> "DONE"
                returnedPhase == "STARTED" -> "STARTED"
                else -> "CONFIRMED"
            }
            _sasState.value = cur?.copy(phase = nextPhase, error = "")
            if (verified && cur != null) {
                loadDevices(cur.userId)
            }
        }
    }

    fun cancelSasVerification(transactionId: String) {
        val h = nativeHandle
        if (h != 0L && transactionId.isNotBlank()) scope.launch { MatrixBridge.cancelVerification(h, transactionId) }
        _sasState.value = null
    }

    fun clearSasState() {
        _sasState.value = null
    }

    private fun notifyIncomingVerification(userId: String, deviceId: String, txId: String) {
        runCatching {
            val ctx = core.context
            val intent = Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val notifId = 200_000 + (txId.hashCode() and 0x7fff)
            val pi = PendingIntent.getActivity(
                ctx,
                notifId,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val label = if (deviceId.isNotBlank()) "Device $deviceId ($userId)" else userId
            val builder = NotificationCompat.Builder(ctx, "messages")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("Matrix Verification Request")
                .setContentText("$label wants to verify your session — tap to review")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
            ctx.getSystemService(NotificationManager::class.java)?.notify(notifId, builder.build())
        }
    }

    suspend fun unlockRecoveryKey(keyOrPassphrase: String): Result<String> = withContext(Dispatchers.IO) {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) return@withContext Result.failure(IllegalStateException("Matrix not connected"))
        val raw = MatrixBridge.unlockRecoveryKey(h, keyOrPassphrase)
        val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
        val err = obj?.get("error")?.asString
        if (!err.isNullOrBlank()) return@withContext Result.failure(IllegalStateException(err))
        val crossSigned = obj?.get("cross_signed")?.asBoolean == true
        val restored = obj?.get("restored")?.asInt ?: 0
        if (crossSigned) {
            _needsRecoveryUnlock.value = false
        }
        val summary = if (crossSigned) {
            "Device cross-signed & verified ($restored room keys restored)"
        } else {
            "Backup unlocked ($restored room keys restored; cross-signing key not found in SSSS)"
        }
        Result.success(summary)
    }

    suspend fun setupRecoveryKey(passphrase: String = ""): Result<String> = withContext(Dispatchers.IO) {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) return@withContext Result.failure(IllegalStateException("Matrix not connected"))
        val raw = MatrixBridge.setupRecoveryKey(h, passphrase)
        val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
        val key = obj?.get("recovery_key")?.asString
        val err = obj?.get("error")?.asString
        if (!err.isNullOrBlank() || key.isNullOrBlank()) {
            Result.failure(IllegalStateException(err ?: "Failed to set up recovery key"))
        } else {
            Result.success(key)
        }
    }

    fun registerUnifiedPush(endpoint: String) {
        MatrixPushRegistrar.registerPusherForSession(nativeHandle, account.matrixDeviceId, endpoint)
    }

    suspend fun adminCall(block: (Long) -> String): Result<JsonObject> = withContext(Dispatchers.IO) {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) {
            return@withContext Result.failure(IllegalStateException("Matrix session not connected"))
        }
        val raw = block(h)
        val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
            ?: return@withContext Result.failure(IllegalStateException(raw.ifBlank { "Invalid response" }))
        val err = obj.get("error")?.asString
        if (!err.isNullOrBlank()) Result.failure(IllegalStateException(err)) else Result.success(obj)
    }

    suspend fun createMatrixRoomOrSpace(
        name: String,
        topic: String,
        isSpace: Boolean,
        isPublic: Boolean,
        localAlias: String,
        parentSpaceId: String?,
        invitees: List<String>
    ): Result<String> = withContext(Dispatchers.IO) {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) {
            return@withContext Result.failure(IllegalStateException("Matrix not connected"))
        }
        val aliasLocal = localAlias.trim().removePrefix("#").substringBefore(':')
        val encryptNew = accountOptionBool("encrypt_new_rooms", core.settings.bool("matrix.encrypt_new_rooms"))
        val req = mutableMapOf<String, Any>(
            "name" to name,
            "topic" to topic,
            "preset" to if (isPublic) "public_chat" else "private_chat",
            "invite" to invitees,
            "encrypt" to (!isPublic && !isSpace && encryptNew),
            "is_space" to isSpace
        )
        if (aliasLocal.isNotBlank()) req["room_alias_name"] = aliasLocal
        if (isSpace) req["room_type"] = "m.space"
        val raw = MatrixBridge.createRoom(h, gson.toJson(req))
        val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
        val err = obj?.get("error")?.asString
        val roomId = obj?.get("room_id")?.asString
        if (!err.isNullOrBlank() || roomId.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException(err ?: "Failed to create room"))
        }
        if (!parentSpaceId.isNullOrBlank()) {
            val via = gson.toJson(listOf(account.domain))
            MatrixBridge.addSpaceChild(h, parentSpaceId, roomId, via, false)
        }
        Result.success(roomId)
    }

    suspend fun addSpaceChild(spaceId: String, childRoomId: String, suggested: Boolean = false): Result<Unit> =
        adminCall { h ->
            MatrixBridge.addSpaceChild(h, spaceId, childRoomId, gson.toJson(listOf(account.domain)), suggested)
        }.map { }

    suspend fun removeSpaceChild(spaceId: String, childRoomId: String): Result<Unit> =
        adminCall { h -> MatrixBridge.removeSpaceChild(h, spaceId, childRoomId) }.map { }

    suspend fun getOrCreateSavedMessagesRoom(): Result<String> = withContext(Dispatchers.IO) {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) {
            return@withContext Result.failure(IllegalStateException("Matrix not connected"))
        }
        val raw = MatrixBridge.getOrCreateSavedMessagesRoom(h)
        val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
        val roomId = obj?.get("room_id")?.asString
        val err = obj?.get("error")?.asString
        if (!err.isNullOrBlank() || roomId.isNullOrBlank()) {
            Result.failure(IllegalStateException(err ?: "Could not open Saved Messages room"))
        } else {
            Result.success(roomId)
        }
    }

    suspend fun searchUserDirectory(query: String, limit: Int = 20): List<Triple<String, String, String>> =
        withContext(Dispatchers.IO) {
            val h = nativeHandle
            if (h == 0L || !MatrixBridge.isAvailable || query.isBlank()) return@withContext emptyList()
            val raw = MatrixBridge.searchUserDirectory(h, query, limit)
            val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull() ?: return@withContext emptyList()
            val arr = obj.getAsJsonArray("results") ?: return@withContext emptyList()
            arr.mapNotNull { el ->
                val o = el.asJsonObject
                val uid = o.get("user_id")?.asString ?: return@mapNotNull null
                val dname = o.get("display_name")?.asString ?: ""
                val avatar = o.get("avatar_url")?.asString ?: ""
                Triple(uid, dname, avatar)
            }
        }

    suspend fun listPublicRooms(server: String = "", search: String = "", limit: Int = 30): List<Triple<String, String, String>> =
        withContext(Dispatchers.IO) {
            val h = nativeHandle
            if (h == 0L || !MatrixBridge.isAvailable) return@withContext emptyList()
            val raw = MatrixBridge.listPublicRooms(h, server, search, limit)
            val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull() ?: return@withContext emptyList()
            val arr = obj.getAsJsonArray("chunk") ?: return@withContext emptyList()
            arr.mapNotNull { el ->
                val o = el.asJsonObject
                val rid = o.get("canonical_alias")?.asString?.takeIf { it.isNotBlank() }
                    ?: o.get("room_id")?.asString ?: return@mapNotNull null
                val name = o.get("name")?.asString ?: rid
                val topic = o.get("topic")?.asString ?: ""
                Triple(rid, name, topic)
            }
        }

    fun findExistingDmRoom(userId: String): String? =
        directPeersByRoom.entries.firstOrNull { it.value.equals(userId, ignoreCase = true) }?.key

    suspend fun joinRoomOrAlias(roomIdOrAlias: String): Result<String> =
        adminCall { h -> MatrixBridge.joinRoom(h, roomIdOrAlias) }
            .map { it.get("room_id")?.asString?.takeIf { s -> s.isNotBlank() } ?: roomIdOrAlias }

    suspend fun createDm(userId: String): Result<String> = withContext(Dispatchers.IO) {
        findExistingDmRoom(userId)?.let { return@withContext Result.success(it) }
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) {
            return@withContext Result.failure(IllegalStateException("Matrix not connected"))
        }
        val raw = MatrixBridge.createDm(h, userId)
        val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
        val roomId = obj?.get("room_id")?.asString
        val err = obj?.get("error")?.asString
        if (!err.isNullOrBlank() || roomId.isNullOrBlank()) {
            Result.failure(IllegalStateException(err ?: "Could not create DM"))
        } else {
            directPeersByRoom[roomId] = userId
            Result.success(roomId)
        }
    }

    suspend fun listOwnDevices(): Result<List<JsonObject>> =
        adminCall { h -> MatrixBridge.listDevices(h) }.map { obj ->
            obj.getAsJsonArray("devices")?.map { it.asJsonObject } ?: emptyList()
        }

    suspend fun renameDevice(deviceId: String, displayName: String): Result<Unit> =
        adminCall { h -> MatrixBridge.renameDevice(h, deviceId, displayName) }.map { }

    suspend fun deleteDevices(deviceIds: List<String>, password: String): Result<Unit> =
        adminCall { h -> MatrixBridge.deleteDevices(h, gson.toJson(deviceIds), password) }.map {
            deviceIds.forEach { dismissUnverifiedLoginAlert(it) }
        }

    suspend fun refreshUnverifiedLoginAlert() = withContext(Dispatchers.IO) {
        val h = nativeHandle
        if (h == 0L || !MatrixBridge.isAvailable) return@withContext
        val ownUid = account.jid
        if (ownUid.isBlank()) return@withContext
        val qRaw = MatrixBridge.queryDevices(h, ownUid)
        val qObj = runCatching { gson.fromJson(qRaw, JsonObject::class.java) }.getOrNull()
        val trustMap = mutableMapOf<String, String>()
        qObj?.getAsJsonArray("devices")?.forEach { el ->
            val d = el.asJsonObject
            val did = d.get("device_id")?.asString ?: return@forEach
            val trust = d.get("trust")?.asString ?: "unverified"
            trustMap[did] = trust
        }
        val ownDevices = listOwnDevices().getOrNull() ?: return@withContext
        val dismissedKey = "matrix.dismissed_login_devices.${account.id}"
        val dismissed = core.settings.string(dismissedKey, "")
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        val unverified = ownDevices.mapNotNull { d ->
            val did = d.get("device_id")?.asString?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (did == account.matrixDeviceId || did in dismissed) return@mapNotNull null
            val trust = trustMap[did] ?: "unverified"
            if (trust == "cross_signed" || trust == "verified") return@mapNotNull null
            val name = d.get("display_name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                .ifBlank { did }
            val ip = d.get("last_seen_ip")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            val ts = d.get("last_seen_ts")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
            MatrixUnverifiedDeviceAlert(
                accountId = account.id,
                userId = ownUid,
                deviceId = did,
                displayName = name,
                lastSeenIp = ip,
                lastSeenTs = ts,
                totalUnverified = 0
            )
        }.sortedByDescending { it.lastSeenTs }

        _unverifiedLoginAlert.value = unverified.firstOrNull()?.copy(totalUnverified = unverified.size)
    }

    fun dismissUnverifiedLoginAlert(deviceId: String) {
        val dismissedKey = "matrix.dismissed_login_devices.${account.id}"
        val current = core.settings.string(dismissedKey, "")
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableSet()
        if (current.add(deviceId)) {
            core.settings.set(dismissedKey, current.joinToString(","))
        }
        scope.launch { refreshUnverifiedLoginAlert() }
    }

    suspend fun logoutDevice(allDevices: Boolean = false): Result<Unit> =
        adminCall { h -> MatrixBridge.logoutDevice(h, allDevices) }.map { }

    suspend fun getIgnoredUsers(): Result<List<String>> =
        adminCall { h -> MatrixBridge.getIgnoredUsers(h) }.map { obj ->
            obj.getAsJsonArray("ignored_users")?.mapNotNull { it.asString } ?: emptyList()
        }

    suspend fun setIgnoredUsers(userIds: List<String>): Result<Unit> =
        adminCall { h -> MatrixBridge.setIgnoredUsers(h, gson.toJson(userIds)) }.map { }

    suspend fun changePassword(oldPassword: String, newPassword: String, logoutDevices: Boolean = false): Result<Unit> =
        adminCall { h -> MatrixBridge.changePassword(h, oldPassword, newPassword, logoutDevices) }.map { }

    suspend fun updateProfile(displayName: String, avatarFilePath: String = "", avatarMimeType: String = ""): Result<Unit> =
        adminCall { h -> MatrixBridge.updateProfile(h, displayName, avatarFilePath, avatarMimeType) }.map { }

    suspend fun exportRoomKeys(passphrase: String, destPath: String): Result<Unit> =
        adminCall { h -> MatrixBridge.exportRoomKeys(h, passphrase, destPath) }.map { }

    suspend fun importRoomKeys(passphrase: String, srcPath: String): Result<Int> =
        adminCall { h -> MatrixBridge.importRoomKeys(h, passphrase, srcPath) }.map { obj ->
            obj.get("imported")?.asInt ?: 0
        }

    suspend fun restoreKeyBackup(): Result<Int> =
        adminCall { h -> MatrixBridge.restoreKeyBackup(h) }.map { obj ->
            obj.get("restored")?.asInt ?: 0
        }

    // ---- Wave 1 Element Matrix Parity Wrappers ----
    suspend fun sendPollStart(
        roomId: String,
        question: String,
        answers: List<String>,
        kind: String = "disclosed",
        maxSelections: Int = 1
    ): Result<String> = adminCall { h ->
        MatrixBridge.sendPollStart(h, roomId, question, gson.toJson(answers), kind, maxSelections)
    }.map { it.get("event_id")?.asString ?: "" }

    suspend fun sendPollResponse(roomId: String, pollEventId: String, answerIds: List<String>): Result<String> =
        adminCall { h ->
            MatrixBridge.sendPollResponse(h, roomId, pollEventId, gson.toJson(answerIds))
        }.map { it.get("event_id")?.asString ?: "" }

    suspend fun sendPollEnd(roomId: String, pollEventId: String, text: String = "Poll ended"): Result<String> =
        adminCall { h -> MatrixBridge.sendPollEnd(h, roomId, pollEventId, text) }
            .map { it.get("event_id")?.asString ?: "" }

    suspend fun getThreads(roomId: String, fromToken: String = "", limit: Int = 50): Result<JsonObject> =
        adminCall { h -> MatrixBridge.getThreads(h, roomId, fromToken, limit) }

    suspend fun sendThreadReply(
        roomId: String,
        threadRootId: String,
        body: String,
        htmlBody: String = "",
        replyToEventId: String = ""
    ): Result<String> = adminCall { h ->
        MatrixBridge.sendThreadReply(h, roomId, threadRootId, body, htmlBody, replyToEventId)
    }.map { it.get("event_id")?.asString ?: "" }

    suspend fun sendThreadReadReceipt(roomId: String, threadId: String, eventId: String, receiptType: String = "m.read"): Result<Unit> =
        adminCall { h -> MatrixBridge.sendThreadReadReceipt(h, roomId, threadId, eventId, receiptType) }.map { }

    suspend fun setPinnedEvents(roomId: String, eventIds: List<String>): Result<Unit> =
        adminCall { h ->
            val json = gson.toJson(eventIds)
            MatrixBridge.setPinnedEvents(h, roomId, json)
        }.onSuccess {
            core.dao.setMatrixRoomPinnedEvents(account.id, roomId, gson.toJson(eventIds))
        }.map { }

    suspend fun updatePowerLevels(roomId: String, patchJson: String): Result<Unit> =
        adminCall { h -> MatrixBridge.updatePowerLevels(h, roomId, patchJson) }.map { }

    suspend fun setRoomAvatar(roomId: String, mxcUrl: String): Result<Unit> =
        adminCall { h -> MatrixBridge.setRoomAvatar(h, roomId, mxcUrl) }.map { }

    suspend fun setJoinRules(roomId: String, joinRule: String, allowJson: String = "[]"): Result<Unit> =
        adminCall { h -> MatrixBridge.setJoinRules(h, roomId, joinRule, allowJson) }.map { }

    suspend fun setHistoryVisibility(roomId: String, visibility: String): Result<Unit> =
        adminCall { h -> MatrixBridge.setHistoryVisibility(h, roomId, visibility) }.map { }

    suspend fun setGuestAccess(roomId: String, guestAccess: String): Result<Unit> =
        adminCall { h -> MatrixBridge.setGuestAccess(h, roomId, guestAccess) }.map { }

    suspend fun putRoomAlias(roomAlias: String, roomId: String): Result<Unit> =
        adminCall { h -> MatrixBridge.putRoomAlias(h, roomAlias, roomId) }.map { }

    suspend fun deleteRoomAlias(roomAlias: String): Result<Unit> =
        adminCall { h -> MatrixBridge.deleteRoomAlias(h, roomAlias) }.map { }

    suspend fun setCanonicalAndAltAliases(roomId: String, alias: String, altAliases: List<String>): Result<Unit> =
        adminCall { h -> MatrixBridge.setCanonicalAndAltAliases(h, roomId, alias, gson.toJson(altAliases)) }.map { }

    suspend fun setRoomDirectoryVisibility(roomId: String, visibility: String): Result<Unit> =
        adminCall { h -> MatrixBridge.setRoomDirectoryVisibility(h, roomId, visibility) }.map { }

    suspend fun getBannedMembers(roomId: String): Result<List<JsonObject>> =
        adminCall { h -> MatrixBridge.getBannedMembers(h, roomId) }.map { obj ->
            obj.getAsJsonArray("members")?.map { it.asJsonObject } ?: emptyList()
        }

    suspend fun getKnockingMembers(roomId: String): Result<List<JsonObject>> =
        adminCall { h -> MatrixBridge.getKnockingMembers(h, roomId) }.map { obj ->
            obj.getAsJsonArray("members")?.map { it.asJsonObject } ?: emptyList()
        }

    suspend fun setServerAcl(roomId: String, allow: List<String>, deny: List<String>, allowIpLiterals: Boolean = false): Result<Unit> =
        adminCall { h -> MatrixBridge.setServerAcl(h, roomId, gson.toJson(allow), gson.toJson(deny), allowIpLiterals) }.map { }

    suspend fun setRoomMemberProfile(roomId: String, userId: String, displayName: String, avatarUrl: String): Result<Unit> =
        adminCall { h -> MatrixBridge.setRoomMemberProfile(h, roomId, userId, displayName, avatarUrl) }.map { }

    suspend fun forgetRoom(roomId: String): Result<Unit> =
        adminCall { h -> MatrixBridge.forgetRoom(h, roomId) }.map { }

    suspend fun peekRoomState(roomId: String): Result<JsonObject> =
        adminCall { h -> MatrixBridge.peekRoomState(h, roomId) }

    suspend fun peekRoomMessages(roomId: String, fromToken: String = "", limit: Int = 50): Result<JsonObject> =
        adminCall { h -> MatrixBridge.peekRoomMessages(h, roomId, fromToken, "", "b", limit, "") }

    suspend fun getRelations(roomId: String, eventId: String, relType: String = "", fromToken: String = "", limit: Int = 50): Result<JsonObject> =
        adminCall { h -> MatrixBridge.getRelations(h, roomId, eventId, relType, fromToken, limit) }

    suspend fun getRoomEvent(roomId: String, eventId: String): Result<JsonObject> =
        adminCall { h -> MatrixBridge.getRoomEvent(h, roomId, eventId) }

    suspend fun getEventContext(roomId: String, eventId: String, limit: Int = 20): Result<JsonObject> =
        adminCall { h -> MatrixBridge.getEventContext(h, roomId, eventId, limit, "") }

    suspend fun timestampToEvent(roomId: String, tsMs: Long, dir: String = "f"): Result<JsonObject> =
        adminCall { h -> MatrixBridge.timestampToEvent(h, roomId, tsMs, dir) }

    suspend fun searchRoomEvents(searchTerm: String, filterJson: String = ""): Result<JsonObject> =
        adminCall { h -> MatrixBridge.searchRoomEvents(h, searchTerm, "[\"content.body\"]", filterJson, "recent", "") }

    suspend fun reportEvent(roomId: String, eventId: String, score: Int = -100, reason: String = ""): Result<Unit> =
        adminCall { h -> MatrixBridge.reportEvent(h, roomId, eventId, score, reason) }.map { }

    suspend fun sendSticker(roomId: String, body: String, mxcUrl: String, encryptedFileJson: String = "", infoJson: String = "{}"): Result<String> =
        adminCall { h -> MatrixBridge.sendSticker(h, roomId, body, mxcUrl, encryptedFileJson, infoJson) }
            .map { it.get("event_id")?.asString ?: "" }

    suspend fun sendLocation(roomId: String, body: String, lat: Double, lon: Double, uncertainty: Double = -1.0, description: String = ""): Result<String> =
        adminCall { h -> MatrixBridge.sendLocation(h, roomId, body, lat, lon, uncertainty, description, System.currentTimeMillis()) }
            .map { it.get("event_id")?.asString ?: "" }

    suspend fun previewUrl(url: String): Result<JsonObject> {
        val cached = urlPreviewTitleCache[url]
        if (cached != null) {
            return Result.success(JsonObject().apply {
                if (cached.isNotEmpty()) addProperty("og:title", cached)
            })
        }
        return adminCall { h -> MatrixBridge.previewUrl(h, url, System.currentTimeMillis()) }
            .onSuccess { obj ->
                val title = obj.get("og:title")?.asString?.trim().orEmpty()
                urlPreviewTitleCache[url] = title
            }
            .onFailure {
                urlPreviewTitleCache[url] = ""
            }
    }

    suspend fun putRoomTag(roomId: String, tag: String, order: Double = 0.5): Result<Unit> =
        adminCall { h -> MatrixBridge.putRoomTag(h, roomId, tag, order) }.map { }

    suspend fun deleteRoomTag(roomId: String, tag: String): Result<Unit> =
        adminCall { h -> MatrixBridge.deleteRoomTag(h, roomId, tag) }.map { }

    suspend fun setMarkedUnread(roomId: String, unread: Boolean): Result<Unit> =
        adminCall { h -> MatrixBridge.setMarkedUnread(h, roomId, unread) }
            .onSuccess { core.dao.setMatrixRoomMarkedUnread(account.id, roomId, unread) }
            .map { }

    suspend fun getPushRules(): Result<JsonObject> =
        adminCall { h -> MatrixBridge.getPushRules(h) }

    suspend fun setRoomNotificationLevel(roomId: String, level: String): Result<Unit> =
        adminCall { h -> MatrixBridge.setRoomNotificationLevel(h, roomId, level) }.map { }

    suspend fun setKeywordPushRule(keyword: String, notify: Boolean = true, highlight: Boolean = true): Result<Unit> =
        adminCall { h -> MatrixBridge.setKeywordPushRule(h, keyword, notify, highlight) }.map { }

    suspend fun deleteKeywordPushRule(keyword: String): Result<Unit> =
        adminCall { h -> MatrixBridge.deleteKeywordPushRule(h, keyword) }.map { }

    suspend fun getUserEmotes(): Result<JsonObject> =
        adminCall { h -> MatrixBridge.getUserEmotes(h) }

    suspend fun getRoomEmotes(roomId: String): Result<JsonObject> =
        adminCall { h -> MatrixBridge.getRoomEmotes(h, roomId, "") }

    suspend fun setRoomWidget(roomId: String, widgetJson: String, legacyType: Boolean = false): Result<Unit> =
        adminCall { h -> MatrixBridge.setRoomWidget(h, roomId, widgetJson, legacyType) }.map { }

    suspend fun removeRoomWidget(roomId: String, widgetId: String, legacyType: Boolean = false): Result<Unit> =
        adminCall { h -> MatrixBridge.removeRoomWidget(h, roomId, widgetId, legacyType) }.map { }

    suspend fun list3pids(): Result<List<JsonObject>> =
        adminCall { h -> MatrixBridge.list3pids(h) }.map { obj ->
            obj.getAsJsonArray("threepids")?.map { it.asJsonObject } ?: emptyList()
        }

    suspend fun requestEmailToken(clientSecret: String, email: String, sendAttempt: Int = 1): Result<String> =
        adminCall { h -> MatrixBridge.requestEmailToken(h, clientSecret, email, sendAttempt, "") }
            .map { it.get("sid")?.asString ?: "" }

    suspend fun add3pid(clientSecret: String, sid: String, authJson: String = ""): Result<Unit> =
        adminCall { h -> MatrixBridge.add3pid(h, clientSecret, sid, authJson) }.map { }

    suspend fun delete3pid(medium: String, address: String): Result<Unit> =
        adminCall { h -> MatrixBridge.delete3pid(h, medium, address) }.map { }

    suspend fun deactivateAccount(erase: Boolean = false, authJson: String = ""): Result<Unit> =
        adminCall { h -> MatrixBridge.deactivateAccount(h, erase, authJson) }.map { }

    suspend fun uploadRoomKeysToBackup(version: String = "", publicKeyB64: String = "", batchSize: Int = 50): Result<JsonObject> =
        adminCall { h -> MatrixBridge.uploadRoomKeysToBackup(h, version, publicKeyB64, batchSize) }

    suspend fun requestMissingSecrets(secretNames: List<String> = emptyList(), targetUserId: String = "", targetDeviceId: String = "*"): Result<Unit> =
        adminCall { h -> MatrixBridge.requestMissingSecrets(h, gson.toJson(secretNames), targetUserId, targetDeviceId) }.map { }

    suspend fun evaluateUserTrust(userId: String): Result<JsonObject> =
        adminCall { h -> MatrixBridge.evaluateUserTrust(h, userId, "", "", "", "") }
}
