package org.ward.android.xmpp

import org.jivesoftware.smack.packet.ExtensionElement
import org.jivesoftware.smack.packet.IQ
import org.jivesoftware.smack.packet.Message
import org.jivesoftware.smack.packet.StandardExtensionElement
import org.jivesoftware.smack.parsing.StandardExtensionElementProvider
import org.jivesoftware.smack.provider.ProviderManager
import org.jivesoftware.smack.util.XmlStringBuilder

object Ns {
    const val MARKDOWN = "urn:xmpp:ward:markdown:0"
    const val SILENT = "urn:ward:silent:0"
    const val REACTIONS = "urn:xmpp:reactions:0"
    const val REPLY = "urn:xmpp:reply:0"
    const val FALLBACK = "urn:xmpp:fallback:0"
    const val CORRECT = "urn:xmpp:message-correct:0"
    const val RETRACT = "urn:xmpp:message-retract:1"
    const val RETRACT_0 = "urn:xmpp:message-retract:0"
    const val FASTEN = "urn:xmpp:fasten:0"
    const val MODERATE = "urn:xmpp:message-moderate:1"
    const val MODERATE_0 = "urn:xmpp:message-moderate:0"
    const val RECEIPTS = "urn:xmpp:receipts"
    const val MARKERS = "urn:xmpp:chat-markers:0"
    const val CHATSTATES = "http://jabber.org/protocol/chatstates"
    const val HINTS = "urn:xmpp:hints"
    const val OOB = "jabber:x:oob"
    const val SFS = "urn:xmpp:sfs:0"
    const val FILE = "urn:xmpp:file:metadata:0"
    const val THUMBS = "urn:xmpp:thumbs:1"
    const val HASHES = "urn:xmpp:hashes:2"
    const val OCCUPANT_ID = "urn:xmpp:occupant-id:0"
    const val REFERENCE = "urn:xmpp:reference:0"
    const val SPOILER = "urn:xmpp:spoiler:0"
    const val OMEMO2 = "urn:xmpp:omemo:2"
    const val OMEMO = "eu.siacs.conversations.axolotl"
    const val PQ = "urn:ward:pq:0"
    const val OPENPGP = "urn:xmpp:openpgp:0"
    const val EME = "urn:xmpp:eme:0"
    const val MUC_USER = "http://jabber.org/protocol/muc#user"
    const val CONFERENCE = "jabber:x:conference"
    const val SID = "urn:xmpp:sid:0"
    const val DELAY = "urn:xmpp:delay"
    const val MAM = "urn:xmpp:mam:2"
    const val CARBONS = "urn:xmpp:carbons:2"
    const val COMMANDS = "http://jabber.org/protocol/commands"
    const val ADMIN = "http://jabber.org/protocol/admin#"
    const val DISCO_ITEMS = "http://jabber.org/protocol/disco#items"
    const val DISCO_INFO = "http://jabber.org/protocol/disco#info"
}

class RawExtension(private val elementName: String, private val namespace: String,
                   val xml: String) : ExtensionElement {
    override fun getElementName() = elementName
    override fun getNamespace() = namespace
    override fun toXML(env: org.jivesoftware.smack.packet.XmlEnvironment?): CharSequence =
        XmlStringBuilder().append(xml)
}

fun Message.ext(name: String, ns: String): StandardExtensionElement? =
    getExtension(name, ns) as? StandardExtensionElement

fun initExtensionProviders() {
    val namespaces = listOf(
        Ns.MARKDOWN to "markdown", Ns.SILENT to "silent", Ns.REACTIONS to "reactions", Ns.REPLY to "reply",
        Ns.FALLBACK to "fallback", Ns.CORRECT to "replace", Ns.RETRACT to "retract",
        Ns.RETRACT_0 to "retract", Ns.FASTEN to "apply-to", Ns.MODERATE to "moderate",
        Ns.SFS to "file-sharing", Ns.FILE to "file", Ns.THUMBS to "thumbnail", Ns.HASHES to "hash",
        Ns.REFERENCE to "reference", Ns.SPOILER to "spoiler", Ns.OCCUPANT_ID to "occupant-id",
        Ns.EME to "encryption", Ns.OPENPGP to "openpgp", Ns.OMEMO2 to "encrypted", Ns.PQ to "encrypted"
    )
    for ((ns, name) in namespaces) {
        if (ProviderManager.getExtensionProvider(name, ns) == null) {
            ProviderManager.addExtensionProvider(name, ns, StandardExtensionElementProvider())
        }
    }
    // file metadata children have different element names
    for (n in listOf("media-type", "name", "size", "width", "height", "length", "desc", "sources", "url-data")) {
        if (ProviderManager.getExtensionProvider(n, Ns.FILE) == null)
            ProviderManager.addExtensionProvider(n, Ns.FILE, StandardExtensionElementProvider())
        if (ProviderManager.getExtensionProvider(n, Ns.SFS) == null)
            ProviderManager.addExtensionProvider(n, Ns.SFS, StandardExtensionElementProvider())
    }
}

fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    .replace("\"", "&quot;").replace("'", "&apos;")

fun Message.addMarkdown() = addExtension(RawExtension("markdown", Ns.MARKDOWN,
    "<markdown xmlns='${Ns.MARKDOWN}'/>"))

fun Message.addCorrection(id: String) = addExtension(RawExtension("replace", Ns.CORRECT,
    "<replace xmlns='${Ns.CORRECT}' id='${esc(id)}'/>"))

fun Message.addRetraction(id: String) {
    addExtension(RawExtension("retract", Ns.RETRACT,
        "<retract xmlns='${Ns.RETRACT}' id='${esc(id)}'/>"))
    addExtension(RawExtension("apply-to", Ns.FASTEN,
        "<apply-to xmlns='${Ns.FASTEN}' id='${esc(id)}'><retract xmlns='${Ns.RETRACT_0}'/></apply-to>"))
    addExtension(RawExtension("fallback", Ns.FALLBACK,
        "<fallback xmlns='${Ns.FALLBACK}' for='${Ns.RETRACT}'/>"))
}

fun Message.addReactions(id: String, emojis: List<String>) {
    val inner = emojis.joinToString("") { "<reaction>${esc(it)}</reaction>" }
    addExtension(RawExtension("reactions", Ns.REACTIONS,
        "<reactions xmlns='${Ns.REACTIONS}' id='${esc(id)}'>$inner</reactions>"))
}

fun Message.addReply(toJid: String, id: String) {
    val to = if (toJid.isNotBlank()) " to='${esc(toJid)}'" else ""
    addExtension(RawExtension("reply", Ns.REPLY,
        "<reply xmlns='${Ns.REPLY}'$to id='${esc(id)}'/>"))
}

fun Message.addReplyFallback(length: Int) {
    addExtension(RawExtension("fallback", Ns.FALLBACK,
        "<fallback xmlns='${Ns.FALLBACK}' for='${Ns.REPLY}'><body start='0' end='$length'/></fallback>"))
}

fun Message.addHint(hint: String) = addExtension(RawExtension(hint, Ns.HINTS,
    "<$hint xmlns='${Ns.HINTS}'/>"))

/**
 * XEP-0425 moderated message retraction. The request is an IQ to the room,
 * containing the MUC-assigned stanza id of the offending message.
 */
class ModerationIq(private val target: String, private val reason: String = "", private val legacy: Boolean = false) :
    IQ(if (legacy) "apply-to" else "moderate", if (legacy) Ns.FASTEN else Ns.MODERATE) {
    init {
        type = IQ.Type.set
    }

    override fun getIQChildElementBuilder(builder: IQ.IQChildElementXmlStringBuilder): IQ.IQChildElementXmlStringBuilder {
        builder.attribute("id", target)
        builder.rightAngleBracket()
        if (legacy) {
            builder.append("<moderate xmlns='").append(Ns.MODERATE_0).append("'>")
                .append("<retract xmlns='").append(Ns.RETRACT_0).append("'/></moderate>")
        } else {
            builder.append("<retract xmlns='").append(Ns.RETRACT).append("'/>")
        }
        if (reason.isNotBlank()) {
            builder.append("<reason>").append(esc(reason)).append("</reason>")
        }
        return builder
    }
}

fun Message.addOriginId(id: String) = addExtension(RawExtension("origin-id", Ns.SID,
    "<origin-id xmlns='${Ns.SID}' id='${esc(id)}'/>"))

fun Message.addChatState(state: String) = addExtension(RawExtension(state, Ns.CHATSTATES,
    "<$state xmlns='${Ns.CHATSTATES}'/>"))

fun Message.addMarker(kind: String, id: String) = addExtension(RawExtension(kind, Ns.MARKERS,
    "<$kind xmlns='${Ns.MARKERS}' id='${esc(id)}'/>"))

fun Message.addMarkable() = addExtension(RawExtension("markable", Ns.MARKERS,
    "<markable xmlns='${Ns.MARKERS}'/>"))

fun Message.addEmojiEncryption(namespace: String, name: String) = addExtension(RawExtension("encryption", Ns.EME,
    "<encryption xmlns='${Ns.EME}' namespace='${esc(namespace)}' name='${esc(name)}'/>"))

fun Message.addFileSharing(url: String, name: String, mime: String, size: Long, encrypted: Boolean = false,
                           width: Int = 0, height: Int = 0, thumbnailB64: String = "", sha256: String = "") {
    val f = StringBuilder()
    f.append("<file-sharing xmlns='${Ns.SFS}' disposition='inline'>")
    f.append("<file xmlns='${Ns.FILE}'>")
    if (mime.isNotBlank()) f.append("<media-type>${esc(mime)}</media-type>")
    f.append("<name>${esc(name)}</name>")
    f.append("<size>$size</size>")
    if (width > 0) f.append("<width>$width</width>")
    if (height > 0) f.append("<height>$height</height>")
    if (sha256.isNotBlank()) f.append("<hash xmlns='${Ns.HASHES}' algo='sha-256'>${esc(sha256)}</hash>")
    if (thumbnailB64.isNotBlank()) f.append("<thumbnail xmlns='${Ns.THUMBS}' uri='data:image/jpeg;base64,${esc(thumbnailB64)}' media-type='image/jpeg'/>")
    f.append("</file>")
    f.append("<sources><url-data xmlns='http://jabber.org/protocol/url-data' target='${esc(url)}'/></sources>")
    f.append("</file-sharing>")
    addExtension(RawExtension("file-sharing", Ns.SFS, f.toString()))
    // OOB for older clients
    addExtension(RawExtension("x", Ns.OOB, "<x xmlns='${Ns.OOB}'><url>${esc(url)}</url><desc>${esc(name)}</desc></x>"))
    if (encrypted) addEmojiEncryption("urn:xmpp:omemo:2", "OMEMO")
}

data class ParsedAttachments(val url: String, val name: String, val mime: String, val size: Long,
                             val width: Int, val height: Int, val thumbnail: String = "")

fun Message.attachments(): List<ParsedAttachments> {
    val out = mutableListOf<ParsedAttachments>()
    val sfs = ext("file-sharing", Ns.SFS)
    if (sfs != null) {
        val file = sfs.getFirstElement("file", Ns.FILE)
        val sources = sfs.getFirstElement("sources", Ns.SFS)
        val url = sources?.getFirstElement("url-data", "http://jabber.org/protocol/url-data")?.getAttributeValue("target")
            ?: ""
        if (url.isNotBlank()) out.add(ParsedAttachments(url,
            file?.getFirstElement("name", Ns.FILE)?.text ?: url.substringAfterLast('/'),
            file?.getFirstElement("media-type", Ns.FILE)?.text ?: "",
            file?.getFirstElement("size", Ns.FILE)?.text?.toLongOrNull() ?: 0,
            file?.getFirstElement("width", Ns.FILE)?.text?.toIntOrNull() ?: 0,
            file?.getFirstElement("height", Ns.FILE)?.text?.toIntOrNull() ?: 0,
            file?.getFirstElement("thumbnail", Ns.THUMBS)?.getAttributeValue("uri") ?: ""))
    }
    if (out.isEmpty()) {
        val bodyText = body ?: ""
        val aes = Regex("aesgcm://\\S+").find(bodyText)
        if (aes != null) {
            val url = aes.value.trimEnd('.', ',', ';', ':', '!', ')', ']', '}')
            val (name, mime) = resolveAesgcmNameAndMime(url, bodyText)
            out.add(ParsedAttachments(url, name, mime, 0, 0, 0))
        }
        val oob = ext("x", Ns.OOB)
        if (oob != null) {
            val url = oob.getFirstElement("url", Ns.OOB)?.text ?: oob.getFirstElement("url")?.text
            if (!url.isNullOrBlank()) out.add(ParsedAttachments(url,
                oob.getFirstElement("desc", Ns.OOB)?.text ?: url.substringAfterLast('/'), "", 0, 0, 0))
        }
    }
    return out
}

private fun resolveAesgcmNameAndMime(url: String, body: String): Pair<String, String> {
    val cleanPath = url.substringAfter("aesgcm://").substringBefore('#').substringBefore('?')
    val rawFile = cleanPath.substringAfterLast('/')
    val isEnc = rawFile.endsWith(".enc", ignoreCase = true)
    // Only treat a body line as the filename when the upload path used legacy `.enc`
    // (or has no filename); otherwise the body text is the user's caption!
    val name = if (isEnc || rawFile.isBlank()) {
        val prevLine = body.substringBefore("aesgcm://").lineSequence()
            .map { it.trim() }
            .lastOrNull { it.isNotEmpty() }
        val stripped = rawFile.removeSuffix(".enc").removeSuffix(".ENC")
        when {
            prevLine != null && prevLine.length <= 200 && '.' in prevLine -> prevLine
            stripped.isNotBlank() -> stripped
            else -> "file"
        }
    } else {
        rawFile
    }
    val mime = guessMime(name).takeUnless { it == "application/octet-stream" }
        ?: guessMime(rawFile.removeSuffix(".enc").removeSuffix(".ENC"))
    return name to mime
}

fun attachmentsFromBody(body: String): List<ParsedAttachments> {
    val out = mutableListOf<ParsedAttachments>()
    val aes = Regex("aesgcm://\\S+").find(body)
    if (aes != null) {
        val url = aes.value.trimEnd('.', ',', ';', ':', '!', ')', ']', '}')
        val (name, mime) = resolveAesgcmNameAndMime(url, body)
        return listOf(ParsedAttachments(url, name, mime, 0, 0, 0))
    }
    // Other clients often share media as a plain HTTPS link with no file-sharing extension.
    // Recognise only URLs whose path has a known video or audio extension: an ordinary web link
    // should stay a link, not turn into an attachment.
    val urls = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE).findAll(body)
    for (match in urls) {
        val url = match.value.trimEnd('.', ',', ';', ':', '!', ')', ']', '}')
        val mime = guessMime(url)
        if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
        val clean = url.substringBefore('?').substringBefore('#')
        val name = clean.substringAfterLast('/').ifBlank { "attachment.${clean.substringAfterLast('.', "bin")}" }
        if (out.none { it.url == url }) out.add(ParsedAttachments(url, name, mime, 0, 0, 0))
    }
    return out
}

fun guessMime(name: String): String {
    val clean = name.substringBefore('?').substringBefore('#').substringAfterLast('/')
    val rawExt = clean.substringAfterLast('.', "").lowercase()
    // Encrypted uploads from Ward and Cheogram often end in .enc. Look at the real extension
    // underneath it so the chat can play the decrypted file.
    val ext = if (rawExt == "enc") clean.removeSuffix(".enc").substringAfterLast('.', "").lowercase() else rawExt
    return when (ext) {
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "gif" -> "image/gif"
        "webp" -> "image/webp"; "heic" -> "image/heic"; "bmp" -> "image/bmp"
        "mp4", "m4v" -> "video/mp4"; "mkv" -> "video/x-matroska"; "webm" -> "video/webm"
        "mov" -> "video/quicktime"; "avi" -> "video/x-msvideo"; "3gp" -> "video/3gpp"
        "3g2" -> "video/3gpp2"; "mpg", "mpeg" -> "video/mpeg"; "ts", "m2ts" -> "video/mp2t"
        "ogv" -> "video/ogg"
        "m4a", "aac" -> "audio/mp4"; "ogg", "oga", "opus" -> "audio/ogg"; "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"; "flac" -> "audio/flac"; "amr" -> "audio/amr"; "weba" -> "audio/webm"
        "pdf" -> "application/pdf"; "txt" -> "text/plain"
        else -> "application/octet-stream"
    }
}

/**
 * Clients that have no usable OMEMO device for the peer (Ward for GTK does this) send a plaintext
 * notice instead of the message. Keeping them puts a wall of identical text in the chat, which is
 * what a history re-sync used to drag in for every contact.
 */
private val CLIENT_FALLBACK_NOTICES = setOf(
    "This message is encrypted with OMEMO. Your app does not support it, or this device was not added.",
    "This message is encrypted with Ward PQ (PQXDH+SPQR). Your app does not support it, or this device was not added.",
    "You received a message encrypted with OMEMO but your client doesn't support OMEMO.",
    "You received a message encrypted with OMEMO but your client doesn’t support OMEMO.",
    "This message is OMEMO encrypted.",
    "I sent you an OMEMO encrypted message but your client doesn't seem to support that. Find more information on https://conversations.im/omemo",
    "I sent you an OMEMO encrypted message but your client doesn’t seem to support that. Find more information on https://conversations.im/omemo",
    "This message is encrypted with OpenPGP (XEP-0374)."
)

fun isClientFallbackNotice(body: String): Boolean = body.trim() in CLIENT_FALLBACK_NOTICES

/** What to do with an incoming stanza when the session's own "online" flag may have drifted. */
enum class OfflineIncoming { PROCESS, RECOVER, DROP }

/**
 * A stanza arriving on a stream that is still up means the session is online, even if the flag
 * says otherwise. Only when the stream itself is gone is the stanza genuinely undeliverable.
 */
fun offlineIncomingAction(online: Boolean, connected: Boolean, authenticated: Boolean): OfflineIncoming = when {
    online -> OfflineIncoming.PROCESS
    connected && authenticated -> OfflineIncoming.RECOVER
    else -> OfflineIncoming.DROP
}

/** Remove a media URL from displayed text when that URL is already rendered as an attachment. */
fun bodyWithoutAttachmentUrls(body: String, attachments: List<ParsedAttachments>): String {
    if (attachments.isEmpty()) return body
    val aes = attachments.firstOrNull { it.url.startsWith("aesgcm://") }
    if (aes != null) {
        val file = aes.url.substringAfter("aesgcm://").substringBefore('#').substringBefore('?').substringAfterLast('/')
        val bare = file.removeSuffix(".enc").removeSuffix(".ENC")
        val withoutUrl = body.replace(aes.url, "")
        return withoutUrl.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it == file || it == bare }
            .joinToString("\n").trim()
    }
    var rest = body
    for (a in attachments) if (a.url in rest) rest = rest.replace(a.url, "")
    return rest.trim()
}

// Overloads for Smack's builder API, so outgoing stanzas can be assembled fluently.
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addMarkdown() =
    addExtension(RawExtension("markdown", Ns.MARKDOWN, "<markdown xmlns='${Ns.MARKDOWN}'/>"))
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addSilent() =
    addExtension(RawExtension("silent", Ns.SILENT, "<silent xmlns='${Ns.SILENT}'/>"))
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addOriginId(id: String) =
    addExtension(RawExtension("origin-id", Ns.SID, "<origin-id xmlns='${Ns.SID}' id='${esc(id)}'/>"))
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addMarkable() =
    addExtension(RawExtension("markable", Ns.MARKERS, "<markable xmlns='${Ns.MARKERS}'/>"))
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addChatState(state: String) =
    addExtension(RawExtension(state, Ns.CHATSTATES, "<$state xmlns='${Ns.CHATSTATES}'/>"))
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addHint(hint: String) =
    addExtension(RawExtension(hint, Ns.HINTS, "<$hint xmlns='${Ns.HINTS}'/>"))
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addMarker(kind: String, id: String) =
    addExtension(RawExtension(kind, Ns.MARKERS, "<$kind xmlns='${Ns.MARKERS}' id='${esc(id)}'/>"))
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addCorrection(id: String) =
    addExtension(RawExtension("replace", Ns.CORRECT, "<replace xmlns='${Ns.CORRECT}' id='${esc(id)}'/>"))
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addReply(toJid: String, id: String) {
    val to = if (toJid.isNotBlank()) " to='${esc(toJid)}'" else ""
    addExtension(RawExtension("reply", Ns.REPLY, "<reply xmlns='${Ns.REPLY}'$to id='${esc(id)}'/>"))
}
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addReplyFallback(length: Int) =
    addExtension(RawExtension("fallback", Ns.FALLBACK, "<fallback xmlns='${Ns.FALLBACK}' for='${Ns.REPLY}'><body start='0' end='$length'/></fallback>"))
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addReactions(id: String, emojis: List<String>) {
    val inner = emojis.joinToString("") { "<reaction>${esc(it)}</reaction>" }
    addExtension(RawExtension("reactions", Ns.REACTIONS, "<reactions xmlns='${Ns.REACTIONS}' id='${esc(id)}'>$inner</reactions>"))
}
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addRetraction(id: String) {
    addExtension(RawExtension("retract", Ns.RETRACT, "<retract xmlns='${Ns.RETRACT}' id='${esc(id)}'/>"))
    addExtension(RawExtension("apply-to", Ns.FASTEN,
        "<apply-to xmlns='${Ns.FASTEN}' id='${esc(id)}'><retract xmlns='${Ns.RETRACT_0}'/></apply-to>"))
    addExtension(RawExtension("fallback", Ns.FALLBACK, "<fallback xmlns='${Ns.FALLBACK}' for='${Ns.RETRACT}'/>"))
}
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addEmojiEncryption(namespace: String, name: String) =
    addExtension(RawExtension("encryption", Ns.EME,
        "<encryption xmlns='${Ns.EME}' namespace='${esc(namespace)}' name='${esc(name)}'/>"))
fun org.jivesoftware.smack.packet.StanzaBuilder<*>.addFileSharing(url: String, name: String, mime: String, size: Long,
        encrypted: Boolean = false, width: Int = 0, height: Int = 0, thumbnailB64: String = "", sha256: String = "") {
    val f = StringBuilder()
    f.append("<file-sharing xmlns='${Ns.SFS}' disposition='inline'>")
    f.append("<file xmlns='${Ns.FILE}'>")
    if (mime.isNotBlank()) f.append("<media-type>${esc(mime)}</media-type>")
    f.append("<name>${esc(name)}</name><size>$size</size>")
    if (width > 0) f.append("<width>$width</width>")
    if (height > 0) f.append("<height>$height</height>")
    if (sha256.isNotBlank()) f.append("<hash xmlns='${Ns.HASHES}' algo='sha-256'>${esc(sha256)}</hash>")
    if (thumbnailB64.isNotBlank()) f.append("<thumbnail xmlns='${Ns.THUMBS}' uri='data:image/jpeg;base64,${esc(thumbnailB64)}' media-type='image/jpeg'/>")
    f.append("</file><sources><url-data xmlns='http://jabber.org/protocol/url-data' target='${esc(url)}'/></sources></file-sharing>")
    addExtension(RawExtension("file-sharing", Ns.SFS, f.toString()))
    addExtension(RawExtension("x", Ns.OOB, "<x xmlns='${Ns.OOB}'><url>${esc(url)}</url><desc>${esc(name)}</desc></x>"))
    if (encrypted) addEmojiEncryption("urn:xmpp:omemo:2", "OMEMO")
    return
}
