package com.mkkh01.livegametranslator.util

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tiny persistent incident log.
 *
 * Exists because "the app stops when I open a game" cannot be diagnosed from a screenshot: we need
 * the real exception class, message and stack head, or the fact that the system stopped the
 * projection. Entries are written to `filesDir/incidents.log` (bounded, no screen content) and the
 * most recent one is surfaced on the diagnostics screen so the user can send it in one message.
 */
object IncidentLog {

    private const val MAX_BYTES = 48 * 1024

    @Volatile
    private var file: File? = null

    @Volatile
    var lastIncident: String? = null
        private set

    fun init(context: Context) {
        if (file != null) return
        file = File(context.applicationContext.filesDir, "incidents.log")
        lastIncident = readTail(1).firstOrNull()
    }

    fun record(tag: String, message: String?, error: Throwable? = null) {
        val stamp = STAMP.format(Date())
        val builder = StringBuilder("$stamp [$tag] ${message ?: error?.message ?: "?"}")
        if (error != null) {
            builder.append(" | ").append(error.javaClass.simpleName)
            error.stackTrace.take(4).forEach { frame -> builder.append(" <- ").append(frame.toString()) }
        }
        val line = builder.toString().replace('\n', ' ')
        lastIncident = line
        append(line)
        Logx.w("incident: $line")
    }

    fun tail(count: Int = 20): List<String> = readTail(count)

    fun clear() {
        lastIncident = null
        runCatching { file?.delete() }
    }

    private fun append(line: String) {
        val target = file ?: return
        runCatching {
            if (target.length() > MAX_BYTES) {
                val kept = target.readLines().takeLast(200)
                target.writeText(kept.joinToString("\n") + "\n")
            }
            target.appendText(line + "\n")
        }
    }

    private fun readTail(count: Int): List<String> {
        val target = file ?: return emptyList()
        return runCatching { target.readLines().takeLast(count) }.getOrDefault(emptyList())
    }

    private val STAMP = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
}
