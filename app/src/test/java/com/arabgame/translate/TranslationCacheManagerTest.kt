package com.arabgame.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * اختبارات الكاش — السيناريو 8: لا يمتلئ بالرموز، TTL، LRU، مفاتيح مرتبطة بزوج اللغات.
 */
class TranslationCacheManagerTest {

    @Before
    fun setUp() {
        TranslationCacheManager.init(null)
        TranslationCacheManager.clear()
    }

    @Test
    fun validTranslationIsStoredAndRetrieved() {
        val stored = TranslationCacheManager.put("en", "ar", "Press start", "ابدأ الآن")
        assertTrue(stored)
        assertEquals("ابدأ الآن", TranslationCacheManager.get("en", "ar", "Press start"))
        assertEquals("ابدأ الآن", TranslationCacheManager.get("en", "ar", "Press   start")) // تطبيع المفتاح
    }

    @Test
    fun invalidTextsAreNotStored() {
        assertFalse(TranslationCacheManager.put("en", "ar", "123", "ترجمة"))
        assertFalse(TranslationCacheManager.put("en", "ar", "|||", "ترجمة"))
        assertFalse(TranslationCacheManager.put("en", "ar", "   ", "ترجمة"))
        assertFalse(TranslationCacheManager.put("en", "ar", "مرحبا", "ترجمة")) // نص عربي
        assertFalse(TranslationCacheManager.put("en", "ar", "Press start", "  ")) // ترجمة فارغة
        assertEquals(0, TranslationCacheManager.size())
    }

    @Test
    fun languagePairKeysAreDistinct() {
        // نفس النص بزوج لغات مختلف → مفتاحان منفصلان (لا خلط بين اللغات)
        TranslationCacheManager.put("en", "ar", "Play now", "العب الآن")
        TranslationCacheManager.put("fr", "ar", "Play now", "تم الآن")
        assertEquals("العب الآن", TranslationCacheManager.get("en", "ar", "Play now"))
        assertEquals("تم الآن", TranslationCacheManager.get("fr", "ar", "Play now"))
        assertEquals(2, TranslationCacheManager.size())
        assertNotEquals(
            TranslationCacheManager.buildKey("en", "ar", "Play now"),
            TranslationCacheManager.buildKey("fr", "ar", "Play now")
        )
    }

    @Test
    fun ttlExpiryRemovesEntries() {
        TranslationCacheManager.put("en", "ar", "Hello there", "مرحبا بك")
        val now = System.currentTimeMillis()
        assertEquals("لا تُزال قبل انتهاء الصلاحية", 0, TranslationCacheManager.cleanupExpired(now))
        assertEquals("مرحبا بك", TranslationCacheManager.get("en", "ar", "Hello there"))
        // بعد انتهاء الصلاحية
        assertEquals(1, TranslationCacheManager.cleanupExpired(now + TranslationCacheManager.TTL_MS + 1_000L))
        assertNull(TranslationCacheManager.get("en", "ar", "Hello there"))
        assertEquals(0, TranslationCacheManager.size())
    }

    @Test
    fun lruEvictionKeepsSizeBounded() {
        val max = 500
        var i = 0
        while (i < max + 100) {
            TranslationCacheManager.put("en", "ar", "Text number $i here", "نص $i")
            i++
        }
        assertTrue("الحجم يبقى ضمن الحد (LRU)", TranslationCacheManager.size() <= max)
    }

    @Test
    fun noDuplicateEntriesForSameKey() {
        TranslationCacheManager.put("en", "ar", "Same text", "نفس الترجمة")
        TranslationCacheManager.put("en", "ar", "Same text", "نفس الترجمة")
        TranslationCacheManager.put("en", "ar", "Same Text", "نفس الترجمة") // تطبيع نفس المفتاح
        assertEquals("لا تكرار غير ضروري", 1, TranslationCacheManager.size())
    }

    @Test
    fun clearRemovesEverything() {
        TranslationCacheManager.put("en", "ar", "Hello", "مرحبا")
        TranslationCacheManager.clear()
        assertEquals(0, TranslationCacheManager.size())
        assertNull(TranslationCacheManager.get("en", "ar", "Hello"))
    }
}
