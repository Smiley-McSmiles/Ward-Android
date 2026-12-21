package org.ward.android.util

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object JidUtil {
    fun bare(jid: String): String {
        var s = jid.trim()
        val isMatrixUri = s.startsWith("matrix:", ignoreCase = true) ||
            s.startsWith("https://matrix.to/#/", ignoreCase = true)
        s = s.removePrefix("xmpp:")
            .removePrefix("matrix:")
            .removePrefix("https://matrix.to/#/")
            .removePrefix("/")
        if (isMatrixUri) {
            s = s.substringBefore('?')
            if ('%' in s) {
                s = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
            }
            s = when {
                s.startsWith("u/") -> "@" + s.removePrefix("u/").substringBefore('/')
                s.startsWith("r/") -> "#" + s.removePrefix("r/").substringBefore('/')
                s.startsWith("roomid/") -> "!" + s.removePrefix("roomid/").substringBefore('/')
                else -> s.substringBefore('/')
            }
        }
        if (s.startsWith("!")) {
            // Matrix room IDs (!opaqueCaseSensitiveId:domain) are case-sensitive!
            return s.substringBefore('?')
        }
        if (s.startsWith("@") || s.startsWith("#")) {
            return s.substringBefore('?').lowercase(Locale.ROOT)
        }
        s = s.substringBefore('/').substringBefore('?')
        return s.lowercase(Locale.ROOT)
    }
    fun domain(jid: String): String {
        val b = bare(jid)
        return if (b.startsWith("@") || b.startsWith("!") || b.startsWith("#")) {
            b.substringAfter(':', b)
        } else {
            b.substringAfter('@', b)
        }
    }
    fun localpart(jid: String): String {
        val b = bare(jid)
        return when {
            b.startsWith("@") -> b.removePrefix("@").substringBefore(':')
            b.startsWith("#") -> b.removePrefix("#").substringBefore(':')
            b.startsWith("!") -> b
            else -> b.substringBefore('@')
        }
    }
    fun valid(jid: String): Boolean {
        val b = bare(jid)
        if (b.startsWith("@")) {
            val colon = b.indexOf(':')
            return colon > 1 && colon < b.length - 1 && !b.any { it.isWhitespace() }
        }
        val at = b.indexOf('@')
        return at > 0 && at < b.length - 1 && b.substringAfter('@').contains('.') && !b.any { it.isWhitespace() }
    }
    fun nick(jid: String): String = localpart(jid).ifBlank { bare(jid) }
    fun randomId(): String = UUID.randomUUID().toString().replace("-", "").take(24)
}

object Colors {
    private val palette = listOf("#e01b24", "#e66100", "#c64600", "#a51d2d", "#9141ac", "#613583",
        "#1c71d8", "#3584e4", "#2190a4", "#26a269", "#2ec27e", "#c88800", "#986a44")
    fun forJid(text: String): String {
        val d = MessageDigest.getInstance("SHA-1").digest(text.lowercase(Locale.ROOT).toByteArray())
        var hue = ((d[0].toInt() and 0xff) or ((d[1].toInt() and 0xff) shl 8))
        // Convert an XEP-0392-ish hue into one of the GNOME palette colours for readable contrast.
        val idx = ((hue % 360 + 360) % 360) * palette.size / 360
        return palette[idx.coerceIn(0, palette.size - 1)]
    }
    fun initials(name: String): String {
        val clean = name.trim().trimStart('@', '#', '!')
        val words = clean.replace("@", " ").replace("#", " ").replace("!", " ")
            .replace(":", " ").replace(".", " ").replace("_", " ")
            .split(' ').filter { it.isNotBlank() }
        return when {
            words.isEmpty() -> "?"
            words.size == 1 -> words[0].take(1).uppercase()
            else -> (words[0].take(1) + words[1].take(1)).uppercase()
        }
    }
    fun avatarText(name: String) = initials(name)
}

object TimeUtil {
    private val fmt12 = DateTimeFormatter.ofPattern("h:mm a")
    private val fmt12Sec = DateTimeFormatter.ofPattern("h:mm:ss a")
    private val fmt24 = DateTimeFormatter.ofPattern("HH:mm")
    private val fmt24Sec = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val fmtFullDay = DateTimeFormatter.ofPattern("d MMMM yyyy")
    private val fmtWeekday = DateTimeFormatter.ofPattern("EEE")
    private val fmtShortDate = DateTimeFormatter.ofPattern("d MMM")

    /** Resolve the "system", 12-hour or 24-hour preference into a concrete clock style. */
    fun twelveHour(context: Context, setting: String): Boolean = when (setting) {
        "12" -> true
        "24" -> false
        else -> !android.text.format.DateFormat.is24HourFormat(context)
    }

    private fun localDateTime(ts: Long) =
        Instant.ofEpochMilli(ts.coerceAtLeast(0L)).atZone(ZoneId.systemDefault()).toLocalDateTime()

    private fun localDate(ts: Long): LocalDate =
        Instant.ofEpochMilli(ts.coerceAtLeast(0L)).atZone(ZoneId.systemDefault()).toLocalDate()

    fun sameDay(ts1: Long, ts2: Long): Boolean {
        if (ts1 <= 0L || ts2 <= 0L) return ts1 == ts2
        return localDate(ts1) == localDate(ts2)
    }

    fun clock(ts: Long, seconds: Boolean = false, twelveHour: Boolean? = null): String {
        val is12 = twelveHour ?: false
        val fmt = if (is12) (if (seconds) fmt12Sec else fmt12) else (if (seconds) fmt24Sec else fmt24)
        return fmt.withLocale(Locale.getDefault()).format(localDateTime(ts))
    }

    fun day(ts: Long): String {
        if (ts <= 0L) return ""
        val d = localDate(ts)
        val today = LocalDate.now(ZoneId.systemDefault())
        return when (d) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> fmtFullDay.withLocale(Locale.getDefault()).format(d)
        }
    }

    fun relative(ts: Long): String {
        if (ts <= 0L) return ""
        val diff = System.currentTimeMillis() - ts
        return when {
            diff < 60_000 -> "just now"
            diff < 3_600_000 -> "${diff / 60_000} min ago"
            diff < 86_400_000 -> "${diff / 3_600_000} h ago"
            diff < 7 * 86_400_000L -> "${diff / 86_400_000} d ago"
            else -> fmtShortDate.withLocale(Locale.getDefault()).format(localDate(ts))
        }
    }

    fun listStamp(ts: Long, seconds: Boolean = false, twelveHour: Boolean? = null): String {
        if (ts <= 0L) return ""
        val now = System.currentTimeMillis()
        val d = localDate(ts)
        val today = LocalDate.now(ZoneId.systemDefault())
        return when {
            d == today && now - ts < 86_400_000 -> clock(ts, seconds, twelveHour)
            now - ts < 7 * 86_400_000L -> fmtWeekday.withLocale(Locale.getDefault()).format(d)
            else -> fmtShortDate.withLocale(Locale.getDefault()).format(d)
        }
    }
}

object SecretStore {
    private const val ALIAS = "ward_password_key"
    @Synchronized
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return gen.generateKey()
    }
    /**
     * Encrypt a password with a non-exportable Android Keystore key. There is deliberately no
     * plaintext fallback: if the keystore is unavailable, saving the password must fail instead
     * of silently degrading to Base64.
     */
    fun encrypt(plain: String): String = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        "enc:" + Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    } catch (e: Exception) {
        throw IllegalStateException(
            "Android secure storage is unavailable, so the password could not be saved.", e)
    }

    /** Encrypt without throwing, for UI paths that can continue with an in-memory password. */
    fun encryptOrNull(plain: String): String? = runCatching { encrypt(plain) }.getOrNull()

    fun decrypt(stored: String): String = try {
        when {
            stored.startsWith("enc:") -> {
                val (iv, data) = stored.removePrefix("enc:").split(':', limit = 2)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
                String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)))
            }
            // Older builds could fall back to Base64 when the keystore failed. Keep reading those
            // values so existing accounts still work, but never write a new one.
            stored.startsWith("b64:") -> String(Base64.decode(stored.removePrefix("b64:"), Base64.NO_WRAP))
            else -> stored
        }
    } catch (_: Exception) { "" }
}

fun Context.dp(value: Float): Int = (value * resources.displayMetrics.density).toInt()
fun now(): Long = System.currentTimeMillis()
