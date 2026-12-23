package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.SelfProfile
import java.time.ZonedDateTime

data class ChatMessage(
    val role: String,
    val content: String
)

data class AskAiTurn(
    val role: String,
    val content: String,
    val sourceTag: String = ""
)

/**
 * Pure JVM-testable sliding-window multi-turn session manager for Form B ("问 AI" mode).
 */
class AskAiSession(private val maxHistoryMessages: Int = DEFAULT_MAX_HISTORY) {

    private val turns = ArrayDeque<AskAiTurn>()

    fun addUserTurn(content: String, sourceTag: String = "提问") {
        val clean = content.trim()
        if (clean.isEmpty()) return
        turns.addLast(AskAiTurn(role = ROLE_USER, content = clean, sourceTag = sourceTag))
        trimToWindow()
    }

    fun addAssistantTurn(content: String) {
        val clean = content.trim()
        if (clean.isEmpty()) return
        turns.addLast(AskAiTurn(role = ROLE_ASSISTANT, content = clean))
        trimToWindow()
    }

    fun history(): List<AskAiTurn> = turns.toList()

    fun turnCount(): Int = turns.count { it.role == ROLE_USER }

    fun lastAssistantReply(): String? = turns.lastOrNull { it.role == ROLE_ASSISTANT }?.content

    fun clear() {
        turns.clear()
    }

    fun buildRequestMessages(
        selfProfile: SelfProfile = SelfProfile(),
        replyLanguage: ReplyLanguage = ReplyLanguage.AUTO,
        now: ZonedDateTime = TimeContextProvider.now()
    ): List<ChatMessage> {
        val result = mutableListOf(
            ChatMessage(role = ROLE_SYSTEM, content = buildSystemPrompt(selfProfile, replyLanguage, now))
        )
        for (turn in turns) {
            result.add(ChatMessage(role = turn.role, content = turn.content))
        }
        return result
    }

    private fun trimToWindow() {
        val limit = maxHistoryMessages.coerceAtLeast(2)
        while (turns.size > limit) {
            turns.removeFirst()
        }
        // Keep window starting cleanly with a user turn when possible
        while (turns.isNotEmpty() && turns.first().role == ROLE_ASSISTANT && turns.size > 1) {
            turns.removeFirst()
        }
    }

    companion object {
        const val ROLE_SYSTEM = "system"
        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"
        const val DEFAULT_MAX_HISTORY = 10

        fun buildSystemPrompt(
            selfProfile: SelfProfile = SelfProfile(),
            replyLanguage: ReplyLanguage = ReplyLanguage.AUTO,
            now: ZonedDateTime = TimeContextProvider.now()
        ): String {
            val timeAnchor = TimeContextProvider.anchor(now)
            val parts = mutableListOf(
                "你是嵌入在手机输入法内的「随时问 AI」高效助手，回答将直接展示在紧凑的键盘面板中，并支持用户一键填入任意 App。",
                "真实时间锚点：${timeAnchor.formatPromptHeader()}",
                "时间推理规则：分析聊天记录、日程或截图中的「[时间: ...]」时，必须以当前真实时间和当前时段为基准进行跨天相对日期换算（例如昨天说的「明天」在今天就是「今天」），绝不照搬过时时间词。",
                "回答要求：结论先行、条理清晰、精炼实用，适合手机小屏快速阅读；若用户要求写文案/翻译/回复，请直接给出可直接粘贴使用的成品文本，不要堆砌多余寒暄。",
                "语言要求：${replyLanguage.promptInstruction}"
            )
            if (selfProfile.hasFacts()) {
                parts.add("用户个人背景（仅作参考）：${selfProfile.facts.trim()}")
            }
            if (selfProfile.hasStyleOrTaboos()) {
                parts.add("用户表达习惯与禁用词（必须遵守）：${selfProfile.styleAndTaboos.trim()}")
            }
            if (selfProfile.strictNoFabrication) {
                parts.add("防捏造硬约束：严禁编造用户未提供的个人事实、数据或不存在的 API/链接；不确定的信息直接明确说明。")
            }
            return parts.joinToString("\n")
        }
    }
}
