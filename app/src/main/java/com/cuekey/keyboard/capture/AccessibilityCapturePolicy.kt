package com.cuekey.keyboard.capture

import com.cuekey.keyboard.model.OneTapCapturePreference

enum class AccessibilityCaptureStatus {
    /** Android 10 (API 29) and below do not support AccessibilityService.takeScreenshot(). */
    UNSUPPORTED_OS,
    /** Default state: AccessibilityService is not enabled in Android system settings. */
    DISABLED,
    /** System AccessibilityService is enabled, but user paused One-Tap Capture inside CueKey settings. */
    PAUSED_IN_APP,
    /** Listed in system settings, but OS has not bound / disconnected the service instance. */
    SERVICE_DISCONNECTED,
    /** Ready: Android 11+, service bound, and user opted in. */
    ACTIVE
}

enum class CaptureFailureReason {
    UNSUPPORTED_OS,
    SERVICE_NOT_RUNNING,
    ALREADY_IN_FLIGHT,
    TIMEOUT,
    INTERVAL_TOO_SHORT,
    NO_ACCESSIBILITY_ACCESS,
    INVALID_DISPLAY,
    SECURE_WINDOW,
    BUFFER_ERROR,
    UNKNOWN
}

class AccessibilityCaptureException(
    val reason: CaptureFailureReason,
    val rawErrorCode: Int? = null,
    override val message: String
) : IllegalStateException(message)

/**
 * Pure-Kotlin state & policy rules for Android 11+ AccessibilityService.takeScreenshot()
 * and Android 13+ sideloaded APK Restricted Settings guidance (JVM-testable).
 */
object AccessibilityCapturePolicy {
    const val MIN_ONE_TAP_SCREENSHOT_SDK = 30
    const val RESTRICTED_SETTINGS_MIN_SDK = 33
    const val PLAY_STORE_INSTALLER_PACKAGE = "com.android.vending"
    const val INTERVAL_RETRY_DELAY_MS = 750L
    const val MAX_INTERVAL_RETRIES = 1

    // Mirror Android AccessibilityService.ERROR_TAKE_SCREENSHOT_* integer values so JVM tests
    // can validate mapping without Android runtime stubs.
    const val PLATFORM_ERROR_INTERNAL = 1
    const val PLATFORM_ERROR_NO_ACCESSIBILITY_ACCESS = 2
    const val PLATFORM_ERROR_INTERVAL_TIME_SHORT = 3
    const val PLATFORM_ERROR_INVALID_DISPLAY = 4
    const val PLATFORM_ERROR_INVALID_WINDOW = 5
    const val PLATFORM_ERROR_SECURE_WINDOW = 6

    fun resolveStatus(
        sdkInt: Int,
        systemSettingEnabled: Boolean,
        serviceRunning: Boolean,
        preference: OneTapCapturePreference
    ): AccessibilityCaptureStatus {
        if (sdkInt < MIN_ONE_TAP_SCREENSHOT_SDK) {
            return AccessibilityCaptureStatus.UNSUPPORTED_OS
        }
        val osEnabled = systemSettingEnabled || serviceRunning
        if (!osEnabled) {
            return AccessibilityCaptureStatus.DISABLED
        }
        if (preference == OneTapCapturePreference.DISABLED_BY_USER) {
            return AccessibilityCaptureStatus.PAUSED_IN_APP
        }
        return if (serviceRunning) {
            AccessibilityCaptureStatus.ACTIVE
        } else {
            AccessibilityCaptureStatus.SERVICE_DISCONNECTED
        }
    }

    fun isEffectiveOneTapReady(
        sdkInt: Int,
        serviceRunning: Boolean,
        preference: OneTapCapturePreference
    ): Boolean {
        return sdkInt >= MIN_ONE_TAP_SCREENSHOT_SDK &&
            serviceRunning &&
            preference == OneTapCapturePreference.FOLLOW_SYSTEM
    }

    /**
     * Sideloaded APKs (direct GitHub APK, browser, file manager, in-app updater, ADB, etc.)
     * have null or non-Play installer packages and hit Android 13+ Restricted Settings when
     * enabling AccessibilityService.
     */
    fun isLikelySideloadedInstaller(installerPackageName: String?): Boolean {
        val clean = installerPackageName?.trim().orEmpty()
        return !clean.equals(PLAY_STORE_INSTALLER_PACKAGE, ignoreCase = true)
    }

    fun shouldShowRestrictedSettingsGuide(
        sdkInt: Int,
        installerPackageName: String?
    ): Boolean {
        return sdkInt >= RESTRICTED_SETTINGS_MIN_SDK &&
            isLikelySideloadedInstaller(installerPackageName)
    }

    fun mapPlatformErrorCode(errorCode: Int): CaptureFailureReason {
        return when (errorCode) {
            PLATFORM_ERROR_NO_ACCESSIBILITY_ACCESS -> CaptureFailureReason.NO_ACCESSIBILITY_ACCESS
            PLATFORM_ERROR_INTERVAL_TIME_SHORT -> CaptureFailureReason.INTERVAL_TOO_SHORT
            PLATFORM_ERROR_INVALID_DISPLAY -> CaptureFailureReason.INVALID_DISPLAY
            PLATFORM_ERROR_SECURE_WINDOW -> CaptureFailureReason.SECURE_WINDOW
            else -> CaptureFailureReason.UNKNOWN
        }
    }

    fun shouldRetryAfterFailure(
        reason: CaptureFailureReason,
        attemptIndex: Int,
        maxRetries: Int = MAX_INTERVAL_RETRIES
    ): Boolean {
        return reason == CaptureFailureReason.INTERVAL_TOO_SHORT && attemptIndex < maxRetries
    }
}
