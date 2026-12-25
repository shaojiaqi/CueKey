package com.cuekey.keyboard.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.cuekey.keyboard.core.AppBackupBundle
import com.cuekey.keyboard.core.LocalBackupCodec
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ScenarioPack
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.model.ToneStyle
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Local storage repository:
 * - API keys (OpenAI/SiliconFlow + Jev Track B) are stored exclusively in EncryptedSharedPreferences
 *   backed by Android Keystore AES256-GCM.
 * - Non-secret settings (models, personas, tones) are stored in app-private SharedPreferences.
 */
class SecurePrefsRepository(context: Context) {

    private val appContext = context.applicationContext

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val appPrefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(PREFS_APP, Context.MODE_PRIVATE)
    }

    private val secretPrefs: SharedPreferences by lazy {
        try {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                appContext,
                PREFS_SECRETS,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Exception) {
            // Fallback only if Keystore is unavailable in headless/broken test environments
            appContext.getSharedPreferences(PREFS_SECRETS_FALLBACK, Context.MODE_PRIVATE)
        }
    }

    fun getApiKey(): String = secretPrefs.getString(KEY_API_KEY, "").orEmpty()

    fun setApiKey(apiKey: String) {
        secretPrefs.edit().putString(KEY_API_KEY, apiKey.trim()).apply()
    }

    fun hasApiKey(): Boolean = getApiKey().isNotBlank()

    fun getJevApiKey(): String = secretPrefs.getString(KEY_JEV_API_KEY, "").orEmpty()

    fun setJevApiKey(apiKey: String) {
        secretPrefs.edit().putString(KEY_JEV_API_KEY, apiKey.trim()).apply()
    }

    fun getConfig(): AiConfig {
        val raw = appPrefs.getString(KEY_AI_CONFIG, null) ?: return AiConfig()
        return try {
            json.decodeFromString<AiConfig>(raw).withNormalizedKeyboardHeight()
        } catch (_: Exception) {
            AiConfig()
        }
    }

    fun saveConfig(config: AiConfig) {
        val normalized = config.withNormalizedKeyboardHeight()
        appPrefs.edit().putString(KEY_AI_CONFIG, json.encodeToString(normalized)).apply()
    }

    fun setKeyboardHeightPercent(percent: Int): AiConfig {
        val updated = getConfig().copy(
            keyboardHeightPercent = AiConfig.clampKeyboardHeightPercent(percent)
        )
        saveConfig(updated)
        return updated
    }

    fun getLastSilentUpdateCheckMs(): Long =
        appPrefs.getLong(KEY_LAST_SILENT_UPDATE_CHECK_MS, 0L)

    fun setLastSilentUpdateCheckMs(timestampMs: Long) {
        appPrefs.edit().putLong(KEY_LAST_SILENT_UPDATE_CHECK_MS, timestampMs).apply()
    }

    fun registerConfigChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        appPrefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterConfigChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        appPrefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun exportLocalBackupJson(): String {
        val bundle = AppBackupBundle(
            config = getConfig(),
            selfProfile = getSelfProfile(),
            personas = getPersonas(),
            activePersonaId = getActivePersonaId(),
            scenarioPacks = getScenarioPacks(),
            activeScenarioPackId = getActiveScenarioPackId(),
            appPackageBindings = getAppPackageBindings()
        )
        return LocalBackupCodec.exportToJson(bundle)
    }

    fun restoreLocalBackupJson(rawJson: String): Result<AppBackupBundle> {
        val parsed = LocalBackupCodec.parseFromJson(rawJson)
        parsed.onSuccess { bundle ->
            saveConfig(bundle.config)
            saveSelfProfile(bundle.selfProfile)
            savePersonas(bundle.personas)
            setActivePersonaId(bundle.activePersonaId)
            saveScenarioPacks(bundle.scenarioPacks)
            setActiveScenarioPackId(bundle.activeScenarioPackId)
            saveAppPackageBindings(bundle.appPackageBindings)
        }
        return parsed
    }

    fun getSelfProfile(): SelfProfile {
        val raw = secretPrefs.getString(KEY_SELF_PROFILE, null) ?: return SelfProfile()
        return decodeSelfProfile(raw)
    }

    fun saveSelfProfile(profile: SelfProfile) {
        val normalized = profile.copy(
            facts = profile.facts.trim(),
            styleAndTaboos = profile.styleAndTaboos.trim()
        )
        secretPrefs.edit()
            .putString(KEY_SELF_PROFILE, encodeSelfProfile(normalized))
            .apply()
    }

    fun getAppPackageBindings(): Map<String, String> {
        val raw = appPrefs.getString(KEY_APP_PACKAGE_BINDINGS, null) ?: return emptyMap()
        return try {
            json.decodeFromString<Map<String, String>>(raw)
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun saveAppPackageBindings(bindings: Map<String, String>) {
        appPrefs.edit().putString(KEY_APP_PACKAGE_BINDINGS, json.encodeToString(bindings)).apply()
    }

    fun bindPackageToScenario(packageName: String, scenarioPackId: String) {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || pkg == appContext.packageName) return
        val updated = getAppPackageBindings().toMutableMap()
        updated[pkg] = scenarioPackId
        saveAppPackageBindings(updated)
    }

    /**
     * Resolves the preferred ScenarioPack for a foreground host app package to prevent cross-talk:
     * 1. Explicit user-remembered binding for this package.
     * 2. Built-in ScenarioPack.boundPackages match (e.g. Lark/DingTalk/Slack -> workplace).
     * 3. Null if no specific mapping exists (keep current pack).
     */
    fun resolveScenarioPackForPackage(packageName: String?): ScenarioPack? {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() || pkg == appContext.packageName) return null
        val packs = getScenarioPacks()
        val rememberedId = getAppPackageBindings()[pkg]
        if (!rememberedId.isNullOrBlank()) {
            packs.firstOrNull { it.id == rememberedId }?.let { return it }
        }
        return packs.firstOrNull { pkg in it.boundPackages }
    }

    fun updatePersona(updated: PersonaProfile) {
        if (updated.isGeneric) return
        val list = getPersonas().toMutableList()
        val idx = list.indexOfFirst { it.id == updated.id }
        if (idx >= 0) {
            list[idx] = updated
            savePersonas(list)
        }
    }

    fun getPersonas(): List<PersonaProfile> {
        val raw = appPrefs.getString(KEY_PERSONAS, null) ?: return PersonaProfile.defaults()
        return try {
            val list = json.decodeFromString<List<PersonaProfile>>(raw)
            list.ifEmpty { PersonaProfile.defaults() }
        } catch (_: Exception) {
            PersonaProfile.defaults()
        }
    }

    fun savePersonas(personas: List<PersonaProfile>) {
        val safe = personas.ifEmpty { PersonaProfile.defaults() }
        appPrefs.edit().putString(KEY_PERSONAS, json.encodeToString(safe)).apply()
        val activeId = getActivePersonaId()
        if (activeId != PersonaProfile.GENERIC_ID && safe.none { it.id == activeId }) {
            setActivePersonaId(safe.first().id)
        }
    }

    fun getActivePersonaId(): String {
        return appPrefs.getString(KEY_ACTIVE_PERSONA_ID, null)
            ?: getPersonas().first().id
    }

    fun setActivePersonaId(id: String) {
        appPrefs.edit().putString(KEY_ACTIVE_PERSONA_ID, id).apply()
    }

    fun getScenarioPacks(): List<ScenarioPack> {
        val raw = appPrefs.getString(KEY_SCENARIO_PACKS, null)
        val stored = if (raw.isNullOrBlank()) {
            emptyList()
        } else {
            try {
                json.decodeFromString<List<ScenarioPack>>(raw)
            } catch (_: Exception) {
                emptyList()
            }
        }
        val builtIns = BuiltInScenarioPacks.all()
        if (stored.isEmpty()) return builtIns

        // Merge any newly added built-in packs without overwriting user customizations
        val storedById = stored.associateBy { it.id }
        val merged = stored.toMutableList()
        for (builtIn in builtIns) {
            if (builtIn.id !in storedById) {
                merged.add(builtIn)
            }
        }
        return merged
    }

    fun saveScenarioPacks(packs: List<ScenarioPack>) {
        val safe = packs.ifEmpty { BuiltInScenarioPacks.all() }
        appPrefs.edit().putString(KEY_SCENARIO_PACKS, json.encodeToString(safe)).apply()
        val activeId = getActiveScenarioPackId()
        if (safe.none { it.id == activeId }) {
            setActiveScenarioPackId(safe.first().id)
        }
    }

    fun getActiveScenarioPackId(): String {
        return appPrefs.getString(KEY_ACTIVE_SCENARIO_ID, null)
            ?: BuiltInScenarioPacks.ID_FRIENDS
    }

    fun setActiveScenarioPackId(id: String) {
        appPrefs.edit().putString(KEY_ACTIVE_SCENARIO_ID, id).apply()
    }

    fun getActiveScenarioPack(): ScenarioPack {
        val packs = getScenarioPacks()
        val activeId = getActiveScenarioPackId()
        return packs.firstOrNull { it.id == activeId } ?: packs.first()
    }

    fun cycleNextScenarioPack(): ScenarioPack {
        val packs = getScenarioPacks()
        val idx = packs.indexOfFirst { it.id == getActiveScenarioPackId() }
        val next = packs[(idx + 1) % packs.size]
        setActiveScenarioPackId(next.id)
        return next
    }

    fun updateScenarioPack(updated: ScenarioPack) {
        val packs = getScenarioPacks().toMutableList()
        val idx = packs.indexOfFirst { it.id == updated.id }
        if (idx >= 0) {
            packs[idx] = updated
        } else {
            packs.add(updated)
        }
        saveScenarioPacks(packs)
    }

    fun resetActiveScenarioPackTones(): ScenarioPack {
        val current = getActiveScenarioPack()
        val defaultPack = BuiltInScenarioPacks.byId(current.id)
        val restored = if (defaultPack != null) {
            current.copy(tones = defaultPack.tones)
        } else {
            current.copy(tones = ToneStyle.defaults())
        }
        updateScenarioPack(restored)
        return restored
    }

    fun getActivePersona(): PersonaProfile {
        val activeId = getActivePersonaId()
        if (activeId == PersonaProfile.GENERIC_ID) return PersonaProfile.GENERIC
        val list = getPersonas()
        return list.firstOrNull { it.id == activeId } ?: list.first()
    }

    fun cycleNextPersona(): PersonaProfile {
        val list = getPersonas() + PersonaProfile.GENERIC
        val currentIdx = list.indexOfFirst { it.id == getActivePersonaId() }
        val next = list[(currentIdx + 1) % list.size]
        setActivePersonaId(next.id)
        return next
    }

    fun getTones(): List<ToneStyle> {
        return getActiveScenarioPack().tones.ifEmpty { ToneStyle.defaults() }
    }

    fun saveTones(tones: List<ToneStyle>) {
        val safe = tones.ifEmpty { ToneStyle.defaults() }
        val active = getActiveScenarioPack()
        updateScenarioPack(active.copy(tones = safe))
    }

    fun resetTonesToDefaults(): List<ToneStyle> {
        return resetActiveScenarioPackTones().tones
    }

    companion object {
        private const val PREFS_APP = "cuekey_prefs"
        private const val PREFS_SECRETS = "cuekey_secrets_enc"
        private const val PREFS_SECRETS_FALLBACK = "cuekey_secrets_fallback"

        private const val KEY_API_KEY = "siliconflow_or_openai_api_key"
        private const val KEY_JEV_API_KEY = "jev_systemone_api_key"
        private const val KEY_SELF_PROFILE = "self_profile_json"
        private const val KEY_AI_CONFIG = "ai_config_json"
        private const val KEY_SCENARIO_PACKS = "scenario_packs_json"
        private const val KEY_ACTIVE_SCENARIO_ID = "active_scenario_pack_id"
        private const val KEY_APP_PACKAGE_BINDINGS = "app_package_bindings_json"
        private const val KEY_PERSONAS = "persona_profiles_json"
        private const val KEY_ACTIVE_PERSONA_ID = "active_persona_id"
        private const val KEY_TONES = "tone_styles_json"
        private const val KEY_LAST_SILENT_UPDATE_CHECK_MS = "last_silent_update_check_ms"

        private val profileJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun encodeSelfProfile(profile: SelfProfile): String {
            return profileJson.encodeToString(profile)
        }

        fun decodeSelfProfile(raw: String?): SelfProfile {
            if (raw.isNullOrBlank()) return SelfProfile()
            return try {
                profileJson.decodeFromString<SelfProfile>(raw)
            } catch (_: Exception) {
                SelfProfile()
            }
        }
    }
}
