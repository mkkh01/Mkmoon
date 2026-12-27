package com.arabgame.translate

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * مدير الترجمة: يwrap محرك الترجمة ([engine]) مع:
 *
 * - **إلغاء الطلبات القديمة:** كل نتيجة تُقبل فقط إذا كان [generation] لا يزال صالحاً
 *   (عند تغيّر النص أو إيقاف الجلسة). لا تصل ترجمات متأخرة لاستبديل ترجمات أحدث.
 * - **منع تراكم المهام:** نصوص قيد التنفيذ لا تُطلب مرتين (دمج الطلبات).
 * - **فترة هدوء للفشل:** نص فاشل لا يُعاد ترجمته فوراً (يُهمل لفترة قصيرة).
 * - **أحدث نتيجة صالحة:** تُسلَّم النتائج عبر callback مع التحقق من الصلاحية.
 */
class TranslationManager(
    private val scope: CoroutineScope,
    private val engine: (List<String>, String, String, EngineMode) -> Map<String, TranslationResult>
) {

    /** يزداد عند إيقاف الجلسة أو تغيّر السياق؛ النتائج من أجيال قديمة تُهمل. */
    val generation: Long
        get() = gen.get()

    private val gen = AtomicLong(0L)

    private val inFlight = HashMap<String, Job>()
    private val failedUntilMs = HashMap<String, Long>()

    private val inFlightLock = Any()
    private val failedLock = Any()

    /** إيقاف كل الطلبات المعلقة (عند إيقاف الترجمة). */
    fun cancelAll() {
        gen.incrementAndGet()
        synchronized(inFlightLock) {
            inFlight.values.forEach { it.cancel() }
            inFlight.clear()
        }
    }

    /** هل النص محظور حالياً (فشل حديث ضمن فترة الهدوء)؟ */
    fun isBlocked(text: String): Boolean {
        synchronized(failedLock) {
            val until = failedUntilMs[normalize(text)] ?: return false
            if (System.currentTimeMillis() - until > FAIL_COOLDOWN_MS) {
                failedUntilMs.remove(normalize(text))
                return false
            }
            return true
        }
    }

    fun noteFailure(text: String) {
        synchronized(failedLock) {
            failedUntilMs[normalize(text)] = System.currentTimeMillis() + FAIL_COOLDOWN_MS
        }
    }

    fun noteSuccess(text: String) {
        synchronized(failedLock) {
            failedUntilMs.remove(normalize(text))
        }
    }

    /**
     * إرسال نصوص للترجمة. النتائج تُسلَّم عبر [onResults] فقط إذا كانت صالحة
     * (لم يتوقف السياق ولم يُستبدل النص).
     */
    fun submit(
        texts: List<String>,
        sourceLang: String,
        targetLang: String,
        engineMode: EngineMode,
        onResults: (Map<String, TranslationResult>) -> Unit
    ) {
        if (texts.isEmpty()) return
        val myGen = gen.get()
        val toTranslate = texts.filter { !isBlocked(it) }.distinct()
        if (toTranslate.isEmpty()) return

        synchronized(inFlightLock) {
            val newTexts = toTranslate.filter { normalize(it) !in inFlight.keys }
            if (newTexts.isEmpty()) return
            val job = scope.launch {
                try {
                    val results = engine(newTexts, sourceLang, targetLang, engineMode)
                    // إلغاء الطلبات القديمة: إذا تغيّر السياق (توليد جديد) تُهمل النتيجة
                    if (gen.get() != myGen) return@launch
                    val valid = results.filterValues { it.isSuccess }
                    val failed = results.filterValues { !it.isSuccess }.keys
                    valid.keys.forEach { noteSuccess(it) }
                    failed.forEach { noteFailure(it) }
                    onResults(valid)
                } catch (_: Exception) {
                    newTexts.forEach { noteFailure(it) }
                } finally {
                    synchronized(inFlightLock) {
                        newTexts.forEach { inFlight.remove(normalize(it)) }
                    }
                }
            }
            newTexts.forEach { inFlight[normalize(it)] = job }
        }
    }

    private fun normalize(text: String): String = TextDetector.normalizeKey(text)

    companion object {
        private const val FAIL_COOLDOWN_MS = 6_000L
    }
}
