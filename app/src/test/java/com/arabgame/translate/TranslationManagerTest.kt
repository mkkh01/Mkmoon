package com.arabgame.translate

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * اختبارات مدير الترجمة — السيناريو 7 (الإيقاف الموثوق):
 * - إيقاف الطلبات المعلقة.
 * - النتائج القديمة (من أجيال سابقة) لا تُسلَّم.
 * - فترة هدوء للفشل.
 */
class TranslationManagerTest {

    private fun result(text: String, engine: String = "Fake") =
        TranslationResult(text, engine)

    @Test
    fun successfulTranslationIsDelivered() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val mgr = TranslationManager(scope) { texts, _, _, _ ->
            texts.map { it to result("T:$it") }.toMap()
        }
        var delivered: Map<String, TranslationResult>? = null
        mgr.submit(listOf("Hello"), "en", "ar", EngineMode.ONLINE_FIRST) { delivered = it }
        // انتظار التسليم (الذراع يُنفَّذ على 线程 خلفية)
        val latch = CountDownLatch(1)
        val t = Thread { Thread.sleep(300); latch.countDown() }
        t.start(); latch.await()
        assertEquals("T:Hello", delivered?.get("Hello")?.translatedText)
        scope.cancel()
    }

    @Test
    fun cancelAllStopsDelivery() {
        // محرك يحبس حتى يُحرَّر — يمثل طلباً طويلاً
        val release = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val mgr = TranslationManager(scope) { texts, _, _, _ ->
            release.await()
            texts.map { it to result("T:$it") }.toMap()
        }
        var delivered = false
        mgr.submit(listOf("Hello"), "en", "ar", EngineMode.ONLINE_FIRST) { delivered = true }

        Thread.sleep(200)
        mgr.cancelAll()
        release.countDown()
        Thread.sleep(400)

        assertFalse("بعد الإيقاف لا تُسلَّم نتائج قديمة", delivered)
        scope.cancel()
    }

    @Test
    fun staleGenerationResultsAreIgnored() {
        // بعد cancelAll (توليد جديد)، حتى لو وصل الرد لا يُسلَّم
        val latch = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val mgr = TranslationManager(scope) { texts, _, _, _ ->
            latch.await()
            texts.map { it to result("T:$it") }.toMap()
        }
        var delivered = false
        mgr.submit(listOf("Hello"), "en", "ar", EngineMode.ONLINE_FIRST) { delivered = true }
        Thread.sleep(150)
        mgr.cancelAll()
        latch.countDown()
        Thread.sleep(300)
        assertFalse(delivered)
        scope.cancel()
    }

    @Test
    fun failureCooldownBlocksImmediateRetry() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val mgr = TranslationManager(scope) { _, _, _, _ -> emptyMap() }
        mgr.noteFailure("Some text")
        assertTrue("النص المحظور لا يُعاد ترجمته فوراً", mgr.isBlocked("Some text"))
        mgr.noteSuccess("Some text")
        assertFalse("بعد النجاح يُزال الحظر", mgr.isBlocked("Some text"))
        scope.cancel()
    }

    @Test
    fun duplicateInFlightRequestsAreCoalesced() {
        val release = CountDownLatch(1)
        val calls = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val mgr = TranslationManager(scope) { texts, _, _, _ ->
            calls.incrementAndGet()
            release.await()
            texts.map { it to result("T:$it") }.toMap()
        }
        mgr.submit(listOf("Hello"), "en", "ar", EngineMode.ONLINE_FIRST) { }
        Thread.sleep(150)
        mgr.submit(listOf("Hello"), "en", "ar", EngineMode.ONLINE_FIRST) { } // طلب مكرر
        Thread.sleep(150)
        assertEquals("طلب واحد فقط (دمج الطلبات)", 1, calls.get())
        release.countDown()
        scope.cancel()
    }
}
