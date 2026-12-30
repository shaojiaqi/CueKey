package com.cuekey.keyboard.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Restrained "Pause & Weigh" 10-minute cool-down vault ("半拍冷静舱").
 * When CueKey detects high conflict/impulse risk (risk >= 6) or a natural closing turn,
 * users can stash their draft/context for 10 minutes with one tap, clear the input box,
 * and step away with dignity — persisted to app-private SharedPreferences so drafts
 * survive IME process death during the cool-down window.
 */
@Serializable
data class CoolDownHoldItem(
    val draftText: String,
    val contextSummary: String,
    val riskScore: Int,
    val riskReason: String,
    val personaName: String,
    val createdAtMs: Long,
    val releaseAtMs: Long
) {
    fun remainingMs(nowMs: Long = System.currentTimeMillis()): Long =
        (releaseAtMs - nowMs).coerceAtLeast(0L)

    fun isCoolDownComplete(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs >= releaseAtMs

    fun formatCountdownLabel(nowMs: Long = System.currentTimeMillis()): String {
        val remMs = remainingMs(nowMs)
        if (remMs <= 0L) return "已冷静完成 · 可回看"
        val totalSec = (remMs + 999L) / 1000L
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return if (mins > 0L) {
            "冷静中 剩 ${mins}分${if (secs > 0L) "${secs}秒" else ""}"
        } else {
            "冷静中 剩 ${secs}秒"
        }
    }

    fun previewSnippet(): String {
        val raw = draftText.ifBlank { contextSummary }.replace(Regex("\\s+"), " ").trim()
        return if (raw.length > 18) raw.take(18) + "…" else raw
    }

    companion object {
        const val DEFAULT_HOLD_DURATION_MS = 10 * 60_000L
        const val MAX_RETENTION_MS = 24 * 60 * 60_000L
    }
}

object CoolDownHoldStore {

    private const val LEGACY_PREFS_NAME = "cuekey_cooldown_hold"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Volatile
    private var secureRepo: com.cuekey.keyboard.storage.SecurePrefsRepository? = null

    @Volatile
    private var activeHold: CoolDownHoldItem? = null

    @Synchronized
    fun init(context: Context) {
        if (secureRepo != null) return
        val appCtx = context.applicationContext
        val repo = com.cuekey.keyboard.storage.SecurePrefsRepository.getInstance(appCtx)
        secureRepo = repo
        // Remove any legacy plaintext cooldown prefs file so sensitive drafts stay encrypted only
        runCatching { appCtx.deleteSharedPreferences(LEGACY_PREFS_NAME) }
        if (activeHold == null) {
            val raw = runCatching { repo.getCoolDownHoldJson() }.getOrNull()
            if (!raw.isNullOrBlank()) {
                activeHold = runCatching { json.decodeFromString<CoolDownHoldItem>(raw) }.getOrNull()
            }
        }
    }

    @Synchronized
    fun hold(
        draftText: String,
        contextSummary: String,
        riskScore: Int,
        riskReason: String,
        personaName: String,
        nowMs: Long = System.currentTimeMillis(),
        durationMs: Long = CoolDownHoldItem.DEFAULT_HOLD_DURATION_MS,
        persistToDisk: Boolean = true
    ): CoolDownHoldItem {
        val item = CoolDownHoldItem(
            draftText = draftText.trim(),
            contextSummary = contextSummary.trim(),
            riskScore = riskScore.coerceIn(0, 9),
            riskReason = riskReason.trim(),
            personaName = personaName.trim(),
            createdAtMs = nowMs,
            releaseAtMs = nowMs + durationMs.coerceAtLeast(1_000L)
        )
        activeHold = item
        if (persistToDisk) persistLocked(item)
        return item
    }

    @Synchronized
    fun peek(nowMs: Long = System.currentTimeMillis()): CoolDownHoldItem? {
        val item = activeHold ?: return null
        if (nowMs - item.createdAtMs > CoolDownHoldItem.MAX_RETENTION_MS) {
            activeHold = null
            persistLocked(null)
            return null
        }
        return item
    }

    @Synchronized
    fun clear() {
        activeHold = null
        persistLocked(null)
    }

    private fun persistLocked(item: CoolDownHoldItem?) {
        val repo = secureRepo ?: return
        runCatching {
            if (item == null) {
                repo.saveCoolDownHoldJson(null)
            } else {
                repo.saveCoolDownHoldJson(json.encodeToString(item))
            }
        }
    }
}
