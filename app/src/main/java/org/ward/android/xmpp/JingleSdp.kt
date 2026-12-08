package org.ward.android.xmpp

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

data class JingleCandidate(
    val foundation: String,
    val component: Int,
    val ip: String,
    val port: Int,
    val priority: Long,
    val type: String,
    val protocol: String = "udp",
    val relAddr: String = "",
    val relPort: Int = 0,
    val generation: Int = 0
)

data class JinglePayload(
    val id: Int,
    val name: String,
    val clock: Int,
    val channels: Int? = null,
    val params: List<Pair<String, String>> = emptyList(),
    val rtcpFb: List<Pair<String, String?>> = emptyList()
)

data class JingleExtmap(val id: Int, val uri: String)

data class JingleSsrc(val ssrc: String, val params: List<Pair<String, String>>)

data class JingleSsrcGroup(val semantics: String, val ssrcs: List<String>)

data class JingleMedia(
    val mid: String,
    val media: String,
    val payloads: List<JinglePayload>,
    val ufrag: String,
    val pwd: String,
    val fingerprint: String,
    val fingerprintHash: String = "sha-256",
    val setup: String,
    val candidates: List<JingleCandidate>,
    val senders: String = "both",
    val extmaps: List<JingleExtmap> = emptyList(),
    val ssrcs: List<JingleSsrc> = emptyList(),
    val ssrcGroups: List<JingleSsrcGroup> = emptyList(),
    val rtcpMux: Boolean = true
)

object JingleSdp {
    const val NS_JINGLE = "urn:xmpp:jingle:1"
    const val NS_RTP = "urn:xmpp:jingle:apps:rtp:1"
    const val NS_ICE = "urn:xmpp:jingle:transports:ice-udp:1"
    const val NS_DTLS = "urn:xmpp:jingle:apps:dtls:0"
    const val NS_GROUP = "urn:xmpp:jingle:apps:grouping:0"
    const val NS_JMI = "urn:xmpp:jingle-message:0"
    const val NS_RTCP_FB = "urn:xmpp:jingle:apps:rtp:rtcp-fb:0"
    const val NS_RTP_HDREXT = "urn:xmpp:jingle:apps:rtp:rtp-hdrext:0"
    const val NS_SSMA = "urn:xmpp:jingle:apps:rtp:ssma:0"

    fun parseCandidateSdp(sdpLine: String): JingleCandidate? {
        val raw = sdpLine.trim().removePrefix("a=").removePrefix("candidate:").trim()
        val p = raw.split(Regex("\\s+"))
        if (p.size < 8) return null
        val component = p[1].toIntOrNull() ?: return null
        val priority = p[3].toLongOrNull() ?: return null
        val port = p[5].toIntOrNull() ?: return null
        if (port <= 0) return null
        var relAddr = ""
        var relPort = 0
        var generation = 0
        var idx = 8
        while (idx + 1 < p.size) {
            when (p[idx]) {
                "raddr" -> relAddr = p[idx + 1]
                "rport" -> relPort = p[idx + 1].toIntOrNull() ?: 0
                "generation" -> generation = p[idx + 1].toIntOrNull() ?: 0
            }
            idx += 2
        }
        return JingleCandidate(
            foundation = p[0],
            component = component,
            ip = p[4],
            port = port,
            priority = priority,
            type = p[7],
            protocol = p[2].lowercase(),
            relAddr = relAddr,
            relPort = relPort,
            generation = generation
        )
    }

    fun candidateToXml(c: JingleCandidate): String {
        val rel = if (c.relAddr.isNotBlank()) " rel-addr='${esc(c.relAddr)}' rel-port='${c.relPort}'" else ""
        return "<candidate component='${c.component}' foundation='${esc(c.foundation)}' generation='${c.generation}' " +
            "id='${esc(c.foundation + c.component)}' ip='${esc(c.ip)}' network='0' port='${c.port}' " +
            "priority='${c.priority}' protocol='${esc(c.protocol.lowercase())}'$rel type='${esc(c.type)}'/>"
    }

    fun candidateToSdp(c: JingleCandidate): String {
        val sb = StringBuilder()
        sb.append("candidate:${c.foundation} ${c.component} ${c.protocol.lowercase()} ${c.priority} ${c.ip} ${c.port} typ ${c.type}")
        if (c.relAddr.isNotBlank()) {
            sb.append(" raddr ${c.relAddr} rport ${c.relPort}")
        } else if (c.type in listOf("srflx", "relay", "prflx")) {
            val fallback = if (c.ip.contains(':')) "::" else "0.0.0.0"
            sb.append(" raddr $fallback rport 0")
        }
        sb.append(" generation ${c.generation}")
        return sb.toString()
    }

    fun extractLocalIce(sdp: String): Map<String, Pair<String, String>> =
        parseSdp(sdp, authorIsInitiator = true).associate { it.mid to (it.ufrag to it.pwd) }

    fun sdpToJingle(sdp: String, sid: String, action: String, initiator: String, responder: String? = null): String {
        val authorIsInitiator = action != "session-accept"
        val media = parseSdp(sdp, authorIsInitiator)
        val contents = StringBuilder()
        for (m in media) {
            // The responder accepts the content the initiator created; creator stays "initiator"
            // for both session-initiate and session-accept.
            contents.append("<content creator='initiator' name='${esc(m.mid)}' senders='${esc(m.senders)}'>")
            contents.append("<description xmlns='$NS_RTP' media='${esc(m.media)}'>")
            for (pt in m.payloads) {
                val ch = pt.channels ?: if (pt.name.equals("opus", ignoreCase = true)) 2 else null
                val chAttr = if (ch != null && ch > 1) " channels='$ch'" else ""
                if (pt.params.isEmpty() && pt.rtcpFb.isEmpty()) {
                    contents.append("<payload-type id='${pt.id}' name='${esc(pt.name)}' clockrate='${pt.clock}'$chAttr/>")
                } else {
                    contents.append("<payload-type id='${pt.id}' name='${esc(pt.name)}' clockrate='${pt.clock}'$chAttr>")
                    for ((k, v) in pt.params) {
                        if (k.isNotBlank()) {
                            contents.append("<parameter name='${esc(k)}' value='${esc(v)}'/>")
                        } else {
                            contents.append("<parameter value='${esc(v)}'/>")
                        }
                    }
                    for ((fbType, fbSub) in pt.rtcpFb) {
                        val subAttr = if (!fbSub.isNullOrBlank()) " subtype='${esc(fbSub)}'" else ""
                        contents.append("<rtcp-fb xmlns='$NS_RTCP_FB' type='${esc(fbType)}'$subAttr/>")
                    }
                    contents.append("</payload-type>")
                }
            }
            for (ext in m.extmaps) {
                contents.append("<rtp-hdrext xmlns='$NS_RTP_HDREXT' id='${ext.id}' uri='${esc(ext.uri)}'/>")
            }
            for (src in m.ssrcs) {
                contents.append("<source xmlns='$NS_SSMA' ssrc='${esc(src.ssrc)}'>")
                for ((k, v) in src.params) {
                    if (v.isNotEmpty()) {
                        contents.append("<parameter name='${esc(k)}' value='${esc(v)}'/>")
                    } else {
                        contents.append("<parameter name='${esc(k)}'/>")
                    }
                }
                contents.append("</source>")
            }
            for (grp in m.ssrcGroups) {
                contents.append("<ssrc-group xmlns='$NS_SSMA' semantics='${esc(grp.semantics)}'>")
                for (s in grp.ssrcs) {
                    contents.append("<source ssrc='${esc(s)}'/>")
                }
                contents.append("</ssrc-group>")
            }
            if (m.rtcpMux) contents.append("<rtcp-mux/>")
            contents.append("</description>")
            contents.append("<transport xmlns='$NS_ICE' ufrag='${esc(m.ufrag)}' pwd='${esc(m.pwd)}'>")
            val fpValue = m.fingerprint.substringAfter(' ', m.fingerprint).trim()
            contents.append("<fingerprint xmlns='$NS_DTLS' hash='${esc(m.fingerprintHash)}' setup='${esc(m.setup)}'>${esc(fpValue)}</fingerprint>")
            for (c in m.candidates) {
                // XEP-0176 ice-udp:1 carries UDP candidates only.
                if (!c.protocol.equals("udp", ignoreCase = true)) continue
                contents.append(candidateToXml(c))
            }
            contents.append("</transport></content>")
        }
        // WebRTC is configured with MAXBUNDLE. Even an audio-only offer/answer needs the group,
        // otherwise libwebrtc rejects the other side's description.
        val group = "<group xmlns='$NS_GROUP' semantics='BUNDLE'>" +
            media.joinToString("") { "<content name='${esc(it.mid)}'/>" } + "</group>"
        val attrs = StringBuilder("xmlns='$NS_JINGLE' action='$action' sid='${esc(sid)}' initiator='${esc(initiator)}'")
        if (responder != null) attrs.append(" responder='${esc(responder)}'")
        return "<jingle $attrs>$contents$group</jingle>"
    }

    fun extractJingle(xml: String): String? {
        val start = xml.indexOf("<jingle")
        if (start < 0) return null
        val end = xml.indexOf("</jingle>", start)
        if (end >= 0) return xml.substring(start, end + 9)
        val openEnd = xml.indexOf('>', start)
        return if (openEnd > start && xml[openEnd - 1] == '/') xml.substring(start, openEnd + 1)
        else xml.substring(start)
    }

    /**
     * Convert a remote Jingle `session-initiate` (`answering = false`, authored by initiator)
     * or `session-accept` (`answering = true`, authored by responder) into an SDP string for libwebrtc.
     */
    fun jingleToSdp(jingleXmlFull: String, answering: Boolean): String? = runCatching {
        val jingleXml = extractJingle(jingleXmlFull) ?: jingleXmlFull
        val doc = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }.newDocumentBuilder().parse(ByteArrayInputStream(jingleXml.toByteArray()))
        val root = doc.documentElement
        if (root.localName != "jingle") return null
        val contents = root.getElementsByTagNameNS(NS_JINGLE, "content")
        if (contents.length == 0) return null
        val medias = mutableListOf<JingleMedia>()
        val mids = mutableListOf<String>()
        for (i in 0 until contents.length) {
            val c = contents.item(i) as Element
            val mid = c.getAttribute("name").ifBlank { i.toString() }
            val desc = first(c, NS_RTP, "description") ?: continue
            val media = desc.getAttribute("media").ifBlank { "audio" }
            val payloads = mutableListOf<JinglePayload>()
            val pts = desc.getElementsByTagNameNS(NS_RTP, "payload-type")
            for (j in 0 until pts.length) {
                val p = pts.item(j) as Element
                val id = p.getAttribute("id").toIntOrNull() ?: continue
                val name = p.getAttribute("name")
                val clock = p.getAttribute("clockrate").toIntOrNull() ?: 48000
                val channels = p.getAttribute("channels").toIntOrNull()
                val params = mutableListOf<Pair<String, String>>()
                val paramNodes = p.getElementsByTagNameNS(NS_RTP, "parameter")
                for (k in 0 until paramNodes.length) {
                    val pe = paramNodes.item(k) as Element
                    params.add(pe.getAttribute("name") to pe.getAttribute("value"))
                }
                val rtcpFb = mutableListOf<Pair<String, String?>>()
                val fbNodes = p.getElementsByTagNameNS(NS_RTCP_FB, "rtcp-fb")
                for (k in 0 until fbNodes.length) {
                    val fbe = fbNodes.item(k) as Element
                    val t = fbe.getAttribute("type")
                    val sub = fbe.getAttribute("subtype").ifBlank { null }
                    if (t.isNotBlank()) rtcpFb.add(t to sub)
                }
                if (name.isNotBlank()) {
                    payloads.add(JinglePayload(id, name, clock, channels, params, rtcpFb))
                }
            }
            val extmaps = mutableListOf<JingleExtmap>()
            val extNodes = desc.getElementsByTagNameNS(NS_RTP_HDREXT, "rtp-hdrext")
            for (j in 0 until extNodes.length) {
                val ee = extNodes.item(j) as Element
                val id = ee.getAttribute("id").toIntOrNull() ?: continue
                val uri = ee.getAttribute("uri")
                if (uri.isNotBlank()) extmaps.add(JingleExtmap(id, uri))
            }
            val ssrcs = mutableListOf<JingleSsrc>()
            val ssrcGroups = mutableListOf<JingleSsrcGroup>()
            val childNodes = desc.childNodes
            for (j in 0 until childNodes.length) {
                val n = childNodes.item(j) as? Element ?: continue
                if (n.namespaceURI == NS_SSMA && n.localName == "source") {
                    val ssrc = n.getAttribute("ssrc")
                    if (ssrc.isNotBlank()) {
                        val sp = mutableListOf<Pair<String, String>>()
                        val pNodes = n.getElementsByTagNameNS(NS_SSMA, "parameter")
                        for (k in 0 until pNodes.length) {
                            val pe = pNodes.item(k) as Element
                            val pn = pe.getAttribute("name")
                            if (pn.isNotBlank()) sp.add(pn to pe.getAttribute("value"))
                        }
                        ssrcs.add(JingleSsrc(ssrc, sp))
                    }
                } else if (n.namespaceURI == NS_SSMA && n.localName == "ssrc-group") {
                    val sem = n.getAttribute("semantics")
                    val ids = mutableListOf<String>()
                    val sNodes = n.getElementsByTagNameNS(NS_SSMA, "source")
                    for (k in 0 until sNodes.length) {
                        val se = sNodes.item(k) as Element
                        val s = se.getAttribute("ssrc")
                        if (s.isNotBlank()) ids.add(s)
                    }
                    if (sem.isNotBlank() && ids.isNotEmpty()) {
                        ssrcGroups.add(JingleSsrcGroup(sem, ids))
                    }
                }
            }
            val rtcpMux = first(desc, NS_RTP, "rtcp-mux") != null
            val tr = first(c, NS_ICE, "transport")
            val fp = tr?.let { first(it, NS_DTLS, "fingerprint") }
            val ufrag = tr?.getAttribute("ufrag") ?: ""
            val pwd = tr?.getAttribute("pwd") ?: ""
            val candidates = mutableListOf<JingleCandidate>()
            tr?.getElementsByTagNameNS(NS_ICE, "candidate")?.let { cs ->
                for (j in 0 until cs.length) {
                    val e = cs.item(j) as Element
                    val ip = e.getAttribute("ip")
                    val port = e.getAttribute("port").toIntOrNull() ?: 0
                    if (ip.isBlank() || port <= 0) continue
                    candidates.add(
                        JingleCandidate(
                            foundation = e.getAttribute("foundation"),
                            component = e.getAttribute("component").toIntOrNull() ?: 1,
                            ip = ip,
                            port = port,
                            priority = e.getAttribute("priority").toLongOrNull() ?: 0,
                            type = e.getAttribute("type").ifBlank { "host" },
                            protocol = e.getAttribute("protocol").ifBlank { "udp" }.lowercase(),
                            relAddr = e.getAttribute("rel-addr"),
                            relPort = e.getAttribute("rel-port").toIntOrNull() ?: 0,
                            generation = e.getAttribute("generation").toIntOrNull() ?: 0
                        )
                    )
                }
            }
            val fpHash = fp?.getAttribute("hash")?.ifBlank { "sha-256" } ?: "sha-256"
            val fpText = fp?.textContent?.trim() ?: ""
            val setup = fp?.getAttribute("setup")?.ifBlank { null }
                ?: if (answering) "active" else "actpass"
            medias.add(
                JingleMedia(
                    mid = mid,
                    media = media,
                    payloads = payloads,
                    ufrag = ufrag,
                    pwd = pwd,
                    fingerprint = fpText,
                    fingerprintHash = fpHash,
                    setup = setup,
                    candidates = candidates,
                    senders = c.getAttribute("senders").ifBlank { "both" },
                    extmaps = extmaps,
                    ssrcs = ssrcs,
                    ssrcGroups = ssrcGroups,
                    rtcpMux = rtcpMux
                )
            )
            mids.add(mid)
        }
        if (medias.isEmpty()) return null
        val group = first(root, NS_GROUP, "group")
        val bundleMids = mutableListOf<String>()
        group?.getElementsByTagNameNS(NS_GROUP, "content")?.let { nodes ->
            for (i in 0 until nodes.length) {
                val name = (nodes.item(i) as? Element)?.getAttribute("name") ?: continue
                if (name.isNotBlank() && name !in bundleMids) bundleMids.add(name)
            }
        }
        val bundleOrder = if (bundleMids.isNotEmpty()) bundleMids else mids
        val authorIsInitiator = !answering
        val sb = StringBuilder()
        sb.append("v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n")
        sb.append("a=group:BUNDLE ${bundleOrder.joinToString(" ")}\r\n")
        sb.append("a=msid-semantic: WMS *\r\n")
        for (m in medias) {
            val payloadIds = m.payloads.joinToString(" ") { it.id.toString() }
                .ifBlank { if (m.media == "audio") "111 0 8" else "96" }
            sb.append("m=${m.media} 9 UDP/TLS/RTP/SAVPF $payloadIds\r\n")
            sb.append("c=IN IP4 0.0.0.0\r\na=rtcp:9 IN IP4 0.0.0.0\r\n")
            sb.append("a=ice-ufrag:${m.ufrag}\r\na=ice-pwd:${m.pwd}\r\na=ice-options:trickle\r\n")
            if (m.fingerprint.isNotBlank()) {
                sb.append("a=fingerprint:${m.fingerprintHash} ${m.fingerprint}\r\n")
            }
            sb.append("a=setup:${m.setup}\r\n")
            sb.append("a=mid:${m.mid}\r\n")
            sb.append("a=${sendersToDirection(m.senders, authorIsInitiator)}\r\n")
            if (m.rtcpMux) sb.append("a=rtcp-mux\r\n")
            for (ext in m.extmaps) {
                sb.append("a=extmap:${ext.id} ${ext.uri}\r\n")
            }
            for (pt in m.payloads) {
                sb.append("a=rtpmap:${pt.id} ${pt.name}/${pt.clock}")
                val ch = pt.channels ?: if (pt.name.equals("opus", ignoreCase = true)) 2 else null
                if (ch != null && ch > 1) sb.append("/$ch")
                sb.append("\r\n")
                if (pt.params.isNotEmpty()) {
                    val fmtp = pt.params.joinToString(";") { (k, v) ->
                        if (k.isNotBlank()) "$k=$v" else v
                    }
                    sb.append("a=fmtp:${pt.id} $fmtp\r\n")
                }
                for ((fbType, fbSub) in pt.rtcpFb) {
                    if (!fbSub.isNullOrBlank()) {
                        sb.append("a=rtcp-fb:${pt.id} $fbType $fbSub\r\n")
                    } else {
                        sb.append("a=rtcp-fb:${pt.id} $fbType\r\n")
                    }
                }
            }
            if (m.payloads.isEmpty() && m.media == "audio") {
                sb.append("a=rtpmap:111 opus/48000/2\r\na=rtpmap:0 PCMU/8000\r\na=rtpmap:8 PCMA/8000\r\n")
            }
            if (m.payloads.isEmpty() && m.media == "video") {
                sb.append("a=rtpmap:96 VP8/90000\r\na=rtpmap:97 H264/90000\r\n")
            }
            for (grp in m.ssrcGroups) {
                sb.append("a=ssrc-group:${grp.semantics} ${grp.ssrcs.joinToString(" ")}\r\n")
            }
            for (src in m.ssrcs) {
                for ((k, v) in src.params) {
                    if (v.isNotEmpty()) {
                        sb.append("a=ssrc:${src.ssrc} $k:$v\r\n")
                    } else {
                        sb.append("a=ssrc:${src.ssrc} $k\r\n")
                    }
                }
            }
            for (c in m.candidates) {
                sb.append("a=${candidateToSdp(c)}\r\n")
            }
        }
        sb.toString()
    }.getOrNull()

    private fun directionToSenders(dir: String, authorIsInitiator: Boolean): String = when (dir) {
        "sendonly" -> if (authorIsInitiator) "initiator" else "responder"
        "recvonly" -> if (authorIsInitiator) "responder" else "initiator"
        "inactive" -> "none"
        else -> "both"
    }

    private fun sendersToDirection(senders: String, authorIsInitiator: Boolean): String = when (senders) {
        "initiator" -> if (authorIsInitiator) "sendonly" else "recvonly"
        "responder" -> if (authorIsInitiator) "recvonly" else "sendonly"
        "none" -> "inactive"
        else -> "sendrecv"
    }

    private fun first(parent: Element, ns: String, name: String): Element? {
        val list = parent.getElementsByTagNameNS(ns, name)
        return if (list.length > 0) list.item(0) as Element else null
    }

    private fun parseSdp(sdp: String, authorIsInitiator: Boolean): List<JingleMedia> {
        val lines = sdp.replace("\r\n", "\n").split('\n').map { it.trim() }
        var sessionFingerprint = ""
        var sessionFingerprintHash = "sha-256"
        var sessionUfrag = ""
        var sessionPwd = ""
        var sessionSetup = "actpass"
        val out = mutableListOf<JingleMedia>()
        var currentMedia = ""
        var mid = ""
        var ufrag = ""
        var pwd = ""
        var fingerprint = ""
        var fingerprintHash = ""
        var setup = ""
        var direction = "sendrecv"
        var rtcpMux = false
        val payloads = mutableListOf<JinglePayload>()
        val fmtpMap = mutableMapOf<Int, MutableList<Pair<String, String>>>()
        val rtcpFbMap = mutableMapOf<Int, MutableList<Pair<String, String?>>>()
        val extmaps = mutableListOf<JingleExtmap>()
        val ssrcOrder = mutableListOf<String>()
        val ssrcParams = mutableMapOf<String, MutableList<Pair<String, String>>>()
        val ssrcGroups = mutableListOf<JingleSsrcGroup>()
        val candidates = mutableListOf<JingleCandidate>()

        fun flush() {
            if (currentMedia.isBlank()) return
            val mergedPayloads = payloads.map { pt ->
                pt.copy(
                    params = fmtpMap[pt.id]?.toList() ?: emptyList(),
                    rtcpFb = rtcpFbMap[pt.id]?.toList() ?: emptyList()
                )
            }
            val mergedSsrcs = ssrcOrder.map { id ->
                JingleSsrc(id, ssrcParams[id]?.toList() ?: emptyList())
            }
            out.add(
                JingleMedia(
                    mid = mid.ifBlank { out.size.toString() },
                    media = currentMedia,
                    payloads = mergedPayloads,
                    ufrag = ufrag.ifBlank { sessionUfrag },
                    pwd = pwd.ifBlank { sessionPwd },
                    fingerprint = fingerprint.ifBlank { sessionFingerprint },
                    fingerprintHash = fingerprintHash.ifBlank { sessionFingerprintHash },
                    setup = setup.ifBlank { sessionSetup },
                    candidates = candidates.toList(),
                    senders = directionToSenders(direction, authorIsInitiator),
                    extmaps = extmaps.toList(),
                    ssrcs = mergedSsrcs,
                    ssrcGroups = ssrcGroups.toList(),
                    rtcpMux = rtcpMux
                )
            )
        }

        for (line in lines) {
            when {
                line.startsWith("m=") -> {
                    flush()
                    payloads.clear()
                    fmtpMap.clear()
                    rtcpFbMap.clear()
                    extmaps.clear()
                    ssrcOrder.clear()
                    ssrcParams.clear()
                    ssrcGroups.clear()
                    candidates.clear()
                    val parts = line.removePrefix("m=").split(' ')
                    currentMedia = parts.firstOrNull() ?: "audio"
                    mid = ""; ufrag = ""; pwd = ""; fingerprint = ""; fingerprintHash = ""
                    setup = ""; direction = "sendrecv"; rtcpMux = false
                }
                line.startsWith("a=mid:") -> mid = line.removePrefix("a=mid:").trim()
                line.startsWith("a=ice-ufrag:") -> {
                    val v = line.removePrefix("a=ice-ufrag:").trim()
                    if (currentMedia.isBlank()) sessionUfrag = v else ufrag = v
                }
                line.startsWith("a=ice-pwd:") -> {
                    val v = line.removePrefix("a=ice-pwd:").trim()
                    if (currentMedia.isBlank()) sessionPwd = v else pwd = v
                }
                line.startsWith("a=setup:") -> {
                    val v = line.removePrefix("a=setup:").trim()
                    if (currentMedia.isBlank()) sessionSetup = v else setup = v
                }
                line.startsWith("a=fingerprint:") -> {
                    val rest = line.removePrefix("a=fingerprint:").trim()
                    val h = rest.substringBefore(' ', "sha-256").trim()
                    val f = rest.substringAfter(' ', rest).trim()
                    if (currentMedia.isBlank()) {
                        sessionFingerprintHash = h
                        sessionFingerprint = f
                    } else {
                        fingerprintHash = h
                        fingerprint = f
                    }
                }
                line == "a=sendrecv" || line == "a=sendonly" || line == "a=recvonly" || line == "a=inactive" -> {
                    direction = line.removePrefix("a=")
                }
                line == "a=rtcp-mux" -> rtcpMux = true
                line.startsWith("a=rtpmap:") -> {
                    val rest = line.removePrefix("a=rtpmap:").trim()
                    val id = rest.substringBefore(' ').toIntOrNull()
                    val codecParts = rest.substringAfter(' ', "").split('/')
                    val name = codecParts.getOrNull(0) ?: ""
                    val clock = codecParts.getOrNull(1)?.toIntOrNull() ?: 48000
                    val channels = codecParts.getOrNull(2)?.toIntOrNull()
                    if (id != null && name.isNotBlank()) {
                        payloads.add(JinglePayload(id, name, clock, channels))
                    }
                }
                line.startsWith("a=fmtp:") -> {
                    val rest = line.removePrefix("a=fmtp:").trim()
                    val id = rest.substringBefore(' ').toIntOrNull()
                    val body = rest.substringAfter(' ', "").trim()
                    if (id != null && body.isNotBlank()) {
                        val list = fmtpMap.getOrPut(id) { mutableListOf() }
                        for (tok in body.split(';')) {
                            val item = tok.trim()
                            if (item.isEmpty()) continue
                            val eq = item.indexOf('=')
                            if (eq > 0) {
                                list.add(item.substring(0, eq).trim() to item.substring(eq + 1).trim())
                            } else {
                                list.add("" to item)
                            }
                        }
                    }
                }
                line.startsWith("a=rtcp-fb:") -> {
                    val rest = line.removePrefix("a=rtcp-fb:").trim()
                    val parts = rest.split(Regex("\\s+"))
                    val id = parts.getOrNull(0)?.toIntOrNull()
                    val fbType = parts.getOrNull(1)
                    val fbSub = parts.getOrNull(2)
                    if (id != null && !fbType.isNullOrBlank()) {
                        rtcpFbMap.getOrPut(id) { mutableListOf() }.add(fbType to fbSub)
                    }
                }
                line.startsWith("a=extmap:") -> {
                    val rest = line.removePrefix("a=extmap:").trim()
                    val idPart = rest.substringBefore(' ').substringBefore('/')
                    val id = idPart.toIntOrNull()
                    val uri = rest.substringAfter(' ', "").trim().substringBefore(' ')
                    if (id != null && uri.isNotBlank()) {
                        extmaps.add(JingleExtmap(id, uri))
                    }
                }
                line.startsWith("a=ssrc-group:") -> {
                    val parts = line.removePrefix("a=ssrc-group:").trim().split(Regex("\\s+"))
                    if (parts.size >= 2) {
                        ssrcGroups.add(JingleSsrcGroup(parts[0], parts.drop(1)))
                    }
                }
                line.startsWith("a=ssrc:") -> {
                    val rest = line.removePrefix("a=ssrc:").trim()
                    val ssrcId = rest.substringBefore(' ')
                    val attr = rest.substringAfter(' ', "").trim()
                    if (ssrcId.isNotBlank() && attr.isNotBlank()) {
                        if (ssrcId !in ssrcParams) ssrcOrder.add(ssrcId)
                        val colon = attr.indexOf(':')
                        val pair = if (colon > 0) {
                            attr.substring(0, colon) to attr.substring(colon + 1)
                        } else {
                            attr to ""
                        }
                        ssrcParams.getOrPut(ssrcId) { mutableListOf() }.add(pair)
                    }
                }
                line.startsWith("a=candidate:") -> {
                    parseCandidateSdp(line)?.let { candidates.add(it) }
                }
            }
        }
        flush()
        return out
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("'", "&apos;").replace("\"", "&quot;")
}
