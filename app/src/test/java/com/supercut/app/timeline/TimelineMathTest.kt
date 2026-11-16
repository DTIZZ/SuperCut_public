package com.supercut.app.timeline

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TimelineMathTest {

    @Test
    fun `usToPx and pxToUs round-trip at zoom 1`() {
        val durationUs = 10_000_000L
        val widthPx = 1000f

        val x = TimelineMath.usToPx(2_500_000L, durationUs, widthPx, zoom = 1f, scrollOffsetPx = 0f)
        assertEquals(250f, x, 0.01f)

        val us = TimelineMath.pxToUs(x, durationUs, widthPx, zoom = 1f, scrollOffsetPx = 0f)
        assertEquals(2_500_000L, us)
    }

    @Test
    fun `pxToUs clamps negative and overflow coordinates`() {
        val durationUs = 8_000_000L
        assertEquals(0L, TimelineMath.pxToUs(-50f, durationUs, 500f, 1f, 0f))
        assertEquals(durationUs, TimelineMath.pxToUs(9999f, durationUs, 500f, 1f, 0f))
    }

    @Test
    fun `zoomAtAnchor keeps timestamp under anchor stationary`() {
        val durationUs = 10_000_000L
        val viewportWidth = 1000f
        val anchorX = 400f
        val initialTimeUs = TimelineMath.pxToUs(anchorX, durationUs, viewportWidth, zoom = 2f, scrollOffsetPx = 300f)

        val (newZoom, newScroll) = TimelineMath.zoomAtAnchor(
            currentZoom = 2f,
            currentScrollOffsetPx = 300f,
            zoomFactor = 2f,
            anchorXPx = anchorX,
            viewportWidthPx = viewportWidth
        )

        assertEquals(4f, newZoom, 0.001f)
        val afterTimeUs = TimelineMath.pxToUs(anchorX, durationUs, viewportWidth, newZoom, newScroll)
        assertEquals(initialTimeUs, afterTimeUs)
    }
}
