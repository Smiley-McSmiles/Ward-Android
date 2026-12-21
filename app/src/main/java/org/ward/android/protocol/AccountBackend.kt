package org.ward.android.protocol

import org.ward.android.data.AccountEntity
import org.ward.android.data.ChatEntity
import org.ward.android.data.MessageEntity

/**
 * Protocol-neutral backend interface implemented by [org.ward.android.xmpp.XmppSession]
 * and [org.ward.android.matrix.MatrixSession] so [org.ward.android.WardCore] can run
 * XMPP and Matrix accounts concurrently.
 */
interface AccountBackend {
    val account: AccountEntity
    val online: Boolean
    fun isAlive(): Boolean = online

    fun start()
    fun stop()

    fun sendChat(chat: ChatEntity, entity: MessageEntity)
    fun sendReaction(chat: ChatEntity, entity: MessageEntity, emojis: List<String>)
    fun sendEdit(chat: ChatEntity, entity: MessageEntity, text: String)
    fun sendRetraction(chat: ChatEntity, entity: MessageEntity)
    fun sendDisplayed(chat: ChatEntity, entity: MessageEntity)
    fun sendTyping(chat: ChatEntity, state: String)

    suspend fun resyncAllChats(): String
    suspend fun resyncChat(chat: ChatEntity): String = resyncAllChats()
    suspend fun loadOlder(chat: ChatEntity, limit: Int = 50): Int = 0
    fun probePeerCapabilities(bareJid: String)
    fun refreshDevices(jid: String)

    fun setPresence(show: String, status: String)
    fun setBlocked(jid: String, block: Boolean)
    fun acceptSubscription(jid: String)
    fun declineSubscription(jid: String)
    fun addContact(jid: String, name: String)
    fun removeContact(jid: String)
    fun renameContact(jid: String, name: String)

    fun joinRoom(chat: ChatEntity)
    fun leaveRoom(chat: ChatEntity)
    fun setSubject(chat: ChatEntity, subject: String)
    fun createGroup(chat: ChatEntity, name: String, preset: String, invitees: List<String>, description: String)
    fun invite(chat: ChatEntity, jid: String)

    suspend fun loadDevices(jid: String)
    fun trustDevice(jid: String, deviceId: Long, fingerprint: String, trusted: Boolean, protocol: String)
    fun forgetDevice(jid: String, deviceId: Long, protocol: String)
    suspend fun removeOwnDevice(deviceId: Long, protocol: String): String
    suspend fun cleanUpDevices(): String

    fun encryptionDiagnostics(): String
    fun startCall(chat: ChatEntity, video: Boolean)
}
