package com.cuekey.keyboard.capture

import com.cuekey.keyboard.core.AppBackupBundle
import com.cuekey.keyboard.core.LocalBackupCodec
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.OneTapCapturePreference
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.SelfProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V240AccessibilityCapturePolicyTest {

    @Test
    fun defaultConfig_startsWithAccessibilityOffAndMediaStoreFallbackUntilUserEnablesOsService() {
        val defaultConfig = AiConfig()
        assertEquals(OneTapCapturePreference.FOLLOW_SYSTEM, defaultConfig.oneTapCapturePreference)

        val status = AccessibilityCapturePolicy.resolveStatus(
            sdkInt = 35,
            systemSettingEnabled = false,
            serviceRunning = false,
            preference = defaultConfig.oneTapCapturePreference
        )
        assertEquals(AccessibilityCaptureStatus.DISABLED, status)
        assertEquals(
            ScreenshotCaptureRoute.MEDIA_STORE_FALLBACK,
            ScreenshotRouteResolver.resolve(
                accessibilityServiceRunning = false,
                sdkInt = 35,
                preference = defaultConfig.oneTapCapturePreference
            )
        )
    }

    @Test
    fun resolveStatus_andRoute_respectAllFiveStatesAndUserPauseOverride() {
        // 1. Android 10 (API 29) -> UNSUPPORTED_OS regardless of flags
        assertEquals(
            AccessibilityCaptureStatus.UNSUPPORTED_OS,
            AccessibilityCapturePolicy.resolveStatus(
                sdkInt = 29,
                systemSettingEnabled = true,
                serviceRunning = true,
                preference = OneTapCapturePreference.FOLLOW_SYSTEM
            )
        )
        assertEquals(
            ScreenshotCaptureRoute.MEDIA_STORE_FALLBACK,
            ScreenshotRouteResolver.resolve(
                accessibilityServiceRunning = true,
                sdkInt = 29,
                preference = OneTapCapturePreference.FOLLOW_SYSTEM
            )
        )

        // 2. Active on Android 11+ (API 30) when OS service is bound & user opted in
        assertEquals(
            AccessibilityCaptureStatus.ACTIVE,
            AccessibilityCapturePolicy.resolveStatus(
                sdkInt = 30,
                systemSettingEnabled = true,
                serviceRunning = true,
                preference = OneTapCapturePreference.FOLLOW_SYSTEM
            )
        )
        assertEquals(
            ScreenshotCaptureRoute.ONE_TAP_ACCESSIBILITY,
            ScreenshotRouteResolver.resolve(
                accessibilityServiceRunning = true,
                sdkInt = 30,
                preference = OneTapCapturePreference.FOLLOW_SYSTEM
            )
        )

        // 3. Paused in app -> smooth fallback to MediaStore gallery even while OS service stays enabled
        assertEquals(
            AccessibilityCaptureStatus.PAUSED_IN_APP,
            AccessibilityCapturePolicy.resolveStatus(
                sdkInt = 35,
                systemSettingEnabled = true,
                serviceRunning = true,
                preference = OneTapCapturePreference.DISABLED_BY_USER
            )
        )
        assertEquals(
            ScreenshotCaptureRoute.MEDIA_STORE_FALLBACK,
            ScreenshotRouteResolver.resolve(
                accessibilityServiceRunning = true,
                sdkInt = 35,
                preference = OneTapCapturePreference.DISABLED_BY_USER
            )
        )

        // 4. Listed in Settings.Secure but service instance disconnected -> SERVICE_DISCONNECTED + MediaStore fallback
        assertEquals(
            AccessibilityCaptureStatus.SERVICE_DISCONNECTED,
            AccessibilityCapturePolicy.resolveStatus(
                sdkInt = 35,
                systemSettingEnabled = true,
                serviceRunning = false,
                preference = OneTapCapturePreference.FOLLOW_SYSTEM
            )
        )
        assertEquals(
            ScreenshotCaptureRoute.MEDIA_STORE_FALLBACK,
            ScreenshotRouteResolver.resolve(
                accessibilityServiceRunning = false,
                sdkInt = 35,
                preference = OneTapCapturePreference.FOLLOW_SYSTEM
            )
        )

        // 5. Explicit forceMediaStore overrides ACTIVE
        assertEquals(
            ScreenshotCaptureRoute.MEDIA_STORE_FALLBACK,
            ScreenshotRouteResolver.resolve(
                accessibilityServiceRunning = true,
                sdkInt = 35,
                forceMediaStore = true,
                preference = OneTapCapturePreference.FOLLOW_SYSTEM
            )
        )
    }

    @Test
    fun restrictedSettingsGuide_shownForApi33PlusSideloadedApksOnly() {
        // Android 12L (API 32) does not enforce sideloaded Restricted Settings
        assertFalse(AccessibilityCapturePolicy.shouldShowRestrictedSettingsGuide(32, null))
        assertFalse(
            AccessibilityCapturePolicy.shouldShowRestrictedSettingsGuide(
                32,
                "com.google.android.packageinstaller"
            )
        )

        // Android 13+ (API 33..37) sideloaded installers MUST show the guide
        val sideloadInstallers = listOf(
            null,
            "",
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.cuekey.keyboard",
            "com.tencent.mm",
            "com.android.shell"
        )
        for (installer in sideloadInstallers) {
            assertTrue(
                "Expected restricted guide for installer=$installer on API 33",
                AccessibilityCapturePolicy.shouldShowRestrictedSettingsGuide(33, installer)
            )
            assertTrue(
                "Expected restricted guide for installer=$installer on API 37",
                AccessibilityCapturePolicy.shouldShowRestrictedSettingsGuide(37, installer)
            )
        }

        // Google Play Store installs bypass sideload Restricted Settings
        assertFalse(
            AccessibilityCapturePolicy.shouldShowRestrictedSettingsGuide(
                35,
                AccessibilityCapturePolicy.PLAY_STORE_INSTALLER_PACKAGE
            )
        )
    }

    @Test
    fun errorMappingAndRetryPolicy_onlyRetriesIntervalTooShortOnce() {
        assertEquals(
            CaptureFailureReason.NO_ACCESSIBILITY_ACCESS,
            AccessibilityCapturePolicy.mapPlatformErrorCode(AccessibilityCapturePolicy.PLATFORM_ERROR_NO_ACCESSIBILITY_ACCESS)
        )
        assertEquals(
            CaptureFailureReason.INTERVAL_TOO_SHORT,
            AccessibilityCapturePolicy.mapPlatformErrorCode(AccessibilityCapturePolicy.PLATFORM_ERROR_INTERVAL_TIME_SHORT)
        )
        assertEquals(
            CaptureFailureReason.INVALID_DISPLAY,
            AccessibilityCapturePolicy.mapPlatformErrorCode(AccessibilityCapturePolicy.PLATFORM_ERROR_INVALID_DISPLAY)
        )
        assertEquals(
            CaptureFailureReason.SECURE_WINDOW,
            AccessibilityCapturePolicy.mapPlatformErrorCode(AccessibilityCapturePolicy.PLATFORM_ERROR_SECURE_WINDOW)
        )
        assertEquals(
            CaptureFailureReason.UNKNOWN,
            AccessibilityCapturePolicy.mapPlatformErrorCode(AccessibilityCapturePolicy.PLATFORM_ERROR_INTERNAL)
        )
        assertEquals(
            CaptureFailureReason.UNKNOWN,
            AccessibilityCapturePolicy.mapPlatformErrorCode(99)
        )

        // Interval-too-short retries once (attempt 0 -> true, attempt 1 -> false)
        assertTrue(AccessibilityCapturePolicy.shouldRetryAfterFailure(CaptureFailureReason.INTERVAL_TOO_SHORT, 0))
        assertFalse(AccessibilityCapturePolicy.shouldRetryAfterFailure(CaptureFailureReason.INTERVAL_TOO_SHORT, 1))

        // Non-interval failures never retry
        assertFalse(AccessibilityCapturePolicy.shouldRetryAfterFailure(CaptureFailureReason.SECURE_WINDOW, 0))
        assertFalse(AccessibilityCapturePolicy.shouldRetryAfterFailure(CaptureFailureReason.NO_ACCESSIBILITY_ACCESS, 0))
        assertFalse(AccessibilityCapturePolicy.shouldRetryAfterFailure(CaptureFailureReason.INVALID_DISPLAY, 0))
        assertFalse(AccessibilityCapturePolicy.shouldRetryAfterFailure(CaptureFailureReason.TIMEOUT, 0))
    }

    @Test
    fun backupCodec_preservesOneTapPreferenceAndBackwardsCompatDefaults() {
        val personas = PersonaProfile.defaults()
        val packs = BuiltInScenarioPacks.all()
        val pausedBundle = AppBackupBundle(
            config = AiConfig(oneTapCapturePreference = OneTapCapturePreference.DISABLED_BY_USER),
            selfProfile = SelfProfile(),
            personas = personas,
            activePersonaId = personas.first().id,
            scenarioPacks = packs,
            activeScenarioPackId = packs.first().id
        )
        val exported = LocalBackupCodec.exportToJson(pausedBundle)
        val restored = LocalBackupCodec.parseFromJson(exported).getOrThrow()
        assertEquals(OneTapCapturePreference.DISABLED_BY_USER, restored.config.oneTapCapturePreference)

        // Simulate legacy v2.3.2 backup JSON missing oneTapCapturePreference field
        val legacyJson = exported.replace(Regex("""\s*"oneTapCapturePreference"\s*:\s*"[^"]+",?"""), "")
        assertFalse(legacyJson.contains("oneTapCapturePreference"))
        val restoredLegacy = LocalBackupCodec.parseFromJson(legacyJson).getOrThrow()
        assertEquals(OneTapCapturePreference.FOLLOW_SYSTEM, restoredLegacy.config.oneTapCapturePreference)
    }
}
