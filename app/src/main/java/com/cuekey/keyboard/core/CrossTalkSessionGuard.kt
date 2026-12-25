package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.PersonaProfile
import kotlin.math.roundToInt

enum class CrossTalkResetReason {
    NONE,
    HOST_APP_CHANGED,
    PERSONA_MANUALLY_SWITCHED,
    OCR_AUTO_SWITCHED_PERSONA,
    OCR_UNBOUND_TO_GENERIC
}

/**
 * Tracks active host app package, active persona ID, and unmatched OCR contact header to
 * deterministically prevent cross-talk (stale "+追加" clipboard queue or residual judge context
 * leaking into another chat or another person).
 */
class CrossTalkSessionGuard {
    var lastHostPackage: String = ""
        private set
    var lastPersonaId: String = ""
        private set
    var lastUnmatchedContactKey: String = ""
        private set

    fun onHostPackageObserved(packageName: String): CrossTalkResetReason {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return CrossTalkResetReason.NONE
        val prev = lastHostPackage
        lastHostPackage = pkg
        return if (prev.isNotEmpty() && prev != pkg) {
            lastUnmatchedContactKey = ""
            CrossTalkResetReason.HOST_APP_CHANGED
        } else {
            CrossTalkResetReason.NONE
        }
    }

    fun onPersonaActivated(
        newPersonaId: String,
        fromOcrAutoSwitch: Boolean
    ): CrossTalkResetReason {
        val id = newPersonaId.trim()
        if (id.isEmpty()) return CrossTalkResetReason.NONE
        val prev = lastPersonaId
        lastPersonaId = id
        if (id != PersonaProfile.GENERIC_ID) {
            lastUnmatchedContactKey = ""
        }
        if (prev.isEmpty() || prev == id) return CrossTalkResetReason.NONE
        return when {
            fromOcrAutoSwitch && id == PersonaProfile.GENERIC_ID ->
                CrossTalkResetReason.OCR_UNBOUND_TO_GENERIC
            fromOcrAutoSwitch ->
                CrossTalkResetReason.OCR_AUTO_SWITCHED_PERSONA
            else ->
                CrossTalkResetReason.PERSONA_MANUALLY_SWITCHED
        }
    }

    /**
     * Records an OCR-detected contact header that did not match any saved persona.
     * Triggers [CrossTalkResetReason.OCR_UNBOUND_TO_GENERIC] when unbinding from a previously bound
     * persona OR when switching from one unmatched stranger to a different unmatched stranger.
     */
    fun onOcrUnmatchedContactObserved(detectedName: String): CrossTalkResetReason {
        val key = ContactPersonaMatcher.normalizeKey(detectedName)
        if (key.isEmpty()) return CrossTalkResetReason.NONE

        val prevPersona = lastPersonaId
        val prevUnmatched = lastUnmatchedContactKey
        lastPersonaId = PersonaProfile.GENERIC_ID
        lastUnmatchedContactKey = key

        return when {
            prevPersona.isNotEmpty() && prevPersona != PersonaProfile.GENERIC_ID ->
                CrossTalkResetReason.OCR_UNBOUND_TO_GENERIC
            prevUnmatched.isNotEmpty() && prevUnmatched != key ->
                CrossTalkResetReason.OCR_UNBOUND_TO_GENERIC
            else ->
                CrossTalkResetReason.NONE
        }
    }

    fun syncInitialPersona(personaId: String) {
        if (lastPersonaId.isEmpty() && personaId.isNotBlank()) {
            lastPersonaId = personaId.trim()
        }
    }
}

/**
 * Pure-Kotlin helper computing dynamic IME panel height in pixels from screen height percentage.
 */
object KeyboardHeightCalculator {

    fun computeHeightPx(
        screenHeightPx: Int,
        heightPercent: Int,
        minHeightPx: Int
    ): Int {
        val clampedPercent = AiConfig.clampKeyboardHeightPercent(heightPercent)
        val rawPx = (screenHeightPx * (clampedPercent / 100f)).roundToInt()
        val maxAllowedPx = (screenHeightPx * (AiConfig.MAX_KEYBOARD_HEIGHT_PERCENT / 100f)).roundToInt()
            .coerceAtLeast(minHeightPx)
        return rawPx.coerceIn(minHeightPx, maxAllowedPx)
    }

    fun presetLabel(heightPercent: Int): String {
        val clamped = AiConfig.clampKeyboardHeightPercent(heightPercent)
        return when (clamped) {
            AiConfig.COMPACT_KEYBOARD_HEIGHT_PERCENT -> "紧凑"
            AiConfig.DEFAULT_KEYBOARD_HEIGHT_PERCENT -> "标准"
            AiConfig.SPACIOUS_KEYBOARD_HEIGHT_PERCENT -> "舒展"
            else -> "自定义"
        }
    }
}
