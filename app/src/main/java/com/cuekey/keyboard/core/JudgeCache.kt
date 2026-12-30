package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.JudgeResult
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory TTL cache (default 5 minutes) for Stage 1 Judge results.
 * Allows "换一批" and tone switching on the same context to reuse the judgment
 * and directly re-run Stage 2 Draft without extra Judge latency/cost.
 */
class JudgeCache(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    private data class Entry(
        val result: JudgeResult,
        val storedAtMs: Long
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    fun buildKey(
        mode: AssistMode,
        contextText: String,
        personaFingerprint: String,
        trackKey: String
    ): String {
        val normalized = contextText.trim().replace(Regex("\\s+"), " ")
        return "${mode.name}|$trackKey|$personaFingerprint|$normalized"
    }

    fun get(key: String): JudgeResult? {
        val entry = entries[key] ?: return null
        val age = nowProvider() - entry.storedAtMs
        if (age > ttlMs) {
            entries.remove(key)
            return null
        }
        return entry.result.copy(fromCache = true)
    }

    fun put(key: String, result: JudgeResult) {
        pruneExpired()
        entries[key] = Entry(result.copy(fromCache = false), nowProvider())
        if (entries.size > MAX_ENTRIES) {
            val oldestKey = entries.entries.minByOrNull { it.value.storedAtMs }?.key
            if (oldestKey != null && oldestKey != key) {
                entries.remove(oldestKey)
            }
        }
    }

    fun clear() {
        entries.clear()
    }

    fun size(): Int {
        pruneExpired()
        return entries.size
    }

    private fun pruneExpired() {
        val now = nowProvider()
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            if (now - item.value.storedAtMs > ttlMs) {
                iterator.remove()
            }
        }
    }

    companion object {
        const val DEFAULT_TTL_MS = 5 * 60 * 1000L // 5 minutes
        const val MAX_ENTRIES = 24
    }
}
