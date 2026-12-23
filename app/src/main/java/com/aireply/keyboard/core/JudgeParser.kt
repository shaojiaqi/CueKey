package com.aireply.keyboard.core

import com.aireply.keyboard.model.IntentCategory
import com.aireply.keyboard.model.JudgeResult
import com.aireply.keyboard.model.JudgeTrack
import com.aireply.keyboard.model.PacingAdvice
import com.aireply.keyboard.model.ToneStyle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Fault-tolerant parser for Stage 1 Judge JSON (Track A LLM & Track B Jev systemone).
 */
object JudgeParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun stripReasoningAndFences(raw: String): String {
        var cleaned = raw.trim()
        // Strip <think>...</think> blocks if a thinking model leaks them
        cleaned = cleaned.replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "").trim()
        // Strip markdown code fences
        val fenceRegex = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
        fenceRegex.find(cleaned)?.let { match ->
            cleaned = match.groupValues[1].trim()
        }
        return cleaned
    }

    fun extractFirstJsonObject(raw: String): String? {
        val cleaned = stripReasoningAndFences(raw)
        val start = cleaned.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until cleaned.length) {
            val c = cleaned[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return cleaned.substring(start, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    fun parseTrackA(
        rawContent: String,
        availableToneNames: List<String> = ToneStyle.DEFAULT_NAMES
    ): JudgeResult {
        val jsonText = extractFirstJsonObject(rawContent)
            ?: return fallbackJudge(
                reason = "模型未返回标准 JSON，已启用保守研判兜底。",
                availableToneNames = availableToneNames
            )

        return try {
            val obj = json.parseToJsonElement(jsonText).jsonObject
            parseFromJsonObject(obj, JudgeTrack.TRACK_A_LLM, availableToneNames)
        } catch (_: Exception) {
            fallbackJudge(
                reason = "研判 JSON 解析异常，已切换保守策略。",
                availableToneNames = availableToneNames
            )
        }
    }

    /**
     * Parses Track B Jev /v1/systemone probabilistic response into unified JudgeResult.
     * Supports standard Jev fields (intent/top_intent, probabilities/probs, confidence, risk,
     * subtext/reason, pacing, recommended_tones) and nested `data`/`result` wrappers.
     */
    fun parseTrackBJev(
        rawContent: String,
        availableToneNames: List<String> = ToneStyle.DEFAULT_NAMES
    ): JudgeResult? {
        val jsonText = extractFirstJsonObject(rawContent) ?: return null
        return try {
            val root = json.parseToJsonElement(jsonText).jsonObject
            val payload = (root["data"] as? JsonObject)
                ?: (root["result"] as? JsonObject)
                ?: root

            // If probabilities map is present, infer top intent & confidence
            val probsObj = (payload["probabilities"] as? JsonObject)
                ?: (payload["probs"] as? JsonObject)
            var inferredIntent: String? = null
            var inferredConf: Float? = null
            if (probsObj != null && probsObj.isNotEmpty()) {
                val top = probsObj.entries.maxByOrNull { (_, v) ->
                    (v as? JsonPrimitive)?.floatOrNull ?: 0f
                }
                if (top != null) {
                    inferredIntent = top.key
                    inferredConf = (top.value as? JsonPrimitive)?.floatOrNull
                }
            }

            val merged = buildMap<String, JsonElement> {
                putAll(payload)
                if (!containsKey("intent") && inferredIntent != null) {
                    put("intent", JsonPrimitive(inferredIntent))
                }
                if (!containsKey("confidence") && inferredConf != null) {
                    put("confidence", JsonPrimitive(inferredConf))
                }
            }
            parseFromJsonObject(JsonObject(merged), JudgeTrack.TRACK_B_JEV, availableToneNames)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseFromJsonObject(
        obj: JsonObject,
        track: JudgeTrack,
        availableToneNames: List<String>
    ): JudgeResult {
        val rawIntent = obj.stringAny("intent", "top_intent", "category")
        val intentCategory = IntentCategory.fromLabel(rawIntent)

        val rawConfidence = obj.floatAny("confidence", "score", "probability") ?: 0.72f
        val normalizedConf = if (rawConfidence > 1f && rawConfidence <= 100f) {
            rawConfidence / 100f
        } else {
            rawConfidence
        }.coerceIn(0f, 1f)

        val rawRisk = obj.intAny("risk", "riskScore", "risk_score")
            ?: defaultRiskFor(intentCategory)
        val clampedRisk = rawRisk.coerceIn(0, 9)

        val rawPacing = obj.stringAny("pacing", "rhythm", "pace")
        val pacing = if (rawPacing.isNullOrBlank()) {
            defaultPacingFor(intentCategory, clampedRisk)
        } else {
            PacingAdvice.fromLabel(rawPacing)
        }

        val subtext = obj.stringAny("subtext", "interpretation", "summary")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: defaultSubtextFor(intentCategory)

        val riskReason = obj.stringAny("riskReason", "risk_reason", "warning", "pitfall")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: defaultRiskReasonFor(intentCategory, clampedRisk)

        val rawTones = extractTones(obj["recommendedTones"] ?: obj["recommended_tones"] ?: obj["tones"])
        val canonicalTones = canonicalizeTones(rawTones, availableToneNames)
            .ifEmpty { defaultTonesFor(intentCategory, clampedRisk, availableToneNames) }
            .take(2)

        return JudgeResult(
            intent = intentCategory.label,
            confidence = normalizedConf,
            subtext = subtext,
            risk = clampedRisk,
            riskReason = riskReason,
            pacing = pacing.label,
            recommendedTones = canonicalTones,
            track = track.label,
            fromCache = false
        )
    }

    private fun extractTones(element: JsonElement?): List<String> {
        return when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            is JsonPrimitive -> element.contentOrNull
                ?.split("、", ",", "，", "/", "|")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?: emptyList()
            else -> emptyList()
        }
    }

    private fun canonicalizeTones(rawTones: List<String>, availableToneNames: List<String>): List<String> {
        val pool = availableToneNames.ifEmpty { ToneStyle.DEFAULT_NAMES }
        val resolved = LinkedHashSet<String>()
        for (raw in rawTones) {
            val exact = pool.firstOrNull { it == raw }
            if (exact != null) {
                resolved.add(exact)
                continue
            }
            val fuzzy = pool.firstOrNull { it.contains(raw) || raw.contains(it) }
                ?: when {
                    raw.contains("自然") || raw.contains("日常") -> pool.firstOrNull { it.contains("自然") }
                    raw.contains("幽默") || raw.contains("调侃") || raw.contains("轻松") -> pool.firstOrNull { it.contains("幽默") }
                    raw.contains("情绪") || raw.contains("共情") || raw.contains("安抚") -> pool.firstOrNull { it.contains("情绪") }
                    raw.contains("推进") || raw.contains("升温") || raw.contains("约") -> pool.firstOrNull { it.contains("推进") }
                    raw.contains("留白") || raw.contains("拉扯") || raw.contains("克制") -> pool.firstOrNull { it.contains("留白") }
                    raw.contains("礼貌") || raw.contains("收尾") || raw.contains("结束") -> pool.firstOrNull { it.contains("收尾") }
                    else -> null
                }
            if (fuzzy != null) resolved.add(fuzzy)
        }
        return resolved.toList()
    }

    private fun defaultRiskFor(intent: IntentCategory): Int = when (intent) {
        IntentCategory.SERIOUS_SHARING -> 2
        IntentCategory.CASUAL_POLITENESS -> 2
        IntentCategory.SEEKING_COMFORT -> 5
        IntentCategory.SUBTLE_PROBING -> 7
        IntentCategory.COLD_PERFUNCTORY -> 6
        IntentCategory.CLEAR_REJECTION -> 8
    }

    private fun defaultPacingFor(intent: IntentCategory, risk: Int): PacingAdvice = when {
        risk >= 7 || intent == IntentCategory.CLEAR_REJECTION || intent == IntentCategory.COLD_PERFUNCTORY -> PacingAdvice.COOL_DOWN
        intent == IntentCategory.SERIOUS_SHARING && risk <= 3 -> PacingAdvice.WARM_UP
        else -> PacingAdvice.STEADY
    }

    private fun defaultSubtextFor(intent: IntentCategory): String = when (intent) {
        IntentCategory.SERIOUS_SHARING -> "对方在主动展开生活或想法，有继续互动的意愿。"
        IntentCategory.CASUAL_POLITENESS -> "偏向礼貌性寒暄，先轻松承接即可。"
        IntentCategory.SEEKING_COMFORT -> "对方在释放压力或委屈，优先接住情绪而非讲道理。"
        IntentCategory.SUBTLE_PROBING -> "话里带着测试或隐性不满，回复需注意分寸避免踩雷。"
        IntentCategory.COLD_PERFUNCTORY -> "当下投入度偏低，不宜长篇追问或过度热情。"
        IntentCategory.CLEAR_REJECTION -> "对方已释放边界或拒绝信号，应体面收束不纠缠。"
    }

    private fun defaultRiskReasonFor(intent: IntentCategory, risk: Int): String = when {
        intent == IntentCategory.SEEKING_COMFORT -> "忌急着讲道理、轻描淡写或转移话题。"
        intent == IntentCategory.SUBTLE_PROBING -> "忌急于辩解、反问质问或敷衍打哈哈。"
        intent == IntentCategory.COLD_PERFUNCTORY -> "忌连续追问或输出长段小作文。"
        intent == IntentCategory.CLEAR_REJECTION -> "忌强行挽留、阴阳怪气或追问原因。"
        risk >= 5 -> "避免用力过猛或显得压迫感太强。"
        else -> "避免油腻客套或过于机械的客服式回复。"
    }

    private fun defaultTonesFor(
        intent: IntentCategory,
        risk: Int,
        availableToneNames: List<String>
    ): List<String> {
        val preferred = when (intent) {
            IntentCategory.SERIOUS_SHARING -> listOf("自然接话", "温和推进")
            IntentCategory.CASUAL_POLITENESS -> listOf("自然接话", "轻松幽默")
            IntentCategory.SEEKING_COMFORT -> listOf("情绪承接", "自然接话")
            IntentCategory.SUBTLE_PROBING -> listOf("情绪承接", "留白拉扯")
            IntentCategory.COLD_PERFUNCTORY -> listOf("留白拉扯", "礼貌收尾")
            IntentCategory.CLEAR_REJECTION -> listOf("礼貌收尾", "留白拉扯")
        }
        val pool = availableToneNames.ifEmpty { ToneStyle.DEFAULT_NAMES }
        val filtered = preferred.filter { it in pool }
        return if (filtered.isNotEmpty()) filtered else listOf(pool.first())
    }

    private fun fallbackJudge(
        reason: String,
        availableToneNames: List<String>
    ): JudgeResult {
        val pool = availableToneNames.ifEmpty { ToneStyle.DEFAULT_NAMES }
        return JudgeResult(
            intent = IntentCategory.CASUAL_POLITENESS.label,
            confidence = 0.5f,
            subtext = reason,
            risk = 4,
            riskReason = "上下文信息有限，建议保持简短自然、留有余地。",
            pacing = PacingAdvice.STEADY.label,
            recommendedTones = listOfNotNull(
                pool.firstOrNull { it.contains("自然") } ?: pool.firstOrNull(),
                pool.firstOrNull { it.contains("留白") }
            ).distinct().take(2),
            track = JudgeTrack.TRACK_A_LLM.label,
            fromCache = false
        )
    }

    private fun JsonObject.stringAny(vararg keys: String): String? {
        for (k in keys) {
            val v = (this[k] as? JsonPrimitive)?.contentOrNull
            if (!v.isNullOrBlank()) return v
        }
        return null
    }

    private fun JsonObject.floatAny(vararg keys: String): Float? {
        for (k in keys) {
            val p = this[k] as? JsonPrimitive ?: continue
            p.floatOrNull?.let { return it }
            p.contentOrNull?.replace("%", "")?.trim()?.toFloatOrNull()?.let { return it }
        }
        return null
    }

    private fun JsonObject.intAny(vararg keys: String): Int? {
        for (k in keys) {
            val p = this[k] as? JsonPrimitive ?: continue
            p.intOrNull?.let { return it }
            p.floatOrNull?.let { return it.toInt() }
            p.contentOrNull?.trim()?.toFloatOrNull()?.let { return it.toInt() }
        }
        return null
    }
}
