package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.ReplyCandidate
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
