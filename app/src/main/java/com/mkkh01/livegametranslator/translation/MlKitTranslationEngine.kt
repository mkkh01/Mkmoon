package com.mkkh01.livegametranslator.translation

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.mkkh01.livegametranslator.util.awaitResult
import com.mkkh01.livegametranslator.util.awaitUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Free, on-device neural machine translation (ML Kit).
 *
 * The first use of a language pair downloads a ~30 MB model; afterwards translation runs fully
 * offline, without an API key, and no text leaves the device.
 */
class MlKitTranslationEngine : TranslationEngine {

    override val id: String = ID
    override val requiresNetwork: Boolean = false

    private val translators = HashMap<String, Translator>()
    private val lock = Mutex()

    override suspend fun prepare(sourceLanguage: String, targetLanguage: String) {
        val translator = translatorFor(sourceLanguage, targetLanguage)
        withContext(Dispatchers.IO) {
            try {
                translator.downloadModelIfNeeded(conditions()).awaitUnit()
            } catch (error: Throwable) {
                throw TranslationException("MODEL_DOWNLOAD_FAILED", "تعذر تنزيل نموذج الترجمة", error)
            }
        }
    }

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        val source = request.sourceLanguage
        if (source == Languages.AUTO) {
            throw TranslationException("SOURCE_NOT_RESOLVED", "لم يتم تحديد لغة المصدر")
        }
        if (source == request.targetLanguage) {
            return TranslationResult(request.text, id)
        }
        val translator = translatorFor(source, request.targetLanguage)
        val startedAt = System.currentTimeMillis()
        val translated = withContext(Dispatchers.IO) {
            try {
                translator.downloadModelIfNeeded(conditions()).awaitUnit()
            } catch (error: Throwable) {
                throw TranslationException("MODEL_DOWNLOAD_FAILED", "تعذر تنزيل نموذج الترجمة", error)
            }
            try {
                translator.translate(request.text).awaitResult()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                throw TranslationException("TRANSLATE_FAILED", "فشلت الترجمة", error)
            }
        }
        if (translated.isBlank()) throw TranslationException("EMPTY_RESULT", "نتيجة ترجمة فارغة")
        com.mkkh01.livegametranslator.util.Logx.d("mlkit translate took ${System.currentTimeMillis() - startedAt} ms")
        return TranslationResult(text = translated.trim(), engineId = id)
    }

    private suspend fun translatorFor(source: String, target: String): Translator {
        val sourceCode = TranslateLanguage.fromLanguageTag(source)
            ?: TranslateLanguage.fromLanguageTag(source.substringBefore('-'))
            ?: throw TranslationException("UNSUPPORTED_SOURCE", "لغة المصدر غير مدعومة: $source")
        val targetCode = TranslateLanguage.fromLanguageTag(target)
            ?: TranslateLanguage.fromLanguageTag(target.substringBefore('-'))
            ?: throw TranslationException("UNSUPPORTED_TARGET", "اللغة الهدف غير مدعومة: $target")
        val key = "$sourceCode->$targetCode"
        return lock.withLock {
            translators[key] ?: Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(sourceCode)
                    .setTargetLanguage(targetCode)
                    .build(),
            ).also { translators[key] = it }
        }
    }

    private fun conditions(): DownloadConditions = DownloadConditions.Builder().build()

    override fun close() {
        translators.values.forEach { runCatching { it.close() } }
        translators.clear()
    }

    companion object {
        const val ID = "mlkit-ondevice-v1"
    }
}
