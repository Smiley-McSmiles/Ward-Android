package org.ward.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.ward.android.data.AccountEntity
import org.ward.android.data.ChatEntity
import org.ward.android.matrix.MatrixAuth
import org.ward.android.matrix.MatrixBridge

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MatrixIntegrationTests {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun extractServerNameHandlesUserIdsAndUrls() {
        assertEquals("matrix.org", MatrixAuth.extractServerName("@alice:matrix.org"))
        assertEquals("matrix.org", MatrixAuth.extractServerName("username:matrix.org"))
        assertEquals("chat.example.com", MatrixAuth.extractServerName("https://chat.example.com:8448"))
        assertEquals("example.org", MatrixAuth.extractServerName("example.org"))
    }

    @Test
    fun matrixBridgeDegradesGracefullyWithoutNativeLib() {
        // On JVM unit tests without libward_matrix_jni.so, MatrixBridge must not throw
        assertFalse(MatrixBridge.isAvailable)
        assertTrue(MatrixBridge.discoverServer("matrix.org").contains("error"))
    }

    @Test
    fun wardCoreSupportsDualProtocolEncryptionPolicy() = runBlocking {
        val core = WardCore.init(context)
        val xmppAcc = AccountEntity(id = 1, jid = "alice@example.org", protocol = "xmpp")
        val matrixAcc = AccountEntity(
            id = 2,
            jid = "@alice:matrix.org",
            protocol = "matrix",
            homeserverUrl = "https://matrix.org"
        )
        assertFalse(xmppAcc.isMatrix)
        assertTrue(matrixAcc.isMatrix)
        assertEquals("matrix.org", matrixAcc.domain)
        assertEquals("alice", matrixAcc.localpart)

        val xmppChat = ChatEntity(id = 10, accountId = 1, jid = "bob@example.org", encryption = "default")
        val matrixEncChat = ChatEntity(id = 11, accountId = 2, jid = "!room:matrix.org", encryption = "matrix_e2ee")
        val matrixPublicChat = ChatEntity(id = 12, accountId = 2, jid = "!public:matrix.org", type = "groupchat", encryption = "off")
        val matrixLegacyDefaultChat = ChatEntity(id = 13, accountId = 2, jid = "!legacy:matrix.org", type = "groupchat", encryption = "default")

        assertEquals("omemo", core.effectiveEncryption(xmppChat, xmppAcc))
        assertEquals("matrix_e2ee", core.effectiveEncryption(matrixEncChat, matrixAcc))
        assertEquals("off", core.effectiveEncryption(matrixPublicChat, matrixAcc))
        assertEquals("off", core.effectiveEncryption(matrixLegacyDefaultChat, matrixAcc))
    }

    @Test
    fun staleAndHistoricalMatrixCallEventsAreIgnored() {
        val now = 1_700_000_000_000L
        val inviteContent = com.google.gson.JsonObject().apply {
            addProperty("call_id", "call-1")
            addProperty("lifetime", 60_000L)
        }
        // Historical backfill call must always be ignored even if timestamp were recent
        assertTrue(
            org.ward.android.matrix.isStaleMatrixCallEvent(
                "m.call.invite", inviteContent, now - 1_000L, nowMs = now, isHistory = true
            )
        )
        // Old 2021 call in initial sync must be ignored
        assertTrue(
            org.ward.android.matrix.isStaleMatrixCallEvent(
                "m.call.invite", inviteContent, 1_631_700_000_000L, nowMs = now, isHistory = false
            )
        )
        // Fresh live incoming call within lifetime must be accepted
        assertFalse(
            org.ward.android.matrix.isStaleMatrixCallEvent(
                "m.call.invite", inviteContent, now - 5_000L, nowMs = now, isHistory = false
            )
        )
    }

    @Test
    fun extractMatrixAttachmentsHandlesPlainAndEncryptedImages() {
        val encryptedEv = """
            {
              "type": "m.room.message",
              "content": {
                "msgtype": "m.image",
                "body": "PXL_20220623_171641207.jpg",
                "file": {
                  "url": "mxc://matrix.org/abcdef123456",
                  "v": "v2",
                  "iv": "AAAA",
                  "hashes": {"sha256": "BBBB"},
                  "key": {"kty": "oct", "k": "CCCC"}
                },
                "info": {"mimetype": "image/jpeg", "size": 109465}
              }
            }
        """.trimIndent()
        val encAtts = org.ward.android.matrix.extractMatrixAttachmentsFromEventJson(encryptedEv, 2L)
        assertEquals(1, encAtts.size)
        assertEquals("mxc://matrix.org/abcdef123456", encAtts[0]["url"])
        assertEquals("PXL_20220623_171641207.jpg", encAtts[0]["name"])
        assertEquals("image/jpeg", encAtts[0]["mime"])
        assertEquals(109465L, encAtts[0]["size"])
        assertEquals(true, encAtts[0]["encrypted"])
        assertEquals(2L, encAtts[0]["matrixAccountId"])
        assertTrue((encAtts[0]["matrixFile"] as String).contains("\"v\":\"v2\""))

        val plainEv = """
            {
              "type": "m.room.message",
              "content": {
                "msgtype": "m.image",
                "body": "photo.png",
                "url": "mxc://example.org/plain999",
                "info": {"mimetype": "image/png", "size": 4200}
              }
            }
        """.trimIndent()
        val plainAtts = org.ward.android.matrix.extractMatrixAttachmentsFromEventJson(plainEv, 2L)
        assertEquals(1, plainAtts.size)
        assertEquals("mxc://example.org/plain999", plainAtts[0]["url"])
        assertEquals(false, plainAtts[0]["encrypted"])
        assertFalse(plainAtts[0].containsKey("matrixFile"))
    }

    @Test
    fun dualProtocolIdCasePreservationAndMentions() {
        // Matrix room IDs are case-sensitive and must never be lowercased by JidUtil.bare
        assertEquals("!NzCIdVSMlLOshSahCt:matrix.org", org.ward.android.util.JidUtil.bare("!NzCIdVSMlLOshSahCt:matrix.org"))
        assertEquals("@alice:matrix.org", org.ward.android.util.JidUtil.bare("@Alice:Matrix.org"))
        assertEquals("#fedora:fedoraproject.org", org.ward.android.util.JidUtil.bare("#Fedora:fedoraproject.org"))
        assertEquals("alice@example.org", org.ward.android.util.JidUtil.bare("xmpp:Alice@Example.org/Phone?message"))

        val mxContact = org.ward.android.data.ContactEntity(accountId = 2, jid = "@thev0id:matrix.org")
        assertEquals("thev0id", mxContact.name)
        val xmppContact = org.ward.android.data.ContactEntity(accountId = 1, jid = "bob@example.org")
        assertEquals("bob", xmppContact.name)

        // Reply fallback stripping and header parsing
        val quoted = "> <@bob:matrix.org> First line\n> Second line\n\nActual reply text"
        assertEquals("Actual reply text", org.ward.android.matrix.stripMatrixReplyFallback(quoted))
        val parsedFallback = org.ward.android.matrix.parseMatrixReplyFallbackHeader(quoted)
        assertEquals("@bob:matrix.org" to "First line Second line", parsedFallback)

        // Matrix attachment width/height preservation
        val imgContent = com.google.gson.Gson().fromJson(
            """{"msgtype":"m.image","body":"fridge.jpg","url":"mxc://matrix.org/abc123","info":{"mimetype":"image/jpeg","size":42000,"w":1280,"h":720}}""",
            com.google.gson.JsonObject::class.java
        )
        val extracted = org.ward.android.matrix.extractMatrixAttachments("m.room.message", imgContent, 2L)
        assertEquals(1, extracted.size)
        assertEquals(1280, extracted[0]["width"])
        assertEquals(720, extracted[0]["height"])

        // WardFileProvider magic-byte MIME sniffing (e.g. JPEG bytes mislabeled as image/png)
        val tmpJpgAsPng = kotlin.io.path.createTempFile("ward-test-", "-image.png").toFile()
        try {
            tmpJpgAsPng.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 0x4A, 0x46))
            assertEquals(
                "image/jpeg" to ".jpg",
                org.ward.android.util.WardFileProvider.sniffMimeAndExt(tmpJpgAsPng, "image/png")
            )
        } finally {
            tmpJpgAsPng.delete()
        }

        // Matrix mention detection
        val mentionContent = com.google.gson.Gson().fromJson(
            """{"m.mentions":{"user_ids":["@alice:matrix.org"]}}""",
            com.google.gson.JsonObject::class.java
        )
        assertTrue(
            org.ward.android.matrix.computeMatrixMentionsMe(
                mentionContent, "Hello there", "@alice:matrix.org", "Alice", ""
            )
        )
        assertFalse(
            org.ward.android.matrix.computeMatrixMentionsMe(
                com.google.gson.JsonObject(), "Random chat message", "@alice:matrix.org", "Alice", ""
            )
        )
    }

    @Test
    fun jidUtilParsesMatrixUrisAndEncodedMatrixToLinks() {
        assertEquals("@alice:matrix.org", org.ward.android.util.JidUtil.bare("matrix:u/Alice:Matrix.org"))
        assertEquals("#fedora:fedoraproject.org", org.ward.android.util.JidUtil.bare("matrix:r/Fedora:fedoraproject.org"))
        assertEquals("!AbCdEf123:matrix.org", org.ward.android.util.JidUtil.bare("matrix:roomid/AbCdEf123:matrix.org?via=matrix.org"))
        assertEquals("@alice:matrix.org", org.ward.android.util.JidUtil.bare("https://matrix.to/#/%40Alice%3AMatrix.org?via=matrix.org"))
        assertEquals("!NzCIdVSMlLOshSahCt:matrix.org", org.ward.android.util.JidUtil.bare("https://matrix.to/#/%21NzCIdVSMlLOshSahCt%3Amatrix.org"))
    }

    @Test
    fun parseMatrixPollHandlesMsc3381AndMsc1767Strings() {
        val pollJson = """
            {
              "type": "org.matrix.msc3381.poll.start",
              "content": {
                "org.matrix.msc3381.poll.start": {
                  "kind": "org.matrix.msc3381.poll.disclosed",
                  "question": { "org.matrix.msc1767.text": "Lunch?" },
                  "answers": [
                    { "id": "a1", "org.matrix.msc1767.text": "Tacos" },
                    { "id": "a2", "m.text": "Ramen" }
                  ]
                }
              }
            }
        """.trimIndent()
        val parsed = org.ward.android.ui.parseMatrixPoll(pollJson, "fallback")
        assertTrue(parsed != null)
        assertEquals("Lunch?", parsed!!.question)
        assertEquals(listOf("a1" to "Tacos", "a2" to "Ramen"), parsed.answers)
        assertFalse(parsed.ended)
        assertFalse(parsed.undisclosed)
    }

    @Test
    fun shouldUpdateChatPreviewPreventsBackfillRegression() {
        // Older backfill message must not overwrite a newer preview
        assertFalse(shouldUpdateChatPreview(curLastActivity = 2000L, curPreview = "Latest", msgTimestamp = 1000L))
        // Newer message advances preview
        assertTrue(shouldUpdateChatPreview(curLastActivity = 2000L, curPreview = "Latest", msgTimestamp = 3000L))
        // Empty preview is populated even by historical sync
        assertTrue(shouldUpdateChatPreview(curLastActivity = 2000L, curPreview = "", msgTimestamp = 1000L))
    }

    @Test
    fun isMatrixAuthFailureDetectsExpiredTokensWithoutTrippingTransientErrors() {
        assertTrue(org.ward.android.matrix.isMatrixAuthFailure("Matrix API error (401 M_UNKNOWN_TOKEN): Token is not active"))
        assertTrue(org.ward.android.matrix.isMatrixAuthFailure("M_MISSING_TOKEN"))
        assertTrue(org.ward.android.matrix.isMatrixAuthFailure("Unauthorized (soft_logout=true)"))
        assertFalse(org.ward.android.matrix.isMatrixAuthFailure("HTTP 502 Bad Gateway"))
        assertFalse(org.ward.android.matrix.isMatrixAuthFailure("Connection timed out"))
        assertFalse(org.ward.android.matrix.isMatrixAuthFailure(""))
    }

    @Test
    fun parseMatrixEventTimestampHandlesMissingAndHistoryFallbacks() {
        val gson = com.google.gson.Gson()
        val withTs = gson.fromJson("""{"origin_server_ts": 1700000000000}""", com.google.gson.JsonObject::class.java)
        assertEquals(
            1700000000000L,
            org.ward.android.matrix.parseMatrixEventTimestamp(withTs, fallbackTs = 100L, isHistory = true, nowMs = 999L)
        )

        val missingTs = gson.fromJson("""{"event_id": "${'$'}abc"}""", com.google.gson.JsonObject::class.java)
        // History events with missing timestamp must use fallbackTs (not nowMs!) so old messages don't jump to top.
        assertEquals(
            500L,
            org.ward.android.matrix.parseMatrixEventTimestamp(missingTs, fallbackTs = 500L, isHistory = true, nowMs = 9999L)
        )
        assertEquals(
            0L,
            org.ward.android.matrix.parseMatrixEventTimestamp(missingTs, fallbackTs = 0L, isHistory = true, nowMs = 9999L)
        )
        // Live events with missing timestamp fall back to nowMs.
        assertEquals(
            9999L,
            org.ward.android.matrix.parseMatrixEventTimestamp(missingTs, fallbackTs = 500L, isHistory = false, nowMs = 9999L)
        )
    }

    @Test
    fun timeUtilSameDayAndDayFormattingAreConsistent() {
        val now = System.currentTimeMillis()
        assertTrue(org.ward.android.util.TimeUtil.sameDay(now, now))
        assertFalse(org.ward.android.util.TimeUtil.sameDay(now, now - 2 * 86_400_000L))
        assertEquals("Today", org.ward.android.util.TimeUtil.day(now))
        assertEquals("Yesterday", org.ward.android.util.TimeUtil.day(now - 86_400_000L))
        assertEquals("", org.ward.android.util.TimeUtil.day(0L))
    }
}
