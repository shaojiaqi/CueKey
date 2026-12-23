package com.aireply.keyboard.core

import com.aireply.keyboard.model.AiConfig
import kotlin.math.roundToInt

enum class CrossTalkResetReason {
    NONE,
    HOST_APP_CHANGED,
    PERSONA_MANUALLY_SWITCHED,
    OCR_AUTO_SWITCHED_PERSONA
}

/**
 * Tracks active host app package and active persona ID to deterministically prevent
 * cross-talk (stale "+追加" clipboard queue or residual judge context leaking into another chat).
 */
class CrossTalkSessionGuard {
    var lastHostPackage: String = ""
        private set
    var lastPersonaId: String = ""
        private set

    fun onHostPackageObserved(packageName: String): CrossTalkResetReason {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return CrossTalkResetReason.NONE
        val prev = lastHostPackage
        lastHostPackage = pkg
        return if (prev.isNotEmpty() && prev != pkg) {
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
        if (prev.isEmpty() || prev == id) return CrossTalkResetReason.NONE
        return if (fromOcrAutoSwitch) {
            CrossTalkResetReason.OCR_AUTO_SWITCHED_PERSONA
        } else {
            CrossTalkResetReason.PERSONA_MANUALLY_SWITCHED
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
