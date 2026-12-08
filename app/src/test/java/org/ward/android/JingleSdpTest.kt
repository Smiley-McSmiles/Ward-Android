package org.ward.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ward.android.xmpp.JingleSdp

class JingleSdpTest {

    /**
     * Exact Jingle session-initiate emitted by Ward-Rust (str0m 0.26) with host, srflx, and relay
     * candidates plus fmtp, rtcp-fb, rtp-hdrext, and ssrc.
     */
    private val wardRustOfferXml = """
        <jingle xmlns="urn:xmpp:jingle:1" action="session-initiate" initiator="alice@example.org/rust" sid="sid-rust-1">
          <content creator="initiator" name="cBg" senders="both">
            <description xmlns="urn:xmpp:jingle:apps:rtp:1" media="audio">
              <payload-type channels="2" clockrate="48000" id="111" name="opus">
                <parameter name="minptime" value="10"/>
                <parameter name="useinbandfec" value="1"/>
                <rtcp-fb xmlns="urn:xmpp:jingle:apps:rtp:rtcp-fb:0" type="transport-cc"/>
              </payload-type>
              <rtp-hdrext xmlns="urn:xmpp:jingle:apps:rtp:rtp-hdrext:0" id="1" uri="urn:ietf:params:rtp-hdrext:ssrc-audio-level"/>
              <source xmlns="urn:xmpp:jingle:apps:rtp:ssma:0" ssrc="2733891093">
                <parameter name="cname" value="M3P7Gu7z0TQFVfTZDcRC"/>
                <parameter name="msid" value="oI3PKItN4kJKydxJY5mh M3P7Gu7z0TQFVfTZDcRC"/>
              </source>
              <rtcp-mux/>
            </description>
            <transport xmlns="urn:xmpp:jingle:transports:ice-udp:1" pwd="QDiOyCaBlMo3geEZKYv5BT" ufrag="29lJVBMFTI43pP2B">
              <fingerprint xmlns="urn:xmpp:jingle:apps:dtls:0" hash="sha-256" setup="actpass">DE:D0:A5:94:74:C2:43:BB:09:59:7D:FB:65:F2:5A:10:CA:01:19:E4:A1:A9:1A:37:98:BE:08:CB:F3:35:7B:34</fingerprint>
              <candidate component="1" foundation="f1" generation="0" id="c1" ip="192.168.1.5" network="0" port="35049" priority="2130706175" protocol="udp" type="host"/>
              <candidate component="1" foundation="f2" generation="0" id="c2" ip="203.0.113.5" network="0" port="45049" priority="1694498815" protocol="udp" rel-addr="192.168.1.5" rel-port="35049" type="srflx"/>
              <candidate component="1" foundation="f3" generation="0" id="c3" ip="198.51.100.9" network="0" port="55555" priority="16777215" protocol="udp" rel-addr="203.0.113.5" rel-port="45049" type="relay"/>
            </transport>
          </content>
          <group xmlns="urn:xmpp:jingle:apps:grouping:0" semantics="BUNDLE"><content name="cBg"/></group>
        </jingle>
    """.trimIndent()

    private val libwebrtcOfferSdp = listOf(
        "v=0",
        "o=- 123456789 2 IN IP4 127.0.0.1",
        "s=-",
        "t=0 0",
        "a=group:BUNDLE 0",
        "a=msid-semantic: WMS ward",
        "m=audio 9 UDP/TLS/RTP/SAVPF 111 0",
        "c=IN IP4 0.0.0.0",
        "a=rtcp:9 IN IP4 0.0.0.0",
        "a=ice-ufrag:ufrag1234",
        "a=ice-pwd:pwd1234567890123456789012",
        "a=ice-options:trickle",
        "a=fingerprint:sha-256 AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99",
        "a=setup:actpass",
        "a=mid:0",
        "a=sendrecv",
        "a=rtcp-mux",
        "a=rtpmap:111 opus/48000/2",
        "a=fmtp:111 minptime=10;useinbandfec=1",
        "a=rtcp-fb:111 transport-cc",
        "a=rtpmap:0 PCMU/8000",
        "a=extmap:1 urn:ietf:params:rtp-hdrext:ssrc-audio-level",
        "a=ssrc:123456 cname:ward-android",
        "a=candidate:1 1 udp 2122260223 192.168.1.20 50000 typ host generation 0",
        "a=candidate:2 1 udp 1686052607 203.0.113.20 51000 typ srflx raddr 192.168.1.20 rport 50000 generation 0",
        "a=candidate:3 1 udp 41885439 198.51.100.10 60000 typ relay raddr 203.0.113.20 rport 51000 generation 0",
        "a=candidate:4 1 tcp 1518280447 192.168.1.20 9 typ host tcptype active generation 0"
    ).joinToString("\r\n") + "\r\n"

    @Test
    fun jingleToSdpPreservesRelAddrFmtpExtmapSsrcAndOmitsEndOfCandidates() {
        val sdp = JingleSdp.jingleToSdp(wardRustOfferXml, answering = false)
        assertNotNull(sdp)
        val text = sdp!!
        assertTrue("must preserve mid cBg", text.contains("a=mid:cBg"))
        assertTrue("must preserve srflx raddr/rport", text.contains("typ srflx raddr 192.168.1.5 rport 35049"))
        assertTrue("must preserve relay raddr/rport", text.contains("typ relay raddr 203.0.113.5 rport 45049"))
        assertTrue("must preserve fmtp", text.contains("a=fmtp:111 ") && text.contains("useinbandfec=1"))
        assertTrue("must preserve rtcp-fb", text.contains("a=rtcp-fb:111 transport-cc"))
        assertTrue("must preserve extmap", text.contains("a=extmap:1 urn:ietf:params:rtp-hdrext:ssrc-audio-level"))
        assertTrue("must preserve ssrc", text.contains("a=ssrc:2733891093 cname:M3P7Gu7z0TQFVfTZDcRC"))
        assertFalse("must NOT unconditionally emit end-of-candidates", text.contains("a=end-of-candidates"))
    }

    @Test
    fun sdpToJinglePreservesRelAddrFmtpAndFiltersTcp() {
        val xml = JingleSdp.sdpToJingle(
            libwebrtcOfferSdp,
            sid = "sid-android-1",
            action = "session-initiate",
            initiator = "bob@example.org/android"
        )
        assertTrue("must preserve srflx rel-addr/rel-port", xml.contains("rel-addr='192.168.1.20'") && xml.contains("rel-port='50000'"))
        assertTrue("must preserve relay rel-addr/rel-port", xml.contains("rel-addr='203.0.113.20'") && xml.contains("rel-port='51000'"))
        assertTrue("must preserve fmtp parameters", xml.contains("name='useinbandfec'") && xml.contains("value='1'"))
        assertTrue("must preserve rtcp-fb", xml.contains("transport-cc"))
        assertTrue("must preserve extmap", xml.contains("urn:ietf:params:rtp-hdrext:ssrc-audio-level"))
        assertTrue("must preserve ssrc", xml.contains("ssrc='123456'"))
        assertFalse("must filter out raw TCP candidates in XEP-0176 ice-udp", xml.contains("protocol='tcp'"))
    }
}
