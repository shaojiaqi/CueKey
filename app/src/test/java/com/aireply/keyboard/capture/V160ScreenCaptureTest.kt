package com.aireply.keyboard.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V160ScreenCaptureTest {

    @Test
    fun screenshotRouteResolver_routesOneTapWhenAccessibilityEnabledOnApi30PlusElseFallsBack() {
        assertEquals(
            ScreenshotCaptureRoute.ONE_TAP_ACCESSIBILITY,
            ScreenshotRouteResolver.resolve(accessibilityServiceRunning = true, sdkInt = 35)
        )
        assertEquals(
            ScreenshotCaptureRoute.ONE_TAP_ACCESSIBILITY,
            ScreenshotRouteResolver.resolve(accessibilityServiceRunning = true, sdkInt = 30)
        )
        // Graceful fallback when AccessibilityService is off
        assertEquals(
            ScreenshotCaptureRoute.MEDIA_STORE_FALLBACK,
            ScreenshotRouteResolver.resolve(accessibilityServiceRunning = false, sdkInt = 35)
        )
        // Graceful fallback on Android 10 (API 29) where takeScreenshot() is unavailable
        assertEquals(
            ScreenshotCaptureRoute.MEDIA_STORE_FALLBACK,
            ScreenshotRouteResolver.resolve(accessibilityServiceRunning = true, sdkInt = 29)
        )
        // Explicit forceMediaStore override
        assertEquals(
            ScreenshotCaptureRoute.MEDIA_STORE_FALLBACK,
            ScreenshotRouteResolver.resolve(accessibilityServiceRunning = true, sdkInt = 35, forceMediaStore = true)
        )
    }

    @Test
    fun singleSlotFrameCache_disposesOldFrameOnOverwriteAndClearAndEvictsInvalidFrames() {
        class FakeFrame(val id: String, var recycled: Boolean = false)

        val disposedIds = mutableListOf<String>()
        val cache = SingleSlotFrameCache<FakeFrame>(
            isValid = { !it.recycled },
            dispose = {
                it.recycled = true
                disposedIds.add(it.id)
            }
        )

        assertFalse(cache.hasValidFrame())
        assertNull(cache.peek())

        val f1 = FakeFrame("frame-1")
        val c1 = cache.put(f1, capturedAtMs = 1000L)
        assertEquals(1L, c1.generation)
        assertTrue(cache.hasValidFrame())
        assertEquals("frame-1", cache.peek()?.value?.id)

        // Overwriting immediately disposes the previous frame (no leak)
        val f2 = FakeFrame("frame-2")
        val c2 = cache.put(f2, capturedAtMs = 2000L)
        assertEquals(2L, c2.generation)
        assertTrue(f1.recycled)
        assertEquals(listOf("frame-1"), disposedIds)
        assertEquals("frame-2", cache.peek()?.value?.id)

        // Privacy clear / persona switch immediately releases the cached frame
        cache.clear()
        assertTrue(f2.recycled)
        assertEquals(listOf("frame-1", "frame-2"), disposedIds)
        assertFalse(cache.hasValidFrame())
        assertNull(cache.peek())

        // Externally recycled frame is safely evicted on peek()
        val f3 = FakeFrame("frame-3")
        cache.put(f3, capturedAtMs = 3000L)
        assertNotNull(cache.peek())
        f3.recycled = true
        assertNull(cache.peek())
        assertFalse(cache.hasValidFrame())
    }
}
