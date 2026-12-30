package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.ReplyCandidate
import com.cuekey.keyboard.model.SelfProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Parses and cleans Stage 2 Draft outputs, supporting both single-bubble replies
 * and 2-part micro-messages (`segments`).
 */
object CandidateSanitizer {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val leadingNumberRegex = Regex("^\\s*(?:[0-9]+[.)、:：\\-]|[-•*]|(?:候选|回复|建议)\\s*(?:[0-9]+[.)、:：\\-]?|[:：]))\\s*")
    private val repeatedBangRegex = Regex("[!！]{2,}")
    private val repeatedQuestionRegex = Regex("[?？]{2,}")
    private val markdownEmphasisRegex = Regex("(\\*\\*|__|`)")
    private val cjkCharRegex = Regex("[\\u4e00-\\u9fff]")

    private val informalScenarioIds = setOf(
        BuiltInScenarioPacks.ID_FRIENDS,
        BuiltInScenarioPacks.ID_DATING
    )

    fun isInformalScenario(scenarioPackId: String?): Boolean {
        return scenarioPackId != null && scenarioPackId in informalScenarioIds
    }

    fun parseAndClean(
        rawContent: String,
        maxCount: Int = 3,
        expectSplitTwo: Boolean = false,
        scenarioPackId: String? = null
    ): List<ReplyCandidate> {
        val cleanedRaw = JudgeParser.stripReasoningAndFences(rawContent)
        val parsed = tryParseJsonCandidates(cleanedRaw)
            .ifEmpty { parseFallbackLines(cleanedRaw) }

        val deduped = LinkedHashMap<String, ReplyCandidate>()
        for (candidate in parsed) {
            val cleanSegments = resolveSegments(candidate, expectSplitTwo, scenarioPackId)
            val cleanText = if (cleanSegments.size >= 2) {
                cleanSegments.joinToString("\n")
            } else {
                cleanReplyText(candidate.text, scenarioPackId)
            }
            if (cleanText.length < 2) continue
            val normalizedKey = cleanText.lowercase().replace(Regex("[\\s，。,.!！?？~～]"), "")
            if (normalizedKey.isEmpty()) continue
            val existing = deduped[normalizedKey]
            val sanitized = candidate.copy(
                text = cleanText,
                fitScore = candidate.fitScore.coerceIn(1, 100),
                angle = candidate.angle.trim().take(12),
                segments = cleanSegments,
                backTranslation = candidate.backTranslation.trim()
            )
            if (existing == null || sanitized.fitScore > existing.fitScore) {
                deduped[normalizedKey] = sanitized
            }
        }

        return deduped.values
            .sortedByDescending { it.fitScore }
            .take(maxCount)
    }

    private fun resolveSegments(
        candidate: ReplyCandidate,
        expectSplitTwo: Boolean,
        scenarioPackId: String?
    ): List<String> {
        val fromField = candidate.segments
            .map { cleanReplyText(it, scenarioPackId) }
            .filter { it.length >= 2 }
            .take(2)
        if (fromField.size == 2) return fromField

        // Check explicit `||` or newline separator in text
        val rawText = candidate.text.trim()
        if (rawText.contains("||")) {
            val parts = rawText.split("||").map { cleanReplyText(it, scenarioPackId) }.filter { it.length >= 2 }.take(2)
            if (parts.size == 2) return parts
        }
        if (rawText.contains("\n")) {
            val parts = rawText.lines().map { cleanReplyText(it, scenarioPackId) }.filter { it.length >= 2 }.take(2)
            if (parts.size == 2) return parts
        }

        // If caller specifically requested split-into-two, gracefully split on sentence boundary
        if (expectSplitTwo) {
            val clean = cleanReplyText(rawText, scenarioPackId = null)
            val splitMatch = Regex("(?<=[。！？?!])\\s*").split(clean)
                .map { cleanReplyText(it, scenarioPackId) }
                .filter { it.length >= 2 }
            if (splitMatch.size >= 2) {
                val first = splitMatch.first()
                val second = splitMatch.drop(1).joinToString("")
                if (second.length >= 2) return listOf(first, second)
            }
            val commaSplit = clean.split("，", ",").map { cleanReplyText(it, scenarioPackId) }.filter { it.length >= 2 }
            if (commaSplit.size >= 2) {
                val mid = commaSplit.size / 2
                return listOf(
                    commaSplit.take(mid).joinToString("，"),
                    commaSplit.drop(mid).joinToString("，")
                )
            }
        }
        return emptyList()
    }

    private val defaultAiEmojiRegex = Regex("[😂🙏🔥✨🎉🥰😘🌹👍🤣😭❤️💕]")
    private val quotedTabooRegex = Regex("[「“\"'『]([^」”\"'』]{1,8})[」”\"'』]")
    private val unquotedTabooClauseRegex = Regex("(?:不用|不要用|禁用|忌用)[：:\\s]*([^；;。\\n]{1,40})")

    private val unverifiedFabricationRegex = Regex(
        "(?:刚(?:醒|起床|睡醒|躺下|下班)|" +
            "我也(?:挺|很|早|一直|刚好|也|正)?(?:想看|想去|想吃|想买|想试|惦记|刷到|听过|去过|嫌|刚好)|" +
            "我(?:还)?没去过|我一直想去|我最近有点乱|我忙起来是有点闷|" +
            "just woke up|i haven'?t been|i'?ve been meaning to)"
    )

    private val scheduleDeferralRegex = Regex("(?:时间你(?:定|挑|看|选)|你看哪天|你定时间)")

    private val judgeJargonLeakCues = listOf(
        "你这句退一步", "你在试探我", "先退一步试探", "情绪价值", "安全感不足", "隐性试探"
    )

    private val scheduleInterrogationCues = listOf(
        "你想哪天", "你哪天有空", "哪天有空", "什么时候有空", "几点下班", "周末去哪"
    )

    /**
     * Stage 2.5 Deterministic Quality Gate:
     * Enforces anti-fabrication, Judge-jargon leak blocking, riskReason taboo obedience,
     * hard filtering on user custom banned phrases (quoted & unquoted), Mirroring Ruler
     * length compliance, default AI emoji removal, dating max-1-question cap, and
     * character-bigram deduplication.
     */
    fun applyQualityGate(
        candidates: List<ReplyCandidate>,
        contextText: String,
        judge: JudgeResult?,
        selfProfile: SelfProfile,
        scenarioPackId: String?,
        maxCount: Int = 3,
        mirrorTelemetry: MirrorTelemetry? = null,
        dedupJaccardThreshold: Float = 0.55f
    ): List<ReplyCandidate> {
        if (candidates.isEmpty()) return emptyList()
        val groundedSource = "$contextText\n${selfProfile.facts}".lowercase()
        val customTaboos = extractCustomBannedTerms(selfProfile.styleAndTaboos)
        val riskWarnsNoScheduleProbe = judge?.riskReason?.let { r ->
            r.contains("追问") || r.contains("查户口") || r.contains("哪天") || r.contains("行程")
        } == true

        data class ScoredCandidate(
            val candidate: ReplyCandidate,
            val effectiveScore: Int,
            val penalty: Int,
            val violatesCustomTaboo: Boolean
        )

        val cleaned = candidates.mapNotNull { cand ->
            val noEmojiText = if (!defaultAiEmojiRegex.containsMatchIn(contextText)) {
                defaultAiEmojiRegex.replace(cand.text, "").replace(Regex("\\s{2,}"), " ").trim()
            } else {
                cand.text
            }
            val cleanSegments = cand.segments.map { seg ->
                if (!defaultAiEmojiRegex.containsMatchIn(contextText)) {
                    defaultAiEmojiRegex.replace(seg, "").trim()
                } else seg
            }.filter { it.length >= 2 }
            val finalText = if (cleanSegments.size >= 2) cleanSegments.joinToString("\n") else noEmojiText
            if (finalText.length < 2) return@mapNotNull null

            val lowerFinal = finalText.lowercase()
            var penalty = 0
            // 1. User custom taboo terms (hard-filter priority)
            val hitsCustomTaboo = customTaboos.any { term -> finalText.contains(term) }
            if (hitsCustomTaboo) {
                penalty += 60
            }
            // 2. Strict anti-fabrication guard (regex catches variants like "我也挺想看" / "我还没去过")
            if (selfProfile.strictNoFabrication) {
                val fabMatch = unverifiedFabricationRegex.find(lowerFinal)
                if (fabMatch != null && !groundedSource.contains(fabMatch.value)) {
                    penalty += 35
                }
            }
            // 3. Judge analysis jargon leakage guard
            if (judgeJargonLeakCues.any { finalText.contains(it) }) {
                penalty += 30
            }
            // 4. Stage 1 riskReason taboo obedience
            if (riskWarnsNoScheduleProbe && scheduleInterrogationCues.any { finalText.contains(it) }) {
                penalty += 30
            }
            // 5. Mirroring Ruler brevity guard (penalize verbose replies overshooting suggestedMaxChars)
            if (mirrorTelemetry != null && scenarioPackId != BuiltInScenarioPacks.ID_AI_PROMPT) {
                val replyUnits = ConversationMirrorAnalyzer.effectiveLengthUnits(finalText)
                if (replyUnits > mirrorTelemetry.suggestedMaxChars + 8) {
                    penalty += 18
                }
            }

            val updated = cand.copy(
                text = finalText,
                segments = cleanSegments,
                fitScore = (cand.fitScore - penalty / 2).coerceIn(50, 99)
            )
            ScoredCandidate(updated, updated.fitScore - penalty, penalty, hitsCustomTaboo)
        }.sortedByDescending { it.effectiveScore }

        // 4. Character-bigram Jaccard + semantic-strategy deduplication so candidates stay distinct
        val distinct = mutableListOf<ScoredCandidate>()
        val nearDupBackup = mutableListOf<ScoredCandidate>()
        for (sc in cleaned) {
            val isExactDup = distinct.any { it.candidate.text.equals(sc.candidate.text, ignoreCase = true) }
            if (isExactDup) continue
            val isNearDup = distinct.any { existing ->
                bigramJaccard(existing.candidate.text, sc.candidate.text) > dedupJaccardThreshold ||
                    (scheduleDeferralRegex.containsMatchIn(existing.candidate.text) &&
                        scheduleDeferralRegex.containsMatchIn(sc.candidate.text))
            }
            if (!isNearDup) {
                distinct.add(sc)
            } else {
                nearDupBackup.add(sc)
            }
        }
        // Never collapse to 1 candidate purely due to near-dup similarity on short phrases (e.g. voice polish)
        if (distinct.size < 2 && nearDupBackup.isNotEmpty()) {
            for (backup in nearDupBackup) {
                if (distinct.size >= 2) break
                distinct.add(backup)
            }
        }

        // 5. Hard-drop custom taboo violations whenever at least 1 compliant candidate exists
        val tabooFree = distinct.filterNot { it.violatesCustomTaboo }
        val afterTaboo = if (tabooFree.isNotEmpty()) tabooFree else distinct

        // 6. Dating scenario max-1-question-ending cap
        val questionCapped = if (scenarioPackId == BuiltInScenarioPacks.ID_DATING && afterTaboo.size > 1) {
            var questionCount = 0
            val kept = mutableListOf<ScoredCandidate>()
            val demoted = mutableListOf<ScoredCandidate>()
            for (sc in afterTaboo) {
                val endsWithQuestion = sc.candidate.text.trimEnd().let { it.endsWith("？") || it.endsWith("?") }
                if (endsWithQuestion) {
                    questionCount++
                    if (questionCount <= 1) kept.add(sc) else demoted.add(sc)
                } else {
                    kept.add(sc)
                }
            }
            if (kept.size >= 2) kept else (kept + demoted)
        } else {
            afterTaboo
        }

        // Prefer penalty-free candidates when enough exist, never returning empty if raw existed
        val cleanOnly = questionCapped.filter { it.penalty == 0 }
        val finalPool = if (cleanOnly.size >= 2) cleanOnly else questionCapped
        return finalPool.take(maxCount).map { it.candidate }
    }

    internal fun extractCustomBannedTerms(styleAndTaboos: String): List<String> {
        if (styleAndTaboos.isBlank()) return emptyList()
        val hasBanCue = styleAndTaboos.contains("不用") ||
            styleAndTaboos.contains("禁用") ||
            styleAndTaboos.contains("不要用") ||
            styleAndTaboos.contains("忌用")
        if (!hasBanCue) return emptyList()

        val found = LinkedHashSet<String>()
        quotedTabooRegex.findAll(styleAndTaboos)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .forEach { found.add(it) }

        // Parse BOTH quoted terms ("「亲」「宝子」") AND unquoted delimited clauses ("不用 亲/宝子")
        val withoutQuoted = quotedTabooRegex.replace(styleAndTaboos, " ")
        unquotedTabooClauseRegex.findAll(withoutQuoted).forEach { m ->
            m.groupValues[1]
                .split(Regex("[、/,，\\s]+"))
                .map { it.trim().trim('「', '」', '“', '”', '"', '\'', '词', '：', ':') }
                .filter { it.length in 1..6 && !it.startsWith("不") && !it.startsWith("也") }
                .forEach { found.add(it) }
        }
        return found.toList()
    }

    internal fun bigramJaccard(a: String, b: String): Float {
        val na = a.lowercase().replace(Regex("[\\s，。,.!！?？~～]"), "")
        val nb = b.lowercase().replace(Regex("[\\s，。,.!！?？~～]"), "")
        if (na == nb) return 1f
        if (na.length < 2 || nb.length < 2) return 0f
        val sa = HashSet<String>(na.length)
        val sb = HashSet<String>(nb.length)
        for (i in 0 until na.length - 1) sa.add(na.substring(i, i + 2))
        for (i in 0 until nb.length - 1) sb.add(nb.substring(i, i + 2))
        val inter = sa.count { it in sb }
        val union = sa.size + sb.size - inter
        return if (union <= 0) 0f else inter.toFloat() / union.toFloat()
    }

    fun cleanReplyText(raw: String, scenarioPackId: String? = null): String {
        var text = raw.trim()
        text = text.replace("\r\n", "\n").replace("\n", " ").replace(Regex("\\s+"), " ")
        text = markdownEmphasisRegex.replace(text, "")
        // Fixed-point prefix & quote unwrapping ensures strict idempotency: clean(clean(x)) == clean(x)
        repeat(4) {
            val before = text
            text = leadingNumberRegex.replace(text, "").trim()
            text = unwrapMatchingQuotes(text)
            text = leadingNumberRegex.replace(text, "").trim()
            if (text == before) return@repeat
        }
        text = repeatedBangRegex.replace(text, "！")
        text = repeatedQuestionRegex.replace(text, "？")
        // Programmatic de-AI safety net for informal Chinese chat (friends / dating):
        // Strip formal trailing Chinese full-stop '。' on short Chinese replies (keep ?/？/，/~/etc.)
        if (isInformalScenario(scenarioPackId) && cjkCharRegex.containsMatchIn(text)) {
            if (text.endsWith("。") && !text.endsWith("。。")) {
                text = text.dropLast(1).trimEnd()
            }
        }
        if (text.endsWith("！") && text.count { it == '！' || it == '!' } >= 2) {
            text = text.dropLast(1)
        }
        return text.trim()
    }

    private fun unwrapMatchingQuotes(input: String): String {
        var text = input.trim()
        val pairs = listOf(
            '"' to '"',
            '\'' to '\'',
            '“' to '”',
            '「' to '」',
            '『' to '』'
        )
        var changed = true
        while (changed && text.length >= 2) {
            changed = false
            for ((open, close) in pairs) {
                if (text.first() == open && text.last() == close) {
                    text = text.substring(1, text.length - 1).trim()
                    changed = true
                    break
                }
            }
        }
        return text
    }

    private fun tryParseJsonCandidates(cleaned: String): List<ReplyCandidate> {
        val jsonText = JudgeParser.extractFirstJsonObject(cleaned) ?: return emptyList()
        return try {
            val obj = json.parseToJsonElement(jsonText).jsonObject
            val arr = (obj["candidates"] as? JsonArray)
                ?: (obj["replies"] as? JsonArray)
                ?: (obj["options"] as? JsonArray)
                ?: return emptyList()

            arr.mapIndexedNotNull { idx, elem ->
                when (elem) {
                    is JsonPrimitive -> {
                        val t = elem.contentOrNull?.trim().orEmpty()
                        if (t.isNotEmpty()) ReplyCandidate(text = t, fitScore = 92 - idx * 4) else null
                    }
                    is JsonObject -> {
                        val segments = (elem["segments"] as? JsonArray)
                            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                            ?.filter { it.isNotEmpty() }
                            .orEmpty()
                        val t = ((elem["text"] ?: elem["reply"] ?: elem["content"]) as? JsonPrimitive)
                            ?.contentOrNull?.trim().orEmpty()
                            .ifEmpty { segments.joinToString("\n") }
                        if (t.isEmpty()) return@mapIndexedNotNull null
                        val score = ((elem["fitScore"] ?: elem["fit_score"] ?: elem["score"]) as? JsonPrimitive)
                            ?.intOrNull ?: (94 - idx * 5)
                        val angle = ((elem["angle"] ?: elem["tag"] ?: elem["label"]) as? JsonPrimitive)
                            ?.contentOrNull?.trim().orEmpty()
                        val backTranslation = ((elem["backTranslation"] ?: elem["back_translation"] ?: elem["nativeTranslation"]) as? JsonPrimitive)
                            ?.contentOrNull?.trim().orEmpty()
                        ReplyCandidate(
                            text = t,
                            fitScore = score,
                            angle = angle,
                            segments = segments,
                            backTranslation = backTranslation
                        )
                    }
                    else -> null
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseFallbackLines(cleaned: String): List<ReplyCandidate> {
        return cleaned.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("{") && !it.startsWith("}") && !it.startsWith("[") && !it.startsWith("]") }
            .mapIndexed { idx, line ->
                ReplyCandidate(
                    text = line,
                    fitScore = (90 - idx * 5).coerceAtLeast(60),
                    angle = ""
                )
            }
    }
}
