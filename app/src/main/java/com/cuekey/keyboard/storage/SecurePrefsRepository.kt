package com.cuekey.keyboard.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.cuekey.keyboard.BuildConfig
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
import java.util.concurrent.Executors

/**
 * Local storage repository:
 * - API keys (OpenAI/SiliconFlow + Jev Track B) and SelfProfile are stored in
 *   EncryptedSharedPreferences backed by Android Keystore AES256-GCM.
 * - Non-secret settings (models, personas, tones) are stored in app-private SharedPreferences
 *   with write-through in-memory caches so Main Thread reads NEVER repeatedly deserialize JSON.
 * - Use [getInstance] across Activity and IME to share the warm in-memory cache process-wide.
 */
class SecurePrefsRepository(context: Context) {

    private val appContext = context.applicationContext

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cachedConfig: AiConfig? = null

    @Volatile
    private var cachedSelfProfile: SelfProfile? = null

    @Volatile
    private var cachedPersonas: List<PersonaProfile>? = null

    @Volatile
    private var cachedScenarioPacks: List<ScenarioPack>? = null

    @Volatile
    private var cachedAppBindings: Map<String, String>? = null

    @Volatile
    private var cachedApiKey: String? = null

    @Volatile
    private var cachedJevApiKey: String? = null

    @Volatile
    private var cachedActivePersonaId: String? = null

    @Volatile
    private var cachedActiveScenarioId: String? = null

    @Volatile
    private var secretsWarmed: Boolean = false

    @Volatile
    var isHardwareEncrypted: Boolean = true
        private set

    private val appPrefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(PREFS_APP, Context.MODE_PRIVATE)
    }

    private val secretPrefsLock = Any()

    @Volatile
    private var secretPrefsInstance: SharedPreferences? = null

    private val secretPrefs: SharedPreferences
        get() = secretPrefsInstance ?: synchronized(secretPrefsLock) {
            secretPrefsInstance ?: createSecretPrefsLocked().also {
                secretPrefsInstance = it
                secretsWarmed = true
            }
        }

    private fun createSecretPrefsLocked(): SharedPreferences {
        fun buildEncrypted(): SharedPreferences {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                appContext,
                PREFS_SECRETS,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
        return try {
            val enc = buildEncrypted()
            isHardwareEncrypted = true
            enc
        } catch (firstErr: Exception) {
            // Only wipe PREFS_SECRETS on genuine cryptographic/keyset corruption;
            // NEVER wipe user keys on transient Binder/Direct-Boot/lock-screen exceptions!
            val isCryptoCorruption = isKeysetCorruptionException(firstErr)
            if (isCryptoCorruption) {
                try {
                    appContext.deleteSharedPreferences(PREFS_SECRETS)
                    val recovered = buildEncrypted()
                    isHardwareEncrypted = true
                    return recovered
                } catch (_: Exception) {
                }
            }
            isHardwareEncrypted = false
            if (BuildConfig.DEBUG) {
                appContext.getSharedPreferences(PREFS_SECRETS_FALLBACK, Context.MODE_PRIVATE)
            } else {
                InMemoryEphemeralPrefs()
            }
        }
    }

    private fun isKeysetCorruptionException(err: Throwable): Boolean {
        var cur: Throwable? = err
        while (cur != null) {
            val name = cur.javaClass.name
            if (cur is java.security.GeneralSecurityException ||
                name.contains("AEADBadTagException") ||
                name.contains("KeyPermanentlyInvalidatedException") ||
                name.contains("InvalidProtocolBufferException")
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    /**
     * Pre-warms Keystore + EncryptedSharedPreferences on a background thread so cold start
     * never stalls the Main Thread on Keystore Binder IPC.
     */
    fun warmupSecretsAsync(onReady: (() -> Unit)? = null) {
        if (secretsWarmed) {
            onReady?.invoke()
            return
        }
        warmupExecutor.execute {
            try {
                val prefs = secretPrefs
                cachedApiKey = prefs.getString(KEY_API_KEY, "").orEmpty()
                cachedJevApiKey = prefs.getString(KEY_JEV_API_KEY, "").orEmpty()
                val rawProfile = prefs.getString(KEY_SELF_PROFILE, null)
                cachedSelfProfile = decodeSelfProfile(rawProfile)
            } catch (_: Exception) {
            } finally {
                onReady?.invoke()
            }
        }
    }

    fun isSecretsReady(): Boolean = secretsWarmed

    fun getApiKey(): String {
        cachedApiKey?.let { return it }
        return secretPrefs.getString(KEY_API_KEY, "").orEmpty().also { cachedApiKey = it }
    }

    fun setApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        cachedApiKey = trimmed
        secretPrefs.edit().putString(KEY_API_KEY, trimmed).apply()
    }

    fun hasApiKey(): Boolean = getApiKey().isNotBlank()

    fun getJevApiKey(): String {
        cachedJevApiKey?.let { return it }
        return secretPrefs.getString(KEY_JEV_API_KEY, "").orEmpty().also { cachedJevApiKey = it }
    }

    fun setJevApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        cachedJevApiKey = trimmed
        secretPrefs.edit().putString(KEY_JEV_API_KEY, trimmed).apply()
    }

    fun getConfig(): AiConfig {
        cachedConfig?.let { return it }
        val raw = appPrefs.getString(KEY_AI_CONFIG, null)
        val parsed = if (raw == null) {
            AiConfig()
        } else {
            try {
                json.decodeFromString<AiConfig>(raw).withNormalizedKeyboardHeight()
            } catch (_: Exception) {
                AiConfig()
            }
        }
        cachedConfig = parsed
        return parsed
    }

    fun saveConfig(config: AiConfig) {
        val normalized = config.withNormalizedKeyboardHeight()
        cachedConfig = normalized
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

    fun getCoolDownHoldJson(): String? = secretPrefs.getString(KEY_COOLDOWN_HOLD, null)

    fun saveCoolDownHoldJson(rawJson: String?) {
        if (rawJson.isNullOrBlank()) {
            secretPrefs.edit().remove(KEY_COOLDOWN_HOLD).apply()
        } else {
            secretPrefs.edit().putString(KEY_COOLDOWN_HOLD, rawJson).apply()
        }
    }

    fun getSelfProfile(): SelfProfile {
        cachedSelfProfile?.let { return it }
        val raw = secretPrefs.getString(KEY_SELF_PROFILE, null)
        return decodeSelfProfile(raw).also { cachedSelfProfile = it }
    }

    fun saveSelfProfile(profile: SelfProfile) {
        val normalized = profile.copy(
            facts = profile.facts.trim(),
            styleAndTaboos = profile.styleAndTaboos.trim()
        )
        cachedSelfProfile = normalized
        secretPrefs.edit()
            .putString(KEY_SELF_PROFILE, encodeSelfProfile(normalized))
            .apply()
    }

    fun getAppPackageBindings(): Map<String, String> {
        cachedAppBindings?.let { return it }
        val raw = appPrefs.getString(KEY_APP_PACKAGE_BINDINGS, null)
        val parsed = if (raw == null) {
            emptyMap()
        } else {
            try {
                json.decodeFromString<Map<String, String>>(raw)
            } catch (_: Exception) {
                emptyMap()
            }
        }
        cachedAppBindings = parsed
        return parsed
    }

    fun saveAppPackageBindings(bindings: Map<String, String>) {
        cachedAppBindings = bindings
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
        cachedPersonas?.let { return it }
        val raw = appPrefs.getString(KEY_PERSONAS, null)
        val parsed = if (raw == null) {
            PersonaProfile.defaults()
        } else {
            try {
                val list = json.decodeFromString<List<PersonaProfile>>(raw)
                list.ifEmpty { PersonaProfile.defaults() }
            } catch (_: Exception) {
                PersonaProfile.defaults()
            }
        }
        cachedPersonas = parsed
        return parsed
    }

    fun savePersonas(personas: List<PersonaProfile>) {
        val safe = personas.ifEmpty { PersonaProfile.defaults() }
        cachedPersonas = safe
        appPrefs.edit().putString(KEY_PERSONAS, json.encodeToString(safe)).apply()
        val activeId = getActivePersonaId()
        if (activeId != PersonaProfile.GENERIC_ID && safe.none { it.id == activeId }) {
            setActivePersonaId(safe.first().id)
        }
    }

    fun getActivePersonaId(): String {
        cachedActivePersonaId?.let { return it }
        val id = appPrefs.getString(KEY_ACTIVE_PERSONA_ID, null)
            ?: getPersonas().first().id
        cachedActivePersonaId = id
        return id
    }

    fun setActivePersonaId(id: String) {
        cachedActivePersonaId = id
        appPrefs.edit().putString(KEY_ACTIVE_PERSONA_ID, id).apply()
    }

    fun getScenarioPacks(): List<ScenarioPack> {
        cachedScenarioPacks?.let { return it }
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
        val result = if (stored.isEmpty()) {
            builtIns
        } else {
            val storedById = stored.associateBy { it.id }
            val merged = stored.toMutableList()
            for (builtIn in builtIns) {
                if (builtIn.id !in storedById) {
                    merged.add(builtIn)
                }
            }
            merged
        }
        cachedScenarioPacks = result
        return result
    }

    fun saveScenarioPacks(packs: List<ScenarioPack>) {
        val safe = packs.ifEmpty { BuiltInScenarioPacks.all() }
        cachedScenarioPacks = safe
        appPrefs.edit().putString(KEY_SCENARIO_PACKS, json.encodeToString(safe)).apply()
        val activeId = getActiveScenarioPackId()
        if (safe.none { it.id == activeId }) {
            setActiveScenarioPackId(safe.first().id)
        }
    }

    fun getActiveScenarioPackId(): String {
        cachedActiveScenarioId?.let { return it }
        val id = appPrefs.getString(KEY_ACTIVE_SCENARIO_ID, null)
            ?: BuiltInScenarioPacks.ID_FRIENDS
        cachedActiveScenarioId = id
        return id
    }

    fun setActiveScenarioPackId(id: String) {
        cachedActiveScenarioId = id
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
        private const val KEY_COOLDOWN_HOLD = "cooldown_hold_json"
        private const val KEY_AI_CONFIG = "ai_config_json"
        private const val KEY_SCENARIO_PACKS = "scenario_packs_json"
        private const val KEY_ACTIVE_SCENARIO_ID = "active_scenario_pack_id"
        private const val KEY_APP_PACKAGE_BINDINGS = "app_package_bindings_json"
        private const val KEY_PERSONAS = "persona_profiles_json"
        private const val KEY_ACTIVE_PERSONA_ID = "active_persona_id"
        private const val KEY_TONES = "tone_styles_json"
        private const val KEY_LAST_SILENT_UPDATE_CHECK_MS = "last_silent_update_check_ms"

        private val warmupExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "CueKey-PrefsWarmup").apply { isDaemon = true }
        }

        @Volatile
        private var sharedInstance: SecurePrefsRepository? = null

        fun getInstance(context: Context): SecurePrefsRepository {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: SecurePrefsRepository(context.applicationContext).also {
                    sharedInstance = it
                }
            }
        }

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

    /**
     * Fail-closed ephemeral SharedPreferences used ONLY in release builds if Android Keystore
     * fails permanently — guarantees secrets are never silently written in plaintext to disk.
     */
    private class InMemoryEphemeralPrefs : SharedPreferences {
        private val map = java.util.concurrent.ConcurrentHashMap<String, Any>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? =
            (key?.let { map[it] } as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (key?.let { map[it] } as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (key?.let { map[it] } as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (key?.let { map[it] } as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (key?.let { map[it] } as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = key != null && map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = HashMap<String, Any?>()
            private var clearAll = false
            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null) pending[key] = value; return this
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) pending[key] = value; return this
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) pending[key] = value; return this
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) pending[key] = value; return this
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) pending[key] = value; return this
            }
            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) pending[key] = null; return this
            }
            override fun clear(): SharedPreferences.Editor { clearAll = true; return this }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) map.clear()
                for ((k, v) in pending) {
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
        }
    }
}
