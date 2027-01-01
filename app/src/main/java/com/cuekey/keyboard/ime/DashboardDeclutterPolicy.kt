package com.cuekey.keyboard.ime

/**
 * On-demand top-bar safety/target capsule state.
 * Keeps the default cockpit header uncluttered while ensuring cross-talk alerts and
 * bound social/scenario target switches always surface explicitly without opening Tools.
 */
enum class HeaderSafetyCapsuleKind {
    NONE,
    CROSS_TALK_ALERT,
    SOCIAL_TARGET_SWITCH
}

/**
 * Snapshot of IME state inputs driving the CUEKEY-1 "Car Dashboard 3 Physical Keys"
 * first-screen declutter policy.
 */
data class DashboardVisibilityInput(
    val isReplyMode: Boolean,
    val isResultState: Boolean,
    val isNumericPadActive: Boolean = false,
    val toolsDrawerExpanded: Boolean = false,
    val coEditExpanded: Boolean = false,
    val hasCandidates: Boolean = false,
    val isResultBlockedByOverlay: Boolean = false,
    val hasRewriteBanner: Boolean = false,
    val hasActiveCrossTalkAlert: Boolean = false,
    val isBoundSocialOrScenarioApp: Boolean = false,
    val hasAppAutoSwitchedScenario: Boolean = false,
    val hasUnmatchedOcrContact: Boolean = false,
    val hasVlFallbackAvailable: Boolean = false,
    val hasClipboardQueue: Boolean = false,
    val isVoicePolishMode: Boolean = false,
    val isNonAutoTargetLanguage: Boolean = false
)

/**
 * Deterministic visibility outputs applied by [AiReplyInputMethodService].
 */
data class DashboardVisibilitySpec(
    val showToolsToggleButton: Boolean,
    val showToolsDrawer: Boolean,
    val showToolsContextRow: Boolean,
    val headerSafetyCapsuleKind: HeaderSafetyCapsuleKind,
    val showCandidateRewriteAction: Boolean,
    val showResultCoEditTool: Boolean,
    val showResultRewriteTool: Boolean,
    val showToolsVlSwitch: Boolean,
    val showToolsPrivacyClear: Boolean,
    val showToolsIdleAssistActions: Boolean,
    val showQuickCreatePersonaOnDemand: Boolean,
    val showToolsBadgeIndicator: Boolean
)

/**
 * Pure-Kotlin state machine policy implementing the CUEKEY-1 "Car Dashboard" declutter principle:
 * - First screen keeps only the 3 high-frequency deterministic physical actions prominent:
 *   (1) One-tap Screen Read / Auto-Analyze, (2) Hold-to-Talk Voice Input, (3) One-tap Candidate Commit.
 * - Low-frequency / advanced controls (scenario/persona picker, target language, Direct/Polish switch,
 *   Co-Edit / Rewrite, Cloud VL switch, Clipboard / Draft / Icebreaker, Privacy Clear, Hide Keyboard)
 *   live in the collapsible Tools drawer (collapsed by default).
 * - Safety guards (cross-talk alert, bound social/scenario switch capsule, unmatched contact profile
 *   prompt) always surface on demand without losing any protection.
 */
object DashboardDeclutterPolicy {

    fun resolve(input: DashboardVisibilityInput): DashboardVisibilitySpec {
        val inReplyActive = input.isReplyMode && !input.isNumericPadActive
        val showToolsToggleButton = !input.isNumericPadActive
        val showToolsDrawer = input.toolsDrawerExpanded && !input.isNumericPadActive

        val safetyCapsuleKind = when {
            !inReplyActive -> HeaderSafetyCapsuleKind.NONE
            input.hasActiveCrossTalkAlert || input.hasUnmatchedOcrContact ->
                HeaderSafetyCapsuleKind.CROSS_TALK_ALERT
            input.hasAppAutoSwitchedScenario || input.isBoundSocialOrScenarioApp ->
                HeaderSafetyCapsuleKind.SOCIAL_TARGET_SWITCH
            else -> HeaderSafetyCapsuleKind.NONE
        }

        val showResultCandidateTools =
            inReplyActive && input.isResultState && input.hasCandidates && !input.isResultBlockedByOverlay
        val showCandidateRewriteAction =
            !input.isResultBlockedByOverlay &&
                (input.toolsDrawerExpanded || input.coEditExpanded || input.hasRewriteBanner)

        val showToolsVlSwitch = when {
            !inReplyActive -> false
            !input.isResultState -> true
            else -> input.hasVlFallbackAvailable
        }

        val showToolsBadgeIndicator = inReplyActive &&
            !input.toolsDrawerExpanded &&
            (input.coEditExpanded ||
                input.hasClipboardQueue ||
                input.isVoicePolishMode ||
                input.isNonAutoTargetLanguage)

        return DashboardVisibilitySpec(
            showToolsToggleButton = showToolsToggleButton,
            showToolsDrawer = showToolsDrawer,
            showToolsContextRow = inReplyActive,
            headerSafetyCapsuleKind = safetyCapsuleKind,
            showCandidateRewriteAction = showCandidateRewriteAction,
            showResultCoEditTool = showResultCandidateTools,
            showResultRewriteTool = showResultCandidateTools,
            showToolsVlSwitch = showToolsVlSwitch,
            showToolsPrivacyClear = inReplyActive,
            showToolsIdleAssistActions = inReplyActive,
            showQuickCreatePersonaOnDemand = inReplyActive && input.hasUnmatchedOcrContact,
            showToolsBadgeIndicator = showToolsBadgeIndicator
        )
    }
}
