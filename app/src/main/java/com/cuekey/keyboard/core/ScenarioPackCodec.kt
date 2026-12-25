package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.EntityFieldDef
import com.cuekey.keyboard.model.JudgeSchema
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.QuickRefineAction
import com.cuekey.keyboard.model.ScenarioPack
import com.cuekey.keyboard.model.ToneStyle
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * JSON export/import codec for individual ScenarioPack sharing ("AI cell lexicon").
 * V2.3.0:
 * - Adds schemaVersion = 1 validation and safe defaults for optional/non-core fields
 *   (id, icon, description, quickRefines, judgeSchema.pacingOptions, tone.id, etc.).
 * - Automatically strips Markdown code fences (```json ... ```) when pasted from LLMs.
 * - Translates raw kotlinx.serialization errors into user-friendly Chinese messages.
 */
object ScenarioPackCodec {

    private val prettyJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
        coerceInputValues = true
        isLenient = true
    }

    private val defaultQuickRefines = listOf(
        QuickRefineAction("qr_short", "短一点", "把回复压缩成更简短自然的 1 句话，去冗余，保留核心意思。"),
        QuickRefineAction("qr_soft", "更温和", "缓和语气、增加自然亲和感，不生硬不说教。"),
        QuickRefineAction("qr_split", "拆成两句", "拆成连续两条极短微信气泡（每条 <= 18 字），像真人分两下发出。", splitIntoTwo = true)
    )

    fun exportToJson(pack: ScenarioPack): String {
        val normalized = pack.copy(schemaVersion = ScenarioPack.CURRENT_SCHEMA_VERSION)
        return prettyJson.encodeToString(normalized)
    }

    fun importFromJson(
        rawJson: String,
        existingIds: Set<String> = emptySet()
    ): Result<ScenarioPack> {
        val cleaned = stripMarkdownCodeFence(rawJson)
        if (cleaned.isEmpty()) {
            return Result.failure(IllegalArgumentException("导入内容为空，请粘贴或选择有效的场景包 JSON。"))
        }
        if (!cleaned.startsWith("{")) {
            return Result.failure(
                IllegalArgumentException("格式不正确：场景包 JSON 必须以 { 开头（单个场景包对象），请检查是否复制完整。")
            )
        }
        return try {
            val parsed = prettyJson.decodeFromString<ScenarioPack>(cleaned)

            if (parsed.schemaVersion > ScenarioPack.CURRENT_SCHEMA_VERSION) {
                return Result.failure(
                    IllegalArgumentException(
                        "该场景包版本（schemaVersion=${parsed.schemaVersion}）高于当前 CueKey 支持的版本（${ScenarioPack.CURRENT_SCHEMA_VERSION}），请先更新应用后再导入。"
                    )
                )
            }

            val cleanName = parsed.name.trim()
            if (cleanName.isEmpty()) {
                return Result.failure(
                    IllegalArgumentException("缺少必填字段「name」（场景名称），例如 \"name\": \"外贸跟单\"。")
                )
            }

            val cleanIntents = parsed.judgeSchema.intents
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            if (cleanIntents.isEmpty()) {
                return Result.failure(
                    IllegalArgumentException("缺少必填字段「judgeSchema.intents」（至少需要 1 个意图分类字符串）。")
                )
            }

            val cleanTones = parsed.tones.mapIndexedNotNull { idx, tone ->
                val toneName = tone.name.trim()
                if (toneName.isEmpty()) return@mapIndexedNotNull null
                val toneId = tone.id.trim().ifEmpty { "tone_${idx + 1}" }
                val toneGuidance = tone.guidance.trim().ifEmpty { "以「$toneName」的风格自然得体地回复。" }
                ToneStyle(id = toneId, name = toneName, guidance = toneGuidance)
            }
            if (cleanTones.isEmpty()) {
                return Result.failure(
                    IllegalArgumentException("缺少必填字段「tones」（至少需要 1 个包含 name 的回复策略档位）。")
                )
            }

            val cleanPacings = parsed.judgeSchema.pacingOptions
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .ifEmpty { JudgeSchema.DEFAULT_PACING_OPTIONS }

            val cleanJudgeSchema = JudgeSchema(
                intents = cleanIntents,
                riskLabel = parsed.judgeSchema.riskLabel.trim().ifEmpty { "分寸风险" },
                riskDescription = parsed.judgeSchema.riskDescription.trim().ifEmpty { "0 极稳妥，9 极高风险" },
                pacingOptions = cleanPacings,
                cautionThreshold = parsed.judgeSchema.cautionThreshold.coerceIn(1, 9),
                cautionHint = parsed.judgeSchema.cautionHint.trim()
                    .ifEmpty { "当前信号偏高风险，建议谨慎核实后再回复或礼貌留白" }
            )

            val cleanQuickRefines = parsed.quickRefines.mapIndexedNotNull { idx, action ->
                val label = action.label.trim()
                if (label.isEmpty()) return@mapIndexedNotNull null
                val actionId = action.id.trim().ifEmpty { "qr_${idx + 1}" }
                val instruction = action.instruction.trim().ifEmpty { "按「$label」的方向微调当前回复，保持口语自然。" }
                QuickRefineAction(
                    id = actionId,
                    label = label,
                    instruction = instruction,
                    splitIntoTwo = action.splitIntoTwo
                )
            }.ifEmpty { defaultQuickRefines }

            val cleanEntityFields = parsed.entityFields.mapNotNull { field ->
                val key = field.key.trim()
                val label = field.label.trim()
                if (key.isEmpty() || label.isEmpty()) null
                else EntityFieldDef(key = key, label = label, hint = field.hint.trim())
            }

            val builtInIds = BuiltInScenarioPacks.all().map { it.id }.toSet()
            val candidateId = parsed.id.trim()
            val safeId = when {
                candidateId.isEmpty() || candidateId in builtInIds || candidateId in existingIds ->
                    "custom_${UUID.randomUUID().toString().take(8)}"
                else -> candidateId
            }

            Result.success(
                parsed.copy(
                    schemaVersion = ScenarioPack.CURRENT_SCHEMA_VERSION,
                    id = safeId,
                    name = cleanName,
                    icon = parsed.icon.trim().ifEmpty { ScenarioPack.DEFAULT_ICON },
                    description = parsed.description.trim().ifEmpty { "自定义场景能力包：$cleanName" },
                    boundPackages = parsed.boundPackages.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                    judgeSchema = cleanJudgeSchema,
                    tones = cleanTones,
                    quickRefines = cleanQuickRefines,
                    guardrails = parsed.guardrails.map { it.trim() }.filter { it.isNotEmpty() },
                    entityFields = cleanEntityFields,
                    knowledgeSnippets = parsed.knowledgeSnippets.map { it.trim() }.filter { it.isNotEmpty() },
                    quickFollowUps = parsed.quickFollowUps.map { it.trim() }.filter { it.isNotEmpty() },
                    builtIn = false
                )
            )
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException(toFriendlyChineseError(e)))
        }
    }

    fun cloneAsCustom(source: ScenarioPack, newName: String = "${source.name}（自定义）"): ScenarioPack {
        return source.copy(
            schemaVersion = ScenarioPack.CURRENT_SCHEMA_VERSION,
            id = "custom_${UUID.randomUUID().toString().take(8)}",
            name = newName.trim().ifEmpty { "${source.name}（自定义）" },
            builtIn = false
        )
    }

    internal fun stripMarkdownCodeFence(raw: String): String {
        val trimmed = raw.trim().removePrefix("\uFEFF").trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewLine = trimmed.indexOf('\n')
        if (firstNewLine < 0) return trimmed
        val withoutOpen = trimmed.substring(firstNewLine + 1)
        val closeIdx = withoutOpen.lastIndexOf("```")
        return if (closeIdx >= 0) withoutOpen.substring(0, closeIdx).trim() else withoutOpen.trim()
    }

    internal fun toFriendlyChineseError(e: Throwable): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("Expected start of the array", ignoreCase = true) ||
                msg.contains("Expected JsonArray", ignoreCase = true) ->
                "字段类型有误：列表型字段（如 intents / tones / guardrails / quickRefines）必须使用方括号 [ ... ] 格式。"
            msg.contains("Expected start of the object", ignoreCase = true) ||
                msg.contains("Expected JsonObject", ignoreCase = true) ->
                "字段类型有误：对象型字段（如 judgeSchema 或 tones 中的每一项）必须使用花括号 { ... } 格式。"
            msg.contains("Unexpected JSON token", ignoreCase = true) ||
                msg.contains("Expected quotation mark", ignoreCase = true) ||
                msg.contains("Expected colon", ignoreCase = true) ||
                msg.contains("Expected end of the object", ignoreCase = true) ||
                msg.contains("EOF", ignoreCase = true) ->
                "JSON 语法有误：请检查是否漏写了双引号、逗号或大括号，或复制时被截断。"
            msg.contains("Failed to parse int", ignoreCase = true) ||
                msg.contains("Numeric value", ignoreCase = true) ->
                "数字字段格式有误：schemaVersion 和 cautionThreshold 请填写整数（例如 1 和 7）。"
            msg.contains("boolean", ignoreCase = true) ->
                "布尔字段格式有误：splitIntoTwo 和 builtIn 请填写 true 或 false（不加引号）。"
            e is SerializationException ->
                "JSON 结构无法识别：请确认顶层包含 name、judgeSchema.intents 和 tones，且符合 CueKey 场景包规范。"
            else ->
                "场景包 JSON 解析失败，请检查文件是否为标准 UTF-8 JSON 格式。"
        }
    }
}

/**
 * Safely merges user-confirmed extracted facts into a PersonaProfile without duplicates
 * and without ever mutating the Generic persona or unconfirmed items.
 */
object FactMemoryMerger {

    fun mergeConfirmedFacts(
        persona: PersonaProfile,
        confirmedFacts: List<String>
    ): PersonaProfile {
        if (persona.isGeneric) return persona
        val cleanNew = confirmedFacts
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinct()
        if (cleanNew.isEmpty()) return persona

        val existing = persona.preferencesAndTaboos.trim()
        val toAppend = cleanNew.filter { fact -> !existing.contains(fact) }
        if (toAppend.isEmpty()) return persona

        val joined = toAppend.joinToString("；")
        val updatedNotes = if (existing.isEmpty()) {
            "【聊天沉淀】$joined"
        } else {
            "$existing；$joined"
        }
        return persona.copy(preferencesAndTaboos = updatedNotes)
    }
}
