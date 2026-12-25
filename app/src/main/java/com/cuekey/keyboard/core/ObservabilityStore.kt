package com.cuekey.keyboard.core

import android.content.Context
import android.content.SharedPreferences
import com.cuekey.keyboard.model.AiConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
enum class TelemetryEntryType(val label: String) {
    OCR("离线 OCR"),
    VOICE("语音识别"),
    JUDGE("局势研判"),
    DRAFT("起草/微调"),
    ASK_AI("问AI"),
    TYPO_FIX("语音纠错"),
    UPDATE("应用更新")
}

/**
 * Pure metadata call record stored in a local 40-entry ring buffer.
 * Strict Privacy Invariant: NEVER contains raw chat text, user drafts, or API keys.
 */
@Serializable
data class TelemetryEvent(
    val timestampMs: Long,
    val entryType: TelemetryEntryType,
    val durationMs: Long,
    val stageTimingsMs: Map<String, Long> = emptyMap(),
    val model: String = "",
    val usedFallbackModel: Boolean = false,
    val scenarioPackId: String = "",
    val targetLanguage: String = "",
    val detectedLanguage: String = "",
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val httpStatus: Int? = null,
    val success: Boolean = true,
    val errorSummary: String = "",
    val judgeCacheHit: Boolean = false
)

/**
 * Temporary in-memory-only debug trace (enabled manually, auto-expires after 15 min or on background).
 * NEVER persisted to disk.
 */
data class DebugTraceEntry(
    val timestampMs: Long,
    val label: String,
    val sanitizedOcrStructure: String = "",
    val promptSummary: String = "",
    val responseSummary: String = ""
)

data class TelemetrySummary(
    val totalEvents: Int,
    val successCount: Int,
    val failureCount: Int,
    val cacheHitCount: Int,
    val fallbackCount: Int,
    val totalPromptTokens: Int,
    val totalCompletionTokens: Int,
    val avgDurationMs: Long,
    val recentErrors: List<String>
)

object DiagnosticSanitizer {

    private val apiKeyRegex = Regex("(?:sk|pk|rk|key|gh[pousr])[-_][A-Za-z0-9_\\-]{6,}", RegexOption.IGNORE_CASE)
    private val bearerRegex = Regex("Bearer\\s+[A-Za-z0-9._\\-]{6,}", RegexOption.IGNORE_CASE)
    private val inlineSecretRegex = Regex("(api[_-]?key|token|secret|password|authorization)\\s*[:=]\\s*[^\\s,;&\"']+", RegexOption.IGNORE_CASE)
    private val emailRegex = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
    private val cnPhoneRegex = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")
    private val urlQueryRegex = Regex("(https?://[^\\s?#]+)\\?[^\\s#]+", RegexOption.IGNORE_CASE)
    private val urlAuthRegex = Regex("(https?://)([^/@\\s]+)@", RegexOption.IGNORE_CASE)
    private val privateHostRegex = Regex(
        "(https?://(?:\\[REDACTED_AUTH\\]@)?)(?:localhost|127\\.\\d+\\.\\d+\\.\\d+|10\\.\\d+\\.\\d+\\.\\d+|192\\.168\\.\\d+\\.\\d+|172\\.(?:1[6-9]|2\\d|3[0-1])\\.\\d+\\.\\d+)(:\\d+)?",
        RegexOption.IGNORE_CASE
    )

    fun maskSensitiveText(raw: String): String {
        if (raw.isEmpty()) return ""
        var out = raw
        out = bearerRegex.replace(out, "Bearer [REDACTED]")
        out = apiKeyRegex.replace(out, "[REDACTED_KEY]")
        out = inlineSecretRegex.replace(out) { m -> "${m.groupValues[1]}=[REDACTED]" }
        out = urlAuthRegex.replace(out) { m -> "${m.groupValues[1]}[REDACTED_AUTH]@" }
        out = urlQueryRegex.replace(out) { m -> "${m.groupValues[1]}?[REDACTED_QUERY]" }
        out = privateHostRegex.replace(out) { m -> "${m.groupValues[1]}[PRIVATE_HOST]" }
        out = emailRegex.replace(out, "[REDACTED_EMAIL]")
        out = cnPhoneRegex.replace(out, "[REDACTED_PHONE]")
        return out
    }

    fun maskEndpointUrl(rawUrl: String): String {
        val clean = rawUrl.trim()
        if (clean.isEmpty()) return "(empty)"
        return maskSensitiveText(clean)
    }

    /**
     * Produces a safe non-identifying summary of prompt/response text (metadata length + masked short hint).
     */
    fun summarizePayloadForDebug(raw: String, maxPreviewChars: Int = 24): String {
        val singleLine = raw.replace(Regex("\\s+"), " ").trim()
        val masked = maskSensitiveText(singleLine)
        val preview = if (masked.length > maxPreviewChars) masked.take(maxPreviewChars) + "…" else masked
        return "chars=${raw.length} | $preview"
    }
}

interface TelemetryStorage {
    fun readJson(): String?
    fun writeJson(json: String)
    fun clear()
}

class InMemoryTelemetryStorage : TelemetryStorage {
    @Volatile
    private var payload: String? = null

    override fun readJson(): String? = payload
    override fun writeJson(json: String) {
        payload = json
    }

    override fun clear() {
        payload = null
    }
}

class SharedPrefsTelemetryStorage(context: Context) : TelemetryStorage {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun readJson(): String? = prefs.getString(KEY_EVENTS, null)

    override fun writeJson(json: String) {
        prefs.edit().putString(KEY_EVENTS, json).apply()
    }

    override fun clear() {
        prefs.edit().remove(KEY_EVENTS).apply()
    }

    companion object {
        private const val PREFS_NAME = "cuekey_observability"
        private const val KEY_EVENTS = "ring_buffer_events_v1"
    }
}

/**
 * Pure local, zero-SDK observability store:
 * - Persists ONLY metadata for the latest [maxEvents] (40) operations (zero chat body, zero API keys).
 * - Supports a manual 15-minute in-memory-only debug trace mode that auto-expires or clears on background.
 */
class ObservabilityStore(
    private val storage: TelemetryStorage = InMemoryTelemetryStorage(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val maxEvents: Int = DEFAULT_MAX_EVENTS,
    private val debugTtlMs: Long = DEFAULT_DEBUG_TTL_MS
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()
    private val events = ArrayDeque<TelemetryEvent>()
    private var loadedFromStorage = false

    // Temporary in-memory-only troubleshooting state (NEVER persisted)
    private var debugExpiresAtMs: Long = 0L
    private val inMemoryDebugTraces = ArrayDeque<DebugTraceEntry>()

    private fun ensureLoadedLocked() {
        if (loadedFromStorage) return
        loadedFromStorage = true
        val raw = storage.readJson()
        if (!raw.isNullOrBlank()) {
            try {
                val parsed = json.decodeFromString<List<TelemetryEvent>>(raw)
                events.clear()
                for (item in parsed.takeLast(maxEvents)) {
                    events.addLast(item)
                }
            } catch (_: Exception) {
                events.clear()
            }
        }
    }

    fun record(event: TelemetryEvent) {
        synchronized(lock) {
            ensureLoadedLocked()
            val sanitized = event.copy(
                timestampMs = if (event.timestampMs > 0L) event.timestampMs else clockMs(),
                durationMs = event.durationMs.coerceAtLeast(0L),
                model = DiagnosticSanitizer.maskSensitiveText(event.model).take(80),
                errorSummary = DiagnosticSanitizer.maskSensitiveText(event.errorSummary).take(140)
            )
            events.addLast(sanitized)
            while (events.size > maxEvents) {
                events.removeFirst()
            }
            persistLocked()
        }
    }

    fun getEvents(): List<TelemetryEvent> = synchronized(lock) {
        ensureLoadedLocked()
        events.toList()
    }

    fun clearEvents() = synchronized(lock) {
        events.clear()
        loadedFromStorage = true
        storage.clear()
    }

    fun enableTemporaryDebugMode(): Long = synchronized(lock) {
        val now = clockMs()
        debugExpiresAtMs = now + debugTtlMs
        debugExpiresAtMs
    }

    fun disableTemporaryDebugMode() = synchronized(lock) {
        debugExpiresAtMs = 0L
        inMemoryDebugTraces.clear()
    }

    fun onAppBackgrounded() {
        disableTemporaryDebugMode()
    }

    fun isDebugModeActive(): Boolean = synchronized(lock) {
        checkDebugExpiryLocked()
    }

    fun debugModeRemainingMs(): Long = synchronized(lock) {
        if (!checkDebugExpiryLocked()) return@synchronized 0L
        (debugExpiresAtMs - clockMs()).coerceAtLeast(0L)
    }

    fun recordDebugTrace(
        label: String,
        sanitizedOcrStructure: String = "",
        promptSummary: String = "",
        responseSummary: String = ""
    ) = synchronized(lock) {
        if (!checkDebugExpiryLocked()) return@synchronized
        inMemoryDebugTraces.addLast(
            DebugTraceEntry(
                timestampMs = clockMs(),
                label = label.take(40),
                sanitizedOcrStructure = DiagnosticSanitizer.maskSensitiveText(sanitizedOcrStructure).take(220),
                promptSummary = DiagnosticSanitizer.maskSensitiveText(promptSummary).take(160),
                responseSummary = DiagnosticSanitizer.maskSensitiveText(responseSummary).take(160)
            )
        )
        while (inMemoryDebugTraces.size > MAX_IN_MEMORY_TRACES) {
            inMemoryDebugTraces.removeFirst()
        }
    }

    fun getDebugTraces(): List<DebugTraceEntry> = synchronized(lock) {
        if (!checkDebugExpiryLocked()) return@synchronized emptyList()
        inMemoryDebugTraces.toList()
    }

    fun summarize(): TelemetrySummary {
        val list = getEvents()
        if (list.isEmpty()) {
            return TelemetrySummary(
                totalEvents = 0,
                successCount = 0,
                failureCount = 0,
                cacheHitCount = 0,
                fallbackCount = 0,
                totalPromptTokens = 0,
                totalCompletionTokens = 0,
                avgDurationMs = 0L,
                recentErrors = emptyList()
            )
        }
        val successCount = list.count { it.success }
        val failureCount = list.size - successCount
        val cacheHitCount = list.count { it.judgeCacheHit }
        val fallbackCount = list.count { it.usedFallbackModel }
        val promptTokens = list.sumOf { it.promptTokens.coerceAtLeast(0) }
        val completionTokens = list.sumOf { it.completionTokens.coerceAtLeast(0) }
        val avgDuration = list.sumOf { it.durationMs.coerceAtLeast(0L) } / list.size
        val recentErrors = list
            .filter { !it.success && it.errorSummary.isNotBlank() }
            .takeLast(5)
            .map { "[${it.entryType.label}] ${it.errorSummary}" }
        return TelemetrySummary(
            totalEvents = list.size,
            successCount = successCount,
            failureCount = failureCount,
            cacheHitCount = cacheHitCount,
            fallbackCount = fallbackCount,
            totalPromptTokens = promptTokens,
            totalCompletionTokens = completionTokens,
            avgDurationMs = avgDuration,
            recentErrors = recentErrors
        )
    }

    fun buildSanitizedDiagnosticReport(
        appVersion: String,
        deviceSummary: String,
        activeScenarioPackId: String,
        config: AiConfig
    ): String {
        val summary = summarize()
        val recent = getEvents().takeLast(20)
        val traces = getDebugTraces()
        val timeFmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

        val rawReport = buildString {
            appendLine("=== CueKey Sanitized Diagnostic Report ===")
            appendLine("AppVersion: v$appVersion")
            appendLine("Device: $deviceSummary")
            appendLine("ScenarioPack: $activeScenarioPackId | ReplyLang: ${config.replyLanguage.name} | UiLang: ${config.appLanguage.name}")
            appendLine("Endpoint: ${DiagnosticSanitizer.maskEndpointUrl(config.baseUrl)}")
            appendLine("Models: text=${config.textModel} | fallback=${config.fallbackTextModel.ifBlank { "(none)" }} | vl=${config.visionModel}")
            appendLine("VoiceEngine: ${config.voiceEngineType.name} | LocalModel: ${config.localAsrModelType.name} | ScreenshotEngine: ${config.screenshotEngineMode.name} | OneTapPref: ${config.oneTapCapturePreference.name}")
            appendLine("PrivacyMode: ${if (isDebugModeActive()) "TEMP_DEBUG_IN_MEMORY" else "STRICT_METADATA_ONLY"}")
            appendLine()
            appendLine("--- Usage Summary (last ${summary.totalEvents} records) ---")
            appendLine("Success/Fail: ${summary.successCount}/${summary.failureCount} | AvgLatency: ${summary.avgDurationMs}ms | JudgeCacheHit: ${summary.cacheHitCount} | ModelFallback: ${summary.fallbackCount}")
            appendLine("Tokens: prompt=${summary.totalPromptTokens}, completion=${summary.totalCompletionTokens}, total=${summary.totalPromptTokens + summary.totalCompletionTokens}")
            if (summary.recentErrors.isNotEmpty()) {
                appendLine("RecentErrors:")
                for (err in summary.recentErrors) {
                    appendLine("  - $err")
                }
            }
            appendLine()
            appendLine("--- Recent Calls (metadata only, zero chat body) ---")
            if (recent.isEmpty()) {
                appendLine("(no records yet)")
            } else {
                for (ev in recent) {
                    val ts = timeFmt.format(Date(ev.timestampMs))
                    val statusTag = if (ev.success) "OK" else "ERR"
                    val httpTag = ev.httpStatus?.let { " http=$it" } ?: ""
                    val cacheTag = if (ev.judgeCacheHit) " [CACHE]" else ""
                    val fbTag = if (ev.usedFallbackModel) " [FALLBACK]" else ""
                    val stages = if (ev.stageTimingsMs.isNotEmpty()) {
                        " stages=" + ev.stageTimingsMs.entries.joinToString(",") { "${it.key}:${it.value}ms" }
                    } else ""
                    val tokens = if (ev.promptTokens > 0 || ev.completionTokens > 0) {
                        " tok=${ev.promptTokens}/${ev.completionTokens}"
                    } else ""
                    val langs = if (ev.targetLanguage.isNotBlank() || ev.detectedLanguage.isNotBlank()) {
                        " lang=${ev.detectedLanguage.ifBlank { "-" }}->${ev.targetLanguage.ifBlank { "-" }}"
                    } else ""
                    val errText = if (!ev.success && ev.errorSummary.isNotBlank()) " err=${ev.errorSummary}" else ""
                    appendLine("[$ts] ${ev.entryType.name} $statusTag ${ev.durationMs}ms model=${ev.model.ifBlank { "-" }} pack=${ev.scenarioPackId.ifBlank { "-" }}$langs$tokens$httpTag$cacheTag$fbTag$stages$errText")
                }
            }
            if (traces.isNotEmpty()) {
                appendLine()
                appendLine("--- Temp In-Memory Debug Traces (auto-clears in 15m / background) ---")
                for (trace in traces) {
                    val ts = timeFmt.format(Date(trace.timestampMs))
                    appendLine("[$ts] ${trace.label}")
                    if (trace.sanitizedOcrStructure.isNotBlank()) appendLine("  ocr: ${trace.sanitizedOcrStructure}")
                    if (trace.promptSummary.isNotBlank()) appendLine("  prompt: ${trace.promptSummary}")
                    if (trace.responseSummary.isNotBlank()) appendLine("  response: ${trace.responseSummary}")
                }
            }
        }
        return DiagnosticSanitizer.maskSensitiveText(rawReport)
    }

    private fun checkDebugExpiryLocked(): Boolean {
        if (debugExpiresAtMs <= 0L) return false
        if (clockMs() >= debugExpiresAtMs) {
            debugExpiresAtMs = 0L
            inMemoryDebugTraces.clear()
            return false
        }
        return true
    }

    private fun persistLocked() {
        try {
            storage.writeJson(json.encodeToString(events.toList()))
        } catch (_: Exception) {
            // Never crash callers if prefs storage fails
        }
    }

    companion object {
        const val DEFAULT_MAX_EVENTS = 40
        const val DEFAULT_DEBUG_TTL_MS = 15L * 60L * 1000L
        private const val MAX_IN_MEMORY_TRACES = 10
    }
}

/**
 * Shared process-local holder initialized once from Application/Activity/IME context.
 */
object ObservabilityHub {
    @Volatile
    private var instance: ObservabilityStore? = null

    fun get(context: Context? = null): ObservabilityStore {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: run {
                val created = if (context != null) {
                    ObservabilityStore(SharedPrefsTelemetryStorage(context))
                } else {
                    ObservabilityStore(InMemoryTelemetryStorage())
                }
                instance = created
                created
            }
        }
    }
}
