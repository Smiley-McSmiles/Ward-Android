package org.ward.android

import org.junit.Assert.*
import org.junit.Test
import org.ward.android.xmpp.PqCrypto

class PqCryptoTest {
    @Test
    fun pqxdhAndSpqrRoundtripAndOutOfOrder() {
        val aliceJid = "alice@example.com"
        val bobJid = "bob@example.com"
        val (aliceId, aliceBundle) = PqCrypto.initIdentity(101L, aliceJid, numOpks = 4, numPqopks = 4)
        val (bobId, bobBundle) = PqCrypto.initIdentity(202L, bobJid, numOpks = 4, numPqopks = 4)

        val bobFp = PqCrypto.verifyBundle(aliceJid, bobJid, 202L, bobBundle)
        assertEquals(bobId.fingerprint, bobFp)
        val aliceFp = PqCrypto.verifyBundle(bobJid, aliceJid, 101L, aliceBundle)
        assertEquals(aliceId.fingerprint, aliceFp)

        val (aliceSess0, fp) = PqCrypto.initSession(aliceId, aliceJid, bobJid, 202L, bobBundle)
        assertEquals(bobId.fingerprint, fp)

        var aliceSess = aliceSess0
        var bobSess: PqCrypto.SessionState? = null

        // Alice -> Bob (PQXDH)
        val enc1 = PqCrypto.encryptMessages(
            aliceId,
            mapOf("$bobJid:202" to aliceSess),
            aliceJid,
            "hello pq!".toByteArray(Charsets.UTF_8),
            listOf(PqCrypto.TargetInput(bobJid, 202L)),
        )
        aliceSess = enc1.updatedSessions["$bobJid:202"]!!
        assertEquals("pqxdh", enc1.envelopes[0].kex)

        val dec1 = PqCrypto.decryptMessage(
            bobId, bobSess, bobJid, aliceJid, 101L,
            enc1.envelopes[0].kex, enc1.envelopes[0].envelopeB64, enc1.payloadB64,
        )
        bobSess = dec1.session
        assertTrue(dec1.pqxdhUsed)
        assertEquals("hello pq!", String(dec1.plaintextBytes!!, Charsets.UTF_8))

        // Bob -> Alice across SPQR interval (20 messages)
        for (i in 1..20) {
            val msg = "reply $i".toByteArray(Charsets.UTF_8)
            val enc = PqCrypto.encryptMessages(
                bobId,
                mapOf("$aliceJid:101" to bobSess!!),
                bobJid,
                msg,
                listOf(PqCrypto.TargetInput(aliceJid, 101L)),
            )
            bobSess = enc.updatedSessions["$aliceJid:101"]!!
            val dec = PqCrypto.decryptMessage(
                aliceId, aliceSess, aliceJid, bobJid, 202L,
                enc.envelopes[0].kex, enc.envelopes[0].envelopeB64, enc.payloadB64,
            )
            aliceSess = dec.session
            assertEquals("reply $i", String(dec.plaintextBytes!!, Charsets.UTF_8))
        }

        // Alice -> Bob out of order (2 messages, decrypt #2 then #1)
        val encA = PqCrypto.encryptMessages(
            aliceId, mapOf("$bobJid:202" to aliceSess), aliceJid,
            "first".toByteArray(), listOf(PqCrypto.TargetInput(bobJid, 202L)),
        )
        aliceSess = encA.updatedSessions["$bobJid:202"]!!
        val encB = PqCrypto.encryptMessages(
            aliceId, mapOf("$bobJid:202" to aliceSess), aliceJid,
            "second".toByteArray(), listOf(PqCrypto.TargetInput(bobJid, 202L)),
        )
        aliceSess = encB.updatedSessions["$bobJid:202"]!!

        val decB = PqCrypto.decryptMessage(
            bobId, bobSess, bobJid, aliceJid, 101L,
            encB.envelopes[0].kex, encB.envelopes[0].envelopeB64, encB.payloadB64,
        )
        bobSess = decB.session
        assertEquals("second", String(decB.plaintextBytes!!, Charsets.UTF_8))

        val decA = PqCrypto.decryptMessage(
            bobId, bobSess, bobJid, aliceJid, 101L,
            encA.envelopes[0].kex, encA.envelopes[0].envelopeB64, encA.payloadB64,
        )
        assertEquals("first", String(decA.plaintextBytes!!, Charsets.UTF_8))
    }
}
