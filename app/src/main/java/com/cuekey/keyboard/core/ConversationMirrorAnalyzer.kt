package com.cuekey.keyboard.core

import kotlin.math.roundToInt

/**
 * Pure deterministic on-device conversational cadence analyzer ("镜像刻度尺 · Mirroring Ruler").
 * Inspects the other party's recent 1-5 messages in <1ms, normalizes CJK vs Latin word units,
 * and fuses Stage 1 Judge risk/intent signals so CueKey NEVER contradicts a tense/defensive
 * read with "对方热聊" ("对方进半步，我方绝不扑三步").
 */
enum class MirrorCadenceLevel(val badgeLabel: String) {
    ULTRA_BRIEF("对方极简"),
    CONCISE("对方偏短"),
    CAUTIOUS("谨慎试探"),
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
    private val defensiveIntentRegex = Regex("(试探|不满|退缩|委屈|冷淡|防备|拒绝|敷衍|质疑|疏离|压迫|生气|抱怨)")
    private val latinWordRegex = Regex("[A-Za-z0-9]+(?:'[A-Za-z]+)?")

    fun analyze(
        contextText: String,
        riskScore: Int? = null,
        intentLabel: String? = null
    ): MirrorTelemetry? {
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

        val unitCounts = samples.map { effectiveLengthUnits(it).coerceAtLeast(1) }
        val avgUnits = unitCounts.average().roundToInt().coerceAtLeast(1)
        val questionCount = samples.count {
            it.contains("?") || it.contains("？") || it.endsWith("吗") || it.endsWith("呢")
        }
        val qRatio = questionCount.toFloat() / samples.size.toFloat()

        val effectiveRisk = riskScore ?: 0
        val isDefensiveOrTense = effectiveRisk >= 4 ||
            (!intentLabel.isNullOrBlank() && defensiveIntentRegex.containsMatchIn(intentLabel))

        val cadence: MirrorCadenceLevel
        val suggestedMax: Int
        val directive: String

        when {
            avgUnits <= 6 && (qRatio < 0.5f || isDefensiveOrTense) -> {
                cadence = MirrorCadenceLevel.ULTRA_BRIEF
                suggestedMax = 14
                directive = "对方近 ${samples.size} 条均长仅 $avgUnits 字、投入克制；我方候选上限收紧至 ${suggestedMax} 字以内，短平快点到为止，严禁写长句热脸贴冷屁股。"
            }
            avgUnits <= 6 -> {
                // Short warm questions (e.g. "真的假的？"/"你在哪儿呀？") show active curiosity, not coldness
                cadence = MirrorCadenceLevel.CONCISE
                suggestedMax = 18
                directive = "对方短句主动提问、氛围轻快；我方候选控制在 ${suggestedMax} 字以内，轻快接话即可，不铺垫。"
            }
            isDefensiveOrTense -> {
                cadence = MirrorCadenceLevel.CAUTIOUS
                suggestedMax = if (avgUnits <= 16) 20 else 24
                directive = "对方当前语气偏谨慎/有情绪试探（风险 $effectiveRisk/9）；我方候选控制在 ${suggestedMax} 字以内，稳接核心意思即可，严禁长篇辩解、严禁过度热情、严禁点破「试探/退一步」。"
            }
            avgUnits <= 14 -> {
                cadence = MirrorCadenceLevel.CONCISE
                suggestedMax = 18
                directive = "对方近 ${samples.size} 条均长 $avgUnits 字、偏简短；我方候选控制在 ${suggestedMax} 字以内，与对方投入对等，不铺垫、不解释。"
            }
            avgUnits <= 24 || samples.size < 2 -> {
                cadence = MirrorCadenceLevel.BALANCED
                suggestedMax = if (avgUnits > 24) 26 else 24
                directive = "对方近 ${samples.size} 条互动正常（均长 $avgUnits 字）；我方候选控制在 ${suggestedMax} 字以内，保持自然松弛节奏，不铺垫、不讨好。"
            }
            else -> {
                cadence = MirrorCadenceLevel.EXPRESSIVE
                suggestedMax = 30
                directive = "对方近 ${samples.size} 条均长 $avgUnits 字、分享欲较高且氛围轻松；我方可围绕其 1 个核心细节回应，仍控制在 ${suggestedMax} 字以内，避免长篇大论。"
            }
        }

        val badge = "镜像尺度 · ${cadence.badgeLabel} ≤${suggestedMax}字"
        return MirrorTelemetry(
            sampleCount = samples.size,
            otherAvgChars = avgUnits,
            otherQuestionRatio = qRatio,
            cadence = cadence,
            suggestedMaxChars = suggestedMax,
            compactBadge = badge,
            promptDirective = directive
        )
    }

    /**
     * Normalizes CJK characters (1.0 unit) and English/Latin words (~1.5 CJK units per word)
     * so a 6-word English brush-off ("Sorry I'm really busy this week") is measured as ~9 units
     * rather than 26 raw characters.
     */
    internal fun effectiveLengthUnits(text: String): Int {
        var cjkCount = 0
        for (ch in text) {
            if (ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF) {
                cjkCount++
            }
        }
        val latinWords = latinWordRegex.findAll(text).count()
        val combined = cjkCount + (latinWords * 1.5).roundToInt()
        if (combined > 0) return combined
        return text.replace(Regex("\\s+"), "").length
    }

    private fun stripNonBody(text: String): String {
        return quoteSuffixRegex.replace(text.trim(), "").trim()
    }
}
