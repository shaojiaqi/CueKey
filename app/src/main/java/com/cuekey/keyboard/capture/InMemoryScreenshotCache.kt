package com.cuekey.keyboard.capture

import android.graphics.Bitmap
import com.cuekey.keyboard.model.OneTapCapturePreference

enum class ScreenshotCaptureRoute {
    ONE_TAP_ACCESSIBILITY,
    MEDIA_STORE_FALLBACK
}

/**
 * Pure-Kotlin capture route decision helper (JVM-testable).
 */
object ScreenshotRouteResolver {
    const val MIN_ACCESSIBILITY_SCREENSHOT_SDK = AccessibilityCapturePolicy.MIN_ONE_TAP_SCREENSHOT_SDK

    fun resolve(
        accessibilityServiceRunning: Boolean,
        sdkInt: Int,
        forceMediaStore: Boolean = false,
        preference: OneTapCapturePreference = OneTapCapturePreference.FOLLOW_SYSTEM
    ): ScreenshotCaptureRoute {
        if (forceMediaStore) return ScreenshotCaptureRoute.MEDIA_STORE_FALLBACK
        return if (
            AccessibilityCapturePolicy.isEffectiveOneTapReady(
                sdkInt = sdkInt,
                serviceRunning = accessibilityServiceRunning,
                preference = preference
            )
        ) {
            ScreenshotCaptureRoute.ONE_TAP_ACCESSIBILITY
        } else {
            ScreenshotCaptureRoute.MEDIA_STORE_FALLBACK
        }
    }
}

data class CachedFrame<T>(
    val value: T,
    val capturedAtMs: Long,
    val generation: Long
)

/**
 * Pure-Kotlin thread-safe single-slot in-memory cache with deterministic disposal
 * whenever overwritten or cleared (e.g. privacy clear / persona switch / service destroy).
 */
class SingleSlotFrameCache<T>(
    private val isValid: (T) -> Boolean = { true },
    private val dispose: (T) -> Unit = {}
) {
    private var current: CachedFrame<T>? = null
    private var generationCounter: Long = 0L

    @Synchronized
    fun put(value: T, capturedAtMs: Long = System.currentTimeMillis()): CachedFrame<T> {
        val old = current
        current = null
        if (old != null && old.value !== value) {
            dispose(old.value)
        }
        generationCounter += 1L
        val frame = CachedFrame(value = value, capturedAtMs = capturedAtMs, generation = generationCounter)
        current = frame
        return frame
    }

    @Synchronized
    fun peek(): CachedFrame<T>? {
        val frame = current ?: return null
        if (!isValid(frame.value)) {
            current = null
            return null
        }
        return frame
    }

    @Synchronized
    fun hasValidFrame(): Boolean = peek() != null

    @Synchronized
    fun clear() {
        val old = current
        current = null
        if (old != null) {
            dispose(old.value)
        }
    }
}

/**
 * Process-local single-slot in-memory Bitmap cache for one-tap screenshots.
 * Never persisted to disk or gallery; recycled immediately on overwrite, privacy clear, or persona switch.
 */
object InMemoryScreenshotCache {
    private val slot = SingleSlotFrameCache<Bitmap>(
        isValid = { bmp -> !bmp.isRecycled },
        dispose = { bmp -> if (!bmp.isRecycled) bmp.recycle() }
    )

    fun put(bitmap: Bitmap, capturedAtMs: Long = System.currentTimeMillis()): CachedFrame<Bitmap> {
        return slot.put(bitmap, capturedAtMs)
    }

    /**
     * Returns an independent defensive copy of the cached bitmap so background OCR/VL workers
     * can NEVER crash with recycled-bitmap exceptions if clear()/put() runs concurrently.
     * Caller owns and must recycle the returned copy's bitmap.
     */
    @Synchronized
    fun borrowSnapshot(): CachedFrame<Bitmap>? {
        val frame = slot.peek() ?: return null
        val bmp = frame.value
        if (bmp.isRecycled) return null
        val cfg = bmp.config ?: Bitmap.Config.ARGB_8888
        val copy = try {
            bmp.copy(cfg, false)
        } catch (_: Exception) {
            null
        } ?: return null
        return frame.copy(value = copy)
    }

    fun peek(): CachedFrame<Bitmap>? = slot.peek()

    fun hasValidBitmap(): Boolean = slot.hasValidFrame()

    fun clear() = slot.clear()
}
