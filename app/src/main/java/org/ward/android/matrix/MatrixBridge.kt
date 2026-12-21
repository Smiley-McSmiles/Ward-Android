package org.ward.android.matrix

import android.util.Log

/**
 * JNI bridge to the shared Rust `ward-matrix` crate (`libward_matrix_jni.so`).
 *
 * Gracefully degrades when the native library is not yet bundled (e.g. JVM unit tests
 * or intermediate builds before `cargo-ndk` produces the `.so` artifacts).
 */
object MatrixBridge {
    private const val TAG = "MatrixBridge"

    @Volatile
    var isAvailable: Boolean = false
        private set

    init {
        try {
            System.loadLibrary("ward_matrix_jni")
            isAvailable = true
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "libward_matrix_jni.so not loaded: ${e.message}")
            isAvailable = false
        }
    }

    fun createClient(configJson: String): Long =
        if (isAvailable) nativeCreateClient(configJson) else 0L

    fun destroyClient(handle: Long) {
        if (isAvailable && handle != 0L) nativeDestroyClient(handle)
    }

    fun discoverServer(serverName: String): String =
        if (isAvailable) nativeDiscoverServer(serverName)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun loginPassword(handle: Long, username: String, password: String): String =
        if (isAvailable && handle != 0L) nativeLoginPassword(handle, username, password)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun startOidcAuth(handle: Long, redirectUri: String): String =
        if (isAvailable && handle != 0L) nativeStartOidcAuth(handle, redirectUri)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun finishOidcAuth(handle: Long, callbackUrl: String, state: String, codeVerifier: String): String =
        if (isAvailable && handle != 0L) nativeFinishOidcAuth(handle, callbackUrl, state, codeVerifier)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun syncOnce(handle: Long, sinceToken: String, timeoutMs: Long = 30_000L): String =
        if (isAvailable && handle != 0L) nativeSyncOnce(handle, sinceToken, timeoutMs)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun backfillRoom(handle: Long, roomId: String, fromToken: String, limit: Int = 50): String =
        if (isAvailable && handle != 0L) nativeBackfillRoom(handle, roomId, fromToken, limit)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun sendMessage(
        handle: Long,
        roomId: String,
        body: String,
        htmlBody: String = "",
        replyToEventId: String = "",
        threadRootId: String = "",
        msgType: String = "m.text"
    ): String =
        if (isAvailable && handle != 0L)
            nativeSendMessage(handle, roomId, body, htmlBody, replyToEventId, threadRootId, msgType)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun sendEdit(handle: Long, roomId: String, targetEventId: String, newBody: String, newHtmlBody: String = ""): String =
        if (isAvailable && handle != 0L) nativeSendEdit(handle, roomId, targetEventId, newBody, newHtmlBody)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun sendReaction(handle: Long, roomId: String, targetEventId: String, emoji: String): String =
        if (isAvailable && handle != 0L) nativeSendReaction(handle, roomId, targetEventId, emoji)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun redactEvent(handle: Long, roomId: String, targetEventId: String, reason: String = ""): String =
        if (isAvailable && handle != 0L) nativeRedactEvent(handle, roomId, targetEventId, reason)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun sendTyping(handle: Long, roomId: String, typing: Boolean, timeoutMs: Long = 20_000L): String =
        if (isAvailable && handle != 0L) nativeSendTyping(handle, roomId, typing, timeoutMs)
        else "{}"

    fun sendReadReceipt(handle: Long, roomId: String, eventId: String): String =
        if (isAvailable && handle != 0L) nativeSendReadReceipt(handle, roomId, eventId)
        else "{}"

    fun uploadMedia(handle: Long, filePath: String, mimeType: String, filename: String, encrypt: Boolean): String =
        if (isAvailable && handle != 0L) nativeUploadMedia(handle, filePath, mimeType, filename, encrypt)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun downloadMedia(handle: Long, mxcUrl: String, destPath: String, encryptedFileJson: String = ""): String =
        if (isAvailable && handle != 0L) nativeDownloadMedia(handle, mxcUrl, destPath, encryptedFileJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun joinRoom(handle: Long, roomIdOrAlias: String): String =
        if (isAvailable && handle != 0L) nativeJoinRoom(handle, roomIdOrAlias)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun leaveRoom(handle: Long, roomId: String): String =
        if (isAvailable && handle != 0L) nativeLeaveRoom(handle, roomId)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun createRoom(handle: Long, requestJson: String): String =
        if (isAvailable && handle != 0L) nativeCreateRoom(handle, requestJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun inviteUser(handle: Long, roomId: String, userId: String): String =
        if (isAvailable && handle != 0L) nativeInviteUser(handle, roomId, userId)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun queryDevices(handle: Long, userId: String): String =
        if (isAvailable && handle != 0L) nativeQueryDevices(handle, userId)
        else """{"devices":[]}"""

    fun startSasVerification(handle: Long, userId: String, deviceId: String): String =
        if (isAvailable && handle != 0L) nativeStartSasVerification(handle, userId, deviceId)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun confirmSasVerification(handle: Long, transactionId: String): String =
        if (isAvailable && handle != 0L) nativeConfirmSasVerification(handle, transactionId)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun cancelVerification(handle: Long, transactionId: String, reason: String = "m.user"): String =
        if (isAvailable && handle != 0L) nativeCancelVerification(handle, transactionId, reason)
        else "{}"

    fun unlockRecoveryKey(handle: Long, recoveryKeyOrPassphrase: String): String =
        if (isAvailable && handle != 0L) nativeUnlockRecoveryKey(handle, recoveryKeyOrPassphrase)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun setupRecoveryKey(handle: Long, passphrase: String = ""): String =
        if (isAvailable && handle != 0L) nativeSetupRecoveryKey(handle, passphrase)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun restoreKeyBackup(handle: Long): String =
        if (isAvailable && handle != 0L) nativeRestoreKeyBackup(handle)
        else """{"restored":0}"""

    fun exportRoomKeys(handle: Long, passphrase: String, destPath: String): String =
        if (isAvailable && handle != 0L) nativeExportRoomKeys(handle, passphrase, destPath)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun importRoomKeys(handle: Long, passphrase: String, srcPath: String): String =
        if (isAvailable && handle != 0L) nativeImportRoomKeys(handle, passphrase, srcPath)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun setPusher(handle: Long, pusherJson: String): String =
        if (isAvailable && handle != 0L) nativeSetPusher(handle, pusherJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun getTurnServer(handle: Long): String =
        if (isAvailable && handle != 0L) nativeGetTurnServer(handle)
        else """{"uris":[]}"""

    fun sendToDevice(handle: Long, eventType: String, messagesJson: String): String =
        if (isAvailable && handle != 0L) nativeSendToDevice(handle, eventType, messagesJson)
        else "{}"

    fun sendStateEvent(handle: Long, roomId: String, eventType: String, stateKey: String, contentJson: String): String =
        if (isAvailable && handle != 0L) nativeSendStateEvent(handle, roomId, eventType, stateKey, contentJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun getLivekitToken(handle: Long, roomId: String, serviceUrl: String): String =
        if (isAvailable && handle != 0L) nativeGetLivekitToken(handle, roomId, serviceUrl)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun encryptionDiagnostics(handle: Long): String =
        if (isAvailable && handle != 0L) nativeEncryptionDiagnostics(handle)
        else "Matrix native engine (libward_matrix_jni.so) not loaded."

    // ---- Matrix Server Admin & Account/Space/Directory Helpers ----
    fun adminDetectCapabilities(handle: Long): String =
        if (isAvailable && handle != 0L) nativeAdminDetectCapabilities(handle)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminListRegistrationTokens(handle: Long, validOnly: Boolean = false): String =
        if (isAvailable && handle != 0L) nativeAdminListRegistrationTokens(handle, validOnly)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminCreateRegistrationToken(handle: Long, requestJson: String): String =
        if (isAvailable && handle != 0L) nativeAdminCreateRegistrationToken(handle, requestJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminDeleteRegistrationToken(handle: Long, token: String): String =
        if (isAvailable && handle != 0L) nativeAdminDeleteRegistrationToken(handle, token)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminListUsers(handle: Long, search: String = "", limit: Int = 50, from: String = ""): String =
        if (isAvailable && handle != 0L) nativeAdminListUsers(handle, search, limit, from)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminWhoisUser(handle: Long, userId: String): String =
        if (isAvailable && handle != 0L) nativeAdminWhoisUser(handle, userId)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminUpsertUser(handle: Long, userId: String, requestJson: String): String =
        if (isAvailable && handle != 0L) nativeAdminUpsertUser(handle, userId, requestJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminDeactivateUser(handle: Long, userId: String, erase: Boolean = false): String =
        if (isAvailable && handle != 0L) nativeAdminDeactivateUser(handle, userId, erase)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminResetPassword(handle: Long, userId: String, newPassword: String, logoutDevices: Boolean = true): String =
        if (isAvailable && handle != 0L) nativeAdminResetPassword(handle, userId, newPassword, logoutDevices)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminListRooms(handle: Long, search: String = "", limit: Int = 50, from: String = ""): String =
        if (isAvailable && handle != 0L) nativeAdminListRooms(handle, search, limit, from)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminDeleteRoom(handle: Long, roomId: String, requestJson: String): String =
        if (isAvailable && handle != 0L) nativeAdminDeleteRoom(handle, roomId, requestJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminMakeRoomAdmin(handle: Long, roomId: String, userId: String): String =
        if (isAvailable && handle != 0L) nativeAdminMakeRoomAdmin(handle, roomId, userId)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminSendServerNotice(handle: Long, userId: String, body: String): String =
        if (isAvailable && handle != 0L) nativeAdminSendServerNotice(handle, userId, body)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminPurgeMediaCache(handle: Long, beforeTsMs: Long): String =
        if (isAvailable && handle != 0L) nativeAdminPurgeMediaCache(handle, beforeTsMs)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminListFederationDestinations(handle: Long, limit: Int = 50, from: String = ""): String =
        if (isAvailable && handle != 0L) nativeAdminListFederationDestinations(handle, limit, from)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun adminSendRoomCommand(handle: Long, adminRoomId: String, command: String): String =
        if (isAvailable && handle != 0L) nativeAdminSendRoomCommand(handle, adminRoomId, command)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun listDevices(handle: Long): String =
        if (isAvailable && handle != 0L) nativeListDevices(handle)
        else """{"devices":[]}"""

    fun renameDevice(handle: Long, deviceId: String, displayName: String): String =
        if (isAvailable && handle != 0L) nativeRenameDevice(handle, deviceId, displayName)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun deleteDevices(handle: Long, deviceIdsJson: String, password: String): String =
        if (isAvailable && handle != 0L) nativeDeleteDevices(handle, deviceIdsJson, password)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun getIgnoredUsers(handle: Long): String =
        if (isAvailable && handle != 0L) nativeGetIgnoredUsers(handle)
        else """{"ignored_users":[]}"""

    fun setIgnoredUsers(handle: Long, userIdsJson: String): String =
        if (isAvailable && handle != 0L) nativeSetIgnoredUsers(handle, userIdsJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun addSpaceChild(handle: Long, spaceId: String, childRoomId: String, viaServersJson: String = "[]", suggested: Boolean = false): String =
        if (isAvailable && handle != 0L) nativeAddSpaceChild(handle, spaceId, childRoomId, viaServersJson, suggested)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun removeSpaceChild(handle: Long, spaceId: String, childRoomId: String): String =
        if (isAvailable && handle != 0L) nativeRemoveSpaceChild(handle, spaceId, childRoomId)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun changePassword(handle: Long, oldPassword: String, newPassword: String, logoutDevices: Boolean = false): String =
        if (isAvailable && handle != 0L) nativeChangePassword(handle, oldPassword, newPassword, logoutDevices)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun updateProfile(handle: Long, displayName: String, avatarFilePath: String = "", avatarMimeType: String = ""): String =
        if (isAvailable && handle != 0L) nativeUpdateProfile(handle, displayName, avatarFilePath, avatarMimeType)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun getOrCreateSavedMessagesRoom(handle: Long): String =
        if (isAvailable && handle != 0L) nativeGetOrCreateSavedMessagesRoom(handle)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun logoutDevice(handle: Long, allDevices: Boolean = false): String =
        if (isAvailable && handle != 0L) nativeLogoutDevice(handle, allDevices)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun searchUserDirectory(handle: Long, query: String, limit: Int = 20): String =
        if (isAvailable && handle != 0L) nativeSearchUserDirectory(handle, query, limit)
        else """{"results":[]}"""

    fun listPublicRooms(handle: Long, server: String = "", search: String = "", limit: Int = 30): String =
        if (isAvailable && handle != 0L) nativeListPublicRooms(handle, server, search, limit)
        else """{"chunk":[]}"""

    fun createDm(handle: Long, userId: String): String =
        if (isAvailable && handle != 0L) nativeCreateDm(handle, userId)
        else """{"error":"Native Matrix engine not loaded"}"""

    // ---- Wave 1 Element Matrix Parity: Polls, Threads, Pinned ----
    fun sendPollStart(
        handle: Long,
        roomId: String,
        question: String,
        answersJson: String,
        kind: String = "disclosed",
        maxSelections: Int = 1
    ): String =
        if (isAvailable && handle != 0L) nativeSendPollStart(handle, roomId, question, answersJson, kind, maxSelections)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun sendPollResponse(handle: Long, roomId: String, pollEventId: String, answerIdsJson: String): String =
        if (isAvailable && handle != 0L) nativeSendPollResponse(handle, roomId, pollEventId, answerIdsJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun sendPollEnd(handle: Long, roomId: String, pollEventId: String, text: String = "Poll ended"): String =
        if (isAvailable && handle != 0L) nativeSendPollEnd(handle, roomId, pollEventId, text)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun getThreads(handle: Long, roomId: String, fromToken: String = "", limit: Int = 50): String =
        if (isAvailable && handle != 0L) nativeGetThreads(handle, roomId, fromToken, limit)
        else """{"chunk":[]}"""

    fun sendThreadReply(
        handle: Long,
        roomId: String,
        threadRootId: String,
        body: String,
        htmlBody: String = "",
        replyToEventId: String = ""
    ): String =
        if (isAvailable && handle != 0L) nativeSendThreadReply(handle, roomId, threadRootId, body, htmlBody, replyToEventId)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun sendThreadReadReceipt(
        handle: Long,
        roomId: String,
        threadId: String,
        eventId: String,
        receiptType: String = "m.read"
    ): String =
        if (isAvailable && handle != 0L) nativeSendThreadReadReceipt(handle, roomId, threadId, eventId, receiptType)
        else "{}"

    fun setPinnedEvents(handle: Long, roomId: String, eventIdsJson: String): String =
        if (isAvailable && handle != 0L) nativeSetPinnedEvents(handle, roomId, eventIdsJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    // ---- Wave 1 Element Matrix Parity: Room Settings & Moderation ----
    fun updatePowerLevels(handle: Long, roomId: String, patchJson: String): String =
        if (isAvailable && handle != 0L) nativeUpdatePowerLevels(handle, roomId, patchJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun setRoomAvatar(handle: Long, roomId: String, mxcUrl: String = ""): String =
        if (isAvailable && handle != 0L) nativeSetRoomAvatar(handle, roomId, mxcUrl)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun setJoinRules(handle: Long, roomId: String, joinRule: String, allowJson: String = "[]"): String =
        if (isAvailable && handle != 0L) nativeSetJoinRules(handle, roomId, joinRule, allowJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun setHistoryVisibility(handle: Long, roomId: String, visibility: String): String =
        if (isAvailable && handle != 0L) nativeSetHistoryVisibility(handle, roomId, visibility)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun setGuestAccess(handle: Long, roomId: String, guestAccess: String): String =
        if (isAvailable && handle != 0L) nativeSetGuestAccess(handle, roomId, guestAccess)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun putRoomAlias(handle: Long, roomAlias: String, roomId: String): String =
        if (isAvailable && handle != 0L) nativePutRoomAlias(handle, roomAlias, roomId)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun deleteRoomAlias(handle: Long, roomAlias: String): String =
        if (isAvailable && handle != 0L) nativeDeleteRoomAlias(handle, roomAlias)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun setCanonicalAndAltAliases(
        handle: Long,
        roomId: String,
        alias: String = "",
        altAliasesJson: String = "[]"
    ): String =
        if (isAvailable && handle != 0L) nativeSetCanonicalAndAltAliases(handle, roomId, alias, altAliasesJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun setRoomDirectoryVisibility(handle: Long, roomId: String, visibility: String): String =
        if (isAvailable && handle != 0L) nativeSetRoomDirectoryVisibility(handle, roomId, visibility)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun getBannedMembers(handle: Long, roomId: String): String =
        if (isAvailable && handle != 0L) nativeGetBannedMembers(handle, roomId)
        else """{"members":[]}"""

    fun getKnockingMembers(handle: Long, roomId: String): String =
        if (isAvailable && handle != 0L) nativeGetKnockingMembers(handle, roomId)
        else """{"members":[]}"""

    fun setServerAcl(
        handle: Long,
        roomId: String,
        allowJson: String,
        denyJson: String,
        allowIpLiterals: Boolean = false
    ): String =
        if (isAvailable && handle != 0L) nativeSetServerAcl(handle, roomId, allowJson, denyJson, allowIpLiterals)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun setRoomMemberProfile(
        handle: Long,
        roomId: String,
        userId: String,
        displayName: String = "",
        avatarUrl: String = ""
    ): String =
        if (isAvailable && handle != 0L) nativeSetRoomMemberProfile(handle, roomId, userId, displayName, avatarUrl)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun forgetRoom(handle: Long, roomId: String): String =
        if (isAvailable && handle != 0L) nativeForgetRoom(handle, roomId)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun peekRoomState(handle: Long, roomId: String): String =
        if (isAvailable && handle != 0L) nativePeekRoomState(handle, roomId)
        else """{"state":[]}"""

    fun peekRoomMessages(
        handle: Long,
        roomId: String,
        fromToken: String = "",
        toToken: String = "",
        dir: String = "b",
        limit: Int = 50,
        filterJson: String = ""
    ): String =
        if (isAvailable && handle != 0L) nativePeekRoomMessages(handle, roomId, fromToken, toToken, dir, limit, filterJson)
        else """{"chunk":[]}"""

    // ---- Wave 1 Element Matrix Parity: Messaging & Discovery ----
    fun getRelations(
        handle: Long,
        roomId: String,
        eventId: String,
        relType: String = "",
        fromToken: String = "",
        limit: Int = 50
    ): String =
        if (isAvailable && handle != 0L) nativeGetRelations(handle, roomId, eventId, relType, fromToken, limit)
        else """{"chunk":[]}"""

    fun getRoomEvent(handle: Long, roomId: String, eventId: String): String =
        if (isAvailable && handle != 0L) nativeGetRoomEvent(handle, roomId, eventId)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun getEventContext(
        handle: Long,
        roomId: String,
        eventId: String,
        limit: Int = 20,
        filterJson: String = ""
    ): String =
        if (isAvailable && handle != 0L) nativeGetEventContext(handle, roomId, eventId, limit, filterJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun timestampToEvent(handle: Long, roomId: String, tsMs: Long, dir: String = "f"): String =
        if (isAvailable && handle != 0L) nativeTimestampToEvent(handle, roomId, tsMs, dir)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun searchRoomEvents(
        handle: Long,
        searchTerm: String,
        keysJson: String = "[]",
        filterJson: String = "",
        orderBy: String = "",
        nextBatch: String = ""
    ): String =
        if (isAvailable && handle != 0L) nativeSearchRoomEvents(handle, searchTerm, keysJson, filterJson, orderBy, nextBatch)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun reportEvent(handle: Long, roomId: String, eventId: String, score: Int = -100, reason: String = ""): String =
        if (isAvailable && handle != 0L) nativeReportEvent(handle, roomId, eventId, score, reason)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun sendSticker(
        handle: Long,
        roomId: String,
        body: String,
        mxcUrl: String,
        encryptedFileJson: String = "",
        infoJson: String = "{}"
    ): String =
        if (isAvailable && handle != 0L) nativeSendSticker(handle, roomId, body, mxcUrl, encryptedFileJson, infoJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun sendLocation(
        handle: Long,
        roomId: String,
        body: String,
        lat: Double,
        lon: Double,
        uncertainty: Double = -1.0,
        description: String = "",
        tsMs: Long = 0L
    ): String =
        if (isAvailable && handle != 0L) nativeSendLocation(handle, roomId, body, lat, lon, uncertainty, description, tsMs)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun previewUrl(handle: Long, url: String, tsMs: Long = 0L): String =
        if (isAvailable && handle != 0L) nativePreviewUrl(handle, url, tsMs)
        else """{"error":"Native Matrix engine not loaded"}"""

    // ---- Wave 1 Element Matrix Parity: Account Data, Push, Emotes, Widgets ----
    fun putRoomTag(handle: Long, roomId: String, tag: String, order: Double = -1.0): String =
        if (isAvailable && handle != 0L) nativePutRoomTag(handle, roomId, tag, order)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun deleteRoomTag(handle: Long, roomId: String, tag: String): String =
        if (isAvailable && handle != 0L) nativeDeleteRoomTag(handle, roomId, tag)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun setMarkedUnread(handle: Long, roomId: String, unread: Boolean): String =
        if (isAvailable && handle != 0L) nativeSetMarkedUnread(handle, roomId, unread)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun getPushRules(handle: Long): String =
        if (isAvailable && handle != 0L) nativeGetPushRules(handle)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun setRoomNotificationLevel(handle: Long, roomId: String, level: String): String =
        if (isAvailable && handle != 0L) nativeSetRoomNotificationLevel(handle, roomId, level)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun setKeywordPushRule(handle: Long, keyword: String, notify: Boolean = true, highlight: Boolean = true): String =
        if (isAvailable && handle != 0L) nativeSetKeywordPushRule(handle, keyword, notify, highlight)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun deleteKeywordPushRule(handle: Long, keyword: String): String =
        if (isAvailable && handle != 0L) nativeDeleteKeywordPushRule(handle, keyword)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun getUserEmotes(handle: Long): String =
        if (isAvailable && handle != 0L) nativeGetUserEmotes(handle)
        else """{"images":{}}"""

    fun getRoomEmotes(handle: Long, roomId: String, stateKey: String = ""): String =
        if (isAvailable && handle != 0L) nativeGetRoomEmotes(handle, roomId, stateKey)
        else """{"images":{}}"""

    fun setRoomWidget(handle: Long, roomId: String, widgetJson: String, legacyType: Boolean = false): String =
        if (isAvailable && handle != 0L) nativeSetRoomWidget(handle, roomId, widgetJson, legacyType)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun removeRoomWidget(handle: Long, roomId: String, widgetId: String, legacyType: Boolean = false): String =
        if (isAvailable && handle != 0L) nativeRemoveRoomWidget(handle, roomId, widgetId, legacyType)
        else """{"error":"Native Matrix engine not loaded"}"""

    // ---- Wave 1 Element Matrix Parity: Auth & E2EE ----
    fun list3pids(handle: Long): String =
        if (isAvailable && handle != 0L) nativeList3pids(handle)
        else """{"threepids":[]}"""

    fun requestEmailToken(
        handle: Long,
        clientSecret: String,
        email: String,
        sendAttempt: Int,
        nextLink: String = ""
    ): String =
        if (isAvailable && handle != 0L) nativeRequestEmailToken(handle, clientSecret, email, sendAttempt, nextLink)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun add3pid(handle: Long, clientSecret: String, sid: String, authJson: String = ""): String =
        if (isAvailable && handle != 0L) nativeAdd3pid(handle, clientSecret, sid, authJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun delete3pid(handle: Long, medium: String, address: String): String =
        if (isAvailable && handle != 0L) nativeDelete3pid(handle, medium, address)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun deactivateAccount(handle: Long, erase: Boolean = false, authJson: String = ""): String =
        if (isAvailable && handle != 0L) nativeDeactivateAccount(handle, erase, authJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun refreshAccessToken(handle: Long, refreshToken: String = ""): String =
        if (isAvailable && handle != 0L) nativeRefreshAccessToken(handle, refreshToken)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun uploadRoomKeysToBackup(
        handle: Long,
        version: String = "",
        publicKeyB64: String = "",
        batchSize: Int = 50
    ): String =
        if (isAvailable && handle != 0L) nativeUploadRoomKeysToBackup(handle, version, publicKeyB64, batchSize)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun requestMissingSecrets(
        handle: Long,
        secretNamesJson: String = "[]",
        targetUserId: String = "",
        targetDeviceId: String = "*"
    ): String =
        if (isAvailable && handle != 0L) nativeRequestMissingSecrets(handle, secretNamesJson, targetUserId, targetDeviceId)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun evaluateUserTrust(
        handle: Long,
        userId: String,
        currentMasterKey: String = "",
        pinnedMasterKey: String = "",
        masterKeyJson: String = "",
        ourUskPub: String = ""
    ): String =
        if (isAvailable && handle != 0L) nativeEvaluateUserTrust(handle, userId, currentMasterKey, pinnedMasterKey, masterKeyJson, ourUskPub)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun sendTimelineEvent(handle: Long, roomId: String, eventType: String, contentJson: String): String =
        if (isAvailable && handle != 0L) nativeSendTimelineEvent(handle, roomId, eventType, contentJson)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun sendMediaMessage(
        handle: Long,
        roomId: String,
        filePath: String,
        mimeType: String,
        filename: String,
        caption: String = "",
        encrypt: Boolean
    ): String =
        if (isAvailable && handle != 0L) nativeSendMediaMessage(handle, roomId, filePath, mimeType, filename, caption, encrypt)
        else """{"error":"Native Matrix engine not loaded"}"""

    fun sendReadReceiptWithType(handle: Long, roomId: String, eventId: String, receiptType: String = "m.read"): String =
        if (isAvailable && handle != 0L) nativeSendReadReceiptWithType(handle, roomId, eventId, receiptType)
        else "{}"

    fun getRoomMembers(handle: Long, roomId: String): String =
        if (isAvailable && handle != 0L) nativeGetRoomMembers(handle, roomId)
        else """{"members":[]}"""

    fun moderateMember(handle: Long, roomId: String, userId: String, action: String, reason: String = ""): String =
        if (isAvailable && handle != 0L) nativeModerateMember(handle, roomId, userId, action, reason)
        else """{"error":"Native Matrix engine not loaded"}"""

    // ---- JNI External Declarations ----
    @JvmStatic private external fun nativeCreateClient(configJson: String): Long
    @JvmStatic private external fun nativeDestroyClient(handle: Long)
    @JvmStatic private external fun nativeDiscoverServer(serverName: String): String
    @JvmStatic private external fun nativeLoginPassword(handle: Long, username: String, password: String): String
    @JvmStatic private external fun nativeStartOidcAuth(handle: Long, redirectUri: String): String
    @JvmStatic private external fun nativeFinishOidcAuth(handle: Long, callbackUrl: String, state: String, codeVerifier: String): String
    @JvmStatic private external fun nativeSyncOnce(handle: Long, sinceToken: String, timeoutMs: Long): String
    @JvmStatic private external fun nativeBackfillRoom(handle: Long, roomId: String, fromToken: String, limit: Int): String
    @JvmStatic private external fun nativeSendMessage(handle: Long, roomId: String, body: String, htmlBody: String, replyToEventId: String, threadRootId: String, msgType: String): String
    @JvmStatic private external fun nativeSendEdit(handle: Long, roomId: String, targetEventId: String, newBody: String, newHtmlBody: String): String
    @JvmStatic private external fun nativeSendReaction(handle: Long, roomId: String, targetEventId: String, emoji: String): String
    @JvmStatic private external fun nativeRedactEvent(handle: Long, roomId: String, targetEventId: String, reason: String): String
    @JvmStatic private external fun nativeSendTyping(handle: Long, roomId: String, typing: Boolean, timeoutMs: Long): String
    @JvmStatic private external fun nativeSendReadReceipt(handle: Long, roomId: String, eventId: String): String
    @JvmStatic private external fun nativeUploadMedia(handle: Long, filePath: String, mimeType: String, filename: String, encrypt: Boolean): String
    @JvmStatic private external fun nativeDownloadMedia(handle: Long, mxcUrl: String, destPath: String, encryptedFileJson: String): String
    @JvmStatic private external fun nativeJoinRoom(handle: Long, roomIdOrAlias: String): String
    @JvmStatic private external fun nativeLeaveRoom(handle: Long, roomId: String): String
    @JvmStatic private external fun nativeCreateRoom(handle: Long, requestJson: String): String
    @JvmStatic private external fun nativeInviteUser(handle: Long, roomId: String, userId: String): String
    @JvmStatic private external fun nativeQueryDevices(handle: Long, userId: String): String
    @JvmStatic private external fun nativeStartSasVerification(handle: Long, userId: String, deviceId: String): String
    @JvmStatic private external fun nativeConfirmSasVerification(handle: Long, transactionId: String): String
    @JvmStatic private external fun nativeCancelVerification(handle: Long, transactionId: String, reason: String): String
    @JvmStatic private external fun nativeUnlockRecoveryKey(handle: Long, recoveryKeyOrPassphrase: String): String
    @JvmStatic private external fun nativeSetupRecoveryKey(handle: Long, passphrase: String): String
    @JvmStatic private external fun nativeRestoreKeyBackup(handle: Long): String
    @JvmStatic private external fun nativeExportRoomKeys(handle: Long, passphrase: String, destPath: String): String
    @JvmStatic private external fun nativeImportRoomKeys(handle: Long, passphrase: String, srcPath: String): String
    @JvmStatic private external fun nativeSetPusher(handle: Long, pusherJson: String): String
    @JvmStatic private external fun nativeGetTurnServer(handle: Long): String
    @JvmStatic private external fun nativeSendToDevice(handle: Long, eventType: String, messagesJson: String): String
    @JvmStatic private external fun nativeSendStateEvent(handle: Long, roomId: String, eventType: String, stateKey: String, contentJson: String): String
    @JvmStatic private external fun nativeGetLivekitToken(handle: Long, roomId: String, serviceUrl: String): String
    @JvmStatic private external fun nativeEncryptionDiagnostics(handle: Long): String
    @JvmStatic private external fun nativeAdminDetectCapabilities(handle: Long): String
    @JvmStatic private external fun nativeAdminListRegistrationTokens(handle: Long, validOnly: Boolean): String
    @JvmStatic private external fun nativeAdminCreateRegistrationToken(handle: Long, requestJson: String): String
    @JvmStatic private external fun nativeAdminDeleteRegistrationToken(handle: Long, token: String): String
    @JvmStatic private external fun nativeAdminListUsers(handle: Long, search: String, limit: Int, from: String): String
    @JvmStatic private external fun nativeAdminWhoisUser(handle: Long, userId: String): String
    @JvmStatic private external fun nativeAdminUpsertUser(handle: Long, userId: String, requestJson: String): String
    @JvmStatic private external fun nativeAdminDeactivateUser(handle: Long, userId: String, erase: Boolean): String
    @JvmStatic private external fun nativeAdminResetPassword(handle: Long, userId: String, newPassword: String, logoutDevices: Boolean): String
    @JvmStatic private external fun nativeAdminListRooms(handle: Long, search: String, limit: Int, from: String): String
    @JvmStatic private external fun nativeAdminDeleteRoom(handle: Long, roomId: String, requestJson: String): String
    @JvmStatic private external fun nativeAdminMakeRoomAdmin(handle: Long, roomId: String, userId: String): String
    @JvmStatic private external fun nativeAdminSendServerNotice(handle: Long, userId: String, body: String): String
    @JvmStatic private external fun nativeAdminPurgeMediaCache(handle: Long, beforeTsMs: Long): String
    @JvmStatic private external fun nativeAdminListFederationDestinations(handle: Long, limit: Int, from: String): String
    @JvmStatic private external fun nativeAdminSendRoomCommand(handle: Long, adminRoomId: String, command: String): String
    @JvmStatic private external fun nativeListDevices(handle: Long): String
    @JvmStatic private external fun nativeRenameDevice(handle: Long, deviceId: String, displayName: String): String
    @JvmStatic private external fun nativeDeleteDevices(handle: Long, deviceIdsJson: String, password: String): String
    @JvmStatic private external fun nativeGetIgnoredUsers(handle: Long): String
    @JvmStatic private external fun nativeSetIgnoredUsers(handle: Long, userIdsJson: String): String
    @JvmStatic private external fun nativeAddSpaceChild(handle: Long, spaceId: String, childRoomId: String, viaServersJson: String, suggested: Boolean): String
    @JvmStatic private external fun nativeRemoveSpaceChild(handle: Long, spaceId: String, childRoomId: String): String
    @JvmStatic private external fun nativeChangePassword(handle: Long, oldPassword: String, newPassword: String, logoutDevices: Boolean): String
    @JvmStatic private external fun nativeUpdateProfile(handle: Long, displayName: String, avatarFilePath: String, avatarMimeType: String): String
    @JvmStatic private external fun nativeGetOrCreateSavedMessagesRoom(handle: Long): String
    @JvmStatic private external fun nativeLogoutDevice(handle: Long, allDevices: Boolean): String
    @JvmStatic private external fun nativeSearchUserDirectory(handle: Long, query: String, limit: Int): String
    @JvmStatic private external fun nativeListPublicRooms(handle: Long, server: String, search: String, limit: Int): String
    @JvmStatic private external fun nativeCreateDm(handle: Long, userId: String): String
    @JvmStatic private external fun nativeSendPollStart(handle: Long, roomId: String, question: String, answersJson: String, kind: String, maxSelections: Int): String
    @JvmStatic private external fun nativeSendPollResponse(handle: Long, roomId: String, pollEventId: String, answerIdsJson: String): String
    @JvmStatic private external fun nativeSendPollEnd(handle: Long, roomId: String, pollEventId: String, text: String): String
    @JvmStatic private external fun nativeGetThreads(handle: Long, roomId: String, fromToken: String, limit: Int): String
    @JvmStatic private external fun nativeSendThreadReply(handle: Long, roomId: String, threadRootId: String, body: String, htmlBody: String, replyToEventId: String): String
    @JvmStatic private external fun nativeSendThreadReadReceipt(handle: Long, roomId: String, threadId: String, eventId: String, receiptType: String): String
    @JvmStatic private external fun nativeSetPinnedEvents(handle: Long, roomId: String, eventIdsJson: String): String
    @JvmStatic private external fun nativeUpdatePowerLevels(handle: Long, roomId: String, patchJson: String): String
    @JvmStatic private external fun nativeSetRoomAvatar(handle: Long, roomId: String, mxcUrl: String): String
    @JvmStatic private external fun nativeSetJoinRules(handle: Long, roomId: String, joinRule: String, allowJson: String): String
    @JvmStatic private external fun nativeSetHistoryVisibility(handle: Long, roomId: String, visibility: String): String
    @JvmStatic private external fun nativeSetGuestAccess(handle: Long, roomId: String, guestAccess: String): String
    @JvmStatic private external fun nativePutRoomAlias(handle: Long, roomAlias: String, roomId: String): String
    @JvmStatic private external fun nativeDeleteRoomAlias(handle: Long, roomAlias: String): String
    @JvmStatic private external fun nativeSetCanonicalAndAltAliases(handle: Long, roomId: String, alias: String, altAliasesJson: String): String
    @JvmStatic private external fun nativeSetRoomDirectoryVisibility(handle: Long, roomId: String, visibility: String): String
    @JvmStatic private external fun nativeGetBannedMembers(handle: Long, roomId: String): String
    @JvmStatic private external fun nativeGetKnockingMembers(handle: Long, roomId: String): String
    @JvmStatic private external fun nativeSetServerAcl(handle: Long, roomId: String, allowJson: String, denyJson: String, allowIpLiterals: Boolean): String
    @JvmStatic private external fun nativeSetRoomMemberProfile(handle: Long, roomId: String, userId: String, displayName: String, avatarUrl: String): String
    @JvmStatic private external fun nativeForgetRoom(handle: Long, roomId: String): String
    @JvmStatic private external fun nativePeekRoomState(handle: Long, roomId: String): String
    @JvmStatic private external fun nativePeekRoomMessages(handle: Long, roomId: String, fromToken: String, toToken: String, dir: String, limit: Int, filterJson: String): String
    @JvmStatic private external fun nativeGetRelations(handle: Long, roomId: String, eventId: String, relType: String, fromToken: String, limit: Int): String
    @JvmStatic private external fun nativeGetRoomEvent(handle: Long, roomId: String, eventId: String): String
    @JvmStatic private external fun nativeGetEventContext(handle: Long, roomId: String, eventId: String, limit: Int, filterJson: String): String
    @JvmStatic private external fun nativeTimestampToEvent(handle: Long, roomId: String, tsMs: Long, dir: String): String
    @JvmStatic private external fun nativeSearchRoomEvents(handle: Long, searchTerm: String, keysJson: String, filterJson: String, orderBy: String, nextBatch: String): String
    @JvmStatic private external fun nativeReportEvent(handle: Long, roomId: String, eventId: String, score: Int, reason: String): String
    @JvmStatic private external fun nativeSendSticker(handle: Long, roomId: String, body: String, mxcUrl: String, encryptedFileJson: String, infoJson: String): String
    @JvmStatic private external fun nativeSendLocation(handle: Long, roomId: String, body: String, lat: Double, lon: Double, uncertainty: Double, description: String, tsMs: Long): String
    @JvmStatic private external fun nativePreviewUrl(handle: Long, url: String, tsMs: Long): String
    @JvmStatic private external fun nativePutRoomTag(handle: Long, roomId: String, tag: String, order: Double): String
    @JvmStatic private external fun nativeDeleteRoomTag(handle: Long, roomId: String, tag: String): String
    @JvmStatic private external fun nativeSetMarkedUnread(handle: Long, roomId: String, unread: Boolean): String
    @JvmStatic private external fun nativeGetPushRules(handle: Long): String
    @JvmStatic private external fun nativeSetRoomNotificationLevel(handle: Long, roomId: String, level: String): String
    @JvmStatic private external fun nativeSetKeywordPushRule(handle: Long, keyword: String, notify: Boolean, highlight: Boolean): String
    @JvmStatic private external fun nativeDeleteKeywordPushRule(handle: Long, keyword: String): String
    @JvmStatic private external fun nativeGetUserEmotes(handle: Long): String
    @JvmStatic private external fun nativeGetRoomEmotes(handle: Long, roomId: String, stateKey: String): String
    @JvmStatic private external fun nativeSetRoomWidget(handle: Long, roomId: String, widgetJson: String, legacyType: Boolean): String
    @JvmStatic private external fun nativeRemoveRoomWidget(handle: Long, roomId: String, widgetId: String, legacyType: Boolean): String
    @JvmStatic private external fun nativeList3pids(handle: Long): String
    @JvmStatic private external fun nativeRequestEmailToken(handle: Long, clientSecret: String, email: String, sendAttempt: Int, nextLink: String): String
    @JvmStatic private external fun nativeAdd3pid(handle: Long, clientSecret: String, sid: String, authJson: String): String
    @JvmStatic private external fun nativeDelete3pid(handle: Long, medium: String, address: String): String
    @JvmStatic private external fun nativeDeactivateAccount(handle: Long, erase: Boolean, authJson: String): String
    @JvmStatic private external fun nativeRefreshAccessToken(handle: Long, refreshToken: String): String
    @JvmStatic private external fun nativeUploadRoomKeysToBackup(handle: Long, version: String, publicKeyB64: String, batchSize: Int): String
    @JvmStatic private external fun nativeRequestMissingSecrets(handle: Long, secretNamesJson: String, targetUserId: String, targetDeviceId: String): String
    @JvmStatic private external fun nativeEvaluateUserTrust(handle: Long, userId: String, currentMasterKey: String, pinnedMasterKey: String, masterKeyJson: String, ourUskPub: String): String
    @JvmStatic private external fun nativeSendTimelineEvent(handle: Long, roomId: String, eventType: String, contentJson: String): String
    @JvmStatic private external fun nativeSendMediaMessage(handle: Long, roomId: String, filePath: String, mimeType: String, filename: String, caption: String, encrypt: Boolean): String
    @JvmStatic private external fun nativeSendReadReceiptWithType(handle: Long, roomId: String, eventId: String, receiptType: String): String
    @JvmStatic private external fun nativeGetRoomMembers(handle: Long, roomId: String): String
    @JvmStatic private external fun nativeModerateMember(handle: Long, roomId: String, userId: String, action: String, reason: String): String
}
