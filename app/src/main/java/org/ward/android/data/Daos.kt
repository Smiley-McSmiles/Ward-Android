package org.ward.android.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface WardDao {
    @Query("SELECT * FROM accounts ORDER BY createdAt") fun accounts(): Flow<List<AccountEntity>>
    @Query("SELECT * FROM accounts ORDER BY createdAt") suspend fun accountsNow(): List<AccountEntity>
    @Query("SELECT * FROM accounts WHERE id=:id") suspend fun account(id: Long): AccountEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertAccount(a: AccountEntity): Long
    @Update suspend fun updateAccount(a: AccountEntity)
    @Query("DELETE FROM accounts WHERE id=:id") suspend fun deleteAccount(id: Long)
    @Query("UPDATE accounts SET isAdmin=:admin WHERE id=:id") suspend fun setAdmin(id: Long, admin: Boolean)
    @Query("UPDATE accounts SET encryptedPassword=:password WHERE id=:id") suspend fun setAccountPassword(id: Long, password: String)
    @Query("UPDATE accounts SET syncToken=:syncToken WHERE id=:id") suspend fun setAccountSyncToken(id: Long, syncToken: String)
    @Query("UPDATE accounts SET matrixDeviceId=:deviceId, homeserverUrl=:homeserverUrl WHERE id=:id")
    suspend fun setAccountMatrixInfo(id: Long, deviceId: String, homeserverUrl: String)
    @Query("UPDATE accounts SET encryptedPassword=:accessToken, matrixRefreshToken=:refreshToken, tokenExpiresAt=:expiresAt WHERE id=:id")
    suspend fun setAccountMatrixTokens(id: Long, accessToken: String, refreshToken: String, expiresAt: Long)

    @Query("SELECT * FROM contacts ORDER BY jid") fun contacts(): Flow<List<ContactEntity>>
    @Query("SELECT * FROM contacts WHERE accountId=:accountId ORDER BY jid") fun contacts(accountId: Long): Flow<List<ContactEntity>>
    @Query("SELECT * FROM contacts WHERE accountId=:accountId ORDER BY jid") suspend fun contactsNow(accountId: Long): List<ContactEntity>
    @Query("SELECT * FROM contacts WHERE accountId=:accountId AND jid=:jid") suspend fun contact(accountId: Long, jid: String): ContactEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertContact(c: ContactEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertContacts(c: List<ContactEntity>)
    @Query("DELETE FROM contacts WHERE accountId=:accountId") suspend fun clearContacts(accountId: Long)

    @Query("SELECT * FROM chats ORDER BY pinned DESC, lastActivity DESC, id DESC") fun chats(): Flow<List<ChatEntity>>
    @Query("SELECT * FROM chats WHERE id=:id") suspend fun chat(id: Long): ChatEntity?
    @Query("SELECT * FROM chats ORDER BY pinned DESC, lastActivity DESC, id DESC") suspend fun chatsNow(): List<ChatEntity>
    @Query("SELECT * FROM chats WHERE accountId=:accountId AND jid=:jid") suspend fun chat(accountId: Long, jid: String): ChatEntity?
    @Query("SELECT * FROM chats WHERE id=:id") fun chatFlow(id: Long): Flow<ChatEntity?>
    @Query("SELECT * FROM contacts WHERE accountId=:accountId AND jid=:jid") fun contactFlow(accountId: Long, jid: String): Flow<ContactEntity?>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertChat(c: ChatEntity): Long
    @Update suspend fun updateChat(c: ChatEntity)
    @Query("DELETE FROM chats WHERE id=:id") suspend fun deleteChat(id: Long)
    @Query("UPDATE chats SET draft=:draft WHERE id=:id") suspend fun setDraft(id: Long, draft: String)
    @Query("UPDATE chats SET encryption=:encryption WHERE id=:id") suspend fun setChatEncryption(id: Long, encryption: String)
    @Query("UPDATE chats SET unread=0, mentions=0, lastReadId=:lastReadId WHERE id=:id") suspend fun markChatRead(id: Long, lastReadId: Long)
    @Query("UPDATE chats SET type=:type, name=:name, avatar=:avatar, memberCount=:memberCount WHERE id=:id")
    suspend fun updateChatMetadata(id: Long, type: String, name: String, avatar: String, memberCount: Int)
    @Query("UPDATE chats SET type=:type, name=:name, encryption=:encryption, subject=:subject, memberCount=:memberCount, joined=:joined, isRequest=:isRequest, avatar=:avatar WHERE id=:id")
    suspend fun updateMatrixChatSyncMeta(id: Long, type: String, name: String, encryption: String, subject: String, memberCount: Int, joined: Boolean, isRequest: Boolean, avatar: String)
    @Query("UPDATE chats SET lastActivity=:lastActivity, preview=:preview, previewSender=:previewSender, unread=:unread, mentions=:mentions WHERE id=:id")
    suspend fun updateChatActivity(id: Long, lastActivity: Long, preview: String, previewSender: String, unread: Int, mentions: Int)

    @Query("SELECT * FROM messages WHERE chatId=:chatId ORDER BY timestamp ASC, id ASC") fun messages(chatId: Long): Flow<List<MessageEntity>>
    @Query("SELECT * FROM messages WHERE chatId=:chatId ORDER BY timestamp DESC, id DESC LIMIT :limit") fun messagesLatest(chatId: Long, limit: Int): Flow<List<MessageEntity>>
    @Query("SELECT COUNT(*) FROM messages WHERE chatId=:chatId") fun messageCount(chatId: Long): Flow<Int>
    @Query("SELECT COUNT(*) FROM messages WHERE chatId=:chatId AND (timestamp > :timestamp OR (timestamp = :timestamp AND id > :id))")
    suspend fun countMessagesAfter(chatId: Long, timestamp: Long, id: Long): Int
    @Query("SELECT * FROM messages WHERE chatId=:chatId ORDER BY timestamp DESC, id DESC LIMIT :limit") suspend fun messagesNow(chatId: Long, limit: Int = 500): List<MessageEntity>
    @Query("SELECT * FROM messages WHERE status = 0 AND direction = 1 AND kind = 'file'") suspend fun pendingOutgoingFiles(): List<MessageEntity>
    @Query("SELECT * FROM messages WHERE chatId=:chatId ORDER BY timestamp DESC, id DESC LIMIT 1") suspend fun lastMessage(chatId: Long): MessageEntity?
    @Query("SELECT * FROM messages WHERE id=:id") suspend fun message(id: Long): MessageEntity?
    @Query("SELECT * FROM messages WHERE chatId=:chatId AND (stanzaId=:ref OR originId=:ref) LIMIT 1") suspend fun findByRef(chatId: Long, ref: String): MessageEntity?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertMessage(m: MessageEntity): Long
    @Update suspend fun updateMessage(m: MessageEntity)
    @Query("DELETE FROM messages WHERE chatId=:chatId") suspend fun clearMessages(chatId: Long)
    @Query("DELETE FROM messages") suspend fun clearAllMessages()
    @Query("DELETE FROM receipts") suspend fun clearAllReceipts()
    @Query("DELETE FROM devices") suspend fun clearAllDevices()
    @Query("DELETE FROM pgp_keys") suspend fun clearAllPgpKeys()
    @Query("DELETE FROM matrix_devices") suspend fun clearAllMatrixDevices()
    @Query("DELETE FROM matrix_rooms") suspend fun clearAllMatrixRooms()
    @Query("DELETE FROM matrix_space_children") suspend fun clearAllMatrixSpaceChildren()
    @Query("DELETE FROM matrix_reaction_events") suspend fun clearAllMatrixReactionEvents()
    @Query("DELETE FROM matrix_read_receipts") suspend fun clearAllMatrixReadReceipts()
    @Query("DELETE FROM matrix_poll_votes") suspend fun clearAllMatrixPollVotes()
    @Query("UPDATE accounts SET syncToken=''") suspend fun clearAllAccountSyncTokens()
    @Query("UPDATE chats SET preview='', previewSender='', unread=0, mentions=0, lastReadId=0") suspend fun resetAllChats()
    @Query("DELETE FROM contacts WHERE accountId=:accountId AND jid=:jid") suspend fun deleteContact(accountId: Long, jid: String)
    @Query("DELETE FROM devices WHERE accountId=:accountId AND jid=:jid") suspend fun deleteDevicesFor(accountId: Long, jid: String)
    @Query("DELETE FROM devices WHERE accountId=:accountId AND jid=:jid AND deviceId=:deviceId AND protocol=:protocol") suspend fun deleteDevice(accountId: Long, jid: String, deviceId: Long, protocol: String)
    @Query("DELETE FROM pgp_keys WHERE accountId=:accountId AND jid=:jid") suspend fun deletePgpKeysFor(accountId: Long, jid: String)
    @Query("DELETE FROM messages WHERE chatId IN (SELECT id FROM chats WHERE accountId=:accountId AND jid=:jid)") suspend fun deleteMessagesForChatJid(accountId: Long, jid: String)
    @Query("DELETE FROM chats WHERE accountId=:accountId AND jid=:jid") suspend fun deleteChatForJid(accountId: Long, jid: String)

    @Query("DELETE FROM messages WHERE id=:id") suspend fun deleteMessage(id: Long)
    @Query("SELECT * FROM messages WHERE chatId=:chatId AND body LIKE '%'||:escaped||'%' ESCAPE '\\' ORDER BY timestamp DESC LIMIT 200")
    suspend fun searchEscaped(chatId: Long, escaped: String): List<MessageEntity>
    suspend fun search(chatId: Long, q: String): List<MessageEntity> =
        searchEscaped(chatId, q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"))

    @Query("SELECT * FROM messages WHERE body LIKE '%'||:escaped||'%' ESCAPE '\\' ORDER BY timestamp DESC LIMIT 200")
    suspend fun searchAllEscaped(escaped: String): List<MessageEntity>
    suspend fun searchAll(q: String): List<MessageEntity> =
        searchAllEscaped(q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"))

    @Query("SELECT * FROM devices WHERE accountId=:accountId AND jid=:jid ORDER BY deviceId") fun devices(accountId: Long, jid: String): Flow<List<DeviceEntity>>
    @Query("SELECT * FROM devices WHERE accountId=:accountId AND jid=:jid ORDER BY deviceId") suspend fun devicesOnce(accountId: Long, jid: String): List<DeviceEntity>
    @Query("SELECT * FROM devices WHERE accountId=:accountId ORDER BY jid, deviceId") suspend fun devicesForAccountNow(accountId: Long): List<DeviceEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertDevice(d: DeviceEntity)
    @Query("UPDATE devices SET trust=:trust WHERE accountId=:accountId AND jid=:jid AND deviceId=:deviceId AND protocol=:protocol") suspend fun setTrust(accountId: Long, jid: String, deviceId: Long, protocol: String, trust: String)

    @Query("SELECT * FROM pgp_keys WHERE accountId=:accountId AND jid=:jid ORDER BY firstSeen") fun pgpKeys(accountId: Long, jid: String): Flow<List<PgpKeyEntity>>
    @Query("SELECT * FROM pgp_keys WHERE accountId=:accountId AND jid=:jid ORDER BY firstSeen") suspend fun pgpKeysNow(accountId: Long, jid: String): List<PgpKeyEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertPgpKey(k: PgpKeyEntity)
    @Query("UPDATE pgp_keys SET trust=:trust WHERE accountId=:accountId AND jid=:jid AND fingerprint=:fp") suspend fun setPgpTrust(accountId: Long, jid: String, fp: String, trust: String)
    @Query("SELECT * FROM pgp_keys WHERE accountId=:accountId AND fingerprint=:fp LIMIT 1") suspend fun pgpKey(accountId: Long, fp: String): PgpKeyEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun receipt(r: ReceiptEntity)
    @Query("SELECT * FROM receipts WHERE messageId=:id") suspend fun receipts(id: Long): List<ReceiptEntity>

    @Query("SELECT * FROM messages WHERE chatId=:chatId AND threadRootId=:threadRootId ORDER BY timestamp ASC, id ASC")
    fun messagesInThread(chatId: Long, threadRootId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM requests ORDER BY createdAt DESC") fun requests(): Flow<List<RequestEntity>>
    @Query("SELECT * FROM requests WHERE accountId=:accountId AND jid=:jid LIMIT 1") suspend fun request(accountId: Long, jid: String): RequestEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertRequest(r: RequestEntity)
    @Query("DELETE FROM requests WHERE accountId=:accountId AND jid=:jid") suspend fun deleteRequest(accountId: Long, jid: String)

    // Matrix Rooms
    @Query("SELECT * FROM matrix_rooms") fun allMatrixRooms(): Flow<List<MatrixRoomEntity>>
    @Query("SELECT * FROM matrix_rooms WHERE accountId=:accountId") fun matrixRooms(accountId: Long): Flow<List<MatrixRoomEntity>>
    @Query("SELECT * FROM matrix_rooms WHERE accountId=:accountId") suspend fun matrixRoomsNow(accountId: Long): List<MatrixRoomEntity>
    @Query("SELECT * FROM matrix_rooms WHERE accountId=:accountId AND roomId=:roomId") suspend fun matrixRoom(accountId: Long, roomId: String): MatrixRoomEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertMatrixRoom(room: MatrixRoomEntity)
    @Query("DELETE FROM matrix_rooms WHERE accountId=:accountId AND roomId=:roomId") suspend fun deleteMatrixRoom(accountId: Long, roomId: String)

    // Matrix Space Children
    @Query("SELECT * FROM matrix_space_children") fun allMatrixSpaceChildren(): Flow<List<MatrixSpaceChildEntity>>
    @Query("SELECT * FROM matrix_space_children WHERE accountId=:accountId") fun matrixSpaceChildren(accountId: Long): Flow<List<MatrixSpaceChildEntity>>
    @Query("SELECT * FROM matrix_space_children WHERE accountId=:accountId AND spaceId=:spaceId ORDER BY orderKey ASC") suspend fun matrixSpaceChildrenNow(accountId: Long, spaceId: String): List<MatrixSpaceChildEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertMatrixSpaceChild(child: MatrixSpaceChildEntity)
    @Query("DELETE FROM matrix_space_children WHERE accountId=:accountId AND spaceId=:spaceId") suspend fun clearMatrixSpaceChildren(accountId: Long, spaceId: String)

    // Matrix Devices
    @Query("SELECT * FROM matrix_devices WHERE accountId=:accountId AND userId=:userId AND deleted=0") fun matrixDevices(accountId: Long, userId: String): Flow<List<MatrixDeviceEntity>>
    @Query("SELECT * FROM matrix_devices WHERE accountId=:accountId AND userId=:userId AND deleted=0") suspend fun matrixDevicesNow(accountId: Long, userId: String): List<MatrixDeviceEntity>
    @Query("SELECT * FROM matrix_devices WHERE accountId=:accountId AND deleted=0") suspend fun allMatrixDevicesNow(accountId: Long): List<MatrixDeviceEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertMatrixDevice(device: MatrixDeviceEntity)
    @Query("UPDATE matrix_devices SET trust=:trust WHERE accountId=:accountId AND userId=:userId AND deviceId=:deviceId")
    suspend fun setMatrixDeviceTrust(accountId: Long, userId: String, deviceId: String, trust: String)
    @Query("UPDATE matrix_devices SET deleted=1 WHERE accountId=:accountId AND userId=:userId AND deviceId=:deviceId")
    suspend fun markMatrixDeviceDeleted(accountId: Long, userId: String, deviceId: String)

    // Matrix Reaction Events
    @Query("SELECT * FROM matrix_reaction_events WHERE accountId=:accountId AND roomId=:roomId AND targetEventId=:targetEventId")
    suspend fun matrixReactionEvents(accountId: Long, roomId: String, targetEventId: String): List<MatrixReactionEventEntity>
    @Query("SELECT * FROM matrix_reaction_events WHERE accountId=:accountId AND roomId=:roomId AND reactionEventId=:reactionEventId LIMIT 1")
    suspend fun matrixReactionByEventId(accountId: Long, roomId: String, reactionEventId: String): MatrixReactionEventEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMatrixReactionEvent(ev: MatrixReactionEventEntity)
    @Query("DELETE FROM matrix_reaction_events WHERE accountId=:accountId AND roomId=:roomId AND targetEventId=:targetEventId AND emoji=:emoji")
    suspend fun deleteMatrixReactionEvent(accountId: Long, roomId: String, targetEventId: String, emoji: String)
    @Query("DELETE FROM matrix_reaction_events WHERE accountId=:accountId AND roomId=:roomId AND reactionEventId=:reactionEventId")
    suspend fun deleteMatrixReactionByEventId(accountId: Long, roomId: String, reactionEventId: String)

    // Matrix Read Receipts
    @Query("SELECT * FROM matrix_read_receipts WHERE accountId=:accountId AND roomId=:roomId")
    fun matrixReadReceipts(accountId: Long, roomId: String): Flow<List<MatrixReadReceiptEntity>>
    @Query("SELECT * FROM matrix_read_receipts WHERE accountId=:accountId AND roomId=:roomId")
    suspend fun matrixReadReceiptsNow(accountId: Long, roomId: String): List<MatrixReadReceiptEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMatrixReadReceipt(receipt: MatrixReadReceiptEntity)

    // Matrix Poll Votes
    @Query("SELECT * FROM matrix_poll_votes WHERE accountId=:accountId AND roomId=:roomId")
    fun matrixPollVotesForRoom(accountId: Long, roomId: String): Flow<List<MatrixPollVoteEntity>>
    @Query("SELECT * FROM matrix_poll_votes WHERE accountId=:accountId AND roomId=:roomId AND pollEventId=:pollEventId")
    suspend fun matrixPollVotesNow(accountId: Long, roomId: String, pollEventId: String): List<MatrixPollVoteEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMatrixPollVote(vote: MatrixPollVoteEntity)

    // Matrix Room updates
    @Query("UPDATE matrix_rooms SET pinnedEventIdsJson=:pinnedJson WHERE accountId=:accountId AND roomId=:roomId")
    suspend fun setMatrixRoomPinnedEvents(accountId: Long, roomId: String, pinnedJson: String)
    @Query("UPDATE matrix_rooms SET tagsJson=:tagsJson WHERE accountId=:accountId AND roomId=:roomId")
    suspend fun setMatrixRoomTags(accountId: Long, roomId: String, tagsJson: String)
    @Query("UPDATE matrix_rooms SET markedUnread=:unread WHERE accountId=:accountId AND roomId=:roomId")
    suspend fun setMatrixRoomMarkedUnread(accountId: Long, roomId: String, unread: Boolean)

    // Matrix Display Name Backfills
    @Query("SELECT DISTINCT senderJid FROM messages WHERE chatId=:chatId AND senderJid LIKE '@%' AND (senderName='' OR senderName=senderJid)")
    suspend fun unresolvedSendersInChat(chatId: Long): List<String>
    @Query("SELECT DISTINCT replyAuthor FROM messages WHERE chatId=:chatId AND replyAuthor LIKE '@%'")
    suspend fun unresolvedReplyAuthorsInChat(chatId: Long): List<String>
    @Query("UPDATE messages SET senderName=:displayName WHERE chatId=:chatId AND senderJid=:userId AND (senderName='' OR senderName=:userId)")
    suspend fun backfillSenderDisplayName(chatId: Long, userId: String, displayName: String)
    @Query("UPDATE messages SET replyAuthor=:displayName WHERE chatId=:chatId AND replyAuthor=:userId")
    suspend fun backfillReplyAuthorDisplayName(chatId: Long, userId: String, displayName: String)
}
