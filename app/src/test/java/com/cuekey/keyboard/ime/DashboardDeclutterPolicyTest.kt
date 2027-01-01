package com.cuekey.keyboard.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class DashboardDeclutterPolicyTest {

    @Test
    fun idleDefaultFirstScreen_isCleanAndCollapsedWithZeroClutter() {
        val spec = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = false
            )
        )

        assertFalse(spec.showToolsDrawer)
        assertEquals(HeaderSafetyCapsuleKind.NONE, spec.headerSafetyCapsuleKind)
        assertFalse(spec.showCandidateRewriteAction)
        assertFalse(spec.showResultCoEditTool)
        assertFalse(spec.showResultRewriteTool)
        assertFalse(spec.showQuickCreatePersonaOnDemand)
        assertFalse(spec.showToolsBadgeIndicator)
        // Reachable inside Tools once expanded
        assertTrue(spec.showToolsContextRow)
        assertTrue(spec.showToolsVlSwitch)
        assertTrue(spec.showToolsPrivacyClear)
        assertTrue(spec.showToolsIdleAssistActions)
    }

    @Test
    fun resultDefaultFirstScreen_hidesPerCardRewriteUntilToolsOrCoEditExpanded() {
        val collapsed = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = true,
                hasCandidates = true,
                hasVlFallbackAvailable = true
            )
        )
        assertFalse(collapsed.showToolsDrawer)
        assertFalse(collapsed.showCandidateRewriteAction)
        assertTrue(collapsed.showResultCoEditTool)
        assertTrue(collapsed.showResultRewriteTool)
        assertTrue(collapsed.showToolsVlSwitch)

        val toolsOpen = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = true,
                toolsDrawerExpanded = true,
                hasCandidates = true,
                hasVlFallbackAvailable = false
            )
        )
        assertTrue(toolsOpen.showToolsDrawer)
        assertTrue(toolsOpen.showCandidateRewriteAction)
        assertFalse(toolsOpen.showToolsVlSwitch)

        val coEditOpen = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = true,
                coEditExpanded = true,
                hasCandidates = true
            )
        )
        assertFalse(coEditOpen.showToolsDrawer)
        assertTrue(coEditOpen.showCandidateRewriteAction)
        assertTrue(coEditOpen.showToolsBadgeIndicator)

        val rewriteActive = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = true,
                hasCandidates = true,
                hasRewriteBanner = true
            )
        )
        assertTrue(rewriteActive.showCandidateRewriteAction)
    }

    @Test
    fun safetyGuards_surfaceOnDemandEvenWhenToolsCollapsed() {
        val crossTalk = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = false,
                hasActiveCrossTalkAlert = true,
                isBoundSocialOrScenarioApp = true
            )
        )
        assertFalse(crossTalk.showToolsDrawer)
        assertEquals(HeaderSafetyCapsuleKind.CROSS_TALK_ALERT, crossTalk.headerSafetyCapsuleKind)

        val unmatchedContact = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = true,
                hasUnmatchedOcrContact = true
            )
        )
        assertEquals(HeaderSafetyCapsuleKind.CROSS_TALK_ALERT, unmatchedContact.headerSafetyCapsuleKind)
        assertTrue(unmatchedContact.showQuickCreatePersonaOnDemand)

        val boundSocialApp = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = false,
                isBoundSocialOrScenarioApp = true
            )
        )
        assertEquals(HeaderSafetyCapsuleKind.SOCIAL_TARGET_SWITCH, boundSocialApp.headerSafetyCapsuleKind)

        val autoSwitched = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = false,
                hasAppAutoSwitchedScenario = true
            )
        )
        assertEquals(HeaderSafetyCapsuleKind.SOCIAL_TARGET_SWITCH, autoSwitched.headerSafetyCapsuleKind)
    }

    @Test
    fun toolsBadgeIndicator_reflectsNonDefaultSettingsOnlyWhenCollapsed() {
        val polishCollapsed = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = false,
                isVoicePolishMode = true
            )
        )
        assertTrue(polishCollapsed.showToolsBadgeIndicator)

        val polishExpanded = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = false,
                toolsDrawerExpanded = true,
                isVoicePolishMode = true
            )
        )
        assertFalse(polishExpanded.showToolsBadgeIndicator)

        val langPinned = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = false,
                isNonAutoTargetLanguage = true
            )
        )
        assertTrue(langPinned.showToolsBadgeIndicator)

        val clipQueued = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = false,
                hasClipboardQueue = true
            )
        )
        assertTrue(clipQueued.showToolsBadgeIndicator)
    }

    @Test
    fun askAiAndNumericPad_suppressReplyToolsAndSafetyCapsule() {
        val askAi = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = false,
                isResultState = false,
                toolsDrawerExpanded = true,
                hasActiveCrossTalkAlert = true
            )
        )
        assertTrue(askAi.showToolsDrawer)
        assertFalse(askAi.showToolsContextRow)
        assertEquals(HeaderSafetyCapsuleKind.NONE, askAi.headerSafetyCapsuleKind)
        assertFalse(askAi.showToolsPrivacyClear)
        assertFalse(askAi.showToolsIdleAssistActions)

        val numericPad = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = false,
                isNumericPadActive = true,
                toolsDrawerExpanded = true,
                hasActiveCrossTalkAlert = true
            )
        )
        assertFalse(numericPad.showToolsToggleButton)
        assertFalse(numericPad.showToolsDrawer)
        assertEquals(HeaderSafetyCapsuleKind.NONE, numericPad.headerSafetyCapsuleKind)
        assertTrue(askAi.showToolsToggleButton)
    }

    @Test
    fun resultBlockedByErrorOrStaleOverlay_hidesCoEditAndRewriteTools() {
        val blocked = DashboardDeclutterPolicy.resolve(
            DashboardVisibilityInput(
                isReplyMode = true,
                isResultState = true,
                toolsDrawerExpanded = true,
                coEditExpanded = true,
                hasCandidates = true,
                isResultBlockedByOverlay = true,
                hasRewriteBanner = true,
                hasVlFallbackAvailable = true
            )
        )
        assertTrue(blocked.showToolsToggleButton)
        assertTrue(blocked.showToolsDrawer)
        assertFalse(blocked.showResultCoEditTool)
        assertFalse(blocked.showResultRewriteTool)
        assertFalse(blocked.showCandidateRewriteAction)
        assertTrue(blocked.showToolsVlSwitch)
    }

    @Test
    fun xmlLayouts_enforceCarDashboardThreePhysicalKeysAndReachableToolsDrawer() {
        val resRoot = findResDir()
        val imeDoc = parseXml(File(resRoot, "layout/ime_keyboard_view.xml"))
        val candidateDoc = parseXml(File(resRoot, "layout/item_candidate_reply.xml"))

        // 1. Collapsible tools drawer & on-demand safety capsule default to GONE
        val toolsDrawer = findById(imeDoc.documentElement, "toolsDrawer")
        assertNotNull("toolsDrawer must exist in ime_keyboard_view.xml", toolsDrawer)
        assertEquals("gone", toolsDrawer!!.getAttribute("android:visibility"))

        val safetyCapsule = findById(imeDoc.documentElement, "btnHeaderSafetyCapsule")
        assertNotNull("btnHeaderSafetyCapsule must exist for on-demand cross-talk / social switch", safetyCapsule)
        assertEquals("gone", safetyCapsule!!.getAttribute("android:visibility"))

        assertNotNull("btnToggleTools must exist in top bar", findById(imeDoc.documentElement, "btnToggleTools"))

        // 2. IDLE screen keeps ONLY the 2 primary physical keys (One-Tap Read + Hold-to-Talk)
        val idleGrid = findById(imeDoc.documentElement, "idleActionGrid")
        assertNotNull(idleGrid)
        assertNotNull("Key #1 cardIdleScreenshot must live in idleActionGrid", findById(idleGrid!!, "cardIdleScreenshot"))
        assertNotNull("Key #2 btnHeroHoldToTalk must live in idleActionGrid", findById(idleGrid, "btnHeroHoldToTalk"))
        assertNull("cardIdleClipboard should be moved out of IDLE first screen", findById(idleGrid, "cardIdleClipboard"))
        assertNull("cardIdleDraft should be moved out of IDLE first screen", findById(idleGrid, "cardIdleDraft"))
        assertNull("cardIdleIcebreaker should be moved out of IDLE first screen", findById(idleGrid, "cardIdleIcebreaker"))
        assertNull("Direct/Polish switch should not clutter idleVoiceHeroCard", findById(idleGrid, "btnHeroVoiceModeDirect"))
        assertNull("Direct/Polish switch should not clutter idleVoiceHeroCard", findById(idleGrid, "btnHeroVoiceModePolish"))

        // 3. RESULT voiceThumbBar keeps ONLY full-width Hold-to-Talk (Direct/Polish moved to toolsDrawer)
        val voiceThumbBar = findById(imeDoc.documentElement, "voiceThumbBar")
        assertNotNull(voiceThumbBar)
        assertNotNull(findById(voiceThumbBar!!, "btnHoldToTalk"))
        assertNull(findById(voiceThumbBar, "voiceModeToggleGroup"))

        // 4. All secondary/advanced controls remain 100% reachable inside toolsDrawer
        val requiredToolIds = listOf(
            "btnContextPicker",
            "btnTargetLang",
            "voiceModeToggleGroup",
            "btnVoiceModeDirect",
            "btnVoiceModePolish",
            "btnToggleCoEdit",
            "btnToolsRewrite",
            "btnFallbackToVl",
            "btnToolsClipboard",
            "btnIdleAppendClip",
            "btnToolsDraft",
            "btnToolsIcebreaker",
            "btnPrivacyClear",
            "btnHideForScreenshot"
        )
        for (id in requiredToolIds) {
            assertNotNull("Expected reachable tool '$id' inside toolsDrawer", findById(toolsDrawer, id))
        }

        // 5. Persona creation shortcut exists inside contextPickerOverlay
        val contextPicker = findById(imeDoc.documentElement, "contextPickerOverlay")
        assertNotNull(contextPicker)
        assertNotNull(findById(contextPicker!!, "btnPickerCreatePersona"))

        // 5b. Target language menu list is wrapped inside a ScrollView to avoid compact-height clipping
        val targetLangScroll = findById(imeDoc.documentElement, "targetLangMenuScroll")
        assertNotNull("targetLangMenuScroll must wrap targetLangMenuList", targetLangScroll)
        assertNotNull(findById(targetLangScroll!!, "targetLangMenuList"))

        // 6. Candidate card (Key #3) hides btnRewriteThis by default on first screen
        val rewriteBtn = findById(candidateDoc.documentElement, "btnRewriteThis")
        assertNotNull("btnRewriteThis must remain in item_candidate_reply.xml", rewriteBtn)
        assertEquals("gone", rewriteBtn!!.getAttribute("android:visibility"))
    }

    private fun findResDir(): File {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
        return candidates.first { it.isDirectory }
    }

    private fun parseXml(file: File) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)

    private fun findById(root: Element, idName: String): Element? {
        val expected = "@+id/$idName"
        if (root.getAttribute("android:id") == expected) return root
        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element) {
                val found = findById(node, idName)
                if (found != null) return found
            }
        }
        return null
    }
}
