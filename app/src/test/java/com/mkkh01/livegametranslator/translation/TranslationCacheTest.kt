package com.mkkh01.livegametranslator.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationCacheTest {

    @Test
    fun `stores and returns a translation`() {
        val cache = TranslationCache()
        val key = cache.key("Hello", "en", "ar", "engine")
        cache.put(key, "مرحبا")
        assertEquals("مرحبا", cache.get(key))
        assertEquals(1L, cache.hits)
    }

    @Test
    fun `same text with different target language is a different key`() {
        val cache = TranslationCache()
        val ar = cache.key("Hello", "en", "ar", "engine")
        val fr = cache.key("Hello", "en", "fr", "engine")
        assertTrue(ar != fr)
    }

    @Test
    fun `same text with different engine is a different key`() {
        val cache = TranslationCache()
        assertTrue(
            cache.key("Hello", "en", "ar", "engineA") !=
                cache.key("Hello", "en", "ar", "engineB"),
        )
    }

    @Test
    fun `expired entries are dropped`() {
        var now = 1_000L
        val cache = TranslationCache(ttlMs = 500L, clock = { now })
        val key = cache.key("Hello", "en", "ar", "engine")
        cache.put(key, "مرحبا")
        now += 600L
        assertNull(cache.get(key))
    }

    @Test
    fun `lru eviction keeps the cache bounded`() {
        val cache = TranslationCache(maxEntries = 2)
        val k1 = cache.key("one", "en", "ar", "e")
        val k2 = cache.key("two", "en", "ar", "e")
        val k3 = cache.key("three", "en", "ar", "e")
        cache.put(k1, "١")
        cache.put(k2, "٢")
        cache.put(k3, "٣")
        assertTrue(cache.size <= 2)
        assertNotNull(cache.get(k3))
    }

    @Test
    fun `clear resets stats`() {
        val cache = TranslationCache()
        cache.put(cache.key("a", "en", "ar", "e"), "ا")
        cache.clear()
        assertEquals(0, cache.size)
        assertEquals(0L, cache.hits)
    }
}
