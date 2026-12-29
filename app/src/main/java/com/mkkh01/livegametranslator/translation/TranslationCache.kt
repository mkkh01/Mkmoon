package com.mkkh01.livegametranslator.translation

import java.security.MessageDigest

/**
 * In-memory LRU cache with TTL.
 *
 * Key = hash(normalizedText + sourceLanguage + targetLanguage + engineId) so a translation can
 * never be reused across a different language pair or a different engine.
 */
class TranslationCache(
    private val maxEntries: Int = 800,
    private val ttlMs: Long = 6 * 60 * 60 * 1000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(val value: String, val createdAtMs: Long)

    private val entries = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > maxEntries
    }

    var hits: Long = 0L
        private set
    var misses: Long = 0L
        private set

    fun key(text: String, sourceLanguage: String, targetLanguage: String, engineId: String): String {
        val normalized = com.mkkh01.livegametranslator.ocr.TextNormalizer.normalize(text)
        return sha256("$engineId|$sourceLanguage|$targetLanguage|$normalized")
    }

    @Synchronized
    fun get(key: String): String? {
        val entry = entries[key]
        if (entry == null) {
            misses++
            return null
        }
        if (clock() - entry.createdAtMs > ttlMs) {
            entries.remove(key)
            misses++
            return null
        }
        hits++
        return entry.value
    }

    @Synchronized
    fun put(key: String, value: String) {
        entries[key] = Entry(value, clock())
    }

    @Synchronized
    fun clear() {
        entries.clear()
        hits = 0
        misses = 0
    }

    @Synchronized
    fun purgeExpired() {
        val now = clock()
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value.createdAtMs > ttlMs) iterator.remove()
        }
    }

    val size: Int
        @Synchronized get() = entries.size

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        val builder = StringBuilder(digest.size * 2)
        for (b in digest) builder.append("%02x".format(b))
        return builder.toString()
    }
}
