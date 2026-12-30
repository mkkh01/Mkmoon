package com.mkkh01.livegametranslator.core.logging

/**
 * Bounded, thread-safe in-memory line buffer used as the fast path of [SystemLog].
 * Pure Kotlin, unit tested.
 */
class LogRingBuffer(private val capacity: Int = 2000) {

    private val lines = ArrayDeque<String>(capacity)

    @Synchronized
    fun add(line: String) {
        if (lines.size >= capacity) lines.removeFirst()
        lines.addLast(line)
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()

    @Synchronized
    fun tail(count: Int): List<String> {
        val from = (lines.size - count).coerceAtLeast(0)
        return lines.toList().subList(from, lines.size)
    }

    @Synchronized
    fun size(): Int = lines.size

    @Synchronized
    fun clear() = lines.clear()
}
