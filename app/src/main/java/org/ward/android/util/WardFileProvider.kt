package org.ward.android.util

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import org.ward.android.xmpp.guessMime
import java.io.File
import java.security.MessageDigest

/**
 * Custom [FileProvider] that sniffs actual magic bytes for MIME type resolution and answers
 * full [MediaStore] metadata projections (`_id`, `mime_type`, `date_modified`, `datetaken`, etc.)
 * so external viewers like Google Photos render single images cleanly without retrying collection
 * or metadata loaders in a loop.
 */
class WardFileProvider : FileProvider() {

    override fun getType(uri: Uri): String {
        val fallback = runCatching { super.getType(uri) }.getOrNull().orEmpty()
        val file = resolveLocalFile(uri)
        if (file != null && file.isFile) {
            return sniffMimeAndExt(file, fallback).first
        }
        return fallback.ifBlank { "application/octet-stream" }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val file = resolveLocalFile(uri)
        var fallbackName: String? = null
        var fallbackSize: Long? = null
        if (file == null || !file.isFile) {
            runCatching {
                super.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    selection,
                    selectionArgs,
                    sortOrder
                )?.use { base ->
                    if (base.moveToFirst()) {
                        val nameIdx = base.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = base.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0 && !base.isNull(nameIdx)) fallbackName = base.getString(nameIdx)
                        if (sizeIdx >= 0 && !base.isNull(sizeIdx)) fallbackSize = base.getLong(sizeIdx)
                    }
                }
            }
        }

        val displayName = file?.name
            ?: fallbackName
            ?: uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "attachment" }
            ?: "attachment"
        val size = file?.takeIf { it.isFile }?.length() ?: fallbackSize ?: 0L
        val mime = getType(uri)
        val lastModMs = file?.takeIf { it.isFile }?.lastModified()?.takeIf { it > 0L }
            ?: System.currentTimeMillis()
        val stableId = (uri.toString().hashCode().toLong() and 0x7fffffffL).coerceAtLeast(1L)

        val cols: Array<String> = if (projection != null && projection.isNotEmpty()) {
            Array(projection.size) { projection[it] }
        } else {
            arrayOf(
                OpenableColumns.DISPLAY_NAME,
                OpenableColumns.SIZE,
                MediaStore.MediaColumns.MIME_TYPE,
                BaseColumns._ID,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.Images.ImageColumns.DATE_TAKEN
            )
        }

        val values = arrayOfNulls<Any>(cols.size)
        for (i in cols.indices) {
            values[i] = when (cols[i]) {
                OpenableColumns.DISPLAY_NAME -> displayName
                MediaStore.MediaColumns.TITLE -> displayName.substringBeforeLast('.').ifBlank { displayName }
                OpenableColumns.SIZE -> size
                MediaStore.MediaColumns.MIME_TYPE -> mime
                BaseColumns._ID -> stableId
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.DATE_ADDED -> lastModMs / 1000L
                MediaStore.Images.ImageColumns.DATE_TAKEN -> lastModMs
                else -> null
            }
        }

        return MatrixCursor(cols, 1).apply { addRow(values) }
    }

    private fun resolveLocalFile(uri: Uri): File? {
        val ctx = context ?: return null
        val segments = uri.pathSegments ?: return null
        if (segments.size < 2) return null
        val root = when (segments[0]) {
            "cache" -> ctx.cacheDir
            "files" -> ctx.filesDir
            else -> return null
        }
        val relPath = segments.drop(1).joinToString(File.separator)
        return runCatching {
            val rootCanon = root.canonicalFile
            val candidate = File(rootCanon, relPath).canonicalFile
            val prefix = rootCanon.path + File.separator
            if (candidate == rootCanon || candidate.path.startsWith(prefix)) candidate else null
        }.getOrNull()
    }

    companion object {
        private val SHA_PREFIX_REGEX = Regex("^[0-9a-fA-F]{64}-")

        fun sniffMimeAndExt(file: File, fallbackMime: String = ""): Pair<String, String> {
            val header = ByteArray(16)
            val n = runCatching {
                if (file.isFile && file.length() >= 4L) {
                    file.inputStream().use { it.read(header) }
                } else 0
            }.getOrDefault(0)

            val cleanFallback = fallbackMime.substringBefore(';').trim().lowercase()
            if (n >= 4) {
                val b0 = header[0].toInt() and 0xFF
                val b1 = header[1].toInt() and 0xFF
                val b2 = header[2].toInt() and 0xFF
                val b3 = header[3].toInt() and 0xFF

                if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) {
                    return "image/jpeg" to ".jpg"
                }
                if (n >= 8 && b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 &&
                    (header[4].toInt() and 0xFF) == 0x0D && (header[5].toInt() and 0xFF) == 0x0A &&
                    (header[6].toInt() and 0xFF) == 0x1A && (header[7].toInt() and 0xFF) == 0x0A
                ) {
                    return "image/png" to ".png"
                }
                if (n >= 6 && b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) {
                    return "image/gif" to ".gif"
                }
                if (n >= 12 && b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46) {
                    val tag = String(header, 8, 4, Charsets.US_ASCII)
                    if (tag == "WEBP") return "image/webp" to ".webp"
                    if (tag == "WAVE") return "audio/wav" to ".wav"
                }
                if (n >= 12 && String(header, 4, 4, Charsets.US_ASCII) == "ftyp") {
                    when (String(header, 8, 4, Charsets.US_ASCII)) {
                        "avif", "avis" -> return "image/avif" to ".avif"
                        "heic", "heix", "hevc", "mif1" -> return "image/heic" to ".heic"
                        "M4A " -> return "audio/mp4" to ".m4a"
                        else -> return (if (cleanFallback.startsWith("audio/")) "audio/mp4" to ".m4a" else "video/mp4" to ".mp4")
                    }
                }
                if (b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3) {
                    return if (cleanFallback.startsWith("audio/")) "audio/webm" to ".weba" else "video/webm" to ".webm"
                }
                if (b0 == 0x4F && b1 == 0x67 && b2 == 0x67 && b3 == 0x53) {
                    return if (cleanFallback.startsWith("video/")) "video/ogg" to ".ogv" else "audio/ogg" to ".ogg"
                }
                if ((b0 == 0x49 && b1 == 0x44 && b2 == 0x33) || (b0 == 0xFF && (b1 and 0xE0) == 0xE0)) {
                    if (cleanFallback.startsWith("audio/") || b0 == 0x49) {
                        return "audio/mpeg" to ".mp3"
                    }
                }
                if (b0 == 0x66 && b1 == 0x4C && b2 == 0x61 && b3 == 0x43) {
                    return "audio/flac" to ".flac"
                }
                if (b0 == 0x25 && b1 == 0x50 && b2 == 0x44 && b3 == 0x46) {
                    return "application/pdf" to ".pdf"
                }
            }

            val guessed = guessMime(file.name).takeUnless { it == "application/octet-stream" }
            val resolvedMime = when {
                cleanFallback.isNotBlank() && cleanFallback != "application/octet-stream" -> cleanFallback
                guessed != null -> guessed
                else -> "application/octet-stream"
            }
            return resolvedMime to extForMime(resolvedMime)
        }

        fun extForMime(mime: String): String = when (mime.substringBefore(';').trim().lowercase()) {
            "image/jpeg", "image/jpg" -> ".jpg"
            "image/png" -> ".png"
            "image/gif" -> ".gif"
            "image/webp" -> ".webp"
            "image/avif" -> ".avif"
            "image/heic", "image/heif" -> ".heic"
            "video/mp4" -> ".mp4"
            "video/x-matroska" -> ".mkv"
            "video/webm" -> ".webm"
            "video/quicktime" -> ".mov"
            "video/ogg" -> ".ogv"
            "audio/mp4" -> ".m4a"
            "audio/mpeg" -> ".mp3"
            "audio/ogg" -> ".ogg"
            "audio/wav" -> ".wav"
            "audio/flac" -> ".flac"
            "audio/webm" -> ".weba"
            "application/pdf" -> ".pdf"
            else -> ""
        }

        /**
         * Stages [src] inside `cacheDir/viewer/<key>/<cleanName><trueExt>` with an extension
         * guaranteed to match the actual magic bytes of [src]. Reuses an existing staged file
         * without copying if its byte length already matches.
         */
        fun prepareViewerFile(
            context: Context,
            src: File,
            displayName: String = src.name,
            declaredMime: String = ""
        ): Pair<File, String> {
            val (trueMime, trueExt) = sniffMimeAndExt(src, declaredMime)
            val rawName = displayName.ifBlank { src.name }
                .replace(SHA_PREFIX_REGEX, "")
                .removeSuffix(".part")
                .removeSuffix(".download")
                .removeSuffix(".enc")
                .replace(Regex("[\\\\/\\u0000:+*?\"<>|]"), "_")
                .trim()
                .ifBlank { "attachment" }

            val finalName = if (trueExt.isNotEmpty()) {
                val dot = rawName.lastIndexOf('.')
                val base = if (dot > 0 && rawName.length - dot <= 8) rawName.substring(0, dot) else rawName
                val safeBase = base.take(120).ifBlank { "attachment" }
                safeBase + trueExt
            } else {
                rawName.take(128)
            }

            val viewerRoot = File(context.cacheDir, "viewer").apply { mkdirs() }
            pruneOldViewerDirs(viewerRoot)

            val keyHash = MessageDigest.getInstance("SHA-256")
                .digest("${src.absolutePath}:${src.length()}".toByteArray())
                .take(6)
                .joinToString("") { "%02x".format(it) }
            val slotDir = File(viewerRoot, keyHash).apply { mkdirs() }
            val target = File(slotDir, finalName)

            if (!target.isFile || target.length() != src.length()) {
                val tmp = File(slotDir, "$finalName.tmp")
                tmp.delete()
                src.copyTo(tmp, overwrite = true)
                target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                val srcMod = src.lastModified()
                if (srcMod > 0L) target.setLastModified(srcMod)
            } else {
                slotDir.setLastModified(System.currentTimeMillis())
            }
            return target to trueMime
        }

        private fun pruneOldViewerDirs(viewerRoot: File) {
            val cutoff = System.currentTimeMillis() - 24L * 3600_000L
            runCatching {
                viewerRoot.listFiles()?.forEach { child ->
                    if (child.lastModified() in 1 until cutoff) {
                        child.deleteRecursively()
                    }
                }
            }
        }
    }
}
