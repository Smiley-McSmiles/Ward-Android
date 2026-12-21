package org.ward.android.xmpp

import android.net.Uri
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.jivesoftware.smack.*
import org.jivesoftware.smack.tcp.*
import org.jivesoftware.smack.chat2.Chat
import org.jivesoftware.smack.packet.*
import org.jivesoftware.smack.roster.Roster
import org.jivesoftware.smack.roster.RosterEntry
import org.jivesoftware.smack.roster.RosterListener
import org.jivesoftware.smack.roster.SubscribeListener
import org.jivesoftware.smack.util.PacketParserUtils
import org.jivesoftware.smack.xml.XmlPullParser
import org.jivesoftware.smackx.iqprivate.PrivateDataManager
import org.jivesoftware.smackx.iqprivate.packet.PrivateData
import org.jivesoftware.smackx.iqprivate.provider.PrivateDataProvider
import org.jivesoftware.smackx.carbons.CarbonCopyReceivedListener
import org.jivesoftware.smackx.carbons.CarbonManager
import org.jivesoftware.smackx.carbons.packet.CarbonExtension
import org.jivesoftware.smackx.chat_markers.ChatMarkersManager
import org.jivesoftware.smackx.chat_markers.element.ChatMarkersElements
import org.jivesoftware.smackx.chatstates.ChatState
import org.jivesoftware.smackx.chatstates.ChatStateListener
import org.jivesoftware.smackx.chatstates.ChatStateManager
import org.jivesoftware.smackx.delay.packet.DelayInformation
import org.jivesoftware.smackx.disco.ServiceDiscoveryManager
import org.jivesoftware.smackx.disco.packet.DiscoverInfo
import org.jivesoftware.smackx.disco.packet.DiscoverItems
import org.jivesoftware.smackx.forward.packet.Forwarded
import org.jivesoftware.smackx.httpfileupload.HttpFileUploadManager
import org.jivesoftware.smackx.httpfileupload.UploadService
import org.jivesoftware.smackx.mam.MamManager
import org.jivesoftware.smackx.pep.PepListener
import org.jivesoftware.smackx.pep.PepManager
import org.jivesoftware.smackx.pubsub.*
import org.jivesoftware.smackx.pubsub.listener.ItemEventListener
import org.jivesoftware.smackx.muc.*
import org.jivesoftware.smackx.omemo.OmemoConfiguration
import org.jivesoftware.smackx.omemo.OmemoManager
import org.jivesoftware.smackx.omemo.OmemoMessage
import org.jivesoftware.smackx.omemo.element.OmemoElement
import org.jivesoftware.smackx.omemo.internal.OmemoDevice
import org.jivesoftware.smackx.omemo.listener.OmemoMessageListener
import org.jivesoftware.smackx.omemo.listener.OmemoMucMessageListener
import org.jivesoftware.smackx.omemo.signal.SignalFileBasedOmemoStore
import org.jivesoftware.smackx.omemo.signal.SignalOmemoService
import org.jivesoftware.smackx.omemo.trust.OmemoFingerprint
import org.jivesoftware.smackx.omemo.trust.OmemoTrustCallback
import org.jivesoftware.smackx.omemo.trust.TrustState
import org.jivesoftware.smackx.omemo.util.MessageOrOmemoMessage
import org.jivesoftware.smackx.receipts.DeliveryReceipt
import org.jivesoftware.smackx.receipts.DeliveryReceiptManager
import org.jivesoftware.smackx.receipts.ReceiptReceivedListener
import org.jxmpp.jid.Jid
import org.jxmpp.jid.EntityBareJid
import org.jxmpp.jid.impl.JidCreate
import org.jxmpp.jid.parts.Resourcepart
import org.jxmpp.stringprep.XmppStringprepException
import org.ward.android.ConnectionState
import org.ward.android.WardCore
import org.ward.android.ReactionSet
import org.ward.android.parseReactions
import org.ward.android.xmpp.OpenPgp
import org.ward.android.data.*
import org.ward.android.protocol.AccountBackend
import org.ward.android.util.JidUtil
import org.ward.android.util.TimeUtil
import org.ward.omemo2.signal.IdentityKeyPair
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.*
import java.util.concurrent.ConcurrentHashMap

private const val AVATAR_META_NS = "urn:xmpp:avatar:metadata"
private const val BOOKMARK_NS = "storage:bookmarks"
private const val BOOKMARK2_NS = "urn:xmpp:bookmarks:1"

private object rawBookmarkProvider : PrivateDataProvider {
    override fun parsePrivateData(parser: XmlPullParser): PrivateData =
        RawPrivateData(PacketParserUtils.parseElement(parser, true).toString())
}

private class RawPrivateData(private val raw: String) : PrivateData {
    override fun getElementName() = "storage"
    override fun getNamespace() = BOOKMARK_NS
    override fun toXML(): CharSequence = raw
}
private const val AVATAR_DATA_NS = "urn:xmpp:avatar:data"

data class OccupantInfo(val nick: String, val jid: String, val role: String, val affiliation: String,
                        val status: String = "", val isSelf: Boolean = false)

class XmppSession(internal val core: WardCore, override var account: AccountEntity, private val password: String) : AccountBackend {
    companion object {
        private val omemoSetupLock = Any()
        @Volatile private var signalOmemoSetupDone = false
    }

    private val coroutineErrorHandler = CoroutineExceptionHandler { _, e ->
        core.addXmlLog(account.id, false, "Session coroutine error (${e.javaClass.simpleName}): ${e.message}")
    }
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + coroutineErrorHandler)
    @Volatile private var running = false
    @Volatile var connection: XMPPTCPConnection? = null
        private set
    @Volatile override var online = false
        private set
    @Volatile var omemo: OmemoManager? = null
        private set
    @Volatile var omemoReady = false
        private set
    @Volatile var omemo2: Omemo2? = null
    @Volatile var pq: PqService? = null
    private var omemo2ListWatch: Job? = null
    var admin: AdminService? = null
        private set
    private val gson = Gson()
    private val legacyDeviceRefreshes = mutableSetOf<String>()
    private val decryptedLegacyCarbons = ConcurrentHashMap<Int, Long>()
    private val avatarWatches = mutableSetOf<String>()
    private val avatarFetches = mutableSetOf<String>()
    private val vcardAvatarFetches = mutableSetOf<String>()
    private val vcardAvatarMisses = mutableSetOf<String>()
    private val wardPeers = ConcurrentHashMap<String, Boolean>()
    private val probedDiscoJids = java.util.Collections.synchronizedSet(HashSet<String>())
    private val rooms = ConcurrentHashMap<String, MultiUserChat>()
    private val _occupants = MutableStateFlow<Map<String, List<OccupantInfo>>>(emptyMap())
    val occupants: StateFlow<Map<String, List<OccupantInfo>>> = _occupants
    private val _moderationSupport = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val moderationSupport: StateFlow<Map<String, Boolean>> = _moderationSupport
    private var reconnectDelay = 2000L
    private var mamSynced = false
    private var roster: Roster? = null
    /**
     * Whether this connection object has already had its roster/message/OMEMO listeners
     * installed. The connection is deliberately reused across reconnects so XEP-0198 can resume
     * the stream; installing a second set of listeners on every reconnect would duplicate
     * messages and leak listeners.
     */
    private var sessionConfigured = false

    sealed class EncryptedPayload {
        data class Omemo(val message: OmemoMessage.Sent) : EncryptedPayload()
        data class Omemo2(val xml: String) : EncryptedPayload()
        data class Pq(val xml: String) : EncryptedPayload()
        data class Pgp(val base64: String) : EncryptedPayload()
    }

    val call = CallManager(this)

    private val options: Map<String, String> by lazy {
        runCatching { gson.fromJson<Map<String, String>>(account.optionsJson, object : TypeToken<Map<String, String>>() {}.type) }
            .getOrNull() ?: emptyMap()
    }

    private fun opt(key: String, def: String = "") = options[key] ?: def

    override fun isAlive(): Boolean = running && scope.isActive

    override fun start() {
        if (running) return
        if (!scope.isActive) scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + coroutineErrorHandler)
        running = true
        scope.launch { connectLoop() }
    }

    override fun stop() {
        running = false
        online = false
        sessionConfigured = false
        omemo2ListWatch?.cancel()
        omemo2ListWatch = null
        runCatching { call.finish() }
        // A clean disconnect drops the XEP-0198 state, so the next session starts fresh.
        runCatching { connection?.disconnect() }
        connection = null
        rooms.clear()
        scope.cancel()
        core.onState(account.id, ConnectionState("offline"))
    }

    override fun startCall(chat: ChatEntity, video: Boolean) = call.start(chat, video)

    private suspend fun connectLoop() {
        while (running) {
            try {
                core.onState(account.id, ConnectionState("connecting", "Looking up the server…"))
                doConnect()
                reconnectDelay = 2000L
                // Smack keeps isConnected() true while an XEP-0198 stream can still be resumed.
                // Exit the wait loop in that state too, otherwise the session would sit forever
                // on a dead socket instead of reconnecting and sending <resume>.
                while (running && connection?.let { it.isConnected && !it.isDisconnectedButSmResumptionPossible() } == true) {
                    delay(1000)
                }
                online = false
                if (connection?.isDisconnectedButSmResumptionPossible() != true) {
                    runCatching { connection?.disconnect() }
                    connection = null
                    sessionConfigured = false
                }
                // Keep the MultiUserChat objects while a resumed stream is possible: the server
                // still considers us joined. They are cleared in afterLogin() if resumption fails
                // and a full re-login has to rejoin the rooms.
                if (!running) break
                core.onState(account.id, ConnectionState("error", "", "Connection lost"))
            } catch (e: Exception) {
                online = false
                // A failed attempt before any authenticated session is not resumable. Recreate
                // the connection next time so a half-initialised socket cannot poison every retry.
                if (connection?.isAuthenticated != true && connection?.isConnected != true) {
                    runCatching { connection?.disconnect() }
                    connection = null
                    sessionConfigured = false
                }
                if (!running) break
                core.onState(account.id, ConnectionState("error", "", friendlyError(e)))
            }
            if (!running) break
            var wait = reconnectDelay
            while (wait > 0 && running) { delay(1000); wait -= 1000 }
            reconnectDelay = (reconnectDelay * 2).coerceAtMost(core.settings.int("advanced.reconnect_cap") * 60_000L)
        }
    }

    private fun friendlyError(e: Throwable): String {
        val m = e.message ?: e.javaClass.simpleName
        return when {
            m.contains("authentication", true) -> "Authentication failed. Check your password."
            m.contains("certificate", true) || m.contains("SSL", true) -> "The server's certificate could not be verified."
            m.contains("UnknownHost", true) || m.contains("resolve", true) -> "The server could not be found."
            m.contains("timeout", true) -> "The connection timed out."
            else -> m
        }
    }


    private fun certFingerprint(cert: java.security.cert.Certificate): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            .joinToString(":") { "%02X".format(it) }

    private fun systemTrustManager(): javax.net.ssl.X509TrustManager? = runCatching {
        val tmf = javax.net.ssl.TrustManagerFactory.getInstance(
            javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()
        )
        tmf.init(null as java.security.KeyStore?)
        tmf.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().firstOrNull()
    }.getOrNull()

    private fun tofuTrustManager(): javax.net.ssl.X509TrustManager {
        val systemTm = systemTrustManager()
        return object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) {
                if (chain.isNullOrEmpty()) throw java.security.cert.CertificateException("No certificate")
                chain[0].checkValidity()
                val fp = certFingerprint(chain[0])
                val caTrusted = runCatching {
                    systemTm?.checkServerTrusted(chain, authType)
                    systemTm != null
                }.getOrDefault(false)
                val key = "certificate.pin.${account.id}"
                val saved = core.settings.string(key, "")
                if (!caTrusted) {
                    if (saved.isBlank()) core.settings.setString(key, fp)
                    else if (!saved.equals(fp, ignoreCase = true)) {
                        throw java.security.cert.CertificateException("The server's certificate changed. Clear the app data for this account or verify the new fingerprint in the XML console.")
                    }
                } else if (saved.isNotBlank() && !saved.equals(fp, ignoreCase = true)) {
                    // Update pin when a CA-trusted cert rotates normally.
                    core.settings.setString(key, fp)
                }
                core.addXmlLog(account.id, false, "server certificate SHA-256 $fp (ca=$caTrusted)")
            }
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> =
                systemTm?.acceptedIssuers ?: emptyArray()
        }
    }

    private fun createConnection(): WardXmppConnection {
        val domain = account.domain
        val builder = XMPPTCPConnectionConfiguration.builder()
            .setXmppDomain(domain)
            .setUsernameAndPassword(account.localpart, password)
            .setResource(opt("resource", "Ward Android").ifBlank { "Ward Android" })
            .setCompressionEnabled(true)
            .setSendPresence(false)
            .setConnectTimeout(30_000)
            .setSecurityMode(ConnectionConfiguration.SecurityMode.required)
        builder.setCustomX509TrustManager(tofuTrustManager())
        builder.setHostnameVerifier { hostname, session ->
            val defaultVerifier = javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier()
            if (defaultVerifier.verify(hostname, session)) return@setHostnameVerifier true
            val peer = runCatching { session.peerCertificates.firstOrNull() }.getOrNull() ?: return@setHostnameVerifier false
            val saved = core.settings.string("certificate.pin.${account.id}", "")
            saved.isNotBlank() && saved.equals(certFingerprint(peer), ignoreCase = true)
        }
        val host = opt("host")
        if (host.isNotBlank()) builder.setHost(host).setPort(opt("port", "5222").toIntOrNull() ?: 5222)
        else opt("port").toIntOrNull()?.let { builder.setPort(it) }
        val conn = WardXmppConnection(builder.build()) { message ->
            core.addXmlLog(account.id, true, message)
        }
        // XEP-0198 has to be enabled before the stream is opened. Resumption also requires the
        // same connection object across reconnect attempts, which is why doConnect() reuses it.
        conn.setUseStreamManagement(true)
        conn.setUseStreamManagementResumption(true)
        conn.setPreferredResumptionTime(300)
        conn.addConnectionListener(object : AbstractConnectionListener() {
            override fun connected(c: XMPPConnection) {
                core.addXmlLog(account.id, false, "connected to ${c.host}:${c.port}")
            }
            override fun connectionClosed() {
                online = false
                if (running) core.onState(account.id, ConnectionState("offline", "", "Disconnected"))
            }
            override fun connectionClosedOnError(e: Exception) {
                online = false
                core.addXmlLog(account.id, false, "connection error: ${e.message}\n${e.stackTraceToString()}")
            }
        })
        return conn
    }

    private fun doConnect() {
        val conn = connection ?: createConnection().also { connection = it }
        core.onState(account.id, ConnectionState("connecting", "Securing the connection…"))
        mamSynced = false
        conn.connect()
        // When a stream is resumable Smack intentionally keeps isAuthenticated() true; calling
        // login() is what sends <resume>. Without this check the session would never use the
        // stream it is holding open for resumption.
        val attemptingResume = conn.isDisconnectedButSmResumptionPossible()
        // The server may start replaying stanzas as soon as it accepts <resume>, before login()
        // returns. Mark the session online first so those messages are not discarded.
        if (attemptingResume) online = true
        if (!conn.isAuthenticated || attemptingResume) {
            conn.login(account.localpart, password,
                Resourcepart.from(opt("resource", "Ward Android").ifBlank { "Ward Android" }))
        }
        val resumed = conn.streamWasResumed()
        online = true
        core.onState(account.id, ConnectionState("online"))
        if (resumed) {
            core.addXmlLog(account.id, false,
                "XEP-0198 stream resumed; unacknowledged stanzas were replayed by the server")
            // Messages composed while the socket was down still need to be sent.
            scope.launch { runCatching { flushOutbox() } }
        } else {
            core.addXmlLog(account.id, false,
                "signed in as ${account.jid} (stream management ${if (conn.isSmEnabled) "enabled" else "unavailable"})")
            afterLogin(conn, firstSession = !sessionConfigured)
            sessionConfigured = true
        }
    }

    private fun afterLogin(conn: XMPPTCPConnection, firstSession: Boolean) {
        // A full re-login means any previous MUC joins are gone; a resumed stream keeps them.
        if (!firstSession) rooms.clear()
        try {
            val presence = Presence(Presence.Type.available)
            conn.sendStanza(presence)
        } catch (_: Exception) {}
        val disco = ServiceDiscoveryManager.getInstanceFor(conn)
        disco.addIdentity(DiscoverInfo.Identity("client", "Ward", "phone"))
        for (feature in listOf(
            "urn:xmpp:jingle:1", "urn:xmpp:jingle:apps:rtp:1",
            "urn:xmpp:jingle:apps:rtp:audio", "urn:xmpp:jingle:apps:rtp:video",
            "urn:xmpp:jingle:transports:ice-udp:1", "urn:xmpp:jingle:apps:dtls:0",
            "urn:xmpp:jingle-message:0", "urn:ietf:rfc:3264", PqService.NS, "${PqService.DEVICES}+notify"
        )) disco.addFeature(feature)
        if (firstSession) {
            setupRoster(conn)
            setupMessageListeners(conn)
            setupManagers(conn)
        } else {
            // Listeners and managers stay attached to the reused connection. Refresh the roster
            // so changes made while offline are reflected without adding duplicate listeners.
            roster?.let { r ->
                scope.launch {
                    runCatching { r.reloadAndWait() }
                    syncRoster(r)
                }
            }
        }
        scope.launch {
            if (firstSession || omemo == null) runCatching { setupOmemo(conn) }
            if (firstSession || omemo2 == null) runCatching { setupOmemo2(conn) }
            if (firstSession || pq == null) runCatching { setupPq(conn) }
            if (firstSession || admin == null) runCatching { setupAdmin(conn) }
            if (firstSession) runCatching { setupOpenPgp(conn) }
            runCatching { syncMam(conn) }
            runCatching { joinBookmarks() }
            runCatching { syncPepBookmarks(conn) }
            runCatching { flushOutbox() }
        }
    }

    private fun setupRoster(conn: XMPPConnection) {
        synchronized(avatarWatches) { avatarWatches.clear() }
        synchronized(avatarFetches) { avatarFetches.clear() }
        synchronized(vcardAvatarFetches) { vcardAvatarFetches.clear() }
        synchronized(vcardAvatarMisses) { vcardAvatarMisses.clear() }
        // The Roster instance is usually created when the connection is created, i.e. before this
        // method runs. Set both the static default and the existing instance to manual, otherwise
        // Smack silently rejects every incoming subscription request before the UI can see it.
        Roster.setDefaultSubscriptionMode(Roster.SubscriptionMode.manual)
        val roster = Roster.getInstanceFor(conn)
        roster.setSubscriptionMode(Roster.SubscriptionMode.manual)
        this.roster = roster
        setupSubscriptionListener(conn)
        roster.addRosterListener(object : RosterListener {
            override fun entriesAdded(addresses: Collection<Jid>) = syncRoster(roster)
            override fun entriesUpdated(addresses: Collection<Jid>) = syncRoster(roster)
            override fun entriesDeleted(addresses: Collection<Jid>) = syncRoster(roster)
            override fun presenceChanged(presence: Presence) {
                val from = presence.from ?: return
                if (from.asEntityBareJidIfPossible() == null) return
                scope.launch {
                    val jid = from.asBareJid().toString()
                    val c = core.dao.contact(account.id, jid)
                    // A subscription request must surface even when the contact row already exists: after
                    // removing each other the old row survives with subscription "none".
                    if (presence.type == Presence.Type.subscribe) requestSubscription(jid, "")
                    else if (c != null) updateContactPresence(c, presence)
                }
            }
        })
        syncRoster(roster)
        roster.reloadAndWait()
        syncRoster(roster)
        scope.launch {
            runCatching { publishLocalAvatarIfDirty(conn) }
            watchAvatar(conn, account.jid, own = true)
        }
    }

    private fun syncRoster(roster: Roster) {
        scope.launch {
            val existing = mutableSetOf<String>()
            for (entry in roster.entries) {
                val jid = entry.jid.toString()
                existing.add(jid)
                val pres = roster.getPresence(entry.jid)
                val subscription = when {
                    entry.canSeeHisPresence() && entry.canSeeMyPresence() -> "both"
                    entry.canSeeMyPresence() -> "from"
                    entry.canSeeHisPresence() -> "to"
                    else -> "none"
                }
                val old = core.dao.contact(account.id, jid)
                core.dao.insertContact(ContactEntity(account.id, jid,
                    rosterName = entry.name ?: old?.rosterName ?: "",
                    groups = entry.groups.joinToString(", ") { it.name },
                    subscription = subscription,
                    ask = if (entry.isSubscriptionPending) "subscribe" else "",
                    inRoster = true, blocked = old?.blocked ?: false,
                    presence = if (pres != null && pres.isAvailable) showOf(pres) else old?.presence ?: "offline",
                    status = pres?.status ?: old?.status ?: "",
                    nickname = old?.nickname ?: "", avatar = old?.avatar ?: ""))
                connection?.let { watchAvatar(it, jid) }
                if (pres != null && pres.isAvailable) probePeerCapabilities(jid)
            }
            // remove contacts no longer in the roster, keeping chat-only contacts
            for (c in core.dao.contactsNow(account.id)) {
                if (c.inRoster && c.jid !in existing) core.dao.insertContact(c.copy(inRoster = false))
            }
        }
    }

    private fun updateContactPresence(c: ContactEntity, p: Presence) {
        scope.launch {
            if (p.type == Presence.Type.unavailable) {
                core.dao.insertContact(c.copy(presence = "offline", status = "", lastSeen = System.currentTimeMillis()))
            } else {
                core.dao.insertContact(c.copy(presence = showOf(p), status = p.status ?: ""))
                probePeerCapabilities(c.jid, specificFullJid = p.from?.toString())
                val hash = vcardPhotoHash(p)
                if (hash.isNotBlank() && !avatarHashCached(hash)) {
                    fetchVCardAvatar(c.jid, hash)
                }
            }
        }
    }

    /** XEP-0153: a presence update can advertise a vCard photo hash instead of a PEP avatar. */
    private fun vcardPhotoHash(p: Presence): String {
        val xml = p.toXML(XmlEnvironment.EMPTY).toString()
        val photo = runCatching {
            parseXml(xml).getElementsByTagNameNS("vcard-temp:x:update", "photo").item(0)
                as? org.w3c.dom.Element
        }.getOrNull() ?: return ""
        val hash = photo.textContent?.trim().orEmpty()
        return if (hash.length in 8..128 && hash.all { it.isLetterOrDigit() }) hash else ""
    }

    private fun avatarHashCached(hash: String): Boolean {
        val dir = File(core.context.filesDir, "avatars")
        if (!dir.isDirectory) return false
        return dir.listFiles()?.any { it.name.startsWith(hash.filter { c -> c.isLetterOrDigit() }) } == true
    }

    private fun fetchVCardAvatar(jid: String, hash: String) {
        val key = "$jid|$hash"
        synchronized(vcardAvatarMisses) { if (key in vcardAvatarMisses) return }
        synchronized(vcardAvatarFetches) { if (!vcardAvatarFetches.add(key)) return }
        scope.launch(Dispatchers.IO) {
            try {
                val conn = connection ?: return@launch
                val bare = runCatching { JidCreate.entityBareFrom(jid) }.getOrNull() ?: return@launch
                val card = org.jivesoftware.smackx.vcardtemp.VCardManager.getInstanceFor(conn).loadVCard(bare)
                val bytes = card.avatar
                if (bytes == null || bytes.isEmpty()) {
                    synchronized(vcardAvatarMisses) { vcardAvatarMisses.add(key) }
                    return@launch
                }
                val file = avatarFile(hash, card.avatarMimeType ?: "image/jpeg")
                file.parentFile?.mkdirs()
                withContext(Dispatchers.IO) { file.writeBytes(bytes) }
                val uri = Uri.fromFile(file).toString()
                if (jid == account.jid) {
                    val acc = core.dao.account(account.id) ?: return@launch
                    if (acc.avatar != uri) {
                        core.updateAccount(acc.copy(avatar = uri))
                        account = account.copy(avatar = uri)
                    }
                } else {
                    val contact = core.dao.contact(account.id, jid) ?: return@launch
                    if (contact.avatar != uri) {
                        core.dao.insertContact(contact.copy(avatar = uri))
                        core.dao.chat(account.id, jid)?.let { core.dao.updateChat(it.copy(avatar = uri)) }
                    }
                }
            } finally {
                synchronized(vcardAvatarFetches) { vcardAvatarFetches.remove(key) }
            }
        }
    }

    private fun showOf(p: Presence): String = when (p.mode ?: Presence.Mode.available) {
        Presence.Mode.chat, Presence.Mode.available -> "available"
        Presence.Mode.away -> "away"; Presence.Mode.xa -> "xa"; Presence.Mode.dnd -> "dnd"
    }

    private fun setupManagers(conn: XMPPConnection) {
        runCatching {
            val carbon = CarbonManager.getInstanceFor(conn)
            carbon.enableCarbons()
        }
        runCatching {
            val receipts = DeliveryReceiptManager.getInstanceFor(conn)
            receipts.setAutoReceiptMode(DeliveryReceiptManager.AutoReceiptMode.always)
            receipts.addReceiptReceivedListener(ReceiptReceivedListener { _, _, id, _ ->
                scope.launch { markReceipt(id, delivered = true) }
            })
        }
        runCatching {
            ChatMarkersManager.getInstanceFor(conn).addIncomingChatMarkerMessageListener { state, message, _ ->
                val id = message.ext("displayed", Ns.MARKERS)?.getAttributeValue("id")
                    ?: message.ext("received", Ns.MARKERS)?.getAttributeValue("id") ?: return@addIncomingChatMarkerMessageListener
                scope.launch { markReceipt(id, delivered = true, displayed = state == org.jivesoftware.smackx.chat_markers.ChatMarkersState.displayed) }
            }
        }
        runCatching {
            ChatStateManager.getInstance(conn).addChatStateListener(object : ChatStateListener {
                override fun stateChanged(chat: Chat, state: ChatState, message: Message) {
                    val jid = message.from?.asBareJid()?.toString() ?: return
                    if (!core.settings.bool("chats.show_typing")) return
                    scope.launch {
                        val c = core.dao.chat(account.id, jid) ?: return@launch
                        if (state == ChatState.composing) core.setTyping(c.id, c.displayName)
                        else core.setTyping(c.id, "")
                    }
                }
            })
        }
        runCatching {
            val pm = org.jivesoftware.smackx.ping.PingManager.getInstanceFor(conn)
            pm.setPingInterval(core.settings.int("advanced.keepalive").coerceAtLeast(30))
        }
        runCatching { setupPepBookmarks(conn) }
    }

    /**
     * XEP-0402 bookmarks live in PEP, not in the legacy storage:bookmarks private data. GTK Ward,
     * Conversations and most current clients publish them there, so listen for changes and join
     * rooms that were bookmarked on another device while Ward is already connected.
     */
    private fun setupPepBookmarks(conn: XMPPConnection) {
        val pep = PepManager.getInstanceFor(conn)
        pep.addPepListener(object : PepListener {
            override fun eventReceived(from: EntityBareJid, event: EventElement, message: Message) {
                val own = runCatching { JidCreate.entityBareFrom(account.jid) }.getOrNull() ?: return
                if (from != own) return
                val node = event.event?.node ?: return
                if (node != BOOKMARK2_NS) return
                core.addXmlLog(account.id, false, "PEP bookmark event on $node")
                scope.launch { runCatching { syncPepBookmarks(conn) } }
            }
        })
    }

    private suspend fun syncPepBookmarks(conn: XMPPConnection) {
        val pep = PepManager.getInstanceFor(conn)
        val node = runCatching { pep.pepPubSubManager.getLeafNode(BOOKMARK2_NS) }
            .onFailure { core.addXmlLog(account.id, false, "PEP bookmarks unavailable: ${it.message}") }
            .getOrNull() ?: return
        val items = runCatching { node.getItems<Item>() }
            .onFailure { core.addXmlLog(account.id, false, "PEP bookmarks fetch failed: ${it.message}") }
            .getOrElse { return }
        core.addXmlLog(account.id, false, "PEP bookmarks: ${items.size} item(s)")
        for (item in items) {
            val roomJid = item.id ?: continue
            val raw = item.toXML(XmlEnvironment.EMPTY).toString()
            val conf = runCatching {
                val doc = parseXml(raw)
                doc.getElementsByTagNameNS(BOOKMARK2_NS, "conference").item(0) as? org.w3c.dom.Element
            }.getOrNull() ?: continue
            if (conf.getAttribute("autojoin") == "false") continue
            fun childText(name: String): String =
                (conf.getElementsByTagNameNS(BOOKMARK2_NS, name).item(0) as? org.w3c.dom.Element)
                    ?.textContent.orEmpty()
            val name = conf.getAttribute("name").ifBlank { roomJid.substringBefore('@') }
            val chat = core.ensureChat(account.id, roomJid, "groupchat", name)
            core.addXmlLog(account.id, false, "PEP bookmark: joining $roomJid")
            joinRoomNow(chat, childText("nick"), childText("password"))
        }
    }

    private fun setupSubscriptionListener(conn: XMPPConnection) {
        val r = roster ?: Roster.getInstanceFor(conn).also { roster = it }
        r.setSubscriptionMode(Roster.SubscriptionMode.manual)
        r.addSubscribeListener(object : SubscribeListener {
            override fun processSubscribe(from: Jid, subscribeRequest: Presence): SubscribeListener.SubscribeAnswer? {
                val bare = from.asBareJid().toString()
                if (bare != account.jid) {
                    scope.launch {
                        if (core.dao.contact(account.id, bare)?.blocked == true) return@launch
                        val chat = core.ensureChat(account.id, bare, "chat")
                        core.dao.updateChat(chat.copy(isRequest = true))
                        core.dao.insertRequest(RequestEntity(account.id, bare, "subscription",
                            "wants to add you to their contact list", chat.id))
                        core.addXmlLog(account.id, true, "Contact request from $bare")
                    }
                }
                // null = leave it pending for the user instead of auto-approving or rejecting.
                return null
            }
        })
    }

    private fun Message.isForwardingWrapper() =
        getExtensionElement("sent", Ns.CARBONS) != null || getExtensionElement("received", Ns.CARBONS) != null ||
            getExtensionElement("result", Ns.MAM) != null

    private fun hasEncryptedElement(raw: String, ns: String): Boolean =
        raw.contains(ns) && Regex("<encrypted\\b[^>]*xmlns=['\"]${Regex.escape(ns)}['\"]").containsMatchIn(raw)

    private fun setupMessageListeners(conn: XMPPConnection) {
        conn.addAsyncStanzaListener({ stanza ->
            try {
            if (stanza is Message) {
                core.addXmlLog(account.id, true, stanza.toXML(XmlEnvironment.EMPTY).toString())
                if (!online) {
                    when (offlineIncomingAction(online, conn.isConnected, conn.isAuthenticated)) {
                        OfflineIncoming.RECOVER -> {
                            // The stream is up and delivering, so the flag is stale. Trust the stream.
                            online = true
                            core.addXmlLog(account.id, false, "Stanza arrived on a live stream while marked offline; marking online")
                        }
                        OfflineIncoming.DROP -> core.addXmlLog(account.id, false,
                            "Dropped incoming stanza from ${stanza.from}: stream is down")
                        OfflineIncoming.PROCESS -> Unit
                    }
                }
                if (stanza.type != Message.Type.groupchat) {
                    // A carbon copy (XEP-0280) or an archive result (XEP-0313) wraps the real
                    // message. The carbon listener below and syncMam handle the inner message;
                    // decrypting the wrapper here used up its OMEMO keys before they got to it.
                    if (stanza.isForwardingWrapper()) return@addAsyncStanzaListener
                    if (stanza.type == Message.Type.headline || stanza.type == Message.Type.error) return@addAsyncStanzaListener
                    val raw = stanza.toXML(XmlEnvironment.EMPTY).toString()
                    if (raw.contains("http://jabber.org/protocol/pubsub#event")) return@addAsyncStanzaListener
                    if (raw.contains("urn:xmpp:jingle-message:0")) {
                        call.onJmi(stanza, raw)
                        return@addAsyncStanzaListener
                    }
                    val envelope2 = hasEncryptedElement(raw, Ns.OMEMO2)
                    val envelopePq = hasEncryptedElement(raw, Ns.PQ)
                    val pgp = stanza.ext("openpgp", Ns.OPENPGP) != null
                    val enc = stanza.getExtensionElement("encrypted", Ns.OMEMO) != null || envelope2 || envelopePq || pgp
                    if (!envelope2 && !envelopePq && !pgp && stanza.getExtensionElement("encrypted", Ns.OMEMO) != null) {
                        val ownId = omemo?.ownDevice?.deviceId
                        val hasKeyForUs = ownId != null && Regex("rid=['\"]$ownId['\"]").containsMatchIn(raw)
                        if (!hasKeyForUs) {
                            val sender = stanza.from?.asEntityBareJidIfPossible()?.toString()
                            if (sender != null) scope.launch { refreshLegacyDeviceList(sender, force = true) }
                        }
                    }
                    if (pgp) {
                        scope.launch { processPgp(stanza) }
                    } else if (envelopePq) {
                        scope.launch { processPq(stanza, null, raw) }
                    } else if (envelope2) {
                        scope.launch { processOmemo2(stanza, null, raw) }
                    } else if (!enc) processMessage(stanza, directionOverride = null)
                }
            }
            } catch (e: Exception) {
                core.addXmlLog(account.id, true, "message listener error: ${e.stackTraceToString()}")
            }
        }, null)
        // Jingle IQs are requests: Smack delivers those only to an IQ request handler, never to
        // stanza listeners. The raw provider also avoids Smack's built-in Jingle parser closing
        // the connection on GTK's <group semantics='BUNDLE'> element.
        JingleIqs.register(conn, call)
        conn.addStanzaInterceptor({ stanza ->
            if (stanza is Message) core.addXmlLog(account.id, false, stanza.toXML(XmlEnvironment.EMPTY).toString())
        }, null)
        runCatching {
            CarbonManager.getInstanceFor(conn).addCarbonCopyReceivedListener(object : CarbonCopyReceivedListener {
                // Smack passes the copied message first and the <message> that carried it second.
                override fun onCarbonCopyReceived(direction: CarbonExtension.Direction, carbonCopy: Message, wrappingMessage: Message) {
                    try {
                    if (carbonCopy.type == Message.Type.groupchat) return
                    val dir = if (direction == CarbonExtension.Direction.sent) 1 else 0
                    val raw = carbonCopy.toXML(XmlEnvironment.EMPTY).toString()
                    when {
                        raw.contains("urn:xmpp:jingle-message:0") -> call.onJmiCarbon(dir == 1, carbonCopy, raw)
                        hasEncryptedElement(raw, Ns.PQ) -> scope.launch { processPq(carbonCopy, dir, raw) }
                        hasEncryptedElement(raw, Ns.OMEMO2) -> scope.launch { processOmemo2(carbonCopy, dir, raw) }
                        // legacy OMEMO copies arrive through OmemoMessageListener.onOmemoCarbonCopyReceived
                        carbonCopy.getExtensionElement("encrypted", Ns.OMEMO) != null -> {
                            val ownId = runCatching { omemo?.ownDevice?.deviceId }.getOrNull()
                            val hasPayload = Regex("<payload\\b").containsMatchIn(raw)
                            val forUs = ownId != null && Regex("rid=['\"]$ownId['\"]").containsMatchIn(raw)
                            if (forUs && hasPayload) {
                                val from = carbonCopy.from?.asEntityBareJidIfPossible()?.toString()
                                    ?: carbonCopy.from?.toString() ?: "unknown"
                                val sid = Regex("sid=['\"](\\d+)['\"]").find(raw)?.groupValues?.get(1) ?: "?"
                                if (!omemoReady) {
                                    core.addXmlLog(account.id, true,
                                        "Legacy OMEMO decrypt failed for carbon copy from $from/$sid: legacy OMEMO not ready")
                                } else {
                                    val carbonKey = System.identityHashCode(carbonCopy)
                                    scope.launch {
                                        delay(2_500L)
                                        if (decryptedLegacyCarbons.remove(carbonKey) == null) {
                                            core.addXmlLog(account.id, true,
                                                "Legacy OMEMO decrypt failed for carbon copy from $from/$sid (id=${carbonCopy.stanzaId ?: "none"})")
                                        }
                                    }
                                }
                            }
                        }
                        carbonCopy.ext("openpgp", Ns.OPENPGP) != null -> if (dir == 0) scope.launch { processPgp(carbonCopy) }
                        else -> processMessage(carbonCopy, directionOverride = dir)
                    }
                    } catch (e: Exception) {
                        core.addXmlLog(account.id, true, "carbon listener error: ${e.stackTraceToString()}")
                    }
                }
            })
        }
    }

    private fun setupOmemo(conn: XMPPConnection) {
        if (!core.settings.bool("encryption.legacy_omemo")) return
        val resetFlag = File(core.context.filesDir, "reset-legacy-omemo")
        if (resetFlag.exists()) {
            runCatching {
                PubSubManager.getInstanceFor(conn, conn.user.asBareJid())
                    .deleteNode("eu.siacs.conversations.axolotl.devicelist")
            }
            resetFlag.delete()
        }
        try {
            // SignalOmemoService registers itself globally with Smack. Calling setup() a second
            // time (multiple accounts, a reconnect, or the legacy retry path) throws
            // "An OmemoService is already registered." Set it up once per process instead.
            val service = synchronized(omemoSetupLock) {
                if (!signalOmemoSetupDone) {
                    SignalOmemoService.acknowledgeLicense()
                    try {
                        SignalOmemoService.setup()
                    } catch (e: Exception) {
                        if (e.message?.contains("already registered", ignoreCase = true) != true) throw e
                        core.addXmlLog(account.id, false, "OMEMO service was already registered; reusing it")
                    }
                    signalOmemoSetupDone = true
                }
                SignalOmemoService.getInstance()
            }
            val root = File(core.context.filesDir, "omemo")
            synchronized(omemoSetupLock) {
                if (service.omemoStoreBackend == null) {
                    val setter = service.javaClass.methods.firstOrNull { it.name == "setOmemoStoreBackend" }
                    setter?.invoke(service, SignalFileBasedOmemoStore(root))
                }
            }
            OmemoConfiguration.setAddOmemoHintBody(false)
            val mgr = OmemoManager.getInstanceFor(conn)
            mgr.setTrustCallback(object : OmemoTrustCallback {
                override fun getTrust(device: OmemoDevice, fingerprint: OmemoFingerprint): TrustState {
                    val saved = runBlocking(Dispatchers.IO) {
                        core.dao.devicesOnce(account.id, device.jid.toString()).firstOrNull { it.deviceId == device.deviceId.toLong() && it.protocol == "omemo" }
                    }
                    if (saved != null) return when (saved.trust) {
                        "verified", "trusted" -> TrustState.trusted
                        "distrusted" -> TrustState.untrusted
                        else -> TrustState.undecided
                    }
                    return if (core.settings.string("encryption.trust") == "btbv") {
                        runBlocking(Dispatchers.IO) {
                            core.dao.insertDevice(DeviceEntity(account.id, device.jid.toString(), device.deviceId.toLong(),
                                fingerprint.toString(), trust = "trusted"))
                        }
                        TrustState.trusted
                    } else TrustState.undecided
                }
                override fun setTrust(device: OmemoDevice, fingerprint: OmemoFingerprint, state: TrustState) {
                    val trust = when (state) {
                        TrustState.trusted -> "trusted"; TrustState.untrusted -> "distrusted"; else -> "undecided"
                    }
                    runBlocking(Dispatchers.IO) {
                        core.dao.insertDevice(DeviceEntity(account.id, device.jid.toString(), device.deviceId.toLong(),
                            fingerprint.toString(), trust = trust))
                    }
                }
            })
            mgr.initialize()
            synchronized(legacyDeviceRefreshes) { legacyDeviceRefreshes.clear() }
            openLegacyBundleNodes(conn, mgr)
            openLegacyDeviceListNode(conn)
            omemo = mgr
            omemoReady = true
            mgr.addOmemoMessageListener(object : OmemoMessageListener {
                override fun onOmemoMessageReceived(stanza: Stanza, decrypted: OmemoMessage.Received) {
                    if (stanza is Message) {
                        val trust = if (omemo?.let { runCatching { it.isTrustedOmemoIdentity(decrypted.senderDevice, decrypted.sendersFingerprint) }.getOrDefault(false) } == true) "trusted" else "undecided"
                        processMessage(stanza, directionOverride = null, decryptedBody = decrypted.body, senderDevice = decrypted.senderDevice.deviceId.toLong(), trust = trust, encrypted = "omemo")
                    }
                }
                override fun onOmemoCarbonCopyReceived(direction: CarbonExtension.Direction, carbonCopy: Message, wrappingMessage: Message, decrypted: OmemoMessage.Received) {
                    val now = System.currentTimeMillis()
                    decryptedLegacyCarbons[System.identityHashCode(carbonCopy)] = now
                    if (decryptedLegacyCarbons.size > 100) {
                        decryptedLegacyCarbons.entries.removeIf { now - it.value > 60_000L }
                    }
                    val dir = if (direction == CarbonExtension.Direction.sent) 1 else 0
                    processMessage(carbonCopy, directionOverride = dir, decryptedBody = decrypted.body,
                        senderDevice = decrypted.senderDevice.deviceId.toLong(), encrypted = "omemo")
                }
            })
            mgr.addOmemoMucMessageListener(object : OmemoMucMessageListener {
                override fun onOmemoMucMessageReceived(muc: MultiUserChat, stanza: Stanza, decrypted: OmemoMessage.Received) {
                    if (stanza is Message) processGroupMessage(muc, stanza, decryptedBody = decrypted.body,
                        senderDevice = decrypted.senderDevice.deviceId.toLong(), encrypted = "omemo")
                }
            })
            refreshOwnDevices()
        } catch (e: Exception) {
            core.addXmlLog(account.id, false, "OMEMO unavailable: ${e.message}")
        }
    }

    /**
     * Smack publishes legacy OMEMO bundles without publish-options. Prosody then creates the
     * per-device bundle node with access_model=presence, so a contact who is not currently
     * subscribed (for example directly after deleting and re-adding each other) cannot fetch the
     * bundle. Other clients then report "SenderNotFound" for every message we send.
     */
    private fun openLegacyBundleNodes(conn: XMPPConnection, mgr: OmemoManager) {
        val own = runCatching { mgr.ownDevice }.getOrNull() ?: return
        val localIds = runCatching {
            SignalOmemoService.getInstance().omemoStoreBackend.localDeviceIdsOf(own.jid).toList()
        }.getOrDefault(emptyList())
        val ids = (localIds + own.deviceId).distinct()
        val pm = PubSubManager.getInstanceFor(conn, conn.user.asBareJid())
        for (id in ids) {
            val nodeName = "eu.siacs.conversations.axolotl.bundles:$id"
            runCatching {
                val node = pm.getLeafNode(nodeName)
                val form = node.getNodeConfiguration().fillableForm
                form.setAccessModel(AccessModel.open)
                form.setPersistentItems(true)
                form.setMaxItems(1)
                node.sendConfigurationForm(form)
                core.addXmlLog(account.id, false, "Legacy OMEMO bundle $nodeName is open")
            }.onFailure {
                core.addXmlLog(account.id, false, "Could not open legacy OMEMO bundle $nodeName: ${it.message}")
            }
        }
    }

    /**
     * Smack creates the legacy device-list node with Prosody's default access_model=presence.
     * Contacts who are not presence subscribers then cannot read the list, so they keep encrypting
     * for old devices. GTK publishes this node as open with a single persistent item.
     */
    private fun openLegacyDeviceListNode(conn: XMPPConnection) {
        val nodeName = "eu.siacs.conversations.axolotl.devicelist"
        runCatching {
            val pm = PubSubManager.getInstanceFor(conn, conn.user.asBareJid())
            val node = runCatching { pm.getLeafNode(nodeName) }.getOrElse { pm.getOrCreateLeafNode(nodeName) }
            val form = node.getNodeConfiguration().fillableForm
            form.setAccessModel(AccessModel.open)
            form.setPersistentItems(true)
            form.setMaxItems(1)
            node.sendConfigurationForm(form)
            core.addXmlLog(account.id, false, "Legacy OMEMO device list is open")
        }.onFailure {
            core.addXmlLog(account.id, false, "Could not open legacy OMEMO device list: ${it.message}")
        }
    }

    private fun refreshLegacyDeviceList(jid: String, force: Boolean = false) {
        val mgr = omemo ?: return
        val bare = runCatching { JidCreate.entityBareFrom(jid) }.getOrNull() ?: return
        synchronized(legacyDeviceRefreshes) {
            if (!force && !legacyDeviceRefreshes.add(bare.toString())) return
        }
        runCatching { mgr.requestDeviceListUpdateFor(bare) }
            .onFailure {
                synchronized(legacyDeviceRefreshes) { legacyDeviceRefreshes.remove(bare.toString()) }
                core.addXmlLog(account.id, false, "Legacy OMEMO device refresh for $bare failed: ${it.message}")
            }
    }

    /**
     * Smack's file store has the identity key pair in
     * omemo/OMEMO_Store/<jid>/<deviceId>/identityKeyPair.  Loading it through the store can fail
     * when the manager is still settling, so read the file directly as a fallback. The bytes use
     * the same serialized IdentityKeyPair format as the OMEMO 2 implementation.
     */
    private fun findLegacyIdentityBytes(deviceId: Int?): ByteArray? {
        val expected = runCatching {
            omemo?.ownFingerprint?.toString()?.replace(":", "")?.lowercase()
        }.getOrNull()
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        val roots = listOf(File(core.context.filesDir, "omemo"), core.context.filesDir)
        for (root in roots) {
            if (!root.isDirectory) continue
            val files = root.walkTopDown()
                .filter { it.isFile && it.name == "identityKeyPair" }
                .filter { f ->
                    val path = f.path
                    path.contains(account.localpart) || path.contains(account.jid)
                }
                .toList()
            if (files.isEmpty()) continue
            val ordered = if (deviceId != null) {
                files.sortedByDescending { it.parentFile?.name == deviceId.toString() }
            } else {
                files.sortedByDescending { it.lastModified() }
            }
            for (f in ordered) {
                if (deviceId != null && f.parentFile?.name != deviceId.toString()) continue
                val bytes = runCatching { f.readBytes() }.getOrNull() ?: continue
                val pair = runCatching { IdentityKeyPair(bytes) }.getOrNull() ?: continue
                if (expected == null || hex(pair.publicKey.publicKey.serializeEd()) == expected) return bytes
            }
            // The device directory may not match the manager's idea of its own id. Prefer the
            // identity whose fingerprint the legacy manager itself reports.
            for (f in files.sortedByDescending { it.lastModified() }) {
                val bytes = runCatching { f.readBytes() }.getOrNull() ?: continue
                val pair = runCatching { IdentityKeyPair(bytes) }.getOrNull() ?: continue
                if (expected == null || hex(pair.publicKey.publicKey.serializeEd()) == expected) return bytes
            }
        }
        return null
    }

    private fun setupOmemo2(conn: XMPPConnection) {        try {
            // OMEMO 2 must use the same identity as legacy OMEMO: other clients store one identity
            // per device id, derived from the legacy bundle. Even when legacy OMEMO is disabled, its
            // store may still hold the identity that contacts already cached.
            val legacy = runCatching {
                val bare = JidCreate.entityBareFrom(account.jid)
                val store = (SignalOmemoService.getInstance().omemoStoreBackend as? SignalFileBasedOmemoStore)
                    ?: SignalFileBasedOmemoStore(File(core.context.filesDir, "omemo"))
                val ownId = omemo?.ownDevice?.deviceId ?: store.localDeviceIdsOf(bare).lastOrNull()
                val identity = ownId?.let {
                    store.loadOmemoIdentityKeyPair(OmemoDevice(bare, it)).serialize()
                }
                ownId to identity
            }.getOrNull()
            val legacyId = legacy?.first ?: omemo?.ownDevice?.deviceId
            var legacyIdentity = legacy?.second
            if (legacyIdentity == null) {
                legacyIdentity = findLegacyIdentityBytes(legacyId)
                if (legacyIdentity != null) {
                    core.addXmlLog(account.id, false,
                        "OMEMO 2 recovered the legacy identity from the OMEMO store file for device $legacyId")
                }
            }
            if (legacyIdentity == null) {
                // Do not disable OMEMO 2 just because the legacy identity could not be read. The
                // per-account OMEMO 2 state may already contain a usable identity; otherwise a
                // standalone identity is generated. Publishing under the legacy device id keeps the
                // envelope address stable, and a fresh bundle lets the contact build a session.
                core.addXmlLog(account.id, false,
                    "OMEMO 2 legacy identity unavailable; using stored or standalone OMEMO 2 identity")
            }
            val mgr = Omemo2(core, account, conn, legacyId, legacyIdentity)
            omemo2 = mgr
            var published = mgr.publish()
            if (!published) {
                core.addXmlLog(account.id, false, "OMEMO 2 first publish did not complete; retrying")
                published = mgr.publish()
            }
            mgr.watchOwnDeviceList()
            omemo2ListWatch?.cancel()
            omemo2ListWatch = scope.launch {
                // Keep the job alive across reconnects; only check the device list while the
                // session is actually online.
                while (running) {
                    delay(30_000L)
                    if (online) runCatching { omemo2?.ensureOwnDeviceListed() }
                }
            }
            runBlocking(Dispatchers.IO) {
                runCatching {
                    core.dao.insertDevice(DeviceEntity(account.id, account.jid, mgr.deviceId.toLong(),
                        mgr.fingerprint(), label = "This device (OMEMO 2)", trust = "verified",
                        own = true, thisDevice = false, protocol = "omemo2"))
                }
            }
            core.addXmlLog(account.id, false,
                "OMEMO 2 ready: device ${mgr.deviceId}, legacy device ${legacyId ?: "none"}, published=$published")
        } catch (e: Exception) {
            core.addXmlLog(account.id, false, "OMEMO 2 unavailable: ${e.stackTraceToString()}")
        }
    }

    private fun refreshOwnDevices() {
        val mgr = omemo ?: return
        val fp = runCatching { mgr.ownFingerprint }.getOrNull() ?: return
        val device = mgr.ownDevice
        runBlocking(Dispatchers.IO) {
            core.dao.insertDevice(DeviceEntity(account.id, account.jid, device.deviceId.toLong(), fp.toString(),
                label = "This device", trust = "verified", own = true, thisDevice = true))
        }
    }

    private fun removeOldOmemo2Devices(conn: XMPPConnection) {
        // 1.0.2 published OMEMO 2 keys with an identity key Ward for GTK rejects. Remove those
        // nodes so contacts fall back to our ordinary legacy OMEMO device.
        val mgr = PubSubManager.getInstanceFor(conn, conn.user.asBareJid())
        for (node in listOf("urn:xmpp:omemo:2:devices", "urn:xmpp:omemo:2:bundles")) {
            runCatching { mgr.deleteNode(node) }
        }
    }

    private fun setupAdmin(conn: XMPPConnection) {
        try {
            val service = AdminService(conn, account.domain)
            admin = service
            val commands = service.listCommands()
            core.onAdmin(account.id, commands)
            core.addXmlLog(account.id, false, "server commands: ${commands.size}")
        } catch (e: Exception) {
            core.addXmlLog(account.id, false, "ad-hoc commands unavailable: ${e.message}")
        }
    }

    // ============================================================ incoming messages
    private fun processMessage(msg: Message, directionOverride: Int?, decryptedBody: String? = null,
                               senderDevice: Long = 0, trust: String = "", encrypted: String = "",
                               timestampOverride: Long? = null, silentOverride: Boolean = false,
                               isHistory: Boolean = false) {
        if (!online) {
            core.addXmlLog(account.id, false, "Dropped message from ${msg.from}: session is offline")
            return
        }
        val from = msg.from ?: return
        var jid = from.asEntityBareJidIfPossible()?.toString() ?: return
        var outgoing = directionOverride == 1 || jid == account.jid
        if (directionOverride == 1 || (jid == account.jid && msg.to?.asEntityBareJidIfPossible() != null)) {
            val to = msg.to?.asEntityBareJidIfPossible()?.toString()
            if (to != null) jid = to
            outgoing = true
        }
        if (jid == account.jid && msg.to?.asBareJid()?.toString() == account.jid) outgoing = false
        val body = decryptedBody ?: msg.body ?: ""
        val stanzaId = msg.stanzaId ?: msg.ext("origin-id", Ns.SID)?.getAttributeValue("id") ?: JidUtil.randomId()
        // Archived messages carry their delay on the <forwarded> wrapper, not on the inner
        // stanza, so a re-sync has to pass it in or history is stamped with the sync time.
        val timestamp = timestampOverride
            ?: (msg.getExtension("delay", Ns.DELAY) as? DelayInformation)?.stamp?.time
            ?: (msg.getExtension("delay", "urn:xmpp:delay") as? DelayInformation)?.stamp?.time
            ?: System.currentTimeMillis()
        val reply = msg.ext("reply", Ns.REPLY)
        val target = msg.ext("replace", Ns.CORRECT)?.getAttributeValue("id")
        val retract = msg.ext("retract", Ns.RETRACT)?.getAttributeValue("id")
            ?: msg.ext("retract", Ns.RETRACT_0)?.getAttributeValue("id")
        val reactions = msg.ext("reactions", Ns.REACTIONS)
        val receipt = msg.ext("received", Ns.RECEIPTS)?.getAttributeValue("id")
            ?: msg.ext("displayed", Ns.MARKERS)?.getAttributeValue("id")
        val marker = msg.ext("displayed", Ns.MARKERS)
        val attachments = msg.attachments().ifEmpty { attachmentsFromBody(body) }
        val hasContent = body.isNotBlank() || attachments.isNotEmpty() || reactions != null || retract != null || target != null
        if (!hasContent) return
        scope.launch {
            try {
            val chat = core.ensureChat(account.id, jid, "chat")
            if (target != null) {
                val old = core.findRef(chat.id, target)
                if (old != null && canModifyDirectMessage(old.direction, outgoing)) {
                    core.dao.updateMessage(old.copy(body = body.stripReplyQuote(reply), edited = true))
                }
                return@launch
            }
            if (retract != null) {
                val old = core.findRef(chat.id, retract)
                if (old != null && canModifyDirectMessage(old.direction, outgoing)) {
                    core.dao.updateMessage(old.copy(retracted = 1))
                }
                return@launch
            }
            if (reactions != null) {
                val rid = reactions.getAttributeValue("id") ?: return@launch
                val old = core.findRef(chat.id, rid) ?: return@launch
                val emojis = runCatching { reactions.getElements("reaction", Ns.REACTIONS) }
                    .getOrNull()?.mapNotNull { it.text } ?: emptyList()
                val list = parseReactions(old.reactionsJson).toMutableList()
                val who = contactName(chat, from)
                list.removeAll { it.who == who }
                if (emojis.isNotEmpty()) list.add(ReactionSet(emojis, who, false))
                core.dao.updateMessage(old.copy(reactionsJson = gson.toJson(list)))
                return@launch
            }
            if (body.isBlank() && attachments.isEmpty()) return@launch
            val isSelfChat = jid.equals(account.jid, ignoreCase = true)
            val contact = core.dao.contact(account.id, jid)
            if (isSelfChat) {
                // Own JID (Saved Messages / Note to Self) is never a stranger; heal any stale request flag.
                val existingChat = core.dao.chat(account.id, jid)
                if (existingChat != null && existingChat.isRequest) {
                    core.dao.updateChat(existingChat.copy(isRequest = false, open = true))
                }
                core.dao.deleteRequest(account.id, jid)
            } else if (contact == null && !outgoing) {
                when (core.settings.string("privacy.strangers", "requests")) {
                    "block" -> return@launch
                    "requests" -> {
                        val c = core.ensureChat(account.id, jid, "chat")
                        if (!c.isRequest) core.dao.updateChat(c.copy(isRequest = true))
                        core.dao.insertRequest(RequestEntity(account.id, jid, "message", body.take(100), c.id))
                    }
                }
            }
            // Ward for GTK sends this notice instead of a message when the peer has no usable
            // OMEMO device. Importing them puts a wall of identical text in the chat.
            if (isClientFallbackNotice(body)) return@launch
            val chatNow = core.dao.chat(chat.id) ?: chat
            if (timestamp <= chatNow.clearedAt) return@launch
            if (!chatNow.open) core.dao.updateChat(chatNow.copy(open = true))
            val name = contactName(chatNow, from)
            val cleanBody = bodyWithoutAttachmentUrls(body, attachments)
            val isSilent = silentOverride || msg.getExtensionElement("silent", Ns.SILENT) != null
            val msgEntity = MessageEntity(chatId = chatNow.id, stanzaId = stanzaId,
                originId = msg.ext("origin-id", Ns.SID)?.getAttributeValue("id") ?: "",
                msgId = msg.stanzaId ?: "", sender = jid, senderJid = from.toString(), senderName = name,
                occupantId = msg.ext("occupant-id", Ns.OCCUPANT_ID)?.getAttributeValue("id") ?: "",
                direction = if (outgoing) 1 else 0, timestamp = timestamp,
                body = cleanBody.stripReplyQuote(reply), kind = if (cleanBody.startsWith("/me ")) "me" else if (attachments.isNotEmpty()) "file" else "text",
                encryption = encrypted, senderDevice = senderDevice, trust = trust,
                replyTo = reply?.getAttributeValue("id") ?: "",
                replyPreview = replyPreview(msg, body), replyAuthor = "",
                status = if (outgoing) 1 else 0,
                mentionsMe = mentionsMe(chatNow, body),
                attachmentsJson = gson.toJson(attachments.map { mapOf("url" to it.url, "name" to it.name,
                    "mime" to it.mime, "size" to it.size, "width" to it.width, "height" to it.height) }),
                rawJson = if (isSilent) "{\"silent\":true}" else "")
            val id = core.dao.insertMessage(msgEntity)
            if (id < 0) return@launch
            val stored = msgEntity.copy(id = id)
            core.touchChat(chatNow, stored, outgoing = outgoing, isHistory = isHistory)
            if (!isHistory && !chatNow.isGroup) {
                scope.launch { runCatching { core.maybeRespondToRemoteLocate(chatNow, account, stored) } }
            }
            val active = core.isChatActive(chatNow.id)
            if (!isHistory && !outgoing && active) {
                if (core.settings.bool("chats.send_receipts")) sendReceipt(chatNow, stanzaId)
                if (core.settings.bool("chats.send_markers")) sendDisplayed(chatNow, stored)
                core.dao.updateChat(chatNow.copy(unread = 0, mentions = 0, lastReadId = id))
            }
            } catch (e: Exception) {
                core.addXmlLog(account.id, false, "message handling failed: ${e.stackTraceToString()}")
            }
        }
    }


    fun isWardPeer(bareJid: String): Boolean = wardPeers[bareJid] == true

    override fun probePeerCapabilities(bareJid: String) = probePeerCapabilities(bareJid, false, null)

    fun probePeerCapabilities(bareJid: String, forceRefresh: Boolean = false, specificFullJid: String? = null) {
        val conn = connection ?: return
        scope.launch(Dispatchers.IO) {
            val disco = runCatching { ServiceDiscoveryManager.getInstanceFor(conn) }.getOrNull()
            val fullJids = buildList {
                if (!specificFullJid.isNullOrBlank() && specificFullJid.contains('/')) add(specificFullJid)
                runCatching {
                    val bare = JidCreate.bareFrom(bareJid)
                    roster?.getPresences(bare)?.forEach { p ->
                        val f = p.from?.toString()
                        if (p.isAvailable && !f.isNullOrBlank() && f.contains('/')) add(f)
                    }
                }
            }.distinct()
            var detectedWard = wardPeers[bareJid] == true
            if (disco != null) {
                for (full in fullJids) {
                    if (!forceRefresh && !probedDiscoJids.add(full)) continue
                    val info = runCatching { disco.discoverInfo(JidCreate.from(full)) }.getOrNull() ?: continue
                    val isWard = info.identities.any {
                        it.category == "client" && it.name.equals("Ward", ignoreCase = true)
                    } || info.containsFeature(PqService.NS) ||
                        info.containsFeature("${PqService.DEVICES}+notify") ||
                        info.containsFeature(PqService.DEVICES)
                    if (isWard) {
                        wardPeers[bareJid] = true
                        detectedWard = true
                    }
                }
            }
            val pqSvc = pq
            if (pqSvc != null) {
                pqSvc.watchDeviceList(bareJid)
                val devs = pqSvc.fetchDevices(bareJid, refresh = forceRefresh || detectedWard)
                if (devs.isNotEmpty() && bareJid != account.jid) {
                    wardPeers[bareJid] = true
                }
            }
            refreshLegacyDeviceList(bareJid, force = forceRefresh)
        }
    }

    private fun setupPq(conn: XMPPConnection) {
        try {
            val mgr = PqService(core, account, conn)
            pq = mgr
            var ok = runCatching { mgr.publish() }.getOrDefault(false)
            if (!ok) ok = runCatching { mgr.publish() }.getOrDefault(false)
            mgr.watchOwnDeviceList()
            core.addXmlLog(account.id, false, "Ward PQ ready: device ${mgr.deviceId}, published=$ok")
            scope.launch(Dispatchers.IO) {
                runCatching {
                    for (chat in core.dao.chatsNow()) {
                        if (chat.accountId == account.id && !chat.isGroup) {
                            mgr.watchDeviceList(chat.jid)
                            val devs = mgr.fetchDevices(chat.jid, refresh = false)
                            if (devs.isNotEmpty() && chat.jid != account.jid) {
                                wardPeers[chat.jid] = true
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            core.addXmlLog(account.id, false, "Ward PQ setup error: ${e.message}")
        }
    }

    private suspend fun processPq(msg: Message, direction: Int?, raw: String) {
        val mgr = pq
        if (mgr == null) { saveUnreadablePq(msg, direction); return }
        val content = mgr.decrypt(msg, raw)
        if (content == null) {
            val forUs = Regex("rid=['\"]${mgr.deviceId}['\"]").containsMatchIn(raw)
            if (forUs) {
                saveUnreadablePq(msg, direction)
                val senderBare = msg.from?.asEntityBareJidIfPossible()?.toString()
                val sid = Regex("sid=['\"](\\d+)['\"]").find(raw)?.groupValues?.get(1)?.toLongOrNull()
                if (senderBare != null && sid != null && sid > 0L) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { mgr.sendKeyExchange(senderBare, sid) }
                            .onFailure {
                                core.addXmlLog(account.id, false, "Ward PQ self-heal failed for $senderBare:$sid: ${it.message}")
                            }
                    }
                }
            }
            return
        }
        val fromBare = msg.from?.asBareJid()?.toString()
        if (!fromBare.isNullOrBlank() && fromBare != account.jid) {
            wardPeers[fromBare] = true
            mgr.watchDeviceList(fromBare)
        }
        if (content.empty) return
        val childSilent = content.children.any { it.elementName == "silent" && it.namespace == Ns.SILENT }
        for (child in content.children) msg.addExtension(child)
        processMessage(msg, directionOverride = direction, decryptedBody = content.body,
            senderDevice = content.deviceId, trust = content.trust, encrypted = "pq",
            silentOverride = childSilent)
    }

    private suspend fun saveUnreadablePq(msg: Message, direction: Int? = null) {
        if (msg.type == Message.Type.headline || msg.type == Message.Type.error) return
        val from = msg.from?.asEntityBareJidIfPossible()?.toString() ?: return
        val isOut = direction == 1 || from == account.jid
        val peer = if (isOut) msg.to?.asEntityBareJidIfPossible()?.toString() ?: return else from
        if (peer == account.jid) return
        val chat = core.ensureChat(account.id, peer, "chat")
        val ref = msg.stanzaId ?: msg.ext("origin-id", Ns.SID)?.getAttributeValue("id")
        if (!ref.isNullOrBlank() && core.dao.findByRef(chat.id, ref) != null) return
        val id = msg.stanzaId ?: JidUtil.randomId()
        val e = MessageEntity(chatId = chat.id, stanzaId = id, originId = msg.ext("origin-id", Ns.SID)?.getAttributeValue("id") ?: "",
            sender = from, senderJid = from,
            senderName = if (isOut) account.displayName else (core.dao.contact(account.id, from)?.name ?: JidUtil.nick(from)),
            direction = if (isOut) 1 else 0, timestamp = System.currentTimeMillis(), kind = "system", encryption = "pq",
            body = "Could not decrypt this Ward PQ message.")
        val lid = core.dao.insertMessage(e)
        if (lid >= 0) core.touchChat(chat, e.copy(id = lid), outgoing = isOut, notify = !isOut)
    }

    private suspend fun processOmemo2(msg: Message, direction: Int?, raw: String) {
        val mgr = omemo2
        if (mgr == null) { saveUnreadableOmemo2(msg, direction); return }
        val content = mgr.decrypt(msg, raw)
        if (content == null) {
            // Only complain when the stanza actually contained a key for this device.
            val forUs = Regex("rid=['\"]${mgr.deviceId}['\"]").containsMatchIn(raw)
            if (forUs) {
                saveUnreadableOmemo2(msg, direction)
                val senderBare = msg.from?.asEntityBareJidIfPossible()?.toString()
                val sid = Regex("sid=['\"](\\d+)['\"]").find(raw)?.groupValues?.get(1)?.toIntOrNull()
                if (senderBare != null && sid != null && sid > 0) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { mgr.sendKeyExchange(senderBare, sid) }
                            .onFailure {
                                core.addXmlLog(account.id, false, "OMEMO 2 self-heal failed for $senderBare/$sid: ${it.message}")
                            }
                    }
                }
            }
            return
        }
        if (content.empty) return
        val childSilent = content.children.any { it.elementName == "silent" && it.namespace == Ns.SILENT }
        for (child in content.children) msg.addExtension(child)
        processMessage(msg, directionOverride = direction, decryptedBody = content.body,
            senderDevice = content.deviceId.toLong(), trust = content.trust, encrypted = "omemo2",
            silentOverride = childSilent)
    }

    private suspend fun saveUnreadableOmemo2(msg: Message, direction: Int? = null) {
        val from = msg.from?.asEntityBareJidIfPossible()?.toString() ?: return
        val isOut = direction == 1 || from == account.jid
        // What our other device sent belongs in the chat with its recipient.
        val peer = if (isOut) msg.to?.asEntityBareJidIfPossible()?.toString() ?: return else from
        if (peer == account.jid) return
        val chat = core.ensureChat(account.id, peer, "chat")
        val id = msg.stanzaId ?: JidUtil.randomId()
        val e = MessageEntity(chatId = chat.id, stanzaId = id, originId = msg.ext("origin-id", Ns.SID)?.getAttributeValue("id") ?: "",
            sender = from, senderJid = from,
            senderName = if (isOut) account.displayName else (core.dao.contact(account.id, from)?.name ?: JidUtil.nick(from)),
            direction = if (isOut) 1 else 0, timestamp = System.currentTimeMillis(), kind = "system", encryption = "omemo2",
            body = "Could not decrypt this OMEMO 2 message. The encrypted session or identity did not match. Check the XML console for the specific error.")
        val lid = core.dao.insertMessage(e)
        if (lid >= 0) core.touchChat(chat, e.copy(id = lid), outgoing = isOut, notify = !isOut)
    }



    private suspend fun processPgp(msg: Message) {
        val ext = msg.ext("openpgp", Ns.OPENPGP) ?: return
        val from = msg.from?.asEntityBareJidIfPossible()?.toString() ?: return
        val secret = OpenPgp.loadSecret(core, account.id) ?: return
        val certs = core.dao.pgpKeysNow(account.id, from)
            .filter { it.trust != "distrusted" }
            .mapNotNull { OpenPgp.parsePublic(it.armored) }
        val decrypted = runCatching {
            val raw = android.util.Base64.decode(ext.text?.trim(), android.util.Base64.DEFAULT)
            OpenPgp.decrypt(secret, certs, raw)
        }.getOrNull()
        if (decrypted == null) {
            val chat = core.ensureChat(account.id, from, "chat")
            val e = MessageEntity(chatId = chat.id, stanzaId = msg.stanzaId ?: JidUtil.randomId(),
                sender = from, senderJid = from, senderName = (core.dao.contact(account.id, from)?.name ?: JidUtil.nick(from)),
                direction = 0, timestamp = System.currentTimeMillis(), kind = "system", encryption = "pgp",
                body = "Could not decrypt this OpenPGP message. The sender's key may not be available.")
            val id = core.dao.insertMessage(e); if (id >= 0) core.touchChat(chat, e.copy(id = id), outgoing = false)
            return
        }
        val body = OpenPgp.parseSigncrypt(String(decrypted), account.jid, from)
        if (body == null) {
            val chat = core.ensureChat(account.id, from, "chat")
            val e = MessageEntity(chatId = chat.id, stanzaId = msg.stanzaId ?: JidUtil.randomId(),
                sender = from, senderJid = from, senderName = (core.dao.contact(account.id, from)?.name ?: JidUtil.nick(from)),
                direction = 0, timestamp = System.currentTimeMillis(), kind = "system", encryption = "pgp",
                body = "Rejected an OpenPGP message meant for someone else, or dated in the future.")
            val id = core.dao.insertMessage(e); if (id >= 0) core.touchChat(chat, e.copy(id = id), outgoing = false)
            return
        }
        processMessage(msg, directionOverride = null, decryptedBody = body, encrypted = "pgp")
    }

    fun ensurePgp() {
        val conn = connection ?: return
        if (!core.settings.bool("pgp.enabled")) return
        scope.launch { runCatching { setupOpenPgp(conn) } }
    }

    suspend fun refreshPgp(jid: String) {
        if (!core.settings.bool("pgp.enabled")) return
        val conn = connection ?: return
        try {
            val mgr = PubSubManager.getInstanceFor(conn, JidCreate.bareFrom(jid))
            val node = mgr.getLeafNode(OpenPgp.NODE_META)
            val items = node.getItems<PayloadItem<*>>()
            for (item in items) {
                val xml = item.toXML(XmlEnvironment.EMPTY).toString()
                val fps = Regex("v4-fingerprint=['\"]([0-9A-Fa-f]+)['\"]").findAll(xml).map { it.groupValues[1].uppercase() }.toList()
                for (fp in fps) {
                    val keyNode = mgr.getLeafNode(OpenPgp.NODE_META + ":" + fp)
                    for (ki in keyNode.getItems<PayloadItem<*>>()) {
                        val kxml = ki.toXML(XmlEnvironment.EMPTY).toString()
                        val data = Regex("<data>([^<]+)</data>").find(kxml)?.groupValues?.get(1) ?: continue
                        val armored = String(android.util.Base64.decode(data, android.util.Base64.DEFAULT))
                        val parsed = OpenPgp.parsePublic(armored) ?: continue
                        val realFp = org.pgpainless.PGPainless.inspectKeyRing(parsed).fingerprint.toString().replace(" ", "").uppercase()
                        if (realFp != fp) continue
                        core.dao.insertPgpKey(PgpKeyEntity(account.id, jid.substringBefore('/'), fp, armored, announced = true))
                    }
                }
            }
        } catch (_: Exception) { }
    }

    private suspend fun setupOpenPgp(conn: XMPPTCPConnection) {
        if (!core.settings.bool("pgp.enabled")) return
        val secret = OpenPgp.ensureKey(core, account)
        val fp = OpenPgp.fingerprint(secret)
        core.setAccountOption(account, "pgp_key", fp)
        val armored = OpenPgp.publicArmor(secret)
        core.dao.insertPgpKey(PgpKeyEntity(account.id, account.jid, fp, armored, name = account.displayName, trust = "verified", announced = true))
        try {
            val mgr = PubSubManager.getInstanceFor(conn, conn.user.asBareJid())
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
                .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date())
            val keyXml = "<pubkey xmlns='${OpenPgp.NS}' date='$stamp'><data>${android.util.Base64.encodeToString(armored.toByteArray(), android.util.Base64.NO_WRAP)}</data></pubkey>"
            mgr.getOrCreateLeafNode(OpenPgp.NODE_META + ":" + fp).publish(PayloadItem(stamp,
                RawExtension("pubkey", OpenPgp.NS, keyXml)))
            val listXml = "<public-keys-list xmlns='${OpenPgp.NS}'><pubkey-metadata v4-fingerprint='$fp' date='$stamp'/></public-keys-list>"
            mgr.getOrCreateLeafNode(OpenPgp.NODE_META).publish(PayloadItem("current",
                RawExtension("public-keys-list", OpenPgp.NS, listXml)))
        } catch (e: Exception) {
            core.addXmlLog(account.id, false, "OpenPGP publish failed: ${e.message}")
        }
    }

    private suspend fun markReceipt(stanzaId: String, delivered: Boolean = false, displayed: Boolean = false) {
        val chats = core.dao.chatsNow().filter { it.accountId == account.id }
        for (chat in chats) {
            val m = core.findRef(chat.id, stanzaId) ?: continue
            if (m.direction != 1) continue
            val status = if (displayed) 3 else if (delivered) maxOf(m.status, 2) else m.status
            core.dao.updateMessage(m.copy(status = status))
            if (delivered) core.dao.receipt(ReceiptEntity(m.id, chat.jid, deliveredAt = System.currentTimeMillis()))
            if (displayed) core.dao.receipt(ReceiptEntity(m.id, chat.jid, displayedAt = System.currentTimeMillis()))
            return
        }
    }

    private fun replyPreview(msg: Message, body: String): String {
        val r = msg.ext("reply", Ns.REPLY) ?: return ""
        val fb = msg.ext("fallback", Ns.FALLBACK)
        val b = fb?.getFirstElement("body", Ns.FALLBACK)
        val start = b?.getAttributeValue("start")?.toIntOrNull() ?: 0
        val end = b?.getAttributeValue("end")?.toIntOrNull() ?: 0
        val quote = if (end > start && end <= body.length) body.substring(start, end) else body.lineSequence().takeWhile { it.startsWith(">") }.joinToString("\n")
        return quote.lines().joinToString("\n") { it.removePrefix("> ").removePrefix(">") }
            .trim().removePrefix("/me ").trimStart()
    }

    private fun String.stripReplyQuote(reply: org.jivesoftware.smack.packet.StandardExtensionElement?): String {
        if (reply == null) return this
        val lines = lineSequence().toMutableList()
        while (lines.isNotEmpty() && lines.first().startsWith(">")) lines.removeAt(0)
        return lines.joinToString("\n").trimStart('\n')
    }

    private fun mentionsMe(chat: ChatEntity, body: String): Boolean {
        if (chat.type != "groupchat") return false
        val lower = body.lowercase()
        val names = mutableListOf(account.nickname, account.localpart, chat.ourNick)
        names += core.settings.list("notify.highlight_words")
        return names.filter { it.isNotBlank() }.any { lower.contains("@${it.lowercase()}") || lower.contains(it.lowercase()) }
    }

    private suspend fun contactName(chat: ChatEntity, from: Jid): String {
        if (chat.isGroup) return from.resourceOrNull?.toString() ?: from.asBareJid().toString()
        val c = core.dao.contact(account.id, from.asEntityBareJidIfPossible()?.toString() ?: chat.jid)
        return c?.name ?: JidUtil.nick(chat.jid)
    }

    private fun requestSubscription(jid: String, text: String) {
        scope.launch {
            val chat = core.ensureChat(account.id, jid, "chat")
            core.dao.insertRequest(RequestEntity(account.id, jid, "subscription", text, chat.id))
            val c = core.dao.contact(account.id, jid) ?: ContactEntity(account.id, jid)
            core.dao.insertContact(c.copy(subscription = "from"))
        }
    }

    // ============================================================ group chat
    override fun joinRoom(chat: ChatEntity) = joinRoom(chat, "", "")

    fun joinRoom(chat: ChatEntity, nick: String = "", password: String = "") {
        scope.launch { joinRoomNow(chat, nick, password) }
    }

    private suspend fun joinRoomNow(chat: ChatEntity, nick: String = "", password: String = "") {
        try {
            val conn = connection ?: throw IllegalStateException("Not connected")
            if (!chat.jid.contains('@')) {
                throw IllegalStateException("That is the group service address, not a room. Use room@conference.${account.domain}")
            }
            val mgr = MultiUserChatManager.getInstanceFor(conn)
            val roomJid = JidCreate.entityBareFrom(chat.jid)
            val muc = rooms[chat.jid] ?: mgr.getMultiUserChat(roomJid).also { rooms[chat.jid] = it; setupMuc(it, chat) }
            val resource = Resourcepart.from(nick.ifBlank { chat.ourNick.ifBlank { account.nickname.ifBlank { account.localpart } } })
            if (!muc.isJoined) {
                if (password.isNotBlank()) muc.join(resource, password) else muc.join(resource)
            }
            val updated = chat.copy(joined = true, joinError = "", ourNick = resource.toString(),
                subject = muc.subject ?: chat.subject, memberCount = muc.occupantsCount)
            core.dao.updateChat(updated)
            updateOccupants(muc, chat)
            runCatching {
                val info = ServiceDiscoveryManager.getInstanceFor(conn).discoverInfo(roomJid)
                val supported = info.containsFeature(Ns.MODERATE) || info.containsFeature(Ns.MODERATE_0)
                _moderationSupport.value = _moderationSupport.value + (chat.jid to supported)
                core.addXmlLog(account.id, false, "Message moderation in ${chat.jid}: $supported")
            }
            // A room joined on another client has no local history yet. Pull the latest room
            // archive page after joining so the group is usable immediately.
            if (core.dao.messagesNow(updated.id, 1).isEmpty()) syncChat(updated)
            runCatching { saveAutojoin(updated) }
        } catch (e: Exception) {
            core.addXmlLog(account.id, false, "Group join failed for ${chat.jid}: ${e.message}")
            core.dao.updateChat(chat.copy(joined = false, joinError = friendlyError(e)))
        }
    }

    private fun setupMuc(muc: MultiUserChat, chat: ChatEntity) {
        muc.addMessageListener { msg ->
            core.addXmlLog(account.id, true, msg.toXML(XmlEnvironment.EMPTY).toString())
            val enc = msg.getExtensionElement("encrypted", Ns.OMEMO) != null ||
                msg.getExtensionElement("encrypted", Ns.OMEMO2) != null ||
                msg.getExtensionElement("encrypted", Ns.PQ) != null
            if (!enc) processGroupMessage(muc, msg)
        }
        muc.addSubjectUpdatedListener { subject, from ->
            scope.launch {
                val c = core.dao.chat(account.id, chat.jid) ?: return@launch
                core.dao.updateChat(c.copy(subject = subject ?: ""))
            }
        }
        muc.addParticipantListener { p ->
            scope.launch {
                updateOccupants(muc, chat)
                val c = core.dao.chat(account.id, chat.jid)
                if (c != null) core.dao.updateChat(c.copy(memberCount = muc.occupantsCount, joined = muc.isJoined))
            }
        }
        muc.addUserStatusListener(object : DefaultUserStatusListener() {
            override fun kicked(actor: Jid?, reason: String?) {
                scope.launch {
                    val c = core.dao.chat(account.id, chat.jid) ?: return@launch
                    core.dao.updateChat(c.copy(joined = false, joinError = "Removed from the group" + (reason?.let { ": $it" } ?: "")))
                }
            }
            override fun roomDestroyed(room: MultiUserChat?, reason: String?) {
                scope.launch {
                    val c = core.dao.chat(account.id, chat.jid) ?: return@launch
                    core.dao.updateChat(c.copy(joined = false, joinError = "The group was destroyed"))
                }
            }
        })
    }

    private fun updateOccupants(muc: MultiUserChat, chat: ChatEntity) {
        val list = try {
            muc.occupants.map { jid ->
                val occ = muc.getOccupant(jid)
                OccupantInfo(jid.resourceOrNull?.toString() ?: jid.toString(),
                    occ?.jid?.toString() ?: "", occ?.role?.toString() ?: "participant",
                    occ?.affiliation?.toString() ?: "none",
                    muc.getOccupantPresence(jid)?.status ?: "",
                    jid.resourceOrNull?.toString() == muc.nickname?.toString())
            }
        } catch (_: Exception) { return }
        _occupants.value = _occupants.value + (chat.jid to list.sortedBy { it.nick.lowercase() })
    }

    private fun processGroupMessage(muc: MultiUserChat, msg: Message, decryptedBody: String? = null,
                                    senderDevice: Long = 0, encrypted: String = "",
                                    selfNick: String = muc.nickname?.toString().orEmpty(),
                                    timestampOverride: Long? = null,
                                    isHistory: Boolean = false) {
        val roomJid = muc.room.toString()
        val nick = msg.from?.resourceOrNull?.toString()
        val body = decryptedBody ?: msg.body ?: ""
        if (decryptedBody == null && isClientFallbackNotice(body)) return
        val stanzaId = msg.stanzaId ?: JidUtil.randomId()
        val timestamp = timestampOverride
            ?: (msg.getExtension("delay", Ns.DELAY) as? DelayInformation)?.stamp?.time
            ?: System.currentTimeMillis()
        val reply = msg.ext("reply", Ns.REPLY)
        val target = msg.ext("replace", Ns.CORRECT)?.getAttributeValue("id")
        val retractEl = msg.ext("retract", Ns.RETRACT)
        val retract = retractEl?.getAttributeValue("id")
        val reactions = msg.ext("reactions", Ns.REACTIONS)
        val attachments = msg.attachments().ifEmpty { attachmentsFromBody(body) }
        if (retract == null && body.isBlank() && attachments.isEmpty() && reactions == null && target == null) return
        scope.launch {
            try {
            val chat = core.ensureChat(account.id, roomJid, "groupchat", muc.room.toString().substringBefore('@'))
            if (timestamp <= chat.clearedAt) return@launch
            if (!chat.open) core.dao.updateChat(chat.copy(open = true))
            if (retract != null) {
                // XEP-0424/XEP-0425 retractions can come from the room itself (no resource).
                val moderated = retractEl?.getElements()?.any { it.elementName == "moderated" } == true
                core.findRef(chat.id, retract)?.let { old ->
                    if (canModifyGroupMessage(old.sender, nick, moderated || nick == null)) {
                        core.dao.updateMessage(old.copy(retracted = if (moderated) 3 else 1))
                    }
                }
                return@launch
            }
            val senderNick = nick ?: return@launch
            if (target != null) {
                core.findRef(chat.id, target)?.let { old ->
                    if (canModifyGroupMessage(old.sender, senderNick, isModeratorAction = false)) {
                        core.dao.updateMessage(old.copy(body = body.stripReplyQuote(reply), edited = true))
                    }
                }
                return@launch
            }
            if (reactions != null) {
                val rid = reactions.getAttributeValue("id") ?: return@launch
                val old = core.findRef(chat.id, rid) ?: return@launch
                val emojis = runCatching { reactions.getElements("reaction", Ns.REACTIONS) }
                    .getOrNull()?.mapNotNull { it.text } ?: emptyList()
                val list = parseReactions(old.reactionsJson).toMutableList()
                list.removeAll { it.who == senderNick }
                if (emojis.isNotEmpty()) list.add(ReactionSet(emojis, senderNick, senderNick == selfNick))
                core.dao.updateMessage(old.copy(reactionsJson = gson.toJson(list)))
                return@launch
            }
            if (body.isBlank() && attachments.isEmpty()) return@launch
            val occ = msg.from?.asEntityFullJidIfPossible()?.let { muc.getOccupant(it)?.jid?.toString() } ?: ""
            val cleanBody = bodyWithoutAttachmentUrls(body, attachments)
            val msgEntity = MessageEntity(chatId = chat.id, stanzaId = stanzaId,
                originId = msg.ext("origin-id", Ns.SID)?.getAttributeValue("id") ?: "", msgId = msg.stanzaId ?: "",
                sender = senderNick, senderJid = occ, senderName = senderNick, direction = if (senderNick == selfNick) 1 else 0,
                timestamp = timestamp, body = cleanBody.stripReplyQuote(reply),
                kind = if (cleanBody.startsWith("/me ")) "me" else if (attachments.isNotEmpty()) "file" else "text",
                encryption = encrypted, senderDevice = senderDevice, replyTo = reply?.getAttributeValue("id") ?: "",
                replyPreview = replyPreview(msg, body), mentionsMe = mentionsMe(chat, body),
                attachmentsJson = gson.toJson(attachments.map { mapOf("url" to it.url, "name" to it.name,
                    "mime" to it.mime, "size" to it.size, "width" to it.width, "height" to it.height) }))
            val id = core.dao.insertMessage(msgEntity)
            if (id >= 0) {
                val stored = msgEntity.copy(id = id)
                core.touchChat(chat, stored, outgoing = msgEntity.direction == 1, isHistory = isHistory)
                if (!isHistory && core.isChatActive(chat.id) && msgEntity.direction == 0) {
                    if (core.settings.bool("chats.send_markers")) sendDisplayed(chat, stored)
                    core.dao.updateChat(chat.copy(unread = 0, mentions = 0, lastReadId = id))
                }
            }
            } catch (e: Exception) {
                core.addXmlLog(account.id, false, "group message handling failed: ${e.stackTraceToString()}")
            }
        }
    }

    override fun leaveRoom(chat: ChatEntity) {
        scope.launch {
            rooms.remove(chat.jid)?.let { runCatching { it.leave() } }
            core.dao.updateChat(chat.copy(joined = false))
        }
    }

    override fun setSubject(chat: ChatEntity, subject: String) {
        scope.launch { rooms[chat.jid]?.changeSubject(subject); core.dao.updateChat(chat.copy(subject = subject)) }
    }
    fun changeNick(chat: ChatEntity, nick: String) {
        scope.launch {
            runCatching { rooms[chat.jid]?.changeNickname(Resourcepart.from(nick)) }
            core.dao.updateChat(chat.copy(ourNick = nick))
        }
    }
    override fun invite(chat: ChatEntity, jid: String) = invite(chat, jid, "")
    fun invite(chat: ChatEntity, jid: String, reason: String = "") {
        scope.launch { runCatching { rooms[chat.jid]?.invite(JidCreate.entityBareFrom(jid), reason) } }
    }
    fun kick(chat: ChatEntity, nick: String, reason: String = "") {
        scope.launch { runCatching { rooms[chat.jid]?.kickParticipant(Resourcepart.from(nick), reason) } }
    }
    fun ban(chat: ChatEntity, jid: String, reason: String = "") {
        scope.launch { runCatching { rooms[chat.jid]?.banUser(JidCreate.entityBareFrom(jid), reason) } }
    }
    fun setRole(chat: ChatEntity, nick: String, role: String) {
        scope.launch {
            val muc = rooms[chat.jid] ?: return@launch
            val r = Resourcepart.from(nick)
            when (role) {
                "moderator" -> muc.grantModerator(r); "participant" -> muc.grantVoice(r)
                "visitor" -> muc.revokeVoice(r)
            }
        }
    }
    fun setAffiliation(chat: ChatEntity, jid: String, affiliation: String) {
        scope.launch {
            val muc = rooms[chat.jid] ?: return@launch
            val j = JidCreate.entityBareFrom(jid)
            when (affiliation) {
                "owner" -> muc.grantOwnership(j); "admin" -> muc.grantAdmin(j)
                "member" -> muc.grantMembership(j); "outcast" -> muc.banUser(j, "")
                else -> muc.revokeMembership(j)
            }
        }
    }

    override fun createGroup(chat: ChatEntity, name: String, preset: String, invitees: List<String>, description: String) {
        scope.launch {
            try {
                val conn = connection ?: throw IllegalStateException("Not connected")
                if (!chat.jid.contains('@')) {
                    throw IllegalStateException("That is the group service address, not a room. Use room@conference.${account.domain}")
                }
                val mgr = MultiUserChatManager.getInstanceFor(conn)
                val muc = mgr.getMultiUserChat(JidCreate.entityBareFrom(chat.jid))
                if (!muc.isJoined) muc.createOrJoin(Resourcepart.from(chat.ourNick.ifBlank { account.nickname.ifBlank { account.localpart } }))
                runCatching {
                    val form = muc.configurationForm
                    val fill = org.jivesoftware.smackx.xdata.form.FillableForm(form.dataForm)
                    fill.setAnswer("muc#roomconfig_roomname", name)
                    fill.setAnswer("muc#roomconfig_roomdesc", description)
                    fill.setAnswer("muc#roomconfig_membersonly", preset == "private")
                    fill.setAnswer("muc#roomconfig_publicroom", preset == "public")
                    fill.setAnswer("muc#roomconfig_whois", if (preset == "private") "members" else "anyone")
                    muc.sendConfigurationForm(fill)
                }
                for (jid in invitees) runCatching { muc.invite(JidCreate.entityBareFrom(jid), "") }
                rooms[chat.jid] = muc
                setupMuc(muc, chat)
                core.dao.updateChat(chat.copy(joined = true, name = name, subject = description,
                    ourNick = muc.nickname?.toString() ?: "", memberCount = muc.occupantsCount,
                    encryption = if (preset == "private" && core.settings.bool("encryption.legacy_omemo")) "omemo" else "off"))
                saveAutojoin(chat)
            } catch (e: Exception) {
                core.dao.updateChat(chat.copy(joined = false, joinError = friendlyError(e)))
            }
        }
    }

    private fun saveAutojoin(chat: ChatEntity) {
        val conn = connection ?: return
        if (!chat.jid.contains('@')) return
        runCatching {
            val raw = rawBookmarks(conn) ?: "<storage xmlns='storage:bookmarks'/>"
            val doc = parseXml(raw)
            val root = doc.documentElement ?: return@runCatching
            val conferences = root.getElementsByTagNameNS(BOOKMARK_NS, "conference")
            val exists = (0 until conferences.length).any {
                (conferences.item(it) as? org.w3c.dom.Element)?.getAttribute("jid") == chat.jid
            }
            if (exists) return@runCatching
            val c = doc.createElementNS(BOOKMARK_NS, "conference")
            c.setAttribute("jid", chat.jid)
            c.setAttribute("name", chat.displayName)
            c.setAttribute("autojoin", "true")
            val nick = doc.createElementNS(BOOKMARK_NS, "nick")
            nick.textContent = chat.ourNick.ifBlank { account.localpart }
            c.appendChild(nick)
            root.appendChild(c)
            writeBookmarks(conn, serializeXml(doc))
        }
        // XEP-0402: the modern bookmark store that GTK Ward, Conversations and others read.
        // Keep the legacy private storage above as well for older clients.
        runCatching {
            val nick = chat.ourNick.ifBlank { account.localpart }
            val xml = buildString {
                append("<conference xmlns='").append(BOOKMARK2_NS).append("' autojoin='true'")
                if (chat.displayName.isNotBlank()) append(" name='").append(xmlEscape(chat.displayName)).append("'")
                append("><nick>").append(xmlEscape(nick)).append("</nick>")
                append("</conference>")
            }
            val item = PayloadItem<SimplePayload>(chat.jid, SimplePayload(xml))
            PepManager.getInstanceFor(conn).publish(BOOKMARK2_NS, item)
        }
    }

    /**
     * Read and repair the private bookmark storage without Smack's BookmarkManager. That manager
     * requires an EntityBareJid for every bookmark; a stale bookmark such as
     * "conference.example.org" (no room localpart) throws while parsing the IQ result and closes
     * the whole connection. Keeping the raw storage lets us drop only the bad entries.
     */
    private suspend fun joinBookmarks() {
        val conn = connection ?: return
        runCatching {
            val raw = rawBookmarks(conn) ?: return@runCatching
            val doc = parseXml(raw)
            val root = doc.documentElement ?: return@runCatching
            val conferences = root.getElementsByTagNameNS(BOOKMARK_NS, "conference")
            var changed = false
            data class RoomBookmark(val jid: String, val name: String, val nick: String, val password: String)
            val valid = mutableListOf<RoomBookmark>()
            for (i in conferences.length - 1 downTo 0) {
                val el = conferences.item(i) as? org.w3c.dom.Element ?: continue
                val jid = el.getAttribute("jid")
                if (!jid.contains('@')) {
                    el.parentNode?.removeChild(el)
                    changed = true
                    core.addXmlLog(account.id, false, "Removed invalid group bookmark $jid")
                    continue
                }
                fun childText(name: String): String {
                    val list = el.getElementsByTagNameNS(BOOKMARK_NS, name)
                    return (list.item(0) as? org.w3c.dom.Element)?.textContent.orEmpty()
                }
                valid.add(RoomBookmark(jid, el.getAttribute("name").ifBlank { jid.substringBefore('@') },
                    childText("nick"), childText("password")))
            }
            if (changed) writeBookmarks(conn, serializeXml(doc))
            for (b in valid) {
                val chat = core.ensureChat(account.id, b.jid, "groupchat", b.name)
                joinRoomNow(chat, b.nick, b.password)
            }
        }
    }

    private fun rawBookmarks(conn: XMPPConnection): String? {
        PrivateDataManager.addPrivateDataProvider("storage", "bookmarks", rawBookmarkProvider)
        val data = runCatching { PrivateDataManager.getInstanceFor(conn).getPrivateData("storage", "bookmarks") }
            .getOrNull() ?: return null
        return stripXmlDeclaration(data.toXML().toString())
    }

    private fun writeBookmarks(conn: XMPPConnection, xml: String) {
        PrivateDataManager.addPrivateDataProvider("storage", "bookmarks", rawBookmarkProvider)
        PrivateDataManager.getInstanceFor(conn).setPrivateData(RawPrivateData(stripXmlDeclaration(xml)))
    }

    private fun stripXmlDeclaration(xml: String): String =
        if (xml.startsWith("<?xml")) xml.substringAfter("?>").trimStart() else xml

    private fun serializeXml(doc: org.w3c.dom.Document): String {
        val out = java.io.StringWriter()
        val transformer = javax.xml.transform.TransformerFactory.newInstance().newTransformer()
        transformer.transform(javax.xml.transform.dom.DOMSource(doc), javax.xml.transform.stream.StreamResult(out))
        return stripXmlDeclaration(out.toString())
    }

    // ============================================================ outgoing
    override fun sendChat(chat: ChatEntity, entity: MessageEntity) {
        scope.launch { sendChatNow(chat, entity) }
    }

    private suspend fun sendChatNow(chat: ChatEntity, entity: MessageEntity) {
        try {
            val conn = connection ?: throw IllegalStateException("Not connected")
            val encrypted = try {
                tryEncrypt(chat, entity)
            } catch (_: PqOnlyThisDeviceException) {
                core.dao.updateMessage(entity.copy(status = 1, encryption = "pq"))
                return
            }
            val message = buildBaseMessage(chat, entity, encrypted)
            if (chat.isGroup) {
                val muc = rooms[chat.jid] ?: throw IllegalStateException("Not in the group")
                muc.sendMessage(message)
            } else {
                conn.sendStanza(message)
            }
            core.dao.updateMessage(entity.copy(status = 1, encryption = when (encrypted) {
                is EncryptedPayload.Omemo -> "omemo"; is EncryptedPayload.Omemo2 -> "omemo2"
                is EncryptedPayload.Pq -> "pq"; is EncryptedPayload.Pgp -> "pgp"; null -> ""
            }))
        } catch (e: Exception) {
            val message = (e.message ?: "").lowercase()
            val connectionLost = !online || connection?.isConnected != true ||
                message.contains("not connected") || message.contains("no longer connected") ||
                e is org.jivesoftware.smack.SmackException.NotConnectedException
            // Keep queued messages queued if the connection vanished between the online check
            // and the send. flushOutbox() retries them on the next connection.
            core.dao.updateMessage(if (connectionLost) entity.copy(status = 0)
                else entity.copy(status = -1, error = friendlyError(e)))
        }
    }

    private fun buildBaseMessage(chat: ChatEntity, entity: MessageEntity, payload: EncryptedPayload?): Message {
        val id = entity.stanzaId.orEmpty().ifBlank { JidUtil.randomId() }
        val builder = StanzaBuilder.buildMessage(id)
        try { builder.to(chat.jid) } catch (_: XmppStringprepException) {}
        builder.ofType(if (chat.isGroup) Message.Type.groupchat else Message.Type.chat)
        var body = entity.body
        if (entity.replyTo.isNotBlank()) {
            val quote = entity.replyPreview.lines().filter { it.isNotBlank() }.take(3).joinToString("\n") { "> $it" }
            if (quote.isNotBlank()) body = quote + "\n" + body
        }
        if (payload == null || payload is EncryptedPayload.Pgp) builder.setBody(body)
        builder.addOriginId(entity.originId.ifBlank { id })
        builder.addMarkdown()
        if (entity.rawJson.contains("\"silent\":true")) builder.addSilent()
        if (!chat.isGroup) builder.addExtension(RawExtension("request", Ns.RECEIPTS, "<request xmlns='${Ns.RECEIPTS}'/>"))
        builder.addMarkable()
        if (core.settings.bool("chats.send_typing")) builder.addChatState("active")
        if (entity.replyTo.isNotBlank() && payload !is EncryptedPayload.Omemo2 && payload !is EncryptedPayload.Pq) {
            builder.addReply(if (chat.isGroup) "" else chat.jid, entity.replyTo)
            if (body.length > entity.body.length) builder.addReplyFallback(body.length - entity.body.length)
        }
        when (payload) {
            is EncryptedPayload.Omemo -> {
                builder.addExtension(payload.message.element)
                builder.addEmojiEncryption(if (payload.message.element is OmemoElement) Ns.OMEMO else Ns.OMEMO2, "OMEMO")
            }
            is EncryptedPayload.Omemo2 -> {
                builder.addExtension(RawExtension("encrypted", Ns.OMEMO2, payload.xml))
                builder.addEmojiEncryption(Ns.OMEMO2, "OMEMO")
            }
            is EncryptedPayload.Pq -> {
                builder.addExtension(RawExtension("encrypted", Ns.PQ, payload.xml))
                builder.addEmojiEncryption(Ns.PQ, PqService.EME_NAME)
                builder.setBody(PqService.FALLBACK_BODY)
            }
            is EncryptedPayload.Pgp -> {
                builder.addExtension(RawExtension("openpgp", Ns.OPENPGP,
                    "<openpgp xmlns='${Ns.OPENPGP}'>${payload.base64}</openpgp>"))
                builder.addEmojiEncryption(Ns.OPENPGP, "OpenPGP for XMPP")
                builder.setBody("This message is encrypted with OpenPGP (XEP-0374).")
            }
            null -> {}
        }
        if (entity.attachmentsJson != "[]") {
            val type = object : TypeToken<List<Map<String, Any>>>() {}.type
            val atts: List<Map<String, Any>> = gson.fromJson(entity.attachmentsJson, type) ?: emptyList()
            atts.firstOrNull()?.let { a ->
                builder.addFileSharing(a["url"]?.toString() ?: "", a["name"]?.toString() ?: entity.body,
                    a["mime"]?.toString() ?: "", (a["size"] as? Number)?.toLong() ?: 0)
            }
        }
        builder.addHint("store")
        return builder.build()
    }

    private fun xmlEscape(s: String): String = buildString {
        for (c in s) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;")
            '"' -> append("&quot;"); '\'' -> append("&apos;"); else -> append(c)
        }
    }

    private fun buildSceContent(chat: ChatEntity, entity: MessageEntity, replaceTargetId: String? = null): String {
        val sb = StringBuilder()
        sb.append("<body xmlns='jabber:client'>").append(xmlEscape(entity.body)).append("</body>")
        if (!replaceTargetId.isNullOrBlank()) {
            sb.append("<replace xmlns='").append(Ns.CORRECT).append("' id='").append(xmlEscape(replaceTargetId)).append("'/>")
        }
        if (entity.rawJson.contains("\"silent\":true")) {
            sb.append("<silent xmlns='").append(Ns.SILENT).append("'/>")
        }
        if (entity.replyTo.isNotBlank()) {
            sb.append("<reply xmlns='").append(Ns.REPLY).append("' id='").append(xmlEscape(entity.replyTo))
                .append("' to='").append(xmlEscape(chat.jid)).append("'>")
            sb.append("<fallback xmlns='").append(Ns.FALLBACK).append("'><body xmlns='jabber:client'>")
                .append(xmlEscape(entity.replyPreview)).append("</body></fallback></reply>")
        }
        return sb.toString()
    }

    private fun ensureLegacyManager(): OmemoManager? {
        omemo?.let { return it }
        if (!core.settings.bool("encryption.legacy_omemo")) return null
        val conn = connection ?: return null
        if (!omemoReady) setupOmemo(conn)
        return omemo
    }

    private suspend fun tryEncrypt(
        chat: ChatEntity,
        entity: MessageEntity,
        replaceTargetId: String? = null,
    ): EncryptedPayload? {
        if (chat.encryption in listOf("off", "plain")) return null
        if (chat.encryption == "pgp") {
            if (!core.settings.bool("pgp.enabled")) throw IllegalStateException("OpenPGP is turned off in Preferences > Encryption")
            val secret = OpenPgp.loadSecret(core, account.id) ?: throw IllegalStateException("Generate an OpenPGP key in the account settings first")
            refreshPgp(chat.jid)
            val certs = (core.dao.pgpKeysNow(account.id, chat.jid)
                .filter { it.trust != "distrusted" }
                .mapNotNull { OpenPgp.parsePublic(it.armored) } +
                listOfNotNull(OpenPgp.parsePublic(OpenPgp.publicArmor(secret)))).distinctBy {
                    org.pgpainless.PGPainless.inspectKeyRing(it).fingerprint.toString()
                }
            if (certs.size <= 1) throw IllegalStateException("${chat.displayName} has no OpenPGP key. Ask them to publish one from Ward.")
            val signcrypt = OpenPgp.signcryptXml(entity.body, chat.jid, account.jid)
            val data = OpenPgp.encrypt(secret, certs, signcrypt.toByteArray())
            return EncryptedPayload.Pgp(android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP))
        }
        val effective = core.effectiveEncryption(chat, account)
        if (effective in listOf("off", "plain")) return null
        if (effective == "pq") {
            val pqSvc = pq
            if (pqSvc != null && !chat.isGroup) {
                val content = buildSceContent(chat, entity, replaceTargetId)
                try {
                    return EncryptedPayload.Pq(pqSvc.encryptContent(chat.jid, content))
                } catch (e: PqOnlyThisDeviceException) {
                    throw e
                } catch (e: PqNoPeerDevicesException) {
                    if (chat.encryption in listOf("pq", "pqxdh", "spqr")) {
                        throw IllegalStateException("${chat.displayName} has no Ward PQ devices.")
                    }
                    // Chat uses Default policy: fall back to OMEMO if peer has OMEMO devices
                }
            } else if (chat.encryption in listOf("pq", "pqxdh", "spqr")) {
                throw IllegalStateException("Ward PQ is not ready or not supported for this chat.")
            }
        }
        if (effective != "omemo" && effective != "pq") {
            throw IllegalStateException("Unsupported encryption policy '$effective'; refusing to send unencrypted.")
        }
        // Default is OMEMO (legacy). OMEMO 2 is used only when this chat explicitly selects it:
        // never sneak it in under "Default", and never silently fall back to legacy when the
        // user asked for OMEMO 2.
        if (chat.encryption == "omemo2") {
            if (chat.isGroup)
                throw IllegalStateException("OMEMO 2 group chats are not supported yet. Choose Default (OMEMO) for this group.")
            val o2 = omemo2 ?: throw IllegalStateException("OMEMO 2 is not ready on this device yet. Try again in a moment.")
            val content = buildSceContent(chat, entity, replaceTargetId)
            val xml = try { o2.encryptContent(chat.jid, content) } catch (e: Exception) {
                core.addXmlLog(account.id, false, "OMEMO 2 encrypt failed: ${e.message}"); null
            } ?: throw IllegalStateException(
                "This contact has no OMEMO 2 devices. Ask them to enable OMEMO 2, or choose Default (OMEMO) in Details.")
            return EncryptedPayload.Omemo2(xml)
        }
        if (!core.settings.bool("encryption.legacy_omemo")) {
            throw IllegalStateException("OMEMO (legacy) is turned off in Settings → Encryption")
        }
        val mgr = ensureLegacyManager()
            ?: throw IllegalStateException("OMEMO is not ready on this device yet. Try again in a moment.")
        if (!omemoReady) throw IllegalStateException("OMEMO is still starting. Try again in a moment.")
        return try {
            if (chat.isGroup) {
                val muc = rooms[chat.jid] ?: throw IllegalStateException("Not in the group yet")
                if (!mgr.multiUserChatSupportsOmemo(muc)) throw IllegalStateException("This group cannot be encrypted; change encryption in Details to Off")
                EncryptedPayload.Omemo(mgr.encrypt(muc, entity.body))
            } else {
                refreshLegacyDeviceList(chat.jid)
                EncryptedPayload.Omemo(mgr.encrypt(JidCreate.entityBareFrom(chat.jid), entity.body))
            }
        } catch (e: Exception) {
            throw IllegalStateException("Could not encrypt: ${e.message ?: e.javaClass.simpleName}. Turn encryption off in Details to send unencrypted.")
        }
    }

    fun sendFile(chat: ChatEntity, entity: MessageEntity, url: String, name: String, mime: String, size: Long,
                 encryptedFile: Boolean = false) {
        scope.launch {
            try {
                val conn = connection ?: throw IllegalStateException("Not connected")
                val enc = core.effectiveEncryption(chat, account) != "off"
                // In an encrypted chat the aesgcm link travels inside the OMEMO payload, never in
                // SFS/OOB metadata. The body must be the bare link: Gajim and other clients only
                // treat a message as an encrypted file when nothing else is in the body.
                val caption = entity.body.trim()
                val wireBody = if (caption.isNotEmpty()) "$caption\n$url" else url
                val sendEntity = if (enc) entity.copy(body = wireBody, attachmentsJson = "[]") else
                    entity.copy(body = wireBody, attachmentsJson = gson.toJson(listOf(mapOf("url" to url,
                        "name" to name, "mime" to mime, "size" to size, "encrypted" to encryptedFile))))
                val sent = if (enc) tryEncrypt(chat, sendEntity) else null
                val msg = buildBaseMessage(chat, sendEntity, sent)
                if (chat.isGroup) rooms[chat.jid]?.sendMessage(msg) else conn.sendStanza(msg)
                core.dao.updateMessage(entity.copy(status = 1, encryption = when (sent) {
                    is EncryptedPayload.Omemo -> "omemo"; is EncryptedPayload.Omemo2 -> "omemo2"
                    is EncryptedPayload.Pq -> "pq"; is EncryptedPayload.Pgp -> "pgp"; null -> ""
                }))
            } catch (e: Exception) {
                core.dao.updateMessage(entity.copy(status = -1, error = friendlyError(e)))
            }
        }
    }

    fun sendReceipt(chat: ChatEntity, stanzaId: String) {
        if (stanzaId.isBlank()) return
        scope.launch {
            runCatching {
                val conn = connection ?: return@runCatching
                val msg = StanzaBuilder.buildMessage().ofType(if (chat.isGroup) Message.Type.groupchat else Message.Type.chat)
                    .to(chat.jid).addExtension(DeliveryReceipt(stanzaId)).build()
                if (chat.isGroup) rooms[chat.jid]?.sendMessage(msg) else conn.sendStanza(msg)
            }
        }
    }

    override fun sendDisplayed(chat: ChatEntity, entity: MessageEntity) {
        val ref = if (chat.isGroup) entity.stanzaId.orEmpty() else entity.msgId.ifBlank { entity.stanzaId.orEmpty() }
        if (ref.isBlank()) return
        scope.launch {
            runCatching {
                val conn = connection ?: return@runCatching
                val b = StanzaBuilder.buildMessage().ofType(if (chat.isGroup) Message.Type.groupchat else Message.Type.chat)
                    .to(chat.jid)
                b.addMarker("displayed", ref)
                b.addHint("store")
                val msg = b.build()
                if (chat.isGroup) rooms[chat.jid]?.sendMessage(msg) else conn.sendStanza(msg)
            }
        }
    }

    /** Sends an OMEMO 2 or Ward PQ encrypted extension-only message (reactions, edits, retractions). */
    private fun sendEncrypted2Content(chat: ChatEntity, contentXml: String): Boolean {
        if (chat.isGroup) return false
        val conn = connection ?: return false
        if (core.effectiveEncryption(chat, account) == "pq") {
            val pqSvc = pq ?: return false
            val xml = runCatching { pqSvc.encryptContent(chat.jid, contentXml) }.getOrNull() ?: return false
            val b = StanzaBuilder.buildMessage().ofType(Message.Type.chat).to(chat.jid)
            b.addOriginId(JidUtil.randomId())
            b.addExtension(RawExtension("encrypted", Ns.PQ, xml))
            b.addEmojiEncryption(Ns.PQ, PqService.EME_NAME)
            b.addHint("store")
            conn.sendStanza(b.build())
            return true
        }
        // Extensions encrypted with OMEMO 2 belong only to chats that explicitly use OMEMO 2.
        if (chat.encryption != "omemo2") return false
        val o2 = omemo2 ?: return false
        val xml = runCatching { o2.encryptContent(chat.jid, contentXml) }.getOrNull() ?: return false
        val b = StanzaBuilder.buildMessage().ofType(Message.Type.chat).to(chat.jid)
        b.addOriginId(JidUtil.randomId())
        b.addExtension(RawExtension("encrypted", Ns.OMEMO2, xml))
        b.addEmojiEncryption(Ns.OMEMO2, "OMEMO")
        b.addHint("store")
        conn.sendStanza(b.build())
        return true
    }

    override fun sendReaction(chat: ChatEntity, entity: MessageEntity, emojis: List<String>) {
        val target = if (chat.isGroup) entity.stanzaId.orEmpty() else entity.originId.ifBlank { entity.msgId }
        if (target.isBlank()) return
        scope.launch {
            runCatching {
                val reactions = buildString {
                    append("<reactions xmlns='").append(Ns.REACTIONS).append("' id='").append(xmlEscape(target)).append("'>")
                    for (e in emojis) append("<reaction>").append(xmlEscape(e)).append("</reaction>")
                    append("</reactions>")
                }
                if (sendEncrypted2Content(chat, reactions)) return@runCatching
                val eff = core.effectiveEncryption(chat, account)
                if (chat.encryption == "omemo2" || eff == "pq") return@runCatching
                val conn = connection ?: return@runCatching
                val b = StanzaBuilder.buildMessage().ofType(if (chat.isGroup) Message.Type.groupchat else Message.Type.chat).to(chat.jid)
                b.setBody("")
                b.addReactions(target, emojis)
                b.addHint("store")
                val msg = b.build()
                if (chat.isGroup) rooms[chat.jid]?.sendMessage(msg) else conn.sendStanza(msg)
            }
        }
    }

    override fun sendEdit(chat: ChatEntity, entity: MessageEntity, text: String) {
        val target = entity.originId.ifBlank { entity.msgId }
        if (target.isBlank()) return
        scope.launch {
            runCatching {
                val conn = connection ?: return@runCatching
                val editEntity = entity.copy(body = text, replyTo = "", attachmentsJson = "[]", rawJson = "")
                val payload = try {
                    tryEncrypt(chat, editEntity, replaceTargetId = target)
                } catch (_: PqOnlyThisDeviceException) {
                    return@runCatching
                }
                val b = StanzaBuilder.buildMessage()
                    .ofType(if (chat.isGroup) Message.Type.groupchat else Message.Type.chat)
                    .to(chat.jid)
                b.addOriginId(JidUtil.randomId())
                b.addMarkdown()
                when (payload) {
                    is EncryptedPayload.Pq -> {
                        b.addExtension(RawExtension("encrypted", Ns.PQ, payload.xml))
                        b.addEmojiEncryption(Ns.PQ, PqService.EME_NAME)
                        b.setBody(PqService.FALLBACK_BODY)
                    }
                    is EncryptedPayload.Omemo2 -> {
                        b.addExtension(RawExtension("encrypted", Ns.OMEMO2, payload.xml))
                        b.addEmojiEncryption(Ns.OMEMO2, "OMEMO")
                    }
                    is EncryptedPayload.Omemo -> {
                        b.addExtension(payload.message.element)
                        b.addEmojiEncryption(
                            if (payload.message.element is OmemoElement) Ns.OMEMO else Ns.OMEMO2,
                            "OMEMO",
                        )
                        b.addCorrection(target)
                    }
                    is EncryptedPayload.Pgp -> {
                        b.addExtension(RawExtension("openpgp", Ns.OPENPGP,
                            "<openpgp xmlns='${Ns.OPENPGP}'>${payload.base64}</openpgp>"))
                        b.addEmojiEncryption(Ns.OPENPGP, "OpenPGP for XMPP")
                        b.setBody("This message is encrypted with OpenPGP (XEP-0374).")
                        b.addCorrection(target)
                    }
                    null -> {
                        // Only reachable when encryption is explicitly Off for this chat/account.
                        b.setBody(text)
                        b.addCorrection(target)
                    }
                }
                b.addHint("store")
                val msg = b.build()
                if (chat.isGroup) rooms[chat.jid]?.sendMessage(msg) else conn.sendStanza(msg)
            }.onFailure { e ->
                core.addXmlLog(account.id, false, "Edit not sent (encryption failed): ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    override fun sendRetraction(chat: ChatEntity, entity: MessageEntity) {
        val target = if (chat.isGroup) (entity.stanzaId.orEmpty().ifBlank { entity.originId }) else (entity.originId.ifBlank { entity.msgId })
        scope.launch {
            runCatching {
                val content = "<retract xmlns='" + Ns.RETRACT + "' id='" + xmlEscape(target) + "'/>"
                if (sendEncrypted2Content(chat, content)) return@runCatching
                val eff = core.effectiveEncryption(chat, account)
                if (chat.encryption == "omemo2" || eff == "pq") return@runCatching
                val conn = connection ?: return@runCatching
                val b = StanzaBuilder.buildMessage().ofType(if (chat.isGroup) Message.Type.groupchat else Message.Type.chat).to(chat.jid)
                b.setBody("This person attempted to retract a previous message, but it's unsupported by your client.")
                b.addRetraction(target); b.addOriginId(JidUtil.randomId()); b.addMarkdown(); b.addHint("store")
                val msg = b.build()
                if (chat.isGroup) rooms[chat.jid]?.sendMessage(msg) else conn.sendStanza(msg)
            }
        }
    }

    fun isModerator(chat: ChatEntity): Boolean {
        val self = _occupants.value[chat.jid]?.firstOrNull { it.isSelf } ?: return false
        return self.role == "moderator" || self.affiliation == "admin" || self.affiliation == "owner"
    }

    fun supportsModeration(chat: ChatEntity): Boolean = _moderationSupport.value[chat.jid] == true

    /** XEP-0425: ask the room service to retract a message sent by someone else. */
    suspend fun moderateMessage(chat: ChatEntity, entity: MessageEntity): Boolean {
        val target = entity.stanzaId.orEmpty().ifBlank { entity.originId }
        if (target.isBlank()) return false
        val conn = connection ?: return false
        suspend fun send(legacy: Boolean): Boolean {
            val iq = ModerationIq(target, legacy = legacy)
            iq.to = JidCreate.entityBareFrom(chat.jid)
            val response = conn.sendIqRequestAndWaitForResponse<IQ>(iq)
            return response.type != IQ.Type.error
        }
        val current = runCatching { send(false) }.getOrDefault(false)
        if (current) return true
        return runCatching { send(true) }.onFailure {
            core.addXmlLog(account.id, false, "Message moderation failed for ${chat.jid}: ${it.message}")
        }.getOrDefault(false)
    }

    override fun sendTyping(chat: ChatEntity, state: String) {
        if (!core.settings.bool("chats.send_typing")) return
        scope.launch {
            runCatching {
                val conn = connection ?: return@runCatching
                val b = StanzaBuilder.buildMessage().ofType(if (chat.isGroup) Message.Type.groupchat else Message.Type.chat).to(chat.jid)
                b.addChatState(state); b.addHint("no-store")
                val msg = b.build()
                if (chat.isGroup) rooms[chat.jid]?.sendMessage(msg) else conn.sendStanza(msg)
            }
        }
    }

    private suspend fun flushOutbox() {
        val chats = core.dao.chatsNow().filter { it.accountId == account.id }
        for (chat in chats) {
            val msgs = core.dao.messagesNow(chat.id, 500).reversed()
                .filter { it.direction == 1 && it.status == 0 && it.kind != "file" && !it.attachmentsJson.contains("\"pending\"") }
            for (m in msgs) if (chat.isGroup && rooms[chat.jid]?.isJoined == true || !chat.isGroup) sendChatNow(chat, m)
        }
    }

    // ============================================================ MAM
    private suspend fun syncMam(conn: XMPPConnection, force: Boolean = false) {
        if (mamSynced && !force) return
        mamSynced = true
        try {
            val mam = MamManager.getInstanceFor(conn)
            if (!mam.isSupported) return
            val prefs = core.context.getSharedPreferences("ward_mam", android.content.Context.MODE_PRIVATE)
            val cursorKey = "last_id_${account.id}"
            val lastSyncKey = "last_sync_${account.id}"
            var cursor = prefs.getString(cursorKey, "").orEmpty()
            var lastSync = prefs.getLong(lastSyncKey, 0L)
            fun args(after: String): MamManager.MamQueryArgs {
                val b = MamManager.MamQueryArgs.builder().setResultPageSize(100)
                if (after.isNotBlank()) b.afterUid(after)
                else {
                    val floor = System.currentTimeMillis() - 7 * 86_400_000L
                    val since = if (lastSync > 0L) maxOf(lastSync - 2_000L, floor) else floor
                    b.limitResultsSince(Date(since))
                }
                return b.build()
            }
            var query = try {
                mam.queryArchive(args(cursor))
            } catch (e: Exception) {
                if (cursor.isBlank()) throw e
                // A cursor from an older archive/server can be rejected. Fall back to the
                // normal seven-day window instead of flooding the server with retries.
                cursor = ""
                prefs.edit().remove(cursorKey).apply()
                mam.queryArchive(args(cursor))
            }
            fun rememberCursor() {
                val id = runCatching { query.mamResultExtensions.lastOrNull()?.id }.getOrNull()
                val newest = runCatching {
                    query.page.forwarded.mapNotNull { it.delayInformation?.stamp?.time }.maxOrNull()
                }.getOrNull()
                val edit = prefs.edit()
                if (!id.isNullOrBlank()) { cursor = id; edit.putString(cursorKey, id) }
                if (newest != null && newest > lastSync) { lastSync = newest; edit.putLong(lastSyncKey, newest) }
                edit.apply()
            }
            var msgs = query.page.forwarded
            var decrypted: List<MessageOrOmemoMessage>? = null
            if (omemoReady) runCatching { decrypted = omemo?.decryptMamQueryResult(query) }
                .onFailure { core.addXmlLog(account.id, true, "Legacy OMEMO decrypt failed for MAM batch: ${it.message}") }
            processMam(msgs, decrypted)
            rememberCursor()
            var guard = 0
            while (!query.isComplete && guard++ < 20) {
                if (query.pageNext(100).isEmpty()) break
                // pageNext replaces query.page: decrypt each page and keep its <delay>, as for the first.
                var more: List<MessageOrOmemoMessage>? = null
                if (omemoReady) runCatching { more = omemo?.decryptMamQueryResult(query) }
                    .onFailure { core.addXmlLog(account.id, true, "Legacy OMEMO decrypt failed for MAM batch: ${it.message}") }
                processMam(query.page.forwarded, more)
                rememberCursor()
            }
        } catch (e: Exception) {
            core.addXmlLog(account.id, false, "MAM sync failed: ${e.message}")
        }
    }

    private fun processMam(forwarded: List<Forwarded<Message>>, decrypted: List<MessageOrOmemoMessage>?) {
        forwarded.forEachIndexed { i, f ->
            val msg = f.forwardedStanza
            val delay = f.delayInformation?.stamp?.time ?: System.currentTimeMillis()
            val raw = msg.toXML(XmlEnvironment.EMPTY).toString()
            if (hasEncryptedElement(raw, Ns.OMEMO2)) {
                val c = omemo2?.decrypt(msg, raw)
                if (c != null && !c.empty) {
                    scope.launch {
                        for (child in c.children) msg.addExtension(child)
                        processMessage(msg, directionOverride = null, decryptedBody = c.body,
                            senderDevice = c.deviceId.toLong(), trust = c.trust, encrypted = "omemo2",
                            timestampOverride = delay, isHistory = true)
                    }
                }
            } else if (hasEncryptedElement(raw, Ns.PQ)) {
                val c = pq?.decrypt(msg, raw)
                if (c != null && !c.empty) {
                    scope.launch {
                        for (child in c.children) msg.addExtension(child)
                        processMessage(msg, directionOverride = null, decryptedBody = c.body,
                            senderDevice = c.deviceId, trust = c.trust, encrypted = "pq",
                            timestampOverride = delay, isHistory = true)
                    }
                }
            } else if (decrypted != null && i < decrypted.size && decrypted[i].isOmemoMessage) {
                val d = decrypted[i].omemoMessage
                processMessage(msg, directionOverride = null, decryptedBody = d.body,
                    senderDevice = d.senderDevice.deviceId.toLong(), encrypted = "omemo",
                    timestampOverride = delay, isHistory = true)
            } else if (raw.contains(Ns.OMEMO) || raw.contains(Ns.EME) || msg.ext("encrypted", Ns.OMEMO) != null ||
                isClientFallbackNotice(msg.body ?: "")) {
                if (hasEncryptedElement(raw, Ns.OMEMO) || msg.getExtensionElement("encrypted", Ns.OMEMO) != null) {
                    val ownId = runCatching { omemo?.ownDevice?.deviceId }.getOrNull()
                    val hasPayload = Regex("<payload\\b").containsMatchIn(raw)
                    val forUs = ownId != null && Regex("rid=['\"]$ownId['\"]").containsMatchIn(raw)
                    if (forUs && hasPayload) {
                        val from = msg.from?.asEntityBareJidIfPossible()?.toString() ?: msg.from?.toString() ?: "unknown"
                        val sid = Regex("sid=['\"](\\d+)['\"]").find(raw)?.groupValues?.get(1) ?: "?"
                        core.addXmlLog(account.id, true,
                            "Legacy OMEMO decrypt failed in MAM from $from/$sid (id=${msg.stanzaId ?: "none"})")
                    }
                }
                // An encrypted stanza we could not open for this device (or its plaintext fallback notice).
                return@forEachIndexed
            } else {
                processMessage(msg, directionOverride = null, timestampOverride = delay, isHistory = true)
            }
        }
    }

    @Volatile private var historyResyncRunning = false

    /**
     * Walk a chat's server archive backwards, independent of the normal MAM cursor. This is the
     * Android equivalent of Ward for GTK's "Re-sync chat history from the server": message ids
     * still deduplicate, but gaps left by a lost cursor or an interrupted sync get filled in.
     */
    private suspend fun resyncChatArchive(chat: ChatEntity): Int {
        val conn = connection ?: return 0
        if (chat.isGroup && !chat.joined) return 0
        val archiveJid = if (chat.isGroup) chat.jid else account.jid
        val manager = MamManager.getInstanceFor(conn, JidCreate.from(archiveJid))
        if (!manager.isSupported) return 0
        val builder = MamManager.MamQueryArgs.builder().queryLastPage().setResultPageSize(100)
        if (!chat.isGroup) builder.limitResultsToJid(JidCreate.from(chat.jid))
        val query = manager.queryArchive(builder.build())

        fun processPage() {
            val decrypted = if (omemoReady) {
                runCatching { omemo?.decryptMamQueryResult(query) }.getOrNull()
            } else null
            if (chat.isGroup) processGroupMam(chat, query.page.forwarded, decrypted)
            else processMam(query.page.forwarded, decrypted)
        }

        suspend fun hasNewMessages(): Boolean {
            val mamResults = runCatching { query.mamResultExtensions }.getOrDefault(emptyList())
            return query.page.forwarded.withIndex().any { (idx, f) ->
                val msg = f.forwardedStanza
                val mamId = mamResults.getOrNull(idx)?.id
                val stanzaIdExt = msg.ext("stanza-id", Ns.SID)?.getAttributeValue("id")
                val originIdExt = msg.ext("origin-id", Ns.SID)?.getAttributeValue("id")
                val refs = listOfNotNull(stanzaIdExt, mamId, originIdExt, msg.stanzaId)
                    .filter { it.isNotBlank() }
                    .distinct()
                refs.isEmpty() || refs.none { ref -> core.dao.findByRef(chat.id, ref) != null }
            }
        }

        var pages = 0
        if (hasNewMessages()) { processPage(); pages++ }
        while (!query.isComplete && pages < 200) {
            val older = query.pagePrevious(100)
            if (older.isEmpty()) break
            // Stop as soon as we reach history we already have. A re-sync then fills the
            // recent gap instead of downloading the entire room archive every time.
            if (!hasNewMessages()) break
            processPage()
            pages++
        }
        core.addXmlLog(account.id, false, "Re-synced ${chat.jid} from the server ($pages page(s))")
        return pages
    }

    override suspend fun resyncAllChats(): String {
        if (historyResyncRunning) return "${account.jid}: a re-sync is already running"
        historyResyncRunning = true
        return try {
            connection?.let { conn ->
                runCatching { syncPepBookmarks(conn) }
                runCatching { joinBookmarks() }
                // Always run account-level MAM catch-up so messages from new contacts or closed
                // chats are discovered even if they aren't in the open chat list yet.
                runCatching { syncMam(conn, force = true) }
            }
            val chats = core.dao.chatsNow().filter { it.accountId == account.id && it.open }
            if (chats.isEmpty()) return "${account.jid}: synced account archive."
            var synced = 0
            var skipped = 0
            for (chat in chats) {
                val pages = runCatching { resyncChatArchive(chat) }.getOrDefault(0)
                if (pages > 0) synced++ else skipped++
            }
            buildString {
                append(account.jid).append(": re-synced ").append(synced).append(" chat")
                if (synced != 1) append('s')
                if (skipped > 0) append(", ").append(skipped).append(" up-to-date")
                append('.')
            }
        } finally {
            historyResyncRunning = false
        }
    }

    override suspend fun resyncChat(chat: ChatEntity): String {
        val conn = connection ?: return "${account.jid}: not connected."
        if (!chat.isGroup) {
            runCatching { syncMam(conn, force = true) }
        }
        val pages = runCatching { resyncChatArchive(chat) }.getOrDefault(0)
        return "XMPP history synced ($pages page(s))"
    }

    fun syncChat(chat: ChatEntity) {
        scope.launch {
            try {
                val conn = connection ?: return@launch
                val archiveJid = if (chat.isGroup) chat.jid else account.jid
                val mam = MamManager.getInstanceFor(conn, JidCreate.from(archiveJid))
                if (!mam.isSupported) return@launch
                val query = if (chat.isGroup) {
                    // Per XEP-0313 §4.1.2, MUC archives must NOT filter `with` to the bare room JID.
                    val args = MamManager.MamQueryArgs.builder()
                        .queryLastPage()
                        .setResultPageSize(80)
                        .build()
                    mam.queryArchive(args)
                } else {
                    mam.queryMostRecentPage(JidCreate.from(chat.jid), 80)
                }
                val decrypted = if (omemoReady) {
                    runCatching { omemo?.decryptMamQueryResult(query) }.getOrNull()
                } else null
                if (chat.isGroup) processGroupMam(chat, query.page.forwarded, decrypted)
                else processMam(query.page.forwarded, decrypted)
            } catch (_: Exception) {}
        }
    }

    /** MAM results for a room contain the sender nick in the resource, so use the MUC path. */
    private fun processGroupMam(chat: ChatEntity, forwarded: List<Forwarded<Message>>,
                                decrypted: List<MessageOrOmemoMessage>?) {
        val conn = connection ?: return
        val roomJid = runCatching { JidCreate.entityBareFrom(chat.jid) }.getOrNull() ?: return
        val muc = rooms[chat.jid]
            ?: MultiUserChatManager.getInstanceFor(conn).getMultiUserChat(roomJid).also { rooms[chat.jid] = it }
        val selfNick = chat.ourNick.ifBlank { account.nickname.ifBlank { account.localpart } }
        forwarded.forEachIndexed { i, f ->
            val msg = f.forwardedStanza
            val delay = f.delayInformation?.stamp?.time
            val raw = msg.toXML(XmlEnvironment.EMPTY).toString()
            if (hasEncryptedElement(raw, Ns.OMEMO2)) {
                val c = omemo2?.decrypt(msg, raw)
                if (c != null && !c.empty) {
                    for (child in c.children) msg.addExtension(child)
                    processGroupMessage(muc, msg, c.body, c.deviceId.toLong(), "omemo2", selfNick, timestampOverride = delay, isHistory = true)
                }
            } else if (hasEncryptedElement(raw, Ns.PQ)) {
                val c = pq?.decrypt(msg, raw)
                if (c != null && !c.empty) {
                    for (child in c.children) msg.addExtension(child)
                    processGroupMessage(muc, msg, c.body, c.deviceId, "pq", selfNick, timestampOverride = delay, isHistory = true)
                }
            } else if (decrypted != null && i < decrypted.size && decrypted[i].isOmemoMessage) {
                val d = decrypted[i].omemoMessage
                processGroupMessage(muc, msg, d.body, d.senderDevice.deviceId.toLong(), "omemo", selfNick, timestampOverride = delay, isHistory = true)
            } else if (raw.contains(Ns.OMEMO) || raw.contains(Ns.EME) || msg.ext("encrypted", Ns.OMEMO) != null ||
                isClientFallbackNotice(msg.body ?: "")) {
                if (hasEncryptedElement(raw, Ns.OMEMO) || msg.getExtensionElement("encrypted", Ns.OMEMO) != null) {
                    val ownId = runCatching { omemo?.ownDevice?.deviceId }.getOrNull()
                    val hasPayload = Regex("<payload\\b").containsMatchIn(raw)
                    val forUs = ownId != null && Regex("rid=['\"]$ownId['\"]").containsMatchIn(raw)
                    if (forUs && hasPayload) {
                        val from = msg.from?.toString() ?: "unknown"
                        val sid = Regex("sid=['\"](\\d+)['\"]").find(raw)?.groupValues?.get(1) ?: "?"
                        core.addXmlLog(account.id, true,
                            "Legacy OMEMO decrypt failed in group MAM from $from/$sid (id=${msg.stanzaId ?: "none"})")
                    }
                }
                return@forEachIndexed
            } else {
                processGroupMessage(muc, msg, selfNick = selfNick, timestampOverride = delay, isHistory = true)
            }
        }
    }

    // ============================================================ rosters / requests / admin
    override fun addContact(jid: String, name: String) = addContact(jid, name, "")
    fun addContact(jid: String, name: String, message: String = "") {
        scope.launch {
            runCatching {
                val r = roster ?: return@runCatching
                val bare = JidCreate.entityBareFrom(jid)
                r.createItemAndRequestSubscription(bare, name, arrayOf())
            }
        }
    }
    override fun renameContact(jid: String, name: String) {
        scope.launch {
            runCatching { roster?.getEntry(JidCreate.entityBareFrom(jid))?.name = name }
            val c = core.dao.contact(account.id, jid)
            if (c != null) core.dao.insertContact(c.copy(rosterName = name))
        }
    }
    override fun removeContact(jid: String) {
        scope.launch {
            runCatching {
                val bare = JidCreate.entityBareFrom(jid)
                roster?.getEntry(bare)?.let { roster?.removeEntry(it) }
                omemo2?.forget(jid)
                pq?.forget(jid)
                forgetLegacy(jid)
                core.dao.deleteContact(account.id, jid)
                core.dao.deleteDevicesFor(account.id, jid)
                core.dao.deletePgpKeysFor(account.id, jid)
                core.dao.deleteRequest(account.id, jid)
                core.dao.deleteMessagesForChatJid(account.id, jid)
                core.dao.deleteChatForJid(account.id, jid)
                core.addXmlLog(account.id, false, "Removed contact and local keys for $jid")
            }
        }
    }

    override fun forgetDevice(jid: String, deviceId: Long, protocol: String) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                when (protocol) {
                    "pq" -> pq?.forgetDevice(jid, deviceId)
                    "omemo2" -> omemo2?.forgetDevice(jid, deviceId.toInt())
                    else -> forgetLegacyDevice(jid, deviceId.toInt())
                }
                core.dao.deleteDevice(account.id, jid, deviceId, protocol)
            }
        }
    }

    /**
     * Drop the per-account OMEMO 2 state and rebuild it from the legacy OMEMO identity. This is
     * used when a previous state no longer matches the published bundle (which makes every incoming
     * message fail authentication) or when a failed publish left stale keys on the server.
     */
    fun repairOmemo2(): String? {
        val conn = connection ?: return null
        omemo2 = null
        val dir = File(core.context.filesDir, "omemo2/${account.id}")
        dir.deleteRecursively()
        setupOmemo2(conn)
        val mgr = omemo2 ?: return "${account.jid}: OMEMO 2 could not be initialized; see the XML console"
        val published = mgr.publish()
        return "${account.jid}: OMEMO 2 device ${mgr.deviceId}, published=$published"
    }

    fun repairPq(): String? {
        if (connection == null) return null
        val mgr = pq ?: return "${account.jid}: Ward PQ is not initialized; see the XML console"
        return mgr.repair()
    }

    override fun encryptionDiagnostics(): String = buildString {
        appendLine("=== ${account.jid} (${if (online) "online" else "offline"}) ===")
        val pqMgr = pq
        if (pqMgr != null) {
            val d = pqMgr.diagnostics()
            val rotAge = if (d.lastSpkRotation > 0L) {
                val hrs = ((System.currentTimeMillis() - d.lastSpkRotation) / 3_600_000L).coerceAtLeast(0L)
                "${hrs}h ago"
            } else "never"
            appendLine("Ward PQ:")
            appendLine("  Device ID: ${d.deviceId} (on PEP: ${if (d.listedOnServer) "yes" else "NO"})")
            appendLine("  Prekeys: ${d.opkCount} OPKs, ${d.pqopkCount} PQOPKs | SPK rotated: $rotAge")
            appendLine("  Active sessions: ${d.sessionCount}")
        } else {
            appendLine("Ward PQ: not initialized")
        }
        val o2Mgr = omemo2
        if (o2Mgr != null) {
            val d = o2Mgr.diagnostics()
            appendLine("OMEMO 2:")
            appendLine("  Device ID: ${d.deviceId} (on PEP: ${if (d.listedOnServer) "yes" else "NO"})")
            appendLine("  Prekeys: ${d.preKeyCount} | Active sessions: ${d.sessionCount}" +
                if (d.badVersionSessions > 0) " (WARNING: ${d.badVersionSessions} stale v3)" else "")
        } else {
            appendLine("OMEMO 2: not initialized")
        }
        val legacyEnabled = core.settings.bool("encryption.legacy_omemo")
        val legMgr = omemo
        if (!legacyEnabled) {
            appendLine("Legacy OMEMO: disabled in settings")
        } else if (legMgr != null && omemoReady) {
            val ownId = runCatching { legMgr.ownDevice.deviceId }.getOrNull()
            val bare = runCatching { JidCreate.entityBareFrom(account.jid) }.getOrNull()
            val listed = if (ownId != null && bare != null) {
                runCatching { legMgr.getDevicesOf(bare).any { it.deviceId == ownId } }.getOrDefault(false)
            } else false
            appendLine("Legacy OMEMO:")
            appendLine("  Device ID: ${ownId ?: "unknown"} (on PEP: ${if (listed) "yes" else "NO"})")
        } else {
            appendLine("Legacy OMEMO: not ready")
        }
        val recentErrors = core.xml.value
            .filter { it.accountId == account.id }
            .filter { e ->
                val t = e.text
                t.contains("decrypt failed", ignoreCase = true) ||
                    t.contains("setup error", ignoreCase = true) ||
                    t.contains("OMEMO unavailable", ignoreCase = true) ||
                    (t.contains("self-heal", ignoreCase = true) && t.contains("failed", ignoreCase = true)) ||
                    (t.contains("session with", ignoreCase = true) && t.contains("failed", ignoreCase = true))
            }
            .takeLast(8)
        if (recentErrors.isNotEmpty()) {
            appendLine("Recent encryption errors (${recentErrors.size}):")
            for (err in recentErrors) {
                val firstLine = err.text.lineSequence().firstOrNull()?.take(180) ?: continue
                appendLine("  • $firstLine")
            }
        } else {
            appendLine("Recent encryption errors: none")
        }
    }.trimEnd()

    private fun forgetLegacy(jid: String) {
        runCatching {
            val mgr = omemo ?: return
            val bare = JidCreate.entityBareFrom(jid)
            val own = mgr.ownDevice
            val store = SignalOmemoService.getInstance().omemoStoreBackend as? SignalFileBasedOmemoStore ?: return
            for (device in mgr.getDevicesOf(bare)) {
                runCatching { store.removeRawSession(own, device) }
                runCatching { store.removeOmemoIdentityKey(own, device) }
            }
        }
    }

    private fun forgetLegacyDevice(jid: String, deviceId: Int) {
        runCatching {
            val mgr = omemo ?: return
            val store = SignalOmemoService.getInstance().omemoStoreBackend as? SignalFileBasedOmemoStore ?: return
            val device = OmemoDevice(JidCreate.entityBareFrom(jid), deviceId)
            store.removeRawSession(mgr.ownDevice, device)
            store.removeOmemoIdentityKey(mgr.ownDevice, device)
        }
    }
    override fun acceptSubscription(jid: String) {
        scope.launch { runCatching {
            val conn = connection ?: return@runCatching
            roster?.let { Roster.getInstanceFor(conn) }
            val p = Presence(Presence.Type.subscribed); p.to = JidCreate.from(jid); conn.sendStanza(p)
            val pp = Presence(Presence.Type.subscribe); pp.to = JidCreate.from(jid); conn.sendStanza(pp)
        } }
    }
    override fun declineSubscription(jid: String) {
        scope.launch { runCatching { val p = Presence(Presence.Type.unsubscribed); p.to = JidCreate.from(jid); connection?.sendStanza(p) } }
    }
    override fun setBlocked(jid: String, block: Boolean) {
        scope.launch {
            runCatching {
                val conn = connection ?: return@runCatching
                val mgr = org.jivesoftware.smackx.blocking.BlockingCommandManager.getInstanceFor(conn)
                val j = JidCreate.entityBareFrom(jid)
                if (block) mgr.blockContacts(listOf(j)) else mgr.unblockContacts(listOf(j))
            }
        }
    }
    override fun setPresence(show: String, status: String) {
        scope.launch {
            runCatching {
                val type = if (show == "offline") Presence.Type.unavailable else Presence.Type.available
                val p = Presence(type)
                if (type == Presence.Type.available) {
                    p.mode = when (show) { "away" -> Presence.Mode.away; "xa" -> Presence.Mode.xa; "dnd" -> Presence.Mode.dnd; else -> Presence.Mode.available }
                    if (status.isNotBlank()) p.status = status
                }
                connection?.sendStanza(p)
            }
        }
    }


    override suspend fun loadDevices(jid: String) {
        val mgr = omemo
        if (mgr != null) {
            val bare = try { JidCreate.entityBareFrom(jid) } catch (_: Exception) { null }
            if (bare != null) {
                val devices = runCatching { mgr.getDevicesOf(bare) }.getOrDefault(emptySet())
                for (device in devices) {
                    val fp = runCatching { mgr.getFingerprint(device) }.getOrNull() ?: continue
                    val trust = when {
                        runCatching { mgr.isTrustedOmemoIdentity(device, fp) }.getOrDefault(false) -> "trusted"
                        runCatching { mgr.isDecidedOmemoIdentity(device, fp) }.getOrDefault(false) -> "distrusted"
                        else -> "undecided"
                    }
                    withContext(Dispatchers.IO) {
                        core.dao.insertDevice(DeviceEntity(account.id, jid, device.deviceId.toLong(), fp.toString(),
                            label = if (device.deviceId == mgr.ownDevice.deviceId) "This device" else "",
                            trust = trust, own = jid == account.jid, thisDevice = jid == account.jid && device.deviceId == mgr.ownDevice.deviceId))
                    }
                }
            }
        }
        val o2 = omemo2
        if (o2 != null) {
            runCatching {
                for ((dev, fp) in o2.loadDeviceInfo(jid)) {
                    withContext(Dispatchers.IO) {
                        val old = core.dao.devicesOnce(account.id, jid)
                            .firstOrNull { it.deviceId == dev.toLong() && it.protocol == "omemo2" }
                        val thisDevice = jid == account.jid && dev == o2.deviceId
                        core.dao.insertDevice(DeviceEntity(account.id, jid, dev.toLong(), fp,
                            label = old?.label?.takeIf { it.isNotBlank() } ?: if (thisDevice) "This device (OMEMO 2)" else "",
                            trust = old?.trust ?: if (core.settings.string("encryption.trust", "btbv") == "btbv") "trusted" else "undecided",
                            own = jid == account.jid, thisDevice = thisDevice, protocol = "omemo2"))
                    }
                }
            }
        }
        pq?.let { p ->
            runCatching { p.fetchDevices(jid, refresh = true) }
        }
    }

    /**
     * Publish a legacy OMEMO device list that contains only this device. Old installs and resets
     * otherwise accumulate in the list, and every contact keeps encrypting new messages for them.
     */
    suspend fun cleanUpLegacyDevices(): String = withContext(Dispatchers.IO) {
        val mgr = omemo ?: return@withContext "OMEMO is not connected"
        runCatching {
            mgr.purgeDeviceList()
            val ownId = mgr.ownDevice.deviceId
            for (d in core.dao.devicesOnce(account.id, account.jid)) {
                if (d.protocol == "omemo" && d.deviceId != ownId.toLong()) {
                    forgetLegacyDevice(account.jid, d.deviceId.toInt())
                    core.dao.deleteDevice(account.id, account.jid, d.deviceId, d.protocol)
                }
            }
            core.addXmlLog(account.id, false, "Published a legacy OMEMO device list containing only device $ownId")
            "Legacy OMEMO device list now contains only this device. Contacts should refresh the chat or reopen it."
        }.getOrElse { "Could not clean up devices: ${it.message}" }
    }

    /**
     * Server-aware cleanup for both OMEMO generations. For legacy OMEMO the PEP device list is
     * authoritative, so we first read it, then republish a list containing only this installation
     * and remove the local sessions/identities for every device that is gone. For OMEMO 2 we keep
     * the devices the server still advertises (they may be other phones) but drop orphaned bundle
     * items and local key material that no longer belongs to any published device.
     */
    override suspend fun cleanUpDevices(): String = withContext(Dispatchers.IO) {
        val lines = mutableListOf<String>()
        val own = runCatching { JidCreate.entityBareFrom(account.jid) }.getOrNull()

        if (own != null) runCatching {
            val mgr = omemo
            if (mgr == null) {
                lines += "Legacy OMEMO: not connected, skipped."
            } else {
                runCatching { mgr.requestDeviceListUpdateFor(own) }
                val before = runCatching { mgr.getDevicesOf(own).map { it.deviceId }.toSet() }
                    .getOrDefault(emptySet())
                val ownId = mgr.ownDevice.deviceId
                mgr.purgeDeviceList()
                var removedLocal = 0
                for (d in core.dao.devicesOnce(account.id, account.jid)) {
                    if (d.protocol == "omemo" && d.deviceId != ownId.toLong()) {
                        forgetLegacyDevice(account.jid, d.deviceId.toInt())
                        core.dao.deleteDevice(account.id, account.jid, d.deviceId, d.protocol)
                        removedLocal++
                    }
                }
                val after = runCatching { mgr.getDevicesOf(own).map { it.deviceId }.toSet() }
                    .getOrDefault(setOf(ownId))
                core.addXmlLog(account.id, false,
                    "Legacy OMEMO cleanup: published ${after.size} device(s), removed $removedLocal local key record(s)")
                lines += "Legacy OMEMO: ${after.size} device(s) published (was ${before.size}); removed $removedLocal old local key record(s)."
            }
        }.onFailure { lines += "Legacy OMEMO: ${it.message ?: "cleanup failed"}" }

        runCatching {
            val o2 = omemo2
            if (o2 == null) {
                lines += "OMEMO 2: not initialised, skipped."
            } else {
                val result = o2.cleanUpOwnDevices()
                if (result.error.isNotBlank()) {
                    lines += "OMEMO 2: ${result.error}."
                } else {
                    var removedLocal = 0
                    for (d in core.dao.devicesOnce(account.id, account.jid)) {
                        if (d.protocol == "omemo2" && d.deviceId.toInt() !in result.listed && d.deviceId.toInt() != o2.deviceId) {
                            core.dao.deleteDevice(account.id, account.jid, d.deviceId, d.protocol)
                            removedLocal++
                        }
                    }
                    val kept = result.listed.count { it != o2.deviceId }
                    val publishNote = if (result.published) "republished" else "could not republish yet; see the XML console"
                    val keptNote = if (kept > 0) " $kept published device(s) were kept; use Remove on a device to take it off the list." else ""
                    lines += "OMEMO 2: ${result.listed.size} device(s) $publishNote; removed ${result.removedBundles} stale bundle(s) and $removedLocal local record(s).$keptNote"
                }
            }
        }.onFailure { lines += "OMEMO 2: ${it.message ?: "cleanup failed"}" }

        if (lines.isEmpty()) "Nothing to clean up." else lines.joinToString("\n")
    }

    /**
     * Remove one of our own other OMEMO 2 devices from the published list and delete its bundle
     * and local key material. Legacy OMEMO has no per-device API in Smack, so for legacy this
     * purges the published list down to this device (all other legacy devices are removed).
     */
    override suspend fun removeOwnDevice(deviceId: Long, protocol: String): String = withContext(Dispatchers.IO) {
        when (protocol) {
            "pq" -> {
                val ok = pq?.removeOwnDevice(deviceId) ?: false
                if (!ok) return@withContext "Could not remove Ward PQ device $deviceId (not connected or the device list could not be published)."
            }
            "omemo2" -> {
                val ok = omemo2?.removeOwnDevice(deviceId.toInt()) ?: false
                if (!ok) return@withContext "Could not remove device $deviceId (not connected or the device list could not be published)."
            }
            else -> {
                val mgr = omemo ?: return@withContext "Legacy OMEMO is not connected."
                runCatching { mgr.purgeDeviceList() }
                    .onFailure { return@withContext "Could not clean up legacy devices: ${it.message ?: "publish failed"}" }
            }
        }
        core.dao.deleteDevice(account.id, account.jid, deviceId, protocol)
        loadDevices(account.jid)
        "Removed device $deviceId."
    }

    override fun refreshDevices(jid: String) = refreshOmemoDevices(jid)

    fun refreshOmemoDevices(jid: String) {
        scope.launch(Dispatchers.IO) {
            runCatching { refreshAllDevices(jid) }
        }
    }

    /**
     * Force a live PEP fetch from the server for Legacy OMEMO, OMEMO 2, and Ward PQ,
     * sync the local device table, and return a short status summary for the UI.
     */
    suspend fun refreshAllDevices(jid: String): String = withContext(Dispatchers.IO) {
        val bare = runCatching { JidCreate.entityBareFrom(jid) }.getOrNull()
            ?: return@withContext "Invalid address: $jid"
        val o2 = omemo2
        o2?.invalidateDeviceCache(jid)
        // 1. Legacy OMEMO
        runCatching { omemo?.requestDeviceListUpdateFor(bare) }
        runCatching { omemo?.getDevicesOf(bare) }
        // 2. OMEMO 2
        if (o2 != null) {
            if (jid == account.jid) runCatching { o2.ensureOwnDeviceListed() }
            runCatching { o2.loadDeviceInfo(jid) }
        }
        // 3. Ward PQ
        val pqSvc = pq
        if (pqSvc != null) {
            runCatching { pqSvc.fetchDevices(jid, refresh = true) }
        }
        loadDevices(jid)
        val all = core.dao.devicesOnce(account.id, jid)
        val pqN = all.count { it.protocol == "pq" }
        val o2N = all.count { it.protocol == "omemo2" }
        val legN = all.count { it.protocol != "pq" && it.protocol != "omemo2" }
        val parts = buildList {
            if (pqN > 0) add("$pqN Ward PQ")
            if (o2N > 0) add("$o2N OMEMO 2")
            if (legN > 0) add("$legN legacy")
        }
        if (parts.isEmpty()) "Refreshed: no published devices found" else "Refreshed: ${parts.joinToString(", ")}"
    }

    override fun trustDevice(jid: String, deviceId: Long, fingerprint: String, trusted: Boolean, protocol: String) {
        if (protocol == "pq") {
            scope.launch(Dispatchers.IO) {
                runCatching { core.dao.setTrust(account.id, jid, deviceId, "pq", if (trusted) "verified" else "distrusted") }
            }
            return
        }
        if (protocol == "omemo2") {
            scope.launch(Dispatchers.IO) {
                omemo2?.rememberTrust(jid, deviceId.toInt(), if (trusted) "verified" else "distrusted")
                runCatching { core.dao.setTrust(account.id, jid, deviceId, "omemo2", if (trusted) "verified" else "distrusted") }
            }
            return
        }
        val mgr = omemo ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val device = OmemoDevice(JidCreate.entityBareFrom(jid), deviceId.toInt())
                val fp = OmemoFingerprint(fingerprint)
                if (trusted) mgr.trustOmemoIdentity(device, fp) else mgr.distrustOmemoIdentity(device, fp)
                core.dao.setTrust(account.id, jid, deviceId, "omemo", if (trusted) "verified" else "distrusted")
            }
        }
    }

    fun setPassword(pw: String) {
        val stored = org.ward.android.util.SecretStore.encryptOrNull(pw) ?: return
        account = account.copy(encryptedPassword = stored)
        scope.launch { core.dao.updateAccount(account) }
    }

    suspend fun upload(file: File, name: String, mime: String): String? = withContext(Dispatchers.IO) {
        try {
            val conn = connection ?: return@withContext null
            val mgr = HttpFileUploadManager.getInstanceFor(conn)
            if (!mgr.isUploadServiceDiscovered) {
                runCatching { mgr.discoverUploadService() }
            }
            if (mgr.getDefaultUploadService() == null) {
                core.addXmlLog(account.id, false, "HTTP upload service not found by Smack; probing discovery")
                ensureUploadService(conn, mgr) ?: run {
                    core.addXmlLog(account.id, false, "No XEP-0363 upload service advertised by this server")
                    return@withContext null
                }
            }
            val service = mgr.getDefaultUploadService()
            core.addXmlLog(account.id, false, "HTTP upload via ${service?.address}")
            try {
                mgr.uploadFile(file.inputStream(), name, file.length()).toString()
            } catch (e: Exception) {
                // Some servers accept the slot request but reject Smack's HTTP upload setup.
                // Request a fresh slot and put the bytes directly, which is the same XEP-0363
                // transaction without Smack's internal URL connection quirks.
                core.addXmlLog(account.id, false,
                    "HTTP upload via Smack failed (${e.javaClass.simpleName}: ${e.message}); retrying direct PUT")
                val slot = mgr.requestSlot(name, file.length(), mime)
                directPut(slot.putUrl, slot.headers, file)
                slot.getUrl.toString()
            }
        } catch (e: Exception) {
            core.addXmlLog(account.id, false, "upload failed: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private fun directPut(url: URL, headers: Map<String, String>, file: File): String {
        val http = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 60_000
            setFixedLengthStreamingMode(file.length())
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                setRequestProperty("Content-Type", "application/octet-stream")
            }
        }
        try {
            http.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
            val code = http.responseCode
            if (code !in 200..299) {
                val text = runCatching { http.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty()
                throw IllegalStateException("Upload server returned HTTP $code${if (text.isBlank()) "" else ": ${text.take(200)}"}")
            }
            return url.toString()
        } finally {
            http.disconnect()
        }
    }

    /**
     * Smack's discoverUploadService() can miss a Prosody upload component when the server's
     * disco#items answer arrives in a slightly different shape. Walk the server's items and
     * feature discovery ourselves, then install the discovered service into the manager.
     */
    private fun ensureUploadService(conn: XMPPConnection, mgr: HttpFileUploadManager): UploadService? {
        val disco = ServiceDiscoveryManager.getInstanceFor(conn)
        val domain = conn.xmppServiceDomain
        val candidates = linkedSetOf<org.jxmpp.jid.Jid>()
        candidates.add(domain)
        runCatching {
            disco.discoverItems(domain).items.forEach { candidates.add(it.entityID) }
        }
        for (prefix in listOf("upload", "httpupload", "files", "share")) {
            runCatching { candidates.add(org.jxmpp.jid.impl.JidCreate.domainBareFrom("$prefix.${domain}")) }
        }
        fun install(info: org.jivesoftware.smackx.disco.packet.DiscoverInfo): UploadService? {
            if (!info.containsFeature("urn:xmpp:http:upload:0") &&
                !info.containsFeature("urn:xmpp:http:upload")) return null
            val service = runCatching {
                val method = HttpFileUploadManager::class.java
                    .getDeclaredMethod("uploadServiceFrom", org.jivesoftware.smackx.disco.packet.DiscoverInfo::class.java)
                method.isAccessible = true
                method.invoke(null, info) as UploadService
            }.getOrNull() ?: return null
            val field = HttpFileUploadManager::class.java.getDeclaredField("defaultUploadService")
            field.isAccessible = true
            field.set(mgr, service)
            core.addXmlLog(account.id, false, "XEP-0363 service: ${service.address} (${info.from})")
            return service
        }
        // Let Smack do the standard server/items walk first.
        runCatching {
            disco.findServicesDiscoverInfo("urn:xmpp:http:upload:0", false, false)
                .firstNotNullOfOrNull { info -> install(info) }
        }.getOrNull()?.let { return it }
        runCatching {
            disco.findServicesDiscoverInfo("urn:xmpp:http:upload", false, false)
                .firstNotNullOfOrNull { info -> install(info) }
        }.getOrNull()?.let { return it }
        for (jid in candidates) {
            val info = runCatching { disco.discoverInfo(jid) }.getOrNull() ?: continue
            install(info)?.let { return it }
        }
        return null
    }

    fun discoverInfo(jid: String): DiscoverInfo? = try {
        ServiceDiscoveryManager.getInstanceFor(connection).discoverInfo(JidCreate.from(jid))
    } catch (_: Exception) { null }
    fun discoverItems(jid: String): DiscoverItems? = try {
        ServiceDiscoveryManager.getInstanceFor(connection).discoverItems(JidCreate.from(jid))
    } catch (_: Exception) { null }

    fun sendRaw(xml: String): Boolean = try {
        val stanza = PacketParserUtils.parseStanza<Stanza>(xml)
        connection?.sendStanza(stanza)
        core.addXmlLog(account.id, false, xml)
        true
    } catch (e: Exception) {
        core.addXmlLog(account.id, false, "error: ${e.message}")
        false
    }

    fun publishAvatar(bytes: ByteArray, mime: String) {
        scope.launch {
            runCatching {
                val conn = connection ?: return@runCatching
                publishAvatarNow(conn, bytes, mime)
                core.setAccountOption(account, "avatar_dirty", "")
            }.onFailure {
                core.addXmlLog(account.id, false, "Avatar publish failed: ${it.message}")
            }
        }
    }

    private suspend fun publishAvatarNow(conn: XMPPConnection, bytes: ByteArray, mime: String) {
        val vcard = org.jivesoftware.smackx.vcardtemp.VCardManager.getInstanceFor(conn)
        val card = vcard.loadVCard(conn.user.asEntityBareJidIfPossible())
        card.setField("PHOTO", Base64.getEncoder().encodeToString(bytes))
        vcard.saveVCard(card)
        publishPepAvatar(conn, bytes, mime)
    }

    /** Re-publish a photo the user chose while offline so other clients receive it on reconnect. */
    private suspend fun publishLocalAvatarIfDirty(conn: XMPPConnection) {
        if (core.accountOption(account, "avatar_dirty") != "true") return
        val path = android.net.Uri.parse(account.avatar).path ?: return
        val f = File(path)
        if (!f.exists() || f.length() == 0L) return
        val bytes = withContext(Dispatchers.IO) { f.readBytes() }
        publishAvatarNow(conn, bytes, org.ward.android.xmpp.guessMime(f.name))
        core.setAccountOption(account, "avatar_dirty", "")
    }

    private fun publishPepAvatar(conn: XMPPConnection, bytes: ByteArray, mime: String) {
        val digest = java.security.MessageDigest.getInstance("SHA-1").digest(bytes)
        val id = digest.joinToString("") { "%02x".format(it) }
        val pm = PubSubManager.getInstanceFor(conn, conn.user.asBareJid())
        val dataNode = pm.getOrCreateLeafNode(AVATAR_DATA_NS)
        configureAvatarNode(dataNode)
        val data = StandardExtensionElement.builder("data", AVATAR_DATA_NS)
            .setText(android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)).build()
        dataNode.publish(PayloadItem(id, data))
        val metadataNode = pm.getOrCreateLeafNode(AVATAR_META_NS)
        configureAvatarNode(metadataNode)
        val info = StandardExtensionElement.builder("info", AVATAR_META_NS)
            .addAttribute("id", id)
            .addAttribute("bytes", bytes.size.toString())
            .addAttribute("type", mime.ifBlank { "image/png" })
            .build()
        val metadata = StandardExtensionElement.builder("metadata", AVATAR_META_NS)
            .addElement(info).build()
        metadataNode.publish(PayloadItem("current", metadata))
        core.addXmlLog(account.id, false, "Published PEP avatar $id")
    }

    private fun configureAvatarNode(node: LeafNode) {
        runCatching {
            val form = node.getNodeConfiguration().fillableForm
            form.setAccessModel(AccessModel.open)
            form.setPersistentItems(true)
            form.setMaxItems(1)
            node.sendConfigurationForm(form)
        }
    }

    /** Watch a contact's (or our own) XEP-0084 avatar metadata and cache the image locally. */
    private fun watchAvatar(conn: XMPPConnection, jid: String, own: Boolean = false) {
        val bare = runCatching { JidCreate.entityBareFrom(jid) }.getOrNull() ?: return
        val key = (if (own) "own:" else "contact:") + bare
        synchronized(avatarWatches) { if (!avatarWatches.add(key)) return }
        scope.launch {
            runCatching {
                val pm = PubSubManager.getInstanceFor(conn, bare)
                val node = runCatching { pm.getLeafNode(AVATAR_META_NS) }.getOrNull() ?: return@runCatching
                node.addItemEventListener(object : ItemEventListener<Item> {
                    override fun handlePublishedItems(event: ItemPublishEvent<Item>) {
                        for (item in event.items) scope.launch {
                            runCatching { handleAvatarMetadata(conn, bare.toString(), item, own) }
                        }
                    }
                })
                for (item in node.getItems<Item>()) {
                    runCatching { handleAvatarMetadata(conn, bare.toString(), item, own) }
                }
            }.onFailure {
                // No avatar node yet: retry on the next roster sync instead of logging noise.
                synchronized(avatarWatches) { avatarWatches.remove(key) }
            }
        }
    }

    private suspend fun handleAvatarMetadata(conn: XMPPConnection, jid: String, item: Item, own: Boolean) {
        val xml = item.toXML(XmlEnvironment.EMPTY).toString()
        val doc = parseXml(xml)
        val infos = doc.getElementsByTagNameNS(AVATAR_META_NS, "info")
        var id = ""
        var mime = "image/png"
        for (i in 0 until infos.length) {
            val el = infos.item(i) as? org.w3c.dom.Element ?: continue
            val candidate = el.getAttribute("id")
            if (candidate.isNotBlank()) {
                id = candidate
                mime = el.getAttribute("type").ifBlank { mime }
                break
            }
        }
        if (id.isBlank()) return
        val file = avatarFile(id, mime)
        if (!file.exists() || file.length() == 0L) {
            val fetchKey = "$jid|$id"
            synchronized(avatarFetches) { if (!avatarFetches.add(fetchKey)) return }
            try {
                val dataNode = PubSubManager.getInstanceFor(conn,
                    JidCreate.entityBareFrom(jid)).getLeafNode(AVATAR_DATA_NS)
                val dataItems = dataNode.getItems<Item>(listOf(id))
                val dataItem = dataItems.firstOrNull { it.id == id } ?: return
                val dataXml = dataItem.toXML(XmlEnvironment.EMPTY).toString()
                val dataDoc = parseXml(dataXml)
                val dataEl = dataDoc.getElementsByTagNameNS(AVATAR_DATA_NS, "data").item(0) as? org.w3c.dom.Element
                    ?: return
                val bytes = android.util.Base64.decode(dataEl.textContent.trim(), android.util.Base64.DEFAULT)
                file.parentFile?.mkdirs()
                file.writeBytes(bytes)
            } finally {
                synchronized(avatarFetches) { avatarFetches.remove(fetchKey) }
            }
        }
        val uri = Uri.fromFile(file).toString()
        if (own) {
            val acc = core.dao.account(account.id) ?: return
            if (acc.avatar != uri) {
                core.updateAccount(acc.copy(avatar = uri))
                account = account.copy(avatar = uri)
            }
        } else {
            val contact = core.dao.contact(account.id, jid) ?: return
            if (contact.avatar != uri) {
                core.dao.insertContact(contact.copy(avatar = uri))
                core.dao.chat(account.id, jid)?.let { core.dao.updateChat(it.copy(avatar = uri)) }
            }
        }
    }

    private fun parseXml(xml: String): org.w3c.dom.Document {
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        return factory.newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml)))
    }

    private fun avatarFile(id: String, mime: String): File {
        val ext = when {
            mime.contains("jpeg", true) || mime.contains("jpg", true) -> "jpg"
            mime.contains("webp", true) -> "webp"
            mime.contains("gif", true) -> "gif"
            else -> "png"
        }
        val safeId = id.filter { it.isLetterOrDigit() }.ifBlank { "avatar" }
        return File(core.context.filesDir, "avatars/$safeId.$ext")
    }

    fun publishNick(nick: String) {
        scope.launch {
            runCatching {
                val conn = connection ?: return@runCatching
                val vcard = org.jivesoftware.smackx.vcardtemp.VCardManager.getInstanceFor(conn)
                val card = vcard.loadVCard(conn.user.asEntityBareJidIfPossible())
                card.nickName = nick
                vcard.saveVCard(card)
            }
        }
    }
}

/** XEP-0308 / XEP-0424 sender check for 1:1 chats: only the original author may edit or retract. */
internal fun canModifyDirectMessage(oldDirection: Int, incomingIsOutgoing: Boolean): Boolean =
    (incomingIsOutgoing && oldDirection == 1) || (!incomingIsOutgoing && oldDirection == 0)

/** XEP-0308 / XEP-0424 / XEP-0425 sender check for MUC rooms. */
internal fun canModifyGroupMessage(oldSender: String, actorNick: String?, isModeratorAction: Boolean): Boolean =
    isModeratorAction || (actorNick != null && oldSender == actorNick)
