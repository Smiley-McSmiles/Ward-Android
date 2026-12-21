package org.ward.android

import android.content.Context

object CrashHandler {
    private const val FILE = "last_crash.txt"
    private const val MAX_BYTES = 16 * 1024
    private const val HEAD_CHARS = 10_000
    private const val TAIL_CHARS = 4_000

    internal fun truncateCrashText(text: String): String {
        if (text.length <= HEAD_CHARS + TAIL_CHARS + 128) return text
        val omitted = text.length - HEAD_CHARS - TAIL_CHARS
        return buildString(HEAD_CHARS + TAIL_CHARS + 80) {
            append(text, 0, HEAD_CHARS)
            append("\n\n... (").append(omitted).append(" characters truncated) ...\n\n")
            append(text, text.length - TAIL_CHARS, text.length)
        }
    }

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = java.io.StringWriter()
                sw.append("Ward crash on ").append(java.util.Date().toString()).append("\n")
                sw.append("App: Ward ").append(BuildConfig.VERSION_NAME)
                    .append(" (").append(BuildConfig.VERSION_CODE.toString()).append(")\n")
                sw.append("Device: ").append(android.os.Build.MANUFACTURER).append(" ")
                    .append(android.os.Build.MODEL)
                    .append(" · Android ").append(android.os.Build.VERSION.RELEASE)
                    .append(" (API ").append(android.os.Build.VERSION.SDK_INT.toString()).append(")\n")
                sw.append("Thread: ").append(thread.name).append("\n\n")
                throwable.printStackTrace(java.io.PrintWriter(sw))
                val text = truncateCrashText(sw.toString())
                appContext.openFileOutput(FILE, Context.MODE_PRIVATE).use { it.write(text.toByteArray()) }
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun read(context: Context): String? = runCatching {
        val file = context.getFileStreamPath(FILE)
        if (!file.exists()) return@runCatching null
        if (file.length() <= MAX_BYTES) {
            file.readText()
        } else {
            // Existing crash file (e.g. from a StackOverflowError) can be megabytes;
            // read only a bounded head + tail so CrashScreen never freezes UI layout.
            java.io.RandomAccessFile(file, "r").use { raf ->
                val headBuf = ByteArray(HEAD_CHARS)
                val headRead = raf.read(headBuf).coerceAtLeast(0)
                val tailLen = TAIL_CHARS.coerceAtMost((raf.length() - headRead).coerceAtLeast(0L).toInt())
                val tailBuf = ByteArray(tailLen)
                if (tailLen > 0) {
                    raf.seek(raf.length() - tailLen)
                    raf.readFully(tailBuf)
                }
                val omitted = (raf.length() - headRead - tailLen).coerceAtLeast(0L)
                buildString {
                    append(String(headBuf, 0, headRead, Charsets.UTF_8))
                    append("\n\n... (").append(omitted).append(" bytes truncated) ...\n\n")
                    append(String(tailBuf, 0, tailLen, Charsets.UTF_8))
                }
            }
        }
    }.getOrNull()

    fun clear(context: Context) { runCatching { context.deleteFile(FILE) } }
}
