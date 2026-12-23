package com.aireply.keyboard.media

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

/**
 * Pure JVM-testable selection, age formatting, & retry logic for finding the latest completed screenshot.
 */
object ScreenshotSelector {

    const val STALE_SCREENSHOT_THRESHOLD_MS = 60_000L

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

    fun isStaleScreenshot(capturedAtMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (capturedAtMs <= 0L) return false
        return (nowMs - capturedAtMs) > STALE_SCREENSHOT_THRESHOLD_MS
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
        if (!isStaleScreenshot(capturedAtMs, nowMs)) return null
        val sec = ageSeconds(capturedAtMs, nowMs)
        val agePhrase = when {
            sec < 3600L -> "${(sec / 60L).coerceAtLeast(1L)} 分钟"
            else -> "${(sec / 3600L).coerceAtLeast(1L)} 小时"
        }
        return "读到的是 $agePhrase 前的旧截图，请先截屏或检查相册全部允许权限"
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
