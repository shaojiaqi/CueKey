package com.aireply.keyboard.core

import com.aireply.keyboard.model.AiConfig
import com.aireply.keyboard.model.BuiltInScenarioPacks
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.SelfProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V151UxAndGuardTest {

    @Test
    fun crossTalkSessionGuard_triggersResetOnHostChangeManualSwitchAndOcrSwitch() {
        val guard = CrossTalkSessionGuard()
        val buffer = ClipboardContextBuffer(maxTurns = 5)
        guard.syncInitialPersona("crush_linwan")

        // Initial host package should not trigger reset
        assertEquals(CrossTalkResetReason.NONE, guard.onHostPackageObserved("com.tencent.mm"))
        buffer.append("上一轮连发消息1")
        buffer.append("上一轮连发消息2")
        assertEquals(2, buffer.count())

        // Same host package does not trigger reset
        assertEquals(CrossTalkResetReason.NONE, guard.onHostPackageObserved("com.tencent.mm"))

        // Switching to another foreground app triggers HOST_APP_CHANGED -> clear queue
        val hostReason = guard.onHostPackageObserved("com.ss.android.lark")
        assertEquals(CrossTalkResetReason.HOST_APP_CHANGED, hostReason)
        buffer.clear()
        assertEquals(0, buffer.count())

        // Manual persona switch triggers PERSONA_MANUALLY_SWITCHED
        buffer.append("同事的消息")
        assertEquals(
            CrossTalkResetReason.PERSONA_MANUALLY_SWITCHED,
            guard.onPersonaActivated("work_partner", fromOcrAutoSwitch = false)
        )
        buffer.clear()
        assertEquals(0, buffer.count())

        // Re-activating the same persona does NOT trigger reset
        assertEquals(
            CrossTalkResetReason.NONE,
            guard.onPersonaActivated("work_partner", fromOcrAutoSwitch = true)
        )

        // Offline OCR recognizing a different contact triggers OCR_AUTO_SWITCHED_PERSONA
        buffer.append("残留剪贴板")
        assertEquals(
            CrossTalkResetReason.OCR_AUTO_SWITCHED_PERSONA,
            guard.onPersonaActivated("crush_linwan", fromOcrAutoSwitch = true)
        )
        buffer.clear()
        assertEquals(0, buffer.count())
    }

    @Test
    fun keyboardHeightCalculator_clampsPercentAndComputesExpectedHeights() {
        assertEquals(46, AiConfig().normalizedKeyboardHeightPercent())
        assertEquals(32, AiConfig.clampKeyboardHeightPercent(10))
        assertEquals(62, AiConfig.clampKeyboardHeightPercent(95))
        assertEquals(38, AiConfig.clampKeyboardHeightPercent(38))

        assertEquals("紧凑", KeyboardHeightCalculator.presetLabel(38))
        assertEquals("标准", KeyboardHeightCalculator.presetLabel(46))
        assertEquals("舒展", KeyboardHeightCalculator.presetLabel(56))
        assertEquals("自定义", KeyboardHeightCalculator.presetLabel(43))

        // Pixel 8 portrait height = 2400px
        val compactPx = KeyboardHeightCalculator.computeHeightPx(2400, 38, 700)
        val standardPx = KeyboardHeightCalculator.computeHeightPx(2400, 46, 700)
        val spaciousPx = KeyboardHeightCalculator.computeHeightPx(2400, 56, 700)
        assertEquals(912, compactPx)
        assertEquals(1104, standardPx)
        assertEquals(1344, spaciousPx)
        assertTrue(compactPx < standardPx && standardPx < spaciousPx)
    }

    @Test
    fun localBackupCodec_roundTripsKeyboardHeightAndSupportsLegacyBackups() {
        val bundle = AppBackupBundle(
            config = AiConfig(keyboardHeightPercent = 56),
            selfProfile = SelfProfile(facts = "常驻杭州", strictNoFabrication = true),
            personas = PersonaProfile.defaults(),
            activePersonaId = "crush_linwan",
            scenarioPacks = BuiltInScenarioPacks.all(),
            activeScenarioPackId = BuiltInScenarioPacks.ID_DATING
        )

        val exported = LocalBackupCodec.exportToJson(bundle)
        assertTrue(exported.contains("\"keyboardHeightPercent\": 56"))
        val restored = LocalBackupCodec.parseFromJson(exported).getOrThrow()
        assertEquals(56, restored.config.keyboardHeightPercent)

        // Legacy backup JSON without keyboardHeightPercent falls back cleanly to 46%
        val legacyJson = exported.replace(Regex(",?\\s*\"keyboardHeightPercent\"\\s*:\\s*56"), "")
        val parsedLegacy = LocalBackupCodec.parseFromJson(legacyJson).getOrThrow()
        assertEquals(AiConfig.DEFAULT_KEYBOARD_HEIGHT_PERCENT, parsedLegacy.config.keyboardHeightPercent)

        // Out-of-range value is clamped into [32, 62]
        val outOfRangeJson = exported.replace("\"keyboardHeightPercent\": 56", "\"keyboardHeightPercent\": 90")
        val parsedClamped = LocalBackupCodec.parseFromJson(outOfRangeJson).getOrThrow()
        assertEquals(AiConfig.MAX_KEYBOARD_HEIGHT_PERCENT, parsedClamped.config.keyboardHeightPercent)
    }
}
