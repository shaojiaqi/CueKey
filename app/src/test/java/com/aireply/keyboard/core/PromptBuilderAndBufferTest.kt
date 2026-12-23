package com.aireply.keyboard.core

import com.aireply.keyboard.model.AssistMode
import com.aireply.keyboard.model.JudgeResult
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.ToneStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptBuilderAndBufferTest {

    @Test
    fun promptBuilder_includesPersonaJudgeToneAndAvoidReplies() {
        val persona = PersonaProfile.defaults()[1]
        val tones = ToneStyle.defaults()
        val judge = JudgeResult(
            intent = "隐性试探或不满",
            confidence = 0.85f,
            subtext = "在乎你有没有主动约她",
            risk = 6,
            riskReason = "不要敷衍说改天",
            pacing = "平缓接话",
            recommendedTones = listOf("情绪承接", "温和推进")
        )

        val judgeSys = PromptBuilder.buildJudgeSystemPrompt(tones)
        assertTrue(judgeSys.contains("认真分享"))
        assertTrue(judgeSys.contains("明确拒意"))
        assertTrue(judgeSys.contains("留白拉扯"))

        val draftSys = PromptBuilder.buildDraftSystemPrompt()
        assertTrue(draftSys.contains("反 AI 味"))
        assertTrue(draftSys.contains("不写小作文"))

        val draftUser = PromptBuilder.buildDraftUserPrompt(
            mode = AssistMode.DRAFT_CHECK,
            contextText = "你别多想了，我太忙了自己去吧",
            persona = persona,
            judge = judge,
            selectedTone = tones[2],
            avoidReplies = listOf("旧候选A")
        )
        assertTrue(draftUser.contains(persona.name))
        assertTrue(draftUser.contains("不要敷衍说改天"))
        assertTrue(draftUser.contains("情绪承接"))
        assertTrue(draftUser.contains("旧候选A"))
        assertTrue(draftUser.contains("润色替换版"))
    }

    @Test
    fun clipboardContextBuffer_deduplicatesAndRetainsMaxTurns() {
        val buffer = ClipboardContextBuffer(maxTurns = 3)
        assertTrue(buffer.append("消息1"))
        assertFalse(buffer.append("消息1")) // consecutive duplicate ignored
        assertTrue(buffer.append("消息2"))
        assertTrue(buffer.append("消息3"))
        assertTrue(buffer.append("消息4"))

        assertEquals(3, buffer.count())
        assertEquals("消息4", buffer.latest())
        val prompt = buffer.formatForPrompt()
        assertFalse(prompt.contains("消息1"))
        assertTrue(prompt.contains("第1条（对方）：消息2"))
        assertTrue(prompt.contains("第3条（对方）：消息4"))

        buffer.clear()
        assertEquals(0, buffer.count())
    }
}
