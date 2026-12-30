package com.mkkh01.livegametranslator.core.logging

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Comprehensive, always-on system log.
 *
 * Everything the app does that can fail is written here with a timestamp, a level, a category
 * tag and (for errors) a full stack trace: session lifecycle, capture create/recreate attempts
 * and their failures, watchdog decisions, scene decisions, scan decisions, OCR and translation
 * outcomes (text lengths and hashes only — recognised text is never written), governor decisions
 * and configuration changes.
 *
 * Logs live in the app's private files directory and rotate by line count; the tail is always
 * available in memory for the bug report and the "copy full logs" action. Privacy: no screen
 * content is stored — only structural facts (lengths, hashes, counts, error messages).
 */
object SystemLog {

    const val TAG_SESSION = "SESSION"
    const val TAG_CAPTURE = "CAPTURE"
    const val TAG_WATCHDOG = "WATCHDOG"
    const val TAG_SCENE = "SCENE"
    const val TAG_OCR = "OCR"
    const val TAG_TRANSLATE = "TRANSLATE"
    const val TAG_PIPELINE = "PIPELINE"
    const val TAG_GOVERNOR = "GOVERNOR"
    const val TAG_SYSTEM = "SYSTEM"

    private const val LOG_DIR = "lgt-logs"
    private const val LOG_FILE = "system.log"
    private const val MAX_FILE_LINES = 3000
    private const val DATE_FORMAT = "HH:mm:ss.SSS"

    private val buffer = LogRingBuffer(2000)
    private var logFile: File? = null
    private var installed = false

    /** Must be called once at application start. Safe to call again (no-op). */
    fun install(context: Context) {
        if (installed) return
        installed = true
        try {
            val dir = File(context.filesDir, LOG_DIR)
            if (!dir.exists()) dir.mkdirs()
            logFile = File(dir, LOG_FILE)
        } catch (error: Throwable) {
            // Logging must never break the app; fall back to memory-only.
            android.util.Log.e("LGT-SystemLog", "install failed", error)
        }
    }

    fun d(tag: String, message: String) = write("D", tag, message, null)
    fun i(tag: String, message: String) = write("I", tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = write("W", tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = write("E", tag, message, error)

    /** Last [count] lines, oldest first. */
    fun tail(count: Int): List<String> = buffer.tail(count)

    /** Full in-memory log (rotated by [LogRingBuffer.capacity]). */
    fun all(): List<String> = buffer.snapshot()

    /** Path of the on-disk log file, or null when not installed. */
    fun filePath(context: Context): String? = logFile?.absolutePath

    fun clear() {
        buffer.clear()
        runCatching { logFile?.delete() }
    }

    private fun write(level: String, tag: String, message: String, error: Throwable?) {
        val stamp = SimpleDateFormat(DATE_FORMAT, Locale.US).format(Date())
        val line = buildString {
            append(stamp)
            append(' ')
            append(level)
            append('/')
            append(tag)
            append(' ')
            append(message)
        }
        buffer.add(line)
        appendToFile(line)
        error?.let {
            buffer.add("$stamp  T $tag android stack: ${android.util.Log.getStackTraceString(it).trimEnd()}")
            appendToFileTrace(it)
        }
    }

    private fun appendToFile(line: String) {
        val file = logFile ?: return
        runCatching {
            if (file.exists() && file.length() > MAX_FILE_LINES * 64L) {
                runCatching { file.delete() }
            }
            java.io.FileWriter(file, true).use { writer -> writer.append(line).append('\n') }
        }
    }

    private fun appendToFileTrace(error: Throwable) {
        val file = logFile ?: return
        runCatching {
            java.io.FileWriter(file, true).use { writer ->
                writer.append(android.util.Log.getStackTraceString(error)).append('\n')
            }
        }
    }
}
