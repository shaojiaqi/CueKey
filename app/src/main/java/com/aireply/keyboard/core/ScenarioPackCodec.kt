package com.aireply.keyboard.core

import com.aireply.keyboard.model.BuiltInScenarioPacks
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.ScenarioPack
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * JSON export/import codec for individual ScenarioPack sharing ("AI cell lexicon").
 */
object ScenarioPackCodec {

    private val prettyJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun exportToJson(pack: ScenarioPack): String {
        return prettyJson.encodeToString(pack)
    }

    fun importFromJson(
        rawJson: String,
        existingIds: Set<String> = emptySet()
    ): Result<ScenarioPack> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("导入内容为空"))
        }
        return try {
            val parsed = prettyJson.decodeFromString<ScenarioPack>(trimmed)
            if (parsed.name.isBlank()) {
                return Result.failure(IllegalArgumentException("场景包缺少 name 字段"))
            }
            if (parsed.judgeSchema.intents.isEmpty()) {
                return Result.failure(IllegalArgumentException("场景包缺少 judgeSchema.intents"))
            }
            if (parsed.tones.isEmpty()) {
                return Result.failure(IllegalArgumentException("场景包缺少 tones 策略档位"))
            }
            val builtInIds = BuiltInScenarioPacks.all().map { it.id }.toSet()
            val safeId = when {
                parsed.id.isBlank() || parsed.id in builtInIds || parsed.id in existingIds ->
                    "custom_${UUID.randomUUID().toString().take(8)}"
                else -> parsed.id.trim()
            }
            Result.success(parsed.copy(id = safeId, builtIn = false))
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("JSON 格式无效：${e.message?.take(80) ?: "解析失败"}"))
        }
    }

    fun cloneAsCustom(source: ScenarioPack, newName: String = "${source.name}（自定义）"): ScenarioPack {
        return source.copy(
            id = "custom_${UUID.randomUUID().toString().take(8)}",
            name = newName.trim().ifEmpty { "${source.name}（自定义）" },
            builtIn = false
        )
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
