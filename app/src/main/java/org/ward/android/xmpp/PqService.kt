package org.ward.android.xmpp

import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jivesoftware.smack.XMPPConnection
import org.jivesoftware.smack.packet.IQ
import org.jivesoftware.smack.packet.Message
import org.jivesoftware.smack.packet.StanzaBuilder
import org.jivesoftware.smack.packet.XmlEnvironment
import org.jivesoftware.smackx.pubsub.Item
import org.jivesoftware.smackx.pubsub.ItemPublishEvent
import org.jivesoftware.smackx.pubsub.PubSubManager
import org.jivesoftware.smackx.pubsub.listener.ItemEventListener
import org.jivesoftware.smackx.pubsub.packet.PubSub
import org.jivesoftware.smackx.pubsub.packet.PubSubNamespace
import org.w3c.dom.Element
import org.ward.android.WardCore
import org.ward.android.data.AccountEntity
import org.ward.android.data.DeviceEntity
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.xml.parsers.DocumentBuilderFactory

class PqNoPeerDevicesException(message: String) : Exception(message)
class PqOnlyThisDeviceException(message: String) : Exception(message)

/**
 * Ward PQ (PQXDH + SPQR) E2E service on Android (`urn:ward:pq:0`), interoperable with Ward GTK.
 */
class PqService(
    private val core: WardCore,
    private val account: AccountEntity,
    private val conn: XMPPConnection,
) {
    companion object {
        const val NS = "urn:ward:pq:0"
        const val DEVICES = "urn:ward:pq:0:devices"
        const val BUNDLES = "urn:ward:pq:0:bundles:"
        const val PUBSUB = "http://jabber.org/protocol/pubsub"
        const val SCE = "urn:xmpp:sce:1"
        const val EME_NAME = "Ward PQ"
        const val FALLBACK_BODY =
            "This message is encrypted with Ward PQ (PQXDH+SPQR). Your app does not support it, or this device was not added."
        private const val MIN_PRE_KEYS = 25
        private const val TARGET_PRE_KEYS = 100
        private const val SPK_ROTATE_MS = 7L * 24 * 60 * 60 * 1000
        private const val SELF_HEAL_COOLDOWN_MS = 5L * 60 * 1000
    }

    data class Disk(
        var identity: PqCrypto.IdentityState? = null,
        var lastSpkRotation: Long = 0L,
        val deviceLists: MutableMap<String, List<Long>> = mutableMapOf(),
        val deviceLabels: MutableMap<String, Map<Long, String>> = mutableMapOf(),
        val sessions: MutableMap<String, PqCrypto.SessionState> = mutableMapOf(),
    )

    data class DecryptedContent(
        val body: String,
        val children: List<org.jivesoftware.smack.packet.ExtensionElement>,
        val deviceId: Long,
        val trust: String,
        val empty: Boolean,
    )

    private val lock = Any()
    private val gson = Gson()
    private val rng = SecureRandom()
    private val file = File(File(File(core.context.filesDir, "pq"), account.id.toString()), "state.json")
    private var disk: Disk = loadOrCreate()
    private val peerDeviceLists = java.util.concurrent.ConcurrentHashMap<String, List<Long>>().apply {
        putAll(disk.deviceLists)
    }
    private var published = false
    private val watched = HashSet<String>()
    private val lastSelfHeal = HashMap<String, Long>()

    val deviceId: Long
        get() = disk.identity?.deviceId ?: 0L

    val fingerprint: String
        get() = disk.identity?.fingerprint ?: ""

    private fun loadOrCreate(): Disk {
        file.parentFile?.mkdirs()
        if (file.exists()) {
            runCatching { gson.fromJson(file.readText(), Disk::class.java) }.getOrNull()?.let { d ->
                if (d.identity != null) return d
            }
        }
        val devId = (rng.nextInt(Int.MAX_VALUE - 1) + 1).toLong()
        val (id, _) = PqCrypto.initIdentity(devId, account.jid, TARGET_PRE_KEYS, TARGET_PRE_KEYS)
        return Disk(identity = id, lastSpkRotation = System.currentTimeMillis()).also { saveDisk(it) }
    }

    private fun saveDisk(d: Disk = disk) {
        runCatching {
            val tmp = File(file.parentFile, "state.json.tmp")
            tmp.writeText(gson.toJson(d))
            tmp.renameTo(file)
        }
    }

    data class Diagnostics(
        val deviceId: Long,
        val fingerprint: String,
        val opkCount: Int,
        val pqopkCount: Int,
        val sessionCount: Int,
        val published: Boolean,
        val listedOnServer: Boolean,
        val lastSpkRotation: Long,
    )

    fun diagnostics(): Diagnostics {
        val serverList = fetchDevicesFromServer(account.jid)
        return synchronized(lock) {
            val id = disk.identity
            Diagnostics(
                deviceId = id?.deviceId ?: 0L,
                fingerprint = id?.fingerprint ?: "",
                opkCount = id?.opks?.size ?: 0,
                pqopkCount = id?.pqopks?.size ?: 0,
                sessionCount = disk.sessions.size,
                published = published,
                listedOnServer = id != null && id.deviceId in serverList,
                lastSpkRotation = disk.lastSpkRotation,
            )
        }
    }

    /**
     * Keep this device's identity key and device ID (preserving verified fingerprints), rotate
     * signed prekeys, top up OPKs/PQOPKs to 100, drop wedged local PQ sessions so peers cleanly
     * re-handshake via PQXDH, and republish the bundle + device list to PEP.
     */
    fun repair(): String = synchronized(lock) {
        val id = disk.identity ?: return "${account.jid}: Ward PQ identity missing"
        val cleared = disk.sessions.size
        disk.sessions.clear()
        lastSelfHeal.clear()
        PqCrypto.rotatePrekeys(
            id, account.jid,
            TARGET_PRE_KEYS, TARGET_PRE_KEYS,
            TARGET_PRE_KEYS, TARGET_PRE_KEYS,
            rotateSpk = true,
            rotatePqspk = true,
        )
        disk.lastSpkRotation = System.currentTimeMillis()
        published = false
        saveDisk()
        val ok = runCatching { publish() }.getOrDefault(false)
        "${account.jid}: Ward PQ device ${id.deviceId} repaired " +
            "(${id.opks.size} OPKs, ${id.pqopks.size} PQOPKs, cleared $cleared sessions, published=$ok)"
    }

    fun hasPeerDevices(jid: String): Boolean {
        val devs = peerDeviceLists[jid] ?: return false
        return if (jid == account.jid) devs.any { it != deviceId } else devs.isNotEmpty()
    }

    fun forget(jid: String) = synchronized(lock) {
        val prefix = "$jid:"
        disk.sessions.keys.removeAll { it.startsWith(prefix) }
        lastSelfHeal.keys.removeAll { it.startsWith(prefix) }
        disk.deviceLists.remove(jid)
        disk.deviceLabels.remove(jid)
        peerDeviceLists.remove(jid)
        saveDisk()
    }

    fun forgetDevice(jid: String, devId: Long) = synchronized(lock) {
        disk.sessions.remove("$jid:$devId")
        lastSelfHeal.remove("$jid:$devId")
        saveDisk()
    }

    fun removeOwnDevice(targetDeviceId: Long): Boolean = synchronized(lock) {
        if (targetDeviceId == deviceId) return false
        val mgr = PubSubManager.getInstanceFor(conn, org.jxmpp.jid.impl.JidCreate.bareFrom(account.jid))
        val existing = fetchDevicesFromServer(account.jid)
        val remaining = (existing.filter { it != targetDeviceId } + deviceId).distinct()
        val labels = disk.deviceLabels[account.jid].orEmpty() - targetDeviceId
        val publishedOk = runCatching {
            publishPepItem(mgr, DEVICES, "current", buildDeviceListXml(remaining, labels))
            true
        }.getOrDefault(false)
        if (!publishedOk) return false
        runCatching { mgr.deleteNode("$BUNDLES$targetDeviceId") }
        disk.deviceLists[account.jid] = remaining
        peerDeviceLists[account.jid] = remaining
        disk.deviceLabels[account.jid] = labels
        disk.sessions.remove("${account.jid}:$targetDeviceId")
        lastSelfHeal.remove("${account.jid}:$targetDeviceId")
        saveDisk()
        true
    }

    fun publish(): Boolean = synchronized(lock) {
        val id = disk.identity ?: return false
        val mgr = PubSubManager.getInstanceFor(conn, org.jxmpp.jid.impl.JidCreate.bareFrom(account.jid))
        // Publish bundle
        val bundle = PqCrypto.exportBundle(id, account.jid)
        val bundleXml = buildBundleXml(bundle)
        publishPepItem(mgr, "$BUNDLES${id.deviceId}", "current", bundleXml)

        // Ensure own device is in device list
        val existing = fetchDevicesFromServer(account.jid)
        val merged = (existing + id.deviceId).distinct()
        if (merged != existing || !published) {
            val labels = disk.deviceLabels[account.jid].orEmpty()
            val devXml = buildDeviceListXml(merged, labels)
            publishPepItem(mgr, DEVICES, "current", devXml)
            disk.deviceLists[account.jid] = merged
            peerDeviceLists[account.jid] = merged
            saveDisk()
        }
        published = true
        true
    }

    fun watchOwnDeviceList() {
        watchDeviceList(account.jid)
    }

    fun watchDeviceList(jid: String) {
        synchronized(lock) { if (!watched.add(jid)) return }
        runCatching {
            val mgr = PubSubManager.getInstanceFor(conn, org.jxmpp.jid.impl.JidCreate.bareFrom(jid))
            val node = mgr.getLeafNode(DEVICES)
            node.addItemEventListener(ItemEventListener<Item> { ev: ItemPublishEvent<Item> ->
                val raw = ev.items.firstOrNull()?.toXML(XmlEnvironment.EMPTY)?.toString() ?: return@ItemEventListener
                val parsed = parseDeviceListXml(raw) ?: return@ItemEventListener
                synchronized(lock) {
                    disk.deviceLists[jid] = parsed.first
                    peerDeviceLists[jid] = parsed.first
                    disk.deviceLabels[jid] = parsed.second
                    saveDisk()
                    if (jid == account.jid && deviceId !in parsed.first) {
                        published = false
                        core.scope.launch(Dispatchers.IO) { runCatching { publish() } }
                    }
                }
                syncDeviceRows(jid, parsed.first, parsed.second)
            })
        }
    }

    fun fetchDevices(jid: String, refresh: Boolean = false): List<Long> {
        synchronized(lock) {
            if (!refresh) {
                disk.deviceLists[jid]?.let { return it }
            }
        }
        val fetched = fetchDevicesFromServer(jid)
        synchronized(lock) {
            if (fetched.isNotEmpty() || !disk.deviceLists.containsKey(jid)) {
                disk.deviceLists[jid] = fetched
                peerDeviceLists[jid] = fetched
                saveDisk()
            }
            return disk.deviceLists[jid] ?: emptyList()
        }
    }

    private fun fetchDevicesFromServer(jid: String): List<Long> = runCatching {
        val mgr = PubSubManager.getInstanceFor(conn, org.jxmpp.jid.impl.JidCreate.bareFrom(jid))
        val node = mgr.getLeafNode(DEVICES)
        val items = node.getItems<Item>(1)
        val xml = items.firstOrNull()?.toXML(XmlEnvironment.EMPTY)?.toString() ?: return emptyList()
        val parsed = parseDeviceListXml(xml) ?: return emptyList()
        synchronized(lock) {
            disk.deviceLabels[jid] = parsed.second
        }
        syncDeviceRows(jid, parsed.first, parsed.second)
        parsed.first
    }.getOrDefault(emptyList())

    private fun fetchBundle(jid: String, devId: Long): PqCrypto.PublicBundle? = runCatching {
        val mgr = PubSubManager.getInstanceFor(conn, org.jxmpp.jid.impl.JidCreate.bareFrom(jid))
        val node = mgr.getLeafNode("$BUNDLES$devId")
        val items = node.getItems<Item>(1)
        val xml = items.firstOrNull()?.toXML(XmlEnvironment.EMPTY)?.toString() ?: return null
        parseBundleXml(xml)
    }.getOrNull()

    private fun ensureSession(jid: String, devId: Long): String? {
        val key = "$jid:$devId"
        disk.sessions[key]?.let { return it.primary.peerFingerprint }
        val bundle = fetchBundle(jid, devId) ?: return null
        val id = disk.identity ?: return null
        val (sess, fp) = runCatching {
            PqCrypto.initSession(id, account.jid, jid, devId, bundle)
        }.getOrNull() ?: return null
        disk.sessions[key] = sess
        saveDisk()
        upsertDeviceTrust(jid, devId, fp)
        return fp
    }

    fun encryptContent(toBare: String, contentXml: String, recipientJids: List<String> = listOf(toBare)): String =
        synchronized(lock) {
            if (!published) publish()
            val id = disk.identity ?: error("PQ identity missing")
            val targets = mutableListOf<PqCrypto.TargetInput>()
            var peerCount = 0
            for (rj in recipientJids.distinct()) {
                for (dev in fetchDevices(rj, refresh = !hasPeerDevices(rj))) {
                    if (rj == account.jid && dev == deviceId) continue
                    val fp = ensureSession(rj, dev) ?: continue
                    val trust = currentTrust(rj, dev, fp)
                    if (trust == "distrusted") continue
                    if (core.settings.string("encryption.trust", "btbv") == "manual" && trust == "undecided") continue
                    targets.add(PqCrypto.TargetInput(rj, dev))
                    peerCount++
                }
            }
            if (peerCount == 0) {
                if (toBare == account.jid) throw PqOnlyThisDeviceException("Only this PQ device exists")
                throw PqNoPeerDevicesException("Contact has no Ward PQ devices")
            }
            if (account.jid !in recipientJids) {
                for (dev in fetchDevices(account.jid)) {
                    if (dev == deviceId) continue
                    val fp = ensureSession(account.jid, dev) ?: continue
                    if (currentTrust(account.jid, dev, fp) == "distrusted") continue
                    targets.add(PqCrypto.TargetInput(account.jid, dev))
                }
            }
            val sceBytes = buildSceEnvelope(contentXml, toBare, account.jid).toByteArray(Charsets.UTF_8)
            val out = PqCrypto.encryptMessages(id, disk.sessions, account.jid, sceBytes, targets)
            disk.sessions.putAll(out.updatedSessions)
            saveDisk()
            buildEncryptedXml(id.deviceId, out.envelopes, out.payloadB64)
        }

    /**
     * Self-heal a broken Ward PQ session with a specific peer device by dropping the local
     * session, fetching a fresh PEP bundle, re-initializing PQXDH, and sending an empty
     * key-exchange message. Rate-limited per (jid, deviceId) to prevent key-exchange loops.
     */
    fun sendKeyExchange(toBare: String, peerDevId: Long): Boolean = synchronized(lock) {
        if (!conn.isConnected || peerDevId <= 0L) return@synchronized false
        if (toBare.equals(account.jid, ignoreCase = true) && peerDevId == deviceId) return@synchronized false
        val key = "$toBare:$peerDevId"
        val now = System.currentTimeMillis()
        val last = lastSelfHeal[key] ?: 0L
        if (now - last < SELF_HEAL_COOLDOWN_MS) return@synchronized false
        lastSelfHeal[key] = now

        if (!published) runCatching { publish() }
        val id = disk.identity ?: return@synchronized false
        disk.sessions.remove(key)
        val bundle = fetchBundle(toBare, peerDevId)
        if (bundle == null) {
            saveDisk()
            core.addXmlLog(account.id, false, "Ward PQ self-heal failed for $key: bundle unavailable")
            return@synchronized false
        }
        val (sess, fp) = runCatching {
            PqCrypto.initSession(id, account.jid, toBare, peerDevId, bundle)
        }.getOrElse { e ->
            saveDisk()
            core.addXmlLog(account.id, false, "Ward PQ self-heal initSession failed for $key: ${e.message}")
            return@synchronized false
        }
        val trust = currentTrust(toBare, peerDevId, fp)
        if (trust == "distrusted" || (core.settings.string("encryption.trust", "btbv") == "manual" && trust == "undecided")) {
            saveDisk()
            return@synchronized false
        }
        disk.sessions[key] = sess
        upsertDeviceTrust(toBare, peerDevId, fp)
        val out = runCatching {
            PqCrypto.encryptMessages(id, disk.sessions, account.jid, null, listOf(PqCrypto.TargetInput(toBare, peerDevId)))
        }.getOrElse { e ->
            saveDisk()
            core.addXmlLog(account.id, false, "Ward PQ self-heal encrypt failed for $key: ${e.message}")
            return@synchronized false
        }
        disk.sessions.putAll(out.updatedSessions)
        saveDisk()
        val encXml = buildEncryptedXml(id.deviceId, out.envelopes, out.payloadB64)
        runCatching {
            val msg = StanzaBuilder.buildMessage().ofType(Message.Type.chat).to(toBare)
                .addExtension(RawExtension("encrypted", NS, encXml))
                .addExtension(RawExtension("store", Ns.HINTS, "<store xmlns='${Ns.HINTS}'/>"))
                .build()
            conn.sendStanza(msg)
            core.addXmlLog(account.id, false, "Ward PQ self-heal key exchange sent to $key")
            true
        }.getOrElse { e ->
            core.addXmlLog(account.id, false, "Ward PQ self-heal send failed for $key: ${e.message}")
            false
        }
    }

    fun decrypt(msg: Message, rawXml: String): DecryptedContent? = synchronized(lock) {
        val id = disk.identity ?: return null
        val fromBare = msg.from?.asEntityBareJidIfPossible()?.toString() ?: return null
        val parsed = parseEncryptedXml(rawXml) ?: return null
        val sid = parsed.sid
        val mine = parsed.keys.firstOrNull { it.jid == account.jid && it.rid == id.deviceId } ?: return null
        val sessKey = "$fromBare:$sid"
        val existingSess = disk.sessions[sessKey]
        val res = runCatching {
            PqCrypto.decryptMessage(
                id, existingSess, account.jid, fromBare, sid,
                mine.kex, mine.envelopeB64, parsed.payloadB64,
            )
        }.getOrElse { e ->
            core.addXmlLog(account.id, false, "PQ decrypt failed from $fromBare:$sid: ${e.message}")
            return null
        }
        disk.sessions[sessKey] = res.session
        val consumedPrekey = res.consumedOpkId != null || res.consumedPqopkId != null
        val rotateDue = System.currentTimeMillis() - disk.lastSpkRotation > SPK_ROTATE_MS
        val (newBundle, changed) = PqCrypto.rotatePrekeys(
            id, account.jid,
            MIN_PRE_KEYS, TARGET_PRE_KEYS,
            MIN_PRE_KEYS, TARGET_PRE_KEYS,
            rotateDue, rotateDue,
        )
        if (rotateDue) disk.lastSpkRotation = System.currentTimeMillis()
        saveDisk()
        if (changed || consumedPrekey) {
            core.scope.launch(Dispatchers.IO) {
                runCatching {
                    val mgr = PubSubManager.getInstanceFor(conn, org.jxmpp.jid.impl.JidCreate.bareFrom(account.jid))
                    publishPepItem(mgr, "$BUNDLES${id.deviceId}", "current", buildBundleXml(newBundle))
                }
            }
        }
        val trust = upsertDeviceTrust(fromBare, sid, res.senderFingerprint)
        if (res.plaintextBytes == null) {
            // Empty key-exchange message
            return DecryptedContent("", emptyList(), sid, trust, empty = true)
        }
        val sce = parseSceEnvelope(res.plaintextBytes, expectedFrom = fromBare) ?: return null
        DecryptedContent(sce.first, sce.second, sid, trust, empty = false)
    }

    private fun findDeviceSync(jid: String, devId: Long): DeviceEntity? = runCatching {
        kotlinx.coroutines.runBlocking {
            core.dao.devicesOnce(account.id, jid).firstOrNull { it.deviceId == devId && it.protocol == "pq" }
        }
    }.getOrNull()

    private fun currentTrust(jid: String, devId: Long, fp: String): String {
        val existing = findDeviceSync(jid, devId)
        if (existing != null) return existing.trust
        return if (core.settings.string("encryption.trust", "btbv") == "manual") "undecided" else "trusted"
    }

    private fun upsertDeviceTrust(jid: String, devId: Long, fp: String): String {
        val now = System.currentTimeMillis()
        val cur = findDeviceSync(jid, devId)
        val trust = cur?.trust ?: if (core.settings.string("encryption.trust", "btbv") == "manual") "undecided" else "trusted"
        core.scope.launch(Dispatchers.IO) {
            runCatching {
                core.dao.insertDevice(
                    DeviceEntity(
                        accountId = account.id,
                        jid = jid,
                        deviceId = devId,
                        fingerprint = fp,
                        label = cur?.label ?: "",
                        trust = trust,
                        active = true,
                        own = jid == account.jid,
                        thisDevice = jid == account.jid && devId == deviceId,
                        versions = "Ward PQ",
                        firstSeen = cur?.firstSeen ?: now,
                        lastUsed = now,
                        kind = "pq",
                        protocol = "pq",
                    )
                )
            }
        }
        return trust
    }

    private fun syncDeviceRows(jid: String, ids: List<Long>, labels: Map<Long, String>) {
        val now = System.currentTimeMillis()
        core.scope.launch(Dispatchers.IO) {
            runCatching {
                val existing = core.dao.devicesOnce(account.id, jid).filter { it.protocol == "pq" }.associateBy { it.deviceId }
                for (id in ids) {
                    val cur = existing[id]
                    val trust = cur?.trust ?: if (core.settings.string("encryption.trust", "btbv") == "manual") "undecided" else "trusted"
                    core.dao.insertDevice(
                        DeviceEntity(
                            accountId = account.id,
                            jid = jid,
                            deviceId = id,
                            fingerprint = cur?.fingerprint ?: "",
                            label = labels[id] ?: cur?.label ?: "",
                            trust = trust,
                            active = true,
                            own = jid == account.jid,
                            thisDevice = jid == account.jid && id == deviceId,
                            versions = "Ward PQ",
                            firstSeen = cur?.firstSeen ?: now,
                            lastUsed = cur?.lastUsed ?: 0L,
                            kind = "pq",
                            protocol = "pq",
                        )
                    )
                }
                val idSet = ids.toSet()
                for ((oldId, cur) in existing) {
                    if (oldId !in idSet && !(jid == account.jid && oldId == deviceId)) {
                        core.dao.insertDevice(cur.copy(active = false))
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ XML helpers
    private fun publishPepItem(mgr: PubSubManager, nodeId: String, itemId: String, payloadXml: String) {
        val ps = PubSub(conn.user.asBareJid(), IQ.Type.set, PubSubNamespace.basic)
        val xml = "<publish node='${esc(nodeId)}'><item id='${esc(itemId)}'>$payloadXml</item></publish>" +
            "<publish-options xmlns='$PUBSUB'><x xmlns='jabber:x:data' type='submit'>" +
            "<field var='FORM_TYPE' type='hidden'><value>http://jabber.org/protocol/pubsub#publish-options</value></field>" +
            "<field var='pubsub#access_model'><value>open</value></field>" +
            "<field var='pubsub#persist_items'><value>true</value></field>" +
            "<field var='pubsub#max_items'><value>1</value></field>" +
            "</x></publish-options>"
        ps.addExtension(RawExtension("publish", PUBSUB, xml))
        conn.sendIqRequestAndWaitForResponse<IQ>(ps)
    }

    private fun buildDeviceListXml(ids: List<Long>, labels: Map<Long, String>): String = buildString {
        append("<devices xmlns='").append(NS).append("'>")
        for (id in ids) {
            append("<device id='").append(id).append("'")
            labels[id]?.takeIf { it.isNotBlank() }?.let { lbl ->
                append(" label='").append(esc(lbl)).append("'")
            }
            append("/>")
        }
        append("</devices>")
    }

    private fun buildBundleXml(b: PqCrypto.PublicBundle): String = buildString {
        append("<bundle xmlns='").append(NS).append("' id='").append(b.deviceId).append("'>")
        append("<ik_ed>").append(b.ikEdB64).append("</ik_ed>")
        append("<ik_x>").append(b.ikXB64).append("</ik_x>")
        append("<ik_bind_sig>").append(b.ikBindSigB64).append("</ik_bind_sig>")
        append("<fingerprint>").append(b.fingerprint).append("</fingerprint>")
        append("<spk id='").append(b.spkId).append("'>").append(b.spkB64).append("</spk>")
        append("<spks>").append(b.spksB64).append("</spks>")
        append("<pqspk id='").append(b.pqspkId).append("'>").append(b.pqspkB64).append("</pqspk>")
        append("<pqspks>").append(b.pqspksB64).append("</pqspks>")
        append("<opks>")
        for (o in b.opks) append("<opk id='").append(o.id).append("'>").append(o.pkB64).append("</opk>")
        append("</opks>")
        append("<pqopks>")
        for (p in b.pqopks) {
            append("<pqopk id='").append(p.id).append("'><ek>").append(p.ekB64).append("</ek><sig>")
                .append(p.sigB64).append("</sig></pqopk>")
        }
        append("</pqopks>")
        append("</bundle>")
    }

    private fun buildEncryptedXml(sid: Long, envs: List<PqCrypto.EncryptedEnvelopeOut>, payloadB64: String?): String = buildString {
        append("<encrypted xmlns='").append(NS).append("'>")
        append("<header sid='").append(sid).append("'>")
        for ((jid, list) in envs.groupBy { it.jid }) {
            append("<keys jid='").append(esc(jid)).append("'>")
            for (e in list) {
                append("<key rid='").append(e.deviceId).append("' kex='").append(esc(e.kex)).append("'>")
                    .append(e.envelopeB64).append("</key>")
            }
            append("</keys>")
        }
        append("</header>")
        if (!payloadB64.isNullOrBlank()) {
            append("<payload>").append(payloadB64).append("</payload>")
        }
        append("</encrypted>")
    }

    private fun parseDom(xml: String): Element? = runCatching {
        val f = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        }
        f.newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement
    }.getOrNull()

    private fun findFirstTag(root: Element, name: String): Element? {
        if (root.localName == name || root.tagName == name) return root
        val list = root.getElementsByTagNameNS("*", name)
        if (list.length > 0) return list.item(0) as? Element
        val list2 = root.getElementsByTagName(name)
        return if (list2.length > 0) list2.item(0) as? Element else null
    }

    private fun parseDeviceListXml(xml: String): Pair<List<Long>, Map<Long, String>>? {
        val root = parseDom(xml) ?: return null
        val devicesEl = findFirstTag(root, "devices") ?: return null
        val ids = mutableListOf<Long>()
        val labels = mutableMapOf<Long, String>()
        val nl = devicesEl.childNodes
        for (i in 0 until nl.length) {
            val ch = nl.item(i) as? Element ?: continue
            if ((ch.localName ?: ch.tagName) != "device") continue
            val id = ch.getAttribute("id").toLongOrNull() ?: continue
            ids.add(id)
            ch.getAttribute("label").takeIf { it.isNotBlank() }?.let { labels[id] = it }
        }
        return ids.distinct() to labels
    }

    private fun parseBundleXml(xml: String): PqCrypto.PublicBundle? {
        val root = parseDom(xml) ?: return null
        val b = findFirstTag(root, "bundle") ?: return null
        val devId = b.getAttribute("id").toLongOrNull() ?: return null
        fun textOf(tag: String): String = findFirstTag(b, tag)?.textContent?.trim() ?: ""
        val spkEl = findFirstTag(b, "spk") ?: return null
        val pqspkEl = findFirstTag(b, "pqspk") ?: return null
        val opks = mutableListOf<PqCrypto.PublicOpk>()
        findFirstTag(b, "opks")?.let { el ->
            val nl = el.childNodes
            for (i in 0 until nl.length) {
                val c = nl.item(i) as? Element ?: continue
                val id = c.getAttribute("id").toLongOrNull() ?: continue
                opks.add(PqCrypto.PublicOpk(id, c.textContent.trim()))
            }
        }
        val pqopks = mutableListOf<PqCrypto.PublicPqopk>()
        findFirstTag(b, "pqopks")?.let { el ->
            val nl = el.childNodes
            for (i in 0 until nl.length) {
                val c = nl.item(i) as? Element ?: continue
                val id = c.getAttribute("id").toLongOrNull() ?: continue
                val ek = findFirstTag(c, "ek")?.textContent?.trim() ?: continue
                val sig = findFirstTag(c, "sig")?.textContent?.trim() ?: continue
                pqopks.add(PqCrypto.PublicPqopk(id, ek, sig))
            }
        }
        return PqCrypto.PublicBundle(
            deviceId = devId,
            ikEdB64 = textOf("ik_ed"),
            ikXB64 = textOf("ik_x"),
            ikBindSigB64 = textOf("ik_bind_sig"),
            fingerprint = textOf("fingerprint"),
            spkId = spkEl.getAttribute("id").toLongOrNull() ?: return null,
            spkB64 = spkEl.textContent.trim(),
            spksB64 = textOf("spks"),
            pqspkId = pqspkEl.getAttribute("id").toLongOrNull() ?: return null,
            pqspkB64 = pqspkEl.textContent.trim(),
            pqspksB64 = textOf("pqspks"),
            opks = opks,
            pqopks = pqopks,
        )
    }

    private data class ParsedKey(val jid: String, val rid: Long, val kex: String, val envelopeB64: String)
    private data class ParsedEncrypted(val sid: Long, val keys: List<ParsedKey>, val payloadB64: String?)

    private fun parseEncryptedXml(rawXml: String): ParsedEncrypted? {
        val root = parseDom(rawXml) ?: return null
        val enc = findFirstTag(root, "encrypted") ?: return null
        if (enc.namespaceURI != NS) return null
        val hdr = findFirstTag(enc, "header") ?: return null
        val sid = hdr.getAttribute("sid").toLongOrNull() ?: return null
        val keys = mutableListOf<ParsedKey>()
        val hChildren = hdr.childNodes
        for (i in 0 until hChildren.length) {
            val keysEl = hChildren.item(i) as? Element ?: continue
            if ((keysEl.localName ?: keysEl.tagName) != "keys") continue
            val jid = keysEl.getAttribute("jid")
            val kChildren = keysEl.childNodes
            for (j in 0 until kChildren.length) {
                val keyEl = kChildren.item(j) as? Element ?: continue
                if ((keyEl.localName ?: keyEl.tagName) != "key") continue
                val rid = keyEl.getAttribute("rid").toLongOrNull() ?: continue
                val kex = keyEl.getAttribute("kex").ifBlank { "dr" }
                keys.add(ParsedKey(jid, rid, kex, keyEl.textContent.trim()))
            }
        }
        val payloadB64 = findFirstTag(enc, "payload")?.textContent?.trim()?.takeIf { it.isNotEmpty() }
        return ParsedEncrypted(sid, keys, payloadB64)
    }

    private fun buildSceEnvelope(contentXml: String, toBare: String, fromBare: String): String {
        val padLen = rng.nextInt(32) + 8
        val pad = ByteArray(padLen).also { rng.nextBytes(it) }
        val rpad = PqCrypto.b64Encode(pad)
        val ts = DateTimeFormatter.ISO_INSTANT.format(Instant.now().atOffset(ZoneOffset.UTC))
        return "<envelope xmlns='$SCE'>" +
            "<content>$contentXml</content>" +
            "<rpad>$rpad</rpad>" +
            "<from jid='${esc(fromBare)}'/>" +
            "<to jid='${esc(toBare)}'/>" +
            "<time stamp='$ts'/>" +
            "</envelope>"
    }

    private fun parseSceEnvelope(bytes: ByteArray, expectedFrom: String): Pair<String, List<org.jivesoftware.smack.packet.ExtensionElement>>? {
        val root = parseDom(String(bytes, Charsets.UTF_8)) ?: return null
        val fromJid = findFirstTag(root, "from")?.getAttribute("jid")
        if (!fromJid.isNullOrBlank() && fromJid != expectedFrom) return null
        val content = findFirstTag(root, "content") ?: return null
        val body = findFirstTag(content, "body")?.textContent ?: ""
        val exts = mutableListOf<org.jivesoftware.smack.packet.ExtensionElement>()
        val nl = content.childNodes
        for (i in 0 until nl.length) {
            val c = nl.item(i) as? Element ?: continue
            val ln = c.localName ?: c.tagName
            if (ln == "body") continue
            val ns = c.namespaceURI ?: ""
            if (ns.isNotBlank()) {
                exts.add(RawExtension(ln, ns, elementToString(c)))
            }
        }
        return body to exts
    }

    private fun elementToString(el: Element): String {
        val tf = javax.xml.transform.TransformerFactory.newInstance().newTransformer()
        tf.setOutputProperty(javax.xml.transform.OutputKeys.OMIT_XML_DECLARATION, "yes")
        val sw = java.io.StringWriter()
        tf.transform(javax.xml.transform.dom.DOMSource(el), javax.xml.transform.stream.StreamResult(sw))
        return sw.toString()
    }
}
