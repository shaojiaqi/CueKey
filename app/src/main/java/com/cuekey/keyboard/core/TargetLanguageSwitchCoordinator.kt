package com.cuekey.keyboard.core

sealed class TargetLanguageSwitchAction {
    data class CancelAndRestartScreenshot(
        val forceCloudVl: Boolean,
        val reuseInMemory: Boolean
    ) : TargetLanguageSwitchAction()

    data class CancelAndRestartVoicePolish(
        val spokenText: String
    ) : TargetLanguageSwitchAction()

    data object RerunLastContext : TargetLanguageSwitchAction()
    data object CancelInFlightOnly : TargetLanguageSwitchAction()
    data object NoOp : TargetLanguageSwitchAction()
}

/**
 * Pure-Kotlin coordinator that eliminates race conditions when the user taps the top-bar
 * target language button (`btnTargetLang`) while an OCR / Cloud VL / Judge / Voice-Polish
 * coroutine is still in flight.
 */
class TargetLanguageSwitchCoordinator {

    private var generation: Long = 0L
    private var inFlightActive: Boolean = false
    private var inFlightScreenshotForceVl: Boolean? = null
    private var inFlightVoicePolishSpoken: String? = null

    fun beginScreenshotRequest(forceCloudVl: Boolean): Long {
        generation++
        inFlightActive = true
        inFlightScreenshotForceVl = forceCloudVl
        inFlightVoicePolishSpoken = null
        return generation
    }

    fun beginVoicePolishRequest(spokenText: String): Long {
        generation++
        inFlightActive = true
        inFlightScreenshotForceVl = null
        inFlightVoicePolishSpoken = spokenText
        return generation
    }

    fun beginGeneralRequest(): Long {
        generation++
        inFlightActive = true
        inFlightScreenshotForceVl = null
        inFlightVoicePolishSpoken = null
        return generation
    }

    fun isCurrent(token: Long): Boolean = token == generation

    fun finishRequest(token: Long) {
        if (token == generation) {
            inFlightActive = false
            inFlightScreenshotForceVl = null
            inFlightVoicePolishSpoken = null
        }
    }

    fun invalidate() {
        generation++
        inFlightActive = false
        inFlightScreenshotForceVl = null
        inFlightVoicePolishSpoken = null
    }

    fun onTargetLanguageSwitched(
        inResultPanel: Boolean,
        hasLastContext: Boolean,
        hasInMemoryScreenshot: Boolean
    ): TargetLanguageSwitchAction {
        val screenshotForceVl = if (inFlightActive) inFlightScreenshotForceVl else null
        val voiceSpoken = if (inFlightActive) inFlightVoicePolishSpoken else null
        val wasInFlight = inFlightActive

        // Always bump generation first so any superseded coroutine cannot commit stale UI
        invalidate()

        return when {
            screenshotForceVl != null -> TargetLanguageSwitchAction.CancelAndRestartScreenshot(
                forceCloudVl = screenshotForceVl,
                reuseInMemory = hasInMemoryScreenshot
            )
            !voiceSpoken.isNullOrBlank() -> TargetLanguageSwitchAction.CancelAndRestartVoicePolish(
                spokenText = voiceSpoken
            )
            inResultPanel && hasLastContext -> TargetLanguageSwitchAction.RerunLastContext
            wasInFlight -> TargetLanguageSwitchAction.CancelInFlightOnly
            else -> TargetLanguageSwitchAction.NoOp
        }
    }
}
