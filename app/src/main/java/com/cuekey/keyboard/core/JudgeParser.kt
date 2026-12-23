package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.IntentCategory
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.JudgeTrack
import com.cuekey.keyboard.model.PacingAdvice
import com.cuekey.keyboard.model.ScenarioPack
import com.cuekey.keyboard.model.ToneStyle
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
 * Fault-tolerant parser for Stage 1 Judge JSON (Track A LLM & Track B Jev systemone),
 * driven by the active ScenarioPack's JudgeSchema.
 */
object JudgeParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun stripReasoningAndFences(raw: String): String {
        var cleaned = raw.trim()
        cleaned = cleaned.replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "").trim()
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
        availableToneNames: List<String> = ToneStyle.DEFAULT_NAMES,
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating
    ): JudgeResult {
        val effectiveTones = availableToneNames.ifEmpty {
            scenarioPack.tones.map { it.name }.ifEmpty { ToneStyle.DEFAULT_NAMES }
        }
        val jsonText = extractFirstJsonObject(rawContent)
            ?: return fallbackJudge(
                reason = "模型未返回标准 JSON，已启用保守研判兜底。",
                availableToneNames = effectiveTones,
                scenarioPack = scenarioPack
            )

        return try {
            val obj = json.parseToJsonElement(jsonText).jsonObject
            parseFromJsonObject(obj, JudgeTrack.TRACK_A_LLM, effectiveTones, scenarioPack)
        } catch (_: Exception) {
            fallbackJudge(
                reason = "研判 JSON 解析异常，已切换保守策略。",
                availableToneNames = effectiveTones,
                scenarioPack = scenarioPack
            )
        }
    }

    fun parseTrackBJev(
        rawContent: String,
        availableToneNames: List<String> = ToneStyle.DEFAULT_NAMES,
        scenarioPack: ScenarioPack = BuiltInScenarioPacks.dating
    ): JudgeResult? {
        val effectiveTones = availableToneNames.ifEmpty {
            scenarioPack.tones.map { it.name }.ifEmpty { ToneStyle.DEFAULT_NAMES }
        }
        val jsonText = extractFirstJsonObject(rawContent) ?: return null
        return try {
            val root = json.parseToJsonElement(jsonText).jsonObject
            val payload = (root["data"] as? JsonObject)
                ?: (root["result"] as? JsonObject)
                ?: root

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
            parseFromJsonObject(JsonObject(merged), JudgeTrack.TRACK_B_JEV, effectiveTones, scenarioPack)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseFromJsonObject(
        obj: JsonObject,
        track: JudgeTrack,
        availableToneNames: List<String>,
        scenarioPack: ScenarioPack
    ): JudgeResult {
        val schema = scenarioPack.judgeSchema
        val rawIntent = obj.stringAny("intent", "top_intent", "category")
        val resolvedIntent = resolveSchemaOption(
            raw = rawIntent,
            allowed = schema.intents,
            datingFallback = { IntentCategory.fromLabel(rawIntent).label }
        )

        val rawConfidence = obj.floatAny("confidence", "score", "probability") ?: 0.72f
        val normalizedConf = if (rawConfidence > 1f && rawConfidence <= 100f) {
            rawConfidence / 100f
        } else {
            rawConfidence
        }.coerceIn(0f, 1f)

        val rawRisk = obj.intAny("risk", "riskScore", "risk_score")
            ?: defaultRiskFor(resolvedIntent)
        val clampedRisk = rawRisk.coerceIn(0, 9)

        val rawPacing = obj.stringAny("pacing", "rhythm", "pace")
        val resolvedPacing = if (rawPacing.isNullOrBlank()) {
            defaultPacingFor(schema.pacingOptions, clampedRisk)
        } else {
            resolveSchemaOption(
                raw = rawPacing,
                allowed = schema.pacingOptions,
                datingFallback = { PacingAdvice.fromLabel(rawPacing).label }
            )
        }

        val subtext = obj.stringAny("subtext", "interpretation", "summary")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "结合当前场景先稳妥接住核心诉求，留意对方边界。"

        val riskReason = obj.stringAny("riskReason", "risk_reason", "warning", "pitfall")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "注意措辞分寸，避免越界承诺或过度情绪化。"

        val rawTones = extractStringList(obj["recommendedTones"] ?: obj["recommended_tones"] ?: obj["tones"])
        val canonicalTones = canonicalizeTones(rawTones, availableToneNames)
            .ifEmpty { defaultTonesFor(resolvedIntent, availableToneNames) }
            .take(2)

        val extractedFacts = extractStringList(
            obj["extractedFacts"] ?: obj["extracted_facts"] ?: obj["newFacts"]
        ).map { it.trim() }.filter { it.length in 2..40 }.distinct().take(5)

        val detectedOtherLanguage = CrossLingualResolver.normalizeLanguageCode(
            obj.stringAny("detectedOtherLanguage", "detected_other_language", "otherLanguage", "other_language")
        )
        val originalGistInUiLang = obj.stringAny(
            "originalGistInUiLang", "original_gist_in_ui_lang", "originalGist", "gist"
        )?.trim().orEmpty()

        val cautionBanner = computeCautionBanner(
            intent = resolvedIntent,
            risk = clampedRisk,
            threshold = schema.cautionThreshold,
            hint = schema.cautionHint
        )

        return JudgeResult(
            intent = resolvedIntent,
            confidence = normalizedConf,
            subtext = subtext,
            risk = clampedRisk,
            riskReason = riskReason,
            pacing = resolvedPacing,
            recommendedTones = canonicalTones,
            track = track.label,
            fromCache = false,
            riskLabel = schema.riskLabel,
            cautionBanner = cautionBanner,
            extractedFacts = extractedFacts,
            detectedOtherLanguage = detectedOtherLanguage,
            originalGistInUiLang = originalGistInUiLang
        )
    }

    private fun computeCautionBanner(
        intent: String,
        risk: Int,
        threshold: Int,
        hint: String
    ): String? {
        val isColdOrReject = intent.contains("冷淡") ||
            intent.contains("敷衍") ||
            intent.contains("拒") ||
            intent.contains("甩锅") ||
            intent.contains("诱导承诺") ||
            intent.contains("红旗") ||
            intent.contains("急症")
        return if (risk >= threshold || isColdOrReject) {
            hint.ifBlank { "高风险或低投入信号，建议暂缓回复或礼貌结束" }
        } else {
            null
        }
    }

    private fun resolveSchemaOption(
        raw: String?,
        allowed: List<String>,
        datingFallback: () -> String
    ): String {
        if (allowed.isEmpty()) return datingFallback()
        if (raw.isNullOrBlank()) return allowed.first()
        val trimmed = raw.trim()
        allowed.firstOrNull { it == trimmed }?.let { return it }
        allowed.firstOrNull { trimmed.contains(it) || it.contains(trimmed) }?.let { return it }
        // Check dating canonical mapping if allowed list matches dating schema
        val datingCandidate = datingFallback()
        if (datingCandidate in allowed) return datingCandidate
        // Keyword overlap fallback
        val best = allowed.maxByOrNull { option ->
            option.count { ch -> ch in trimmed }
        }
        return best ?: allowed.first()
    }

    private fun extractStringList(element: JsonElement?): List<String> {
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
                    raw.contains("幽默") || raw.contains("调侃") || raw.contains("轻松") -> pool.firstOrNull { it.contains("幽默") || it.contains("调侃") }
                    raw.contains("情绪") || raw.contains("共情") || raw.contains("安抚") -> pool.firstOrNull { it.contains("情绪") || it.contains("温和") }
                    raw.contains("推进") || raw.contains("升温") || raw.contains("约") -> pool.firstOrNull { it.contains("推进") || it.contains("约") }
                    raw.contains("留白") || raw.contains("拉扯") || raw.contains("克制") -> pool.firstOrNull { it.contains("留白") || it.contains("边界") }
                    raw.contains("礼貌") || raw.contains("收尾") || raw.contains("拒绝") -> pool.firstOrNull { it.contains("收尾") || it.contains("拒") }
                    else -> null
                }
            if (fuzzy != null) resolved.add(fuzzy)
        }
        return resolved.toList()
    }

    private fun defaultRiskFor(intent: String): Int = when {
        intent.contains("拒") || intent.contains("诱导") || intent.contains("甩锅") -> 8
        intent.contains("试探") || intent.contains("不满") || intent.contains("批评") -> 7
        intent.contains("冷淡") || intent.contains("敷衍") -> 6
        intent.contains("安抚") || intent.contains("焦虑") -> 5
        else -> 2
    }

    private fun defaultPacingFor(pacingOptions: List<String>, risk: Int): String {
        if (pacingOptions.isEmpty()) return PacingAdvice.STEADY.label
        return when {
            risk >= 7 -> pacingOptions.last()
            risk <= 2 -> pacingOptions.first()
            else -> pacingOptions[pacingOptions.size / 2]
        }
    }

    private fun defaultTonesFor(intent: String, availableToneNames: List<String>): List<String> {
        val pool = availableToneNames.ifEmpty { ToneStyle.DEFAULT_NAMES }
        if (intent.contains("拒") || intent.contains("冷淡") || intent.contains("敷衍")) {
            val safe = pool.filter { it.contains("收尾") || it.contains("留白") || it.contains("边界") || it.contains("拒") }
            if (safe.isNotEmpty()) return safe.take(2)
        }
        return pool.take(minOf(2, pool.size))
    }

    private fun fallbackJudge(
        reason: String,
        availableToneNames: List<String>,
        scenarioPack: ScenarioPack
    ): JudgeResult {
        val schema = scenarioPack.judgeSchema
        val pool = availableToneNames.ifEmpty { ToneStyle.DEFAULT_NAMES }
        return JudgeResult(
            intent = schema.intents.getOrElse(1) { schema.intents.firstOrNull() ?: IntentCategory.CASUAL_POLITENESS.label },
            confidence = 0.5f,
            subtext = reason,
            risk = 4,
            riskReason = "上下文信息有限，建议保持简短自然、留有余地。",
            pacing = schema.pacingOptions.getOrElse(1) { schema.pacingOptions.firstOrNull() ?: PacingAdvice.STEADY.label },
            recommendedTones = pool.take(minOf(2, pool.size)),
            track = JudgeTrack.TRACK_A_LLM.label,
            fromCache = false,
            riskLabel = schema.riskLabel,
            cautionBanner = null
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
