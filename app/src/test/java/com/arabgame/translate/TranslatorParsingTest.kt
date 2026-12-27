package com.arabgame.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranslatorParsingTest {

    @Test
    fun parseGoogleGtxJoinsMultipleSentences() {
        val sample = """[[["مرحباً أيها البطل. ","Hello hero. ",null,null,1],["هل أنت مستعد؟","Are you ready?",null,null,1]],null,"en"]"""
        assertEquals("مرحباً أيها البطل. هل أنت مستعد؟", Translator.parseGoogleGtx(sample))
    }

    @Test
    fun parseMyMemoryAccepts200AndDecodesEntities() {
        val sample = """{"responseStatus":200,"responseData":{"translatedText":"اللعبة &amp; الإعدادات &#39;الآن&#39;"}}"""
        assertEquals("اللعبة & الإعدادات 'الآن'", Translator.parseMyMemory(sample))
    }

    @Test
    fun parseMyMemoryRejectsWarningAndNon200() {
        val warning = """{"responseStatus":200,"responseData":{"translatedText":"MYMEMORY WARNING: YOU USED ALL AVAILABLE FREE TRANSLATIONS FOR TODAY."}}"""
        assertNull(Translator.parseMyMemory(warning))

        val rateLimited = """{"responseStatus":429,"responseData":{"translatedText":"Too many requests"}}"""
        assertNull(Translator.parseMyMemory(rateLimited))
    }

    @Test
    fun cacheKeyIncludesLanguagePair() {
        TranslationCacheManager.init(null)
        val enAr = TranslationCacheManager.buildKey("en", "ar", "  Start   Game ")
        val frAr = TranslationCacheManager.buildKey("fr", "ar", "Start Game")
        val enArNormalized = TranslationCacheManager.buildKey("en", "ar", "start game")
        assertEquals(enAr, enArNormalized)
        assertNotEquals(enAr, frAr)
    }

    @Test
    fun htmlEntityDecodingHandlesNumericAndNamedEntities() {
        assertEquals("Don't stop & \"go\" <now>", Translator.decodeHtmlEntities("Don&#39;t stop &amp; &quot;go&quot; &lt;now&gt;"))
        assertEquals("A", Translator.decodeHtmlEntities("&#x41;"))
        assertEquals("B", Translator.decodeHtmlEntities("&#66;"))
    }

    @Test
    fun preprocessNormalizesAllCapsAndButtonSymbols() {
        assertEquals("Tap to start", Translator.preprocessForTranslation("TAP TO START"))
        assertEquals("Settings", Translator.preprocessForTranslation("SETTINGS"))
        assertEquals("Play", Translator.preprocessForTranslation("• PLAY >"))
        assertEquals("ok", Translator.preprocessForTranslation("OK"))
        assertEquals("Hello World", Translator.preprocessForTranslation("Hello World"))
    }
}
