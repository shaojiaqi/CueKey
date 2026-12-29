package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ScenarioPack
import com.cuekey.keyboard.model.SelfProfile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Portable full local user data backup bundle.
 * Security: Strictly excludes all API keys (SiliconFlow/OpenAI & Jev Track B).
 */
@Serializable
data class AppBackupBundle(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long = System.currentTimeMillis(),
    val apiKeysExcluded: Boolean = true,
    val config: AiConfig = AiConfig(),
    val selfProfile: SelfProfile = SelfProfile(),
    val personas: List<PersonaProfile> = PersonaProfile.defaults(),
    val activePersonaId: String = PersonaProfile.defaults().first().id,
    val scenarioPacks: List<ScenarioPack> = BuiltInScenarioPacks.all(),
    val activeScenarioPackId: String = BuiltInScenarioPacks.ID_FRIENDS,
    val appPackageBindings: Map<String, String> = emptyMap()
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

object LocalBackupCodec {

    private val prettyJson = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun exportToJson(bundle: AppBackupBundle): String {
        val sanitized = bundle.copy(
            apiKeysExcluded = true,
            config = bundle.config.withNormalizedKeyboardHeight()
        )
        return prettyJson.encodeToString(sanitized)
    }

    fun parseFromJson(rawJson: String): Result<AppBackupBundle> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("备份内容为空"))
        }
        return try {
            val bundle = prettyJson.decodeFromString<AppBackupBundle>(trimmed)
            if (bundle.personas.isEmpty()) {
                return Result.failure(IllegalArgumentException("备份文件缺少有效的对象档案列表"))
            }
            if (bundle.scenarioPacks.isEmpty()) {
                return Result.failure(IllegalArgumentException("备份文件缺少有效的场景能力包"))
            }
            Result.success(
                bundle.copy(
                    apiKeysExcluded = true,
                    config = bundle.config.withNormalizedKeyboardHeight()
                )
            )
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("备份 JSON 解析失败，请确认文件格式正确"))
        }
    }
}
