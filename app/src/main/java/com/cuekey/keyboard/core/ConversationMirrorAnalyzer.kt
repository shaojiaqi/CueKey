package com.cuekey.keyboard.core

import kotlin.math.roundToInt

/**
 * Pure deterministic on-device conversational cadence analyzer ("镜像刻度尺 · Mirroring Ruler").
 * Inspects the other party's recent 1-5 messages in <1ms to calibrate reply brevity and energy
 * so CueKey naturally mirrors the other person's investment ("对方进半步，我方绝不扑三步").
 */
enum class MirrorCadenceLevel(val badgeLabel: String) {
    ULTRA_BRIEF("对方极简"),
    CONCISE("对方偏短"),
    BALANCED("正常互动"),
    EXPRESSIVE("对方热聊")
}

data class MirrorTelemetry(
    val sampleCount: Int,
    val otherAvgChars: Int,
    val otherQuestionRatio: Float,
    val cadence: MirrorCadenceLevel,
    val suggestedMaxChars: Int,
    val compactBadge: String,
    val promptDirective: String
)

object ConversationMirrorAnalyzer {

    private val otherLineRegex = Regex("^\\s*(?:\\[对方(?:[·•][^\\]]*)?]|\\[消息\\d+]|对方[:：])\\s*(.+)$")
    private val selfLineRegex = Regex("^\\s*(?:\\[我]|我[:：])")
    private val metadataLineRegex = Regex("^\\s*(?:聊天对象[:：]|截图类型[:：]|\\[时间[:：]|氛围线索[:：])")
    private val quoteSuffixRegex = Regex("（引用：.*）$")

    fun analyze(contextText: String): MirrorTelemetry? {
        val otherMessages = mutableListOf<String>()
        val fallbackLines = mutableListOf<String>()

        for (rawLine in contextText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || metadataLineRegex.containsMatchIn(line)) continue
            if (selfLineRegex.containsMatchIn(line)) continue
            val match = otherLineRegex.matchEntire(line)
            if (match != null) {
                val clean = stripNonBody(match.groupValues[1])
                if (clean.isNotEmpty() && clean != "[图片]") {
                    otherMessages.add(clean)
                }
            } else {
                val clean = stripNonBody(line)
                if (clean.isNotEmpty() && clean != "[图片]") {
                    fallbackLines.add(clean)
                }
            }
        }

        val samples = (if (otherMessages.isNotEmpty()) otherMessages else fallbackLines).takeLast(5)
        if (samples.isEmpty()) return null

        val charCounts = samples.map { it.replace(Regex("\\s+"), "").length.coerceAtLeast(1) }
        val avgChars = charCounts.average().roundToInt().coerceAtLeast(1)
        val questionCount = samples.count { it.contains("?") || it.contains("？") || it.endsWith("吗") || it.endsWith("呢") }
        val qRatio = questionCount.toFloat() / samples.size.toFloat()

        val cadence: MirrorCadenceLevel
        val suggestedMax: Int
        val directive: String

        when {
            avgChars <= 6 -> {
                cadence = MirrorCadenceLevel.ULTRA_BRIEF
                suggestedMax = 14
                directive = "对方近 ${samples.size} 条均长仅 $avgChars 字、投入克制；我方候选上限收紧至 ${suggestedMax} 字以内，短平快点到为止，严禁写长句热脸贴冷屁股。"
            }
            avgChars <= 14 -> {
                cadence = MirrorCadenceLevel.CONCISE
                suggestedMax = 18
                directive = "对方近 ${samples.size} 条均长 $avgChars 字、偏简短；我方候选控制在 ${suggestedMax} 字以内，与对方投入对等，不铺垫、不解释。"
            }
            avgChars <= 24 -> {
                cadence = MirrorCadenceLevel.BALANCED
                suggestedMax = 24
                directive = "对方近 ${samples.size} 条均长 $avgChars 字、互动正常；我方候选控制在 ${suggestedMax} 字以内，保持自然松弛节奏。"
            }
            else -> {
                cadence = MirrorCadenceLevel.EXPRESSIVE
                suggestedMax = 30
                directive = "对方近 ${samples.size} 条均长 $avgChars 字、分享欲较高；我方可围绕其 1 个核心细节回应，仍控制在 ${suggestedMax} 字以内，避免长篇大论。"
            }
        }

        val badge = "镜像尺度 · ${cadence.badgeLabel} ≤${suggestedMax}字"
        return MirrorTelemetry(
            sampleCount = samples.size,
            otherAvgChars = avgChars,
            otherQuestionRatio = qRatio,
            cadence = cadence,
            suggestedMaxChars = suggestedMax,
            compactBadge = badge,
            promptDirective = directive
        )
    }

    private fun stripNonBody(text: String): String {
        return quoteSuffixRegex.replace(text.trim(), "").trim()
    }
}
