package com.supercut.app.timeline

/**
 * Pure pixel ↔ microsecond timeline coordinate math.
 *
 * Free of Android framework dependencies so all invariants run as fast JVM unit tests.
 */
object TimelineMath {

    const val MIN_ZOOM: Float = 1f
    const val MAX_ZOOM: Float = 32f

    fun clampZoom(zoom: Float): Float =
        if (zoom.isNaN()) MIN_ZOOM else zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)

    fun totalContentWidthPx(viewportWidthPx: Float, zoom: Float): Float {
        if (viewportWidthPx <= 0f) return 0f
        return viewportWidthPx * clampZoom(zoom)
    }

    fun maxScrollOffsetPx(viewportWidthPx: Float, zoom: Float): Float =
        (totalContentWidthPx(viewportWidthPx, zoom) - viewportWidthPx).coerceAtLeast(0f)

    fun clampScrollOffset(scrollOffsetPx: Float, viewportWidthPx: Float, zoom: Float): Float {
        if (scrollOffsetPx.isNaN()) return 0f
        return scrollOffsetPx.coerceIn(0f, maxScrollOffsetPx(viewportWidthPx, zoom))
    }

    fun usToPx(
        timeUs: Long,
        durationUs: Long,
        viewportWidthPx: Float,
        zoom: Float,
        scrollOffsetPx: Float
    ): Float {
        if (durationUs <= 0L || viewportWidthPx <= 0f) return 0f
        val totalWidth = totalContentWidthPx(viewportWidthPx, zoom)
        val fraction = (timeUs.coerceIn(0L, durationUs).toDouble() / durationUs.toDouble())
        return (fraction * totalWidth).toFloat() - clampScrollOffset(scrollOffsetPx, viewportWidthPx, zoom)
    }

    fun pxToUs(
        xPx: Float,
        durationUs: Long,
        viewportWidthPx: Float,
        zoom: Float,
        scrollOffsetPx: Float
    ): Long {
        if (durationUs <= 0L || viewportWidthPx <= 0f) return 0L
        val totalWidth = totalContentWidthPx(viewportWidthPx, zoom)
        if (totalWidth <= 0f) return 0L
        val clampedScroll = clampScrollOffset(scrollOffsetPx, viewportWidthPx, zoom)
        val contentX = (xPx + clampedScroll).coerceIn(0f, totalWidth)
        val fraction = contentX.toDouble() / totalWidth.toDouble()
        return (fraction * durationUs.toDouble()).toLong().coerceIn(0L, durationUs)
    }

    /**
     * Computes new `(zoom, scrollOffsetPx)` after scaling by [zoomFactor], keeping
     * the media timestamp at [anchorXPx] visually stationary.
     */
    fun zoomAtAnchor(
        currentZoom: Float,
        currentScrollOffsetPx: Float,
        zoomFactor: Float,
        anchorXPx: Float,
        viewportWidthPx: Float
    ): Pair<Float, Float> {
        if (viewportWidthPx <= 0f || zoomFactor <= 0f || zoomFactor.isNaN()) {
            return clampZoom(currentZoom) to clampScrollOffset(
                currentScrollOffsetPx,
                viewportWidthPx,
                currentZoom
            )
        }
        val oldZoom = clampZoom(currentZoom)
        val newZoom = clampZoom(oldZoom * zoomFactor)
        val oldScroll = clampScrollOffset(currentScrollOffsetPx, viewportWidthPx, oldZoom)
        val clampedAnchorX = anchorXPx.coerceIn(0f, viewportWidthPx)
        val anchorContentFraction = (clampedAnchorX + oldScroll) / (viewportWidthPx * oldZoom)
        val newContentAnchorX = anchorContentFraction * (viewportWidthPx * newZoom)
        val newScroll = clampScrollOffset(newContentAnchorX - clampedAnchorX, viewportWidthPx, newZoom)
        return newZoom to newScroll
    }
}
