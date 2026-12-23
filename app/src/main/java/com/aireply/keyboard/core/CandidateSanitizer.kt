package com.aireply.keyboard.core

import com.aireply.keyboard.model.ReplyCandidate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Parses and cleans Stage 2 Draft outputs to ensure short, natural, de-AI-ified chat replies.
 */
object CandidateSanitizer {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val leadingNumberRegex = Regex("^\\s*(?:[0-9]+[.)、:：\\-]|[-•*]|候选\\s*[0-9]*[:：]?|回复\\s*[0-9]*[:：]?|建议\\s*[0-9]*[:：]?)\\s*")
    private val repeatedBangRegex = Regex("[!！]{2,}")
    private val repeatedQuestionRegex = Regex("[?？]{2,}")
    private val markdownEmphasisRegex = Regex("(\\*\\*|__|`)")

    fun parseAndClean(rawContent: String, maxCount: Int = 3): List<ReplyCandidate> {
        val cleanedRaw = JudgeParser.stripReasoningAndFences(rawContent)
        val parsed = tryParseJsonCandidates(cleanedRaw)
            .ifEmpty { parseFallbackLines(cleanedRaw) }

        val deduped = LinkedHashMap<String, ReplyCandidate>()
        for (candidate in parsed) {
            val cleanText = cleanReplyText(candidate.text)
            if (cleanText.length < 2) continue
            val normalizedKey = cleanText.lowercase().replace(Regex("[\\s，。,.!！?？~～]"), "")
            if (normalizedKey.isEmpty()) continue
            val existing = deduped[normalizedKey]
            val sanitized = candidate.copy(
                text = cleanText,
                fitScore = candidate.fitScore.coerceIn(1, 100),
                angle = candidate.angle.trim().take(12)
            )
            if (existing == null || sanitized.fitScore > existing.fitScore) {
                deduped[normalizedKey] = sanitized
            }
        }

        return deduped.values
            .sortedByDescending { it.fitScore }
            .take(maxCount)
    }

    fun cleanReplyText(raw: String): String {
        var text = raw.trim()
        text = text.replace("\r\n", "\n").replace("\n", " ").replace(Regex("\\s+"), " ")
        text = markdownEmphasisRegex.replace(text, "")
        text = leadingNumberRegex.replace(text, "").trim()
        text = unwrapMatchingQuotes(text)
        text = leadingNumberRegex.replace(text, "").trim()
        text = repeatedBangRegex.replace(text, "！")
        text = repeatedQuestionRegex.replace(text, "？")
        // Trim overly enthusiastic single trailing exclamation if the sentence is already plain statement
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
                        val t = ((elem["text"] ?: elem["reply"] ?: elem["content"]) as? JsonPrimitive)
                            ?.contentOrNull?.trim().orEmpty()
                        if (t.isEmpty()) return@mapIndexedNotNull null
                        val score = ((elem["fitScore"] ?: elem["fit_score"] ?: elem["score"]) as? JsonPrimitive)
                            ?.intOrNull ?: (94 - idx * 5)
                        val angle = ((elem["angle"] ?: elem["tag"] ?: elem["label"]) as? JsonPrimitive)
                            ?.contentOrNull?.trim().orEmpty()
                        ReplyCandidate(text = t, fitScore = score, angle = angle)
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
