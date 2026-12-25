package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.JudgeResult

/**
 * Deterministic restraint advisor that detects when a conversation turn can naturally end
 * without forcing another reply ("本轮也可直接不回，留白结束"), while keeping candidate replies
 * available for the user to use on demand.
 */
object NoReplyAdvisor {

    const val NO_REPLY_HINT_TEXT = "本轮也可直接不回，留白结束"

    private const val MAX_CLOSING_CORE_LENGTH = 18

    private val selfSpeakerPrefixRegex = Regex("^\\s*(?:\\[我]|我[:：])")
    private val otherSpeakerPrefixRegex = Regex("^\\s*(?:\\[对方(?:[·•][^\\]]*)?]|\\[消息\\d+]|对方[:：])\\s*")
    private val metadataLineRegex = Regex("^\\s*(?:聊天对象[:：]|截图类型[:：]|\\[时间[:：]|氛围线索[:：])")

    private val interrogativeOrOpenBallCues = listOf(
        "?", "？", "吗", "怎么", "什么", "啥", "哪", "几点", "什么时候", "多久", "多少",
        "要不要", "行不行", "可不可以", "可以吗", "好吗", "有空", "约", "发我", "发一下",
        "告诉我", "帮我", "为什么", "咋", "你呢", "你咋", "你在"
    )

    private val trailingDecorationRegex = Regex("[!！。.~～、，,\\s\\p{So}\\p{Cs}]+$")
    private val leadingDecorationRegex = Regex("^[!！。.~～、，,\\s\\p{So}\\p{Cs}]+")
    private val clauseSplitRegex = Regex("[\\s,，、!！。.~～]+")

    private val leadingSoftenerPrefixes = listOf(
        "哈哈哈哈", "哈哈哈", "哈哈", "嘿嘿嘿", "嘿嘿", "嘻嘻嘻", "嘻嘻", "呵呵",
        "嗯嗯嗯", "嗯嗯", "嗯", "哦哦哦", "哦哦", "哦", "噢噢", "噢",
        "哎呀", "那好吧", "那好", "那", "你也", "你先", "我也", "我先"
    )

    private val closingPhrases = setOf(
        // Polite acknowledgements / soft wrap-ups
        "好", "好的", "好哒", "好滴", "好嘞", "好呀", "好哟", "好哦", "好呢", "好吧",
        "好的呀", "好的哦", "好的呢", "好的吧", "好的啦", "好的嘛",
        "行", "行吧", "行呀", "行哦", "行哒", "可以", "可以呀", "可以的", "可以哦",
        "没问题", "收到", "了解", "明白", "知道了", "知道啦", "晓得了", "懂了",
        "谢谢", "谢谢呀", "谢谢啦", "谢谢哦", "谢谢你", "多谢", "辛苦了", "辛苦啦",
        "麻烦了", "客气了", "不客气", "没事", "没事儿", "没事啦", "没关系", "不用谢",
        // Soft murmur / laughter / agreement wrap-ups
        "嗯", "嗯嗯", "嗯嗯嗯", "嗯呐", "嗯哼", "嗯好", "嗯好的", "嗯好哒", "嗯好滴",
        "哦", "哦哦", "哦好", "哦好的", "噢", "噢噢", "噢好", "噢好的",
        "哈", "哈哈", "哈哈哈", "哈哈哈哈", "嘿嘿", "嘻嘻", "呵呵",
        "确实", "也是", "对呀", "对的", "是呀", "是的", "这样呀", "这样啊", "原来如此",
        // Sleep / rest / farewell wrap-ups
        "晚安", "晚安呀", "晚安啦", "晚安哦",
        "早点睡", "早点睡呀", "早点睡啦", "早点睡哦", "早睡",
        "早点休息", "早点休息呀", "早点休息啦", "早些休息", "好好休息", "快去睡吧",
        "先睡了", "先睡啦", "睡了", "睡啦", "去睡了", "去睡啦",
        "拜拜", "拜拜呀", "拜拜啦", "再见", "回见", "下次聊", "改天聊", "回头聊", "晚点聊", "明天聊",
        "先忙了", "先忙啦", "先去忙了", "去忙吧", "忙吧", "忙去吧", "先这样", "那先这样",
        // English closings
        "ok", "okay", "okk", "okkk", "k", "kk", "got it", "sounds good", "alright", "cool", "sure",
        "thanks", "thx", "ty", "thank you", "np", "no problem",
        "bye", "byebye", "bye bye", "good night", "goodnight", "gn", "night", "see you", "see ya", "ttyl",
        "haha", "hahaha", "lol", "hehe"
    )

    fun enrich(
        judge: JudgeResult,
        contextText: String,
        mode: AssistMode
    ): JudgeResult {
        val hint = evaluate(judge, contextText, mode)
        return if (hint == judge.optionalNoReplyHint) judge else judge.copy(optionalNoReplyHint = hint)
    }

    fun evaluate(
        judge: JudgeResult,
        contextText: String,
        mode: AssistMode
    ): String? {
        if (mode != AssistMode.SCREENSHOT_REPLY && mode != AssistMode.CLIPBOARD_REPLY) {
            return null
        }
        if (!isCasualPolitenessIntent(judge.intent)) return null
        if (!isCoolDownPacing(judge.pacing)) return null

        val latestOtherMessage = extractLatestOtherMessage(contextText) ?: return null
        return if (isNaturalClosingUtterance(latestOtherMessage)) NO_REPLY_HINT_TEXT else null
    }

    fun isCasualPolitenessIntent(intent: String): Boolean {
        val trimmed = intent.trim()
        return trimmed.contains("随口客套") || trimmed.contains("随口寒暄")
    }

    fun isCoolDownPacing(pacing: String): Boolean {
        val trimmed = pacing.trim()
        return trimmed.contains("留白") || trimmed.contains("降温")
    }

    /**
     * Extracts the latest message if and only if it was sent by the other party.
     * Returns null if the last turn in the transcript belongs to `[我]` or if no message exists.
     */
    fun extractLatestOtherMessage(contextText: String): String? {
        val meaningfulLines = contextText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !metadataLineRegex.containsMatchIn(it) }
            .toList()
        if (meaningfulLines.isEmpty()) return null

        val lastLine = meaningfulLines.last()
        if (selfSpeakerPrefixRegex.containsMatchIn(lastLine)) {
            return null
        }
        return otherSpeakerPrefixRegex.replace(lastLine, "").trim().takeIf { it.isNotEmpty() }
    }

    fun isNaturalClosingUtterance(rawMessage: String): Boolean {
        val trimmed = rawMessage.trim()
        if (trimmed.isEmpty()) return false

        // Any question or open-ball continuation cue disqualifies "可不回"
        if (interrogativeOrOpenBallCues.any { trimmed.contains(it, ignoreCase = true) }) {
            return false
        }

        val cleaned = stripDecorations(trimmed).lowercase()
        if (cleaned.isEmpty()) return false
        val compactLength = cleaned.replace(Regex("\\s+"), "").length
        if (compactLength > MAX_CLOSING_CORE_LENGTH) return false

        // Whole utterance match (supports English multi-word phrases like "sounds good", "good night")
        if (matchesClosingClause(cleaned)) return true

        // Multi-clause short wrap-up (e.g. "嗯嗯 早点睡", "好的，晚安呀", "哈哈好哒 谢谢啦")
        val clauses = cleaned.split(clauseSplitRegex).filter { it.isNotEmpty() }
        if (clauses.size in 2..3 && clauses.all { matchesClosingClause(it) }) {
            return true
        }
        return false
    }

    private fun matchesClosingClause(clause: String): Boolean {
        val normalized = stripDecorations(clause).lowercase()
        if (normalized.isEmpty()) return false
        if (normalized in closingPhrases) return true

        // Repeatedly peel optional leading softeners/laughter (e.g. "哈哈" + "好的哦", "你也" + "早点睡")
        var remaining = normalized
        var peeled = true
        while (peeled && remaining.isNotEmpty()) {
            peeled = false
            for (prefix in leadingSoftenerPrefixes) {
                if (remaining.startsWith(prefix) && remaining.length > prefix.length) {
                    val rest = remaining.removePrefix(prefix).trim()
                    if (rest in closingPhrases) return true
                    // Allow chained softeners like "嗯嗯哈哈好的哦"
                    if (rest.isNotEmpty()) {
                        remaining = rest
                        peeled = true
                        break
                    }
                }
            }
        }
        return remaining in closingPhrases
    }

    private fun stripDecorations(text: String): String {
        var s = text.trim()
        s = leadingDecorationRegex.replace(s, "")
        s = trailingDecorationRegex.replace(s, "")
        return s.trim()
    }
}
