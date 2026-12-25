package com.cuekey.keyboard.media

/**
 * Pure JVM-testable metadata record representing a MediaStore image row.
 */
data class MediaImageRecord(
    val id: Long,
    val displayName: String,
    val bucketName: String,
    val relativePath: String,
    val dateAddedSec: Long,
    val dateModifiedSec: Long,
    val sizeBytes: Long,
    val isPending: Boolean = false,
    val dateTakenMs: Long = 0L
) {
    /**
     * Unified millisecond timestamp resilient to Chinese ROM MediaStore quirks where
     * DATE_TAKEN (ms), DATE_ADDED (sec), and DATE_MODIFIED (sec) can diverge.
     */
    val effectiveTimestampMs: Long
        get() = maxOf(
            dateTakenMs.coerceAtLeast(0L),
            dateAddedSec.coerceAtLeast(0L) * 1000L,
            dateModifiedSec.coerceAtLeast(0L) * 1000L
        )

    val effectiveTimestampSec: Long
        get() = effectiveTimestampMs / 1000L

    val uniqueKey: String
        get() = "$id|$displayName|$sizeBytes|$effectiveTimestampMs"
}

enum class ScreenshotFreshnessTier {
    /** <= 3 minutes: fresh screenshot, zero warning. */
    FRESH,
    /** > 3 minutes and <= 15 minutes: mild reminder only, allowed to proceed normally. */
    MILD_WARNING,
    /** > 15 minutes: stale screenshot, blocked by default before OCR / persona switch / LLM. */
    BLOCKED_STALE
}

data class ScreenshotFreshnessAssessment(
    val tier: ScreenshotFreshnessTier,
    val ageMs: Long,
    val ageShortLabel: String,
    val ageHumanPhrase: String,
    val mildNotice: String?,
    val blockTitle: String?,
    val blockBody: String?
) {
    val shouldBlockByDefault: Boolean
        get() = tier == ScreenshotFreshnessTier.BLOCKED_STALE
}

/**
 * Pure JVM-testable selection, 3-tier freshness assessment, age formatting, & retry logic
 * for finding the latest completed screenshot.
 */
object ScreenshotSelector {

    const val FRESH_SCREENSHOT_MAX_MS = 3 * 60_000L
    const val MILD_STALE_SCREENSHOT_MAX_MS = 15 * 60_000L
    const val STALE_SCREENSHOT_THRESHOLD_MS = FRESH_SCREENSHOT_MAX_MS

    fun isScreenshotRecord(record: MediaImageRecord): Boolean {
        val haystack = "${record.relativePath} ${record.bucketName} ${record.displayName}".lowercase()
        return haystack.contains("screenshot") ||
            haystack.contains("screen_shot") ||
            haystack.contains("screencapture") ||
            haystack.contains("screen_capture") ||
            haystack.contains("screencap") ||
            haystack.contains("screen_cap") ||
            haystack.contains("截屏") ||
            haystack.contains("截图")
    }

    fun hasPendingScreenshot(records: List<MediaImageRecord>): Boolean {
        return records.any { (it.isPending || it.sizeBytes <= 0L) && isScreenshotRecord(it) }
    }

    /**
     * Selects the newest completed (non-pending, non-empty) screenshot using strict Kotlin-side sorting
     * on unified millisecond timestamp max(DATE_TAKEN, DATE_ADDED*1000, DATE_MODIFIED*1000) and _ID DESC.
     * Falls back to the newest completed image if no screenshot folder/name matches.
     */
    fun selectLatestCompleted(records: List<MediaImageRecord>): MediaImageRecord? {
        val completed = records
            .filter { !it.isPending && it.sizeBytes > 0L }
            .sortedWith(
                compareByDescending<MediaImageRecord> { it.effectiveTimestampMs }
                    .thenByDescending { it.dateTakenMs }
                    .thenByDescending { it.dateModifiedSec }
                    .thenByDescending { it.dateAddedSec }
                    .thenByDescending { it.id }
            )
        if (completed.isEmpty()) return null
        return completed.firstOrNull { isScreenshotRecord(it) } ?: completed.first()
    }

    fun ageSeconds(capturedAtMs: Long, nowMs: Long = System.currentTimeMillis()): Long {
        if (capturedAtMs <= 0L) return 0L
        return ((nowMs - capturedAtMs).coerceAtLeast(0L)) / 1000L
    }

    fun assessFreshness(
        capturedAtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): ScreenshotFreshnessAssessment {
        if (capturedAtMs <= 0L) {
            return ScreenshotFreshnessAssessment(
                tier = ScreenshotFreshnessTier.FRESH,
                ageMs = 0L,
                ageShortLabel = "刚截屏",
                ageHumanPhrase = "刚截屏",
                mildNotice = null,
                blockTitle = null,
                blockBody = null
            )
        }
        val ageMs = (nowMs - capturedAtMs).coerceAtLeast(0L)
        val ageShort = formatScreenshotAgeShort(capturedAtMs, nowMs)
        val agePhrase = formatAgeHumanPhrase(ageMs)

        return when {
            ageMs <= FRESH_SCREENSHOT_MAX_MS -> ScreenshotFreshnessAssessment(
                tier = ScreenshotFreshnessTier.FRESH,
                ageMs = ageMs,
                ageShortLabel = ageShort,
                ageHumanPhrase = agePhrase,
                mildNotice = null,
                blockTitle = null,
                blockBody = null
            )
            ageMs <= MILD_STALE_SCREENSHOT_MAX_MS -> ScreenshotFreshnessAssessment(
                tier = ScreenshotFreshnessTier.MILD_WARNING,
                ageMs = ageMs,
                ageShortLabel = ageShort,
                ageHumanPhrase = agePhrase,
                mildNotice = "截图已有 $agePhrase（轻提醒，可继续）",
                blockTitle = null,
                blockBody = null
            )
            else -> ScreenshotFreshnessAssessment(
                tier = ScreenshotFreshnessTier.BLOCKED_STALE,
                ageMs = ageMs,
                ageShortLabel = ageShort,
                ageHumanPhrase = agePhrase,
                mildNotice = null,
                blockTitle = "检测到 $agePhrase 前的旧截图，已默认暂停读取",
                blockBody = "为防止旧图误切对象串台和浪费 Token，已暂停本次 OCR 与生成。请先重新截屏，或点击下方「仍要读取旧图」确认继续。"
            )
        }
    }

    fun isStaleScreenshot(capturedAtMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        return assessFreshness(capturedAtMs, nowMs).tier != ScreenshotFreshnessTier.FRESH
    }

    fun formatAgeHumanPhrase(ageMs: Long): String {
        val sec = (ageMs.coerceAtLeast(0L)) / 1000L
        return when {
            sec < 60L -> "${sec.coerceAtLeast(1L)} 秒"
            sec < 3600L -> "${(sec / 60L).coerceAtLeast(1L)} 分钟"
            else -> "${(sec / 3600L).coerceAtLeast(1L)} 小时"
        }
    }

    fun formatScreenshotAgeShort(capturedAtMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (capturedAtMs <= 0L) return "刚截屏"
        val sec = ageSeconds(capturedAtMs, nowMs)
        return when {
            sec < 60L -> "${sec.coerceAtLeast(1L)}秒前截图"
            sec < 3600L -> "${sec / 60L}分钟前截图"
            else -> "${sec / 3600L}小时前截图"
        }
    }

    fun buildStaleScreenshotWarning(capturedAtMs: Long, nowMs: Long = System.currentTimeMillis()): String? {
        val assessment = assessFreshness(capturedAtMs, nowMs)
        return when (assessment.tier) {
            ScreenshotFreshnessTier.FRESH -> null
            ScreenshotFreshnessTier.MILD_WARNING -> assessment.mildNotice
            ScreenshotFreshnessTier.BLOCKED_STALE ->
                "读到的是 ${assessment.ageHumanPhrase} 前的旧截图，已默认拦截以防串台，请先截屏或点「仍要读取旧图」"
        }
    }

    /**
     * Polls the snapshot provider briefly when a newly taken screenshot is still flushing
     * (IS_PENDING = 1 / SIZE = 0) or when the latest visible screenshot still equals the
     * previously processed one right after the user took a second screenshot.
     */
    fun selectWithPendingRetry(
        previousScreenshotKey: String?,
        maxAttempts: Int = 6,
        sleepFn: (Long) -> Unit = { Thread.sleep(it) },
        delayMs: Long = 280L,
        queryRecords: () -> List<MediaImageRecord>
    ): MediaImageRecord? {
        var best: MediaImageRecord? = null
        val attempts = maxAttempts.coerceAtLeast(1)
        for (attempt in 1..attempts) {
            val records = queryRecords()
            val candidate = selectLatestCompleted(records)
            val pendingNow = hasPendingScreenshot(records)

            if (candidate != null) {
                best = candidate
                val isNewerThanPrevious = previousScreenshotKey.isNullOrBlank() ||
                    candidate.uniqueKey != previousScreenshotKey
                if (isNewerThanPrevious && !pendingNow) {
                    return candidate
                }
            }

            if (attempt < attempts) {
                // Retry if a screenshot is still pending OR we only see the old screenshot so far
                val shouldRetry = pendingNow ||
                    candidate == null ||
                    (!previousScreenshotKey.isNullOrBlank() && candidate.uniqueKey == previousScreenshotKey)
                if (!shouldRetry) break
                sleepFn(delayMs)
            }
        }
        return best
    }
}
