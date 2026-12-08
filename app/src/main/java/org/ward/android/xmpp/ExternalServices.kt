package org.ward.android.xmpp

import org.jivesoftware.smack.packet.IQ
import org.jivesoftware.smack.packet.XmlEnvironment
import org.jivesoftware.smack.provider.IQProvider
import org.jivesoftware.smack.provider.ProviderManager
import org.jivesoftware.smack.util.PacketParserUtils
import org.jivesoftware.smack.xml.XmlPullParser

/**
 * XEP-0215 external service discovery (supports both extdisco:2 and extdisco:1).
 * Smack has no manager for this, and its generic IQ parser turns the <services> payload
 * into an UnparsedIQ, so keep the element as raw XML.
 */
class ExternalServicesIq(private val raw: String = "", ns: String = NS) : IQ("services", ns) {
    companion object {
        const val NS = "urn:xmpp:extdisco:2"
        const val NS_V1 = "urn:xmpp:extdisco:1"

        @Volatile private var registered = false

        fun register() {
            if (registered) return
            synchronized(ExternalServicesIq::class.java) {
                if (registered) return
                for (ns in listOf(NS, NS_V1)) {
                    ProviderManager.removeIQProvider("services", ns)
                    ProviderManager.addIQProvider("services", ns, object : IQProvider<ExternalServicesIq>() {
                        override fun parse(parser: XmlPullParser, initialDepth: Int, xmlEnvironment: XmlEnvironment): ExternalServicesIq {
                            return ExternalServicesIq(PacketParserUtils.parseElement(parser).toString(), ns)
                        }
                    })
                }
                registered = true
            }
        }
    }

    val rawXml: String get() = raw

    override fun getIQChildElementBuilder(builder: IQ.IQChildElementXmlStringBuilder): IQ.IQChildElementXmlStringBuilder {
        if (raw.isBlank()) {
            builder.rightAngleBracket()
            return builder
        }
        val open = raw.substringAfter('<')
        val attrs = open.substringBefore('>')
        val inner = raw.substringAfter('>').substringBeforeLast("</services>")
        Regex("([a-zA-Z0-9_-]+)=['\"]([^'\"]*)['\"]").findAll(attrs).forEach { m ->
            if (m.groupValues[1] != "xmlns") {
                val unescaped = m.groupValues[2]
                    .replace("&lt;", "<").replace("&gt;", ">")
                    .replace("&quot;", "\"").replace("&apos;", "'")
                    .replace("&amp;", "&")
                builder.attribute(m.groupValues[1], unescaped)
            }
        }
        builder.rightAngleBracket()
        builder.append(inner)
        return builder
    }
}
