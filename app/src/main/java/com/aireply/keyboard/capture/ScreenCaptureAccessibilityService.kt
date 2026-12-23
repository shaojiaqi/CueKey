package com.aireply.keyboard.capture

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * Restrained optional AccessibilityService used STRICTLY for Android 11+ (API 30+)
 * on-demand in-memory `takeScreenshot()` when the user explicitly taps "一键截屏".
 *
 * Security & privacy invariants:
 * - `canRetrieveWindowContent="false"`: never reads third-party view hierarchies or text.
 * - `onAccessibilityEvent` is a complete no-op.
 * - Never performs automated clicks, gestures, or message sends.
 * - Captured Bitmaps stay strictly in memory (never written to MediaStore or disk).
 */
class ScreenCaptureAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally empty: never inspects window content or third-party events.
    }

    override fun onInterrupt() {
        // No continuous feedback or automation.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (activeInstance === this) {
            activeInstance = null
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    companion object {
        private const val DEFAULT_CAPTURE_TIMEOUT_MS = 3_000L
        private const val MAX_BITMAP_DIMENSION = 1440

        @Volatile
        private var activeInstance: ScreenCaptureAccessibilityService? = null

        private val captureInFlight = AtomicBoolean(false)

        fun isEnabled(): Boolean {
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && activeInstance != null
        }

        fun isEnabledInSystemSettings(context: Context): Boolean {
            if (isEnabled()) return true
            val enabledRaw = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            if (enabledRaw.isBlank()) return false
            val expected = ComponentName(context, ScreenCaptureAccessibilityService::class.java)
            val fullName = expected.flattenToString()
            val shortName = expected.flattenToShortString()
            return enabledRaw.split(':').any { token ->
                token.equals(fullName, ignoreCase = true) ||
                    token.equals(shortName, ignoreCase = true)
            }
        }

        /**
         * Takes a single in-memory screenshot on API 30+ with re-entrancy guard,
         * immediate HardwareBuffer closure, software ARGB_8888 conversion, and timeout protection.
         */
        suspend fun captureScreenBitmap(timeoutMs: Long = DEFAULT_CAPTURE_TIMEOUT_MS): Result<Bitmap> {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                return Result.failure(
                    UnsupportedOperationException("一键内存截屏需要 Android 11 及以上系统，已自动改用相册读图。")
                )
            }
            val service = activeInstance ?: return Result.failure(
                IllegalStateException("一键截屏无障碍服务未开启，请先在主 App「引导」页开启。")
            )
            if (!captureInFlight.compareAndSet(false, true)) {
                return Result.failure(IllegalStateException("正在截屏中，请稍候片刻。"))
            }

            return try {
                withTimeout(timeoutMs) {
                    suspendCancellableCoroutine<Result<Bitmap>> { cont ->
                        service.takeScreenshot(
                            Display.DEFAULT_DISPLAY,
                            service.mainExecutor,
                            object : TakeScreenshotCallback {
                                override fun onSuccess(screenshot: ScreenshotResult) {
                                    val converted = convertScreenshotToSoftwareBitmap(screenshot)
                                    if (!cont.isActive) {
                                        converted.getOrNull()?.let { bmp ->
                                            if (!bmp.isRecycled) bmp.recycle()
                                        }
                                        return
                                    }
                                    cont.resume(converted)
                                }

                                override fun onFailure(errorCode: Int) {
                                    if (!cont.isActive) return
                                    cont.resume(Result.failure(IllegalStateException(mapErrorCode(errorCode))))
                                }
                            }
                        )
                    }
                }
            } catch (_: TimeoutCancellationException) {
                Result.failure(IllegalStateException("一键内存截屏超时（超过 3 秒），请重试。"))
            } catch (e: Exception) {
                Result.failure(IllegalStateException(e.message ?: "一键内存截屏失败，请重试。"))
            } finally {
                captureInFlight.set(false)
            }
        }

        private fun convertScreenshotToSoftwareBitmap(screenshot: ScreenshotResult): Result<Bitmap> {
            val buffer = screenshot.hardwareBuffer
            val colorSpace = screenshot.colorSpace
            return try {
                val hwBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace)
                    ?: return Result.failure(IllegalStateException("无法解析系统截屏缓冲区，请重试。"))
                val softwareBitmap = try {
                    hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                } finally {
                    if (!hwBitmap.isRecycled) hwBitmap.recycle()
                }
                if (softwareBitmap == null) {
                    return Result.failure(IllegalStateException("系统截屏转换内存位图失败，请重试。"))
                }
                Result.success(downscaleIfNeeded(softwareBitmap, MAX_BITMAP_DIMENSION))
            } catch (e: Exception) {
                Result.failure(IllegalStateException("截屏图像处理失败：${e.message ?: "未知错误"}"))
            } finally {
                try {
                    buffer.close()
                } catch (_: Exception) {
                }
            }
        }

        private fun downscaleIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
            val maxSide = max(bitmap.width, bitmap.height)
            if (maxSide <= maxDimension) return bitmap
            val scale = maxDimension.toFloat() / maxSide.toFloat()
            val targetW = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val targetH = (bitmap.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
            if (scaled !== bitmap && !bitmap.isRecycled) {
                bitmap.recycle()
            }
            return scaled
        }

        private fun mapErrorCode(errorCode: Int): String {
            return when (errorCode) {
                ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                    "两次一键截屏间隔过短，请等待 1 秒后再试。"
                ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                    "无障碍截屏权限未生效，请到系统无障碍设置重新开启。"
                ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY ->
                    "当前屏幕不可截屏，请回到聊天界面后重试。"
                ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                    "当前页面受系统隐私保护禁止截屏，可改用「读剪贴板」。"
                else ->
                    "系统一键截屏暂时不可用（错误码 $errorCode），请稍后重试。"
            }
        }
    }
}
