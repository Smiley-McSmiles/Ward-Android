package org.ward.android.util

import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

data class AesgcmLink(val httpsUrl: String, val iv: ByteArray, val key: ByteArray, val fragment: String)

object FileCrypto {
    private const val CHUNK = 128 * 1024
    private const val TAG = 16

    fun encrypt(src: File, dst: File): Pair<ByteArray, ByteArray> {
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val gcm = GCMBlockCipher.newInstance(AESEngine.newInstance())
        gcm.init(true, AEADParameters(KeyParameter(key), TAG * 8, iv))
        try {
            src.inputStream().use { input ->
                dst.outputStream().use { output ->
                    val inBuf = ByteArray(CHUNK)
                    val outBuf = ByteArray(CHUNK + 32)
                    while (true) {
                        val n = input.read(inBuf)
                        if (n < 0) break
                        val written = gcm.processBytes(inBuf, 0, n, outBuf, 0)
                        if (written > 0) output.write(outBuf, 0, written)
                    }
                    val finalBuf = ByteArray(gcm.getOutputSize(0).coerceAtLeast(TAG + 16))
                    val finalLen = gcm.doFinal(finalBuf, 0)
                    if (finalLen > 0) output.write(finalBuf, 0, finalLen)
                }
            }
        } catch (t: Throwable) {
            dst.delete()
            throw t
        }
        return key to iv
    }

    /**
     * Stream-decrypt an XEP-0454 AES-GCM file in constant O(1) memory (~256 KB RAM regardless of
     * file size). Android's JCA `AES/GCM/NoPadding` buffers the entire ciphertext in JVM heap
     * until `doFinal()`, causing OOM on 100+ MB attachments; BouncyCastle's `GCMBlockCipher`
     * streams plaintext chunks directly to the un-published `.part` temp file and deletes it
     * immediately if tag verification fails in `doFinal()`.
     */
    fun decrypt(src: File, dst: File, key: ByteArray, iv: ByteArray) {
        val size = src.length()
        require(size >= TAG) { "encrypted file is too short" }
        val gcm = GCMBlockCipher.newInstance(AESEngine.newInstance())
        gcm.init(false, AEADParameters(KeyParameter(key), TAG * 8, iv))
        try {
            src.inputStream().use { input ->
                dst.outputStream().use { output ->
                    val inBuf = ByteArray(CHUNK)
                    val outBuf = ByteArray(CHUNK + 32)
                    while (true) {
                        val n = input.read(inBuf)
                        if (n < 0) break
                        val written = gcm.processBytes(inBuf, 0, n, outBuf, 0)
                        if (written > 0) output.write(outBuf, 0, written)
                    }
                    val finalBuf = ByteArray(gcm.getOutputSize(0).coerceAtLeast(32))
                    val finalLen = gcm.doFinal(finalBuf, 0)
                    if (finalLen > 0) output.write(finalBuf, 0, finalLen)
                }
            }
        } catch (t: Throwable) {
            dst.delete()
            throw t
        }
    }

    fun aesgcmUrl(httpsUrl: String, iv: ByteArray, key: ByteArray): String {
        require(httpsUrl.startsWith("https://")) { "encrypted files need an HTTPS upload URL" }
        return "aesgcm://" + httpsUrl.removePrefix("https://") + "#" + (iv + key).joinToString("") { "%02x".format(it) }
    }

    fun parse(uri: String): AesgcmLink? {
        if (!uri.startsWith("aesgcm://", ignoreCase = true)) return null
        val body = uri.substring(9)
        val hash = body.indexOf('#')
        if (hash <= 0) return null
        val frag = body.substring(hash + 1)
        if (frag.length != 88 && frag.length != 96) return null
        val raw = try { frag.chunked(2).map { it.toInt(16).toByte() }.toByteArray() } catch (_: Exception) { return null }
        return when (raw.size) {
            44 -> AesgcmLink("https://" + body.substring(0, hash), raw.copyOfRange(0, 12), raw.copyOfRange(12, 44), frag)
            48 -> AesgcmLink("https://" + body.substring(0, hash), raw.copyOfRange(0, 16), raw.copyOfRange(16, 48), frag)
            else -> null
        }
    }

    fun cacheName(url: String, name: String): String {
        val prefix = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) } + "-"
        val clean = name.replace(Regex("[\\\\/\\u0000]"), "_")
        val maxTail = 255 - prefix.length - 10 // leave room for .download / .part
        val safeName = if (clean.length <= maxTail) clean else {
            val dot = clean.lastIndexOf('.')
            if (dot > 0 && clean.length - dot <= 16) {
                val ext = clean.substring(dot)
                clean.substring(0, (maxTail - ext.length).coerceAtLeast(1)) + ext
            } else {
                clean.substring(0, maxTail)
            }
        }
        return prefix + safeName
    }

    /**
     * Whether a file in the attachment cache is a finished download for [url]. In-progress
     * transfers keep their data in ".download" (network) and ".part" (decrypt) files, which must
     * never be handed to a viewer as if they were complete.
     */
    fun isCompleteCacheFile(fileName: String, url: String, length: Long): Boolean =
        length > 0 && fileName.startsWith(cacheName(url, "")) &&
            !fileName.endsWith(".download") && !fileName.endsWith(".part")
}
