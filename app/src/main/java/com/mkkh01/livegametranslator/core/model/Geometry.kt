package com.mkkh01.livegametranslator.core.model

/**
 * Immutable integer rectangle in pixel coordinates.
 * Pure Kotlin on purpose: it is used by the change detector, the region tracker and the
 * overlay mapper, all of which are unit tested on the JVM.
 */
data class Box(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Long get() = width.toLong() * height.toLong()
    val isEmpty: Boolean get() = width <= 0 || height <= 0
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2

    fun intersect(other: Box): Box? {
        val l = maxOf(left, other.left)
        val t = maxOf(top, other.top)
        val r = minOf(right, other.right)
        val b = minOf(bottom, other.bottom)
        return if (l < r && t < b) Box(l, t, r, b) else null
    }

    fun intersects(other: Box): Boolean = intersect(other) != null

    fun union(other: Box): Box = Box(
        left = minOf(left, other.left),
        top = minOf(top, other.top),
        right = maxOf(right, other.right),
        bottom = maxOf(bottom, other.bottom),
    )

    /** Intersection over union, in the range 0..1. */
    fun iou(other: Box): Float {
        val intersection = intersect(other) ?: return 0f
        val unionArea = area + other.area - intersection.area
        return if (unionArea <= 0L) 0f else intersection.area.toFloat() / unionArea.toFloat()
    }

    fun expand(dx: Int, dy: Int): Box = Box(left - dx, top - dy, right + dx, bottom + dy)

    fun scale(factor: Float): Box = Box(
        left = (left * factor).toInt(),
        top = (top * factor).toInt(),
        right = (right * factor).toInt(),
        bottom = (bottom * factor).toInt(),
    )

    fun clampTo(width: Int, height: Int): Box = Box(
        left = left.coerceIn(0, width),
        top = top.coerceIn(0, height),
        right = right.coerceIn(0, width),
        bottom = bottom.coerceIn(0, height),
    )

    fun contains(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom

    companion object {
        fun ofSize(width: Int, height: Int): Box = Box(0, 0, width, height)
    }
}

/** Immutable float rectangle (screen space) used by the overlay mapper. */
data class FloatRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun clampTo(width: Float, height: Float): FloatRect = FloatRect(
        left = left.coerceIn(0f, maxOf(0f, width)),
        top = top.coerceIn(0f, maxOf(0f, height)),
        right = right.coerceIn(0f, maxOf(0f, width)),
        bottom = bottom.coerceIn(0f, maxOf(0f, height)),
    )
}
