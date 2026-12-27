package com.arabgame.translate

/**
 * محرك تصفية النصوص: يفصل النصوص الإنجليزية الحقيقية عن الضوضاء.
 *
 * معايير القبول:
 * - ثقة OCR (عندما تكون متاحة من ML Kit) يجب أن تكون فوق الحد الأدنى.
 * - أبعاد مستطيل كافية (لا عناصر صغيرة/أزرار مفردة ضبابية).
 * - وجود حروف حقيقية (أرقام ورموز منفردة تُستبعد).
 * - عدم تجاوز الرموز لعدد الحروف (ضوضاء مثل |||-- أو IIII).
 * - تخطّي النصوص التي هي بالفعل بلغة الهدف (العربية عند الترجمة إلى العربية).
 * - تخطّي منطقة شريط الحالة العلوي (رموز النظام والإشعارات).
 *
 * لا يُسمح بأن تتحول كل مجموعة رموز يتعرف عليها OCR إلى ترجمة وصندوق جديد.
 */
object TextFilteringEngine {

    /** الحد الأدنى لثقة OCR (عندما تكون متاحة و > 0). */
    const val MIN_CONFIDENCE = 0.50f

    /**
     * هل النص المرشّح قابل للترجمة؟
     * [ignoreTopPx] يتخطى النصوص الموجودة بالكامل داخل الشريط العلوي (status bar).
     */
    fun isRelevant(
        candidate: TextCandidate,
        targetLang: String = "ar",
        ignoreTopPx: Int = 0
    ): Boolean {
        val rect = candidate.rect

        // 1) منطقة شريط الحالة / إشعارات النظام
        if (ignoreTopPx > 0 && rect.bottom <= ignoreTopPx) return false

        // 2) أبعاد المستطيل
        if (rect.width < 20 || rect.height < 12) return false

        // 3) ثقة OCR (إذا كانت متاحة)
        if (candidate.confidence > 0f && candidate.confidence < MIN_CONFIDENCE) return false

        // 4) محتوى النص
        return TextDetector.isRelevantText(candidate.text, rect.width, rect.height, targetLang)
    }

    /**
     * تصفية قائمة مرشّحات: تعيد فقط النصوص القابلة للترجمة.
     */
    fun filter(
        candidates: List<TextCandidate>,
        targetLang: String = "ar",
        ignoreTopPx: Int = 0
    ): List<TextCandidate> {
        val out = ArrayList<TextCandidate>(candidates.size)
        for (c in candidates) {
            if (isRelevant(c, targetLang, ignoreTopPx)) out.add(c)
        }
        return out
    }

    /**
     * فحص صلاحية النص المراد تخزينه في الكاش (تخزين النصوص الصحيحة فقط):
     * - غير فارغ، يحتوي على حرفين على الأقل، ليس ضوضاء، ليس نصًا بالهدف.
     */
    fun isCacheableSourceText(text: String, targetLang: String = "ar"): Boolean {
        val t = text.trim()
        if (t.length < 2) return false
        val letters = t.count { it.isLetter() }
        if (letters < 2) return false
        val symbols = t.count { !it.isLetterOrDigit() && !it.isWhitespace() }
        if (symbols > letters) return false
        if (targetLang.equals("ar", ignoreCase = true) && TextDetector.isMostlyArabic(t)) return false
        return true
    }
}
