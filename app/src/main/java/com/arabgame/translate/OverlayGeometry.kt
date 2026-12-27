package com.arabgame.translate

/**
 * حسابات هندسية لوضع صناديق الترجمة (خالية من Android — قابلة للاختبار).
 *
 * القواعد:
 * - الصندوق يوضع بالقرب من النص الأصلي (فوق النص أو أسفله حسب الوضع).
 * - عرض الصندوق مناسب لطول الترجمة وضمن حدود الشاشة.
 * - لا تخرج الصناديق عن حدود الشاشة.
 * - منع التراكب بين صناديق الترجمات المختلفة (قدر الإمكان).
 * - نصوص في أماكن مختلفة → صناديق منفصلة.
 */
object OverlayGeometry {

    data class Box(val x: Int, val y: Int, val w: Int, val h: Int) {
        val right: Int get() = x + w
        val bottom: Int get() = y + h
        fun intersects(other: Box): Boolean =
            x < other.right && other.x < right && y < other.bottom && other.y < bottom
        fun isInside(screenW: Int, screenH: Int): Boolean =
            x >= 0 && y >= 0 && right <= screenW && bottom <= screenH
    }

    /** تقدير ارتفاع الصندوق (بالبكس) حسب طول النص وحجم الخط. */
    fun estimateHeight(text: String, fontSp: Float, density: Float, sourceH: Int): Int {
        val charsPerLine = maxOf(1, (60f / fontSp).toInt())
        val lines = maxOf(1, (text.length + charsPerLine - 1) / charsPerLine)
        val lineH = (fontSp * 1.35f * density).toInt().coerceAtLeast(14)
        val h = lines * lineH + (6 * density).toInt()
        return maxOf(h, sourceH.coerceAtLeast(16))
    }

    /** تقدير عرض النص (بالبكس) تقريبيًا. */
    private fun estimateTextWidth(text: String, fontSp: Float, density: Float): Int {
        // متوسط عرض الحرف العربي ~0.55em، واللاتيني ~0.5em — نستخدم 0.6em كتقدير آمن
        val charW = fontSp * 0.62f * density
        return (text.length * charW + 8 * density).toInt()
    }

    /**
     * حساب موضع وحجم صندوق الترجمة للنص [text] الظاهر عند [source].
     *
     * @param existing الصناديق النشطة الأخرى (تُستخدم لتجنب التراكب، بدون الصندوق نفسه).
     * @param density كثافة الشاشة.
     * @param fontScale معامل حجم الخط من الإعدادات.
     */
    fun computeBox(
        source: OcrRect,
        text: String,
        density: Float,
        fontScale: Float,
        screenW: Int,
        screenH: Int,
        placement: OverlayPlacement,
        existing: List<Box> = emptyList()
    ): Box {
        val fontSp = (15f * fontScale).coerceIn(11f, 28f)
        val estH = estimateHeight(text, fontSp, density, source.height)

        // العرض: يبدأ من عرض النص الأصلي + هامش، ويُوسّع ليكون كافياً للنص، مع حد أقصى.
        val pad = (10 * density).toInt()
        val minW = (44 * density).toInt().coerceAtLeast(40)
        val maxW = (screenW * 0.88f).toInt().coerceAtLeast(minW)
        val desiredW = maxOf(
            source.width + 2 * pad,
            estimateTextWidth(text, fontSp, density).coerceAtLeast(source.width)
        ).coerceIn(minW, maxW)

        // الموضع الأفقي: تقعيع على النص الأصلي (لا تجميع كل الترجمات في منتصف الشاشة).
        val x = (((source.left + source.right) - desiredW) / 2)
            .coerceIn(0, (screenW - desiredW).coerceAtLeast(0))

        // الموضع الرأسي: فوق النص أو أسفله حسب الوضع، مع البقاء داخل الشاشة.
        val gap = (4 * density).toInt()
        val y = when (placement) {
            OverlayPlacement.OVER -> {
                val above = source.top - estH - gap
                if (above >= 0) above
                else (source.bottom + gap).coerceIn(0, (screenH - estH).coerceAtLeast(0))
            }
            OverlayPlacement.BELOW -> {
                val below = source.bottom + gap
                if (below + estH <= screenH) below
                else (source.top - estH - gap).coerceIn(0, (screenH - estH).coerceAtLeast(0))
            }
        }

        var box = Box(x, y, desiredW, estH)

        // منع التراكب: محاولة الإزاحة ثم التصغير.
        box = avoidOverlap(box, existing, screenW, screenH, estH, desiredW)
        return box
    }

    private fun avoidOverlap(
        box: Box,
        existing: List<Box>,
        screenW: Int,
        screenH: Int,
        estH: Int,
        desiredW: Int
    ): Box {
        if (existing.isEmpty()) return clamp(box, screenW, screenH)

        // تُرتب الصناديق لتعطيل التراكب بشكل مستقر (من الأعلى ثم اليسار).
        val others = existing.sortedWith(compareBy({ it.y }, { it.x }))
        var current = box

        for (other in others) {
            if (!current.intersects(other)) continue
            // المحاولة 1: إزاحة لأعلى
            var moved = Box(current.x, current.y - estH - (8), current.w, current.h)
            if (moved.y >= 0 && !moved.intersects(other) && allClear(moved, others, other)) {
                current = moved
                continue
            }
            // المحاولة 2: إزاحة للأسفل
            moved = Box(current.x, other.bottom + 8, current.w, current.h)
            if (moved.y + moved.h <= screenH && !moved.intersects(other) && allClear(moved, others, other)) {
                current = moved
                continue
            }
            // المحاولة 3: تصغير العرض
            val shrunkW = (desiredW * 0.7f).toInt().coerceAtLeast((44 * 2).toInt())
            moved = Box(current.x, current.y, shrunkW, current.h)
            if (!moved.intersects(other) && allClear(moved, others, other)) {
                current = moved
                continue
            }
            // المحاولة 4: إزاحة يمين/يسار
            val shiftX = other.right - current.x + 8
            moved = Box((current.x + shiftX).coerceIn(0, (screenW - current.w).coerceAtLeast(0)), current.y, current.w, current.h)
            if (!moved.intersects(other)) current = moved
        }
        return clamp(current, screenW, screenH)
    }

    private fun allClear(box: Box, others: List<Box>, exclude: Box): Boolean =
        others.all { it !== exclude && !box.intersects(it) }

    private fun clamp(box: Box, screenW: Int, screenH: Int): Box {
        val w = box.w.coerceIn(1, screenW)
        val h = box.h.coerceIn(1, screenH)
        val x = box.x.coerceIn(0, (screenW - w).coerceAtLeast(0))
        val y = box.y.coerceIn(0, (screenH - h).coerceAtLeast(0))
        return Box(x, y, w, h)
    }
}
