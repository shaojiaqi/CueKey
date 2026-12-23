package com.aireply.keyboard.media

import kotlin.math.max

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
    val isPending: Boolean = false
) {
    val effectiveTimestampSec: Long
        get() = max(dateAddedSec, dateModifiedSec)

    val uniqueKey: String
        get() = "$id|$displayName|$sizeBytes|$dateModifiedSec"
}

/**
 * Pure JVM-testable selection & retry logic for finding the latest completed screenshot.
 */
object ScreenshotSelector {

    fun isScreenshotRecord(record: MediaImageRecord): Boolean {
        val haystack = "${record.relativePath} ${record.bucketName} ${record.displayName}".lowercase()
        return haystack.contains("screenshot") ||
            haystack.contains("screen_shot") ||
            haystack.contains("screencapture") ||
            haystack.contains("screen_capture") ||
            haystack.contains("截屏") ||
            haystack.contains("截图")
    }

    fun hasPendingScreenshot(records: List<MediaImageRecord>): Boolean {
        return records.any { (it.isPending || it.sizeBytes <= 0L) && isScreenshotRecord(it) }
    }

    /**
     * Selects the newest completed (non-pending, non-empty) screenshot.
     * Falls back to the newest completed image if no screenshot folder/name matches.
     */
    fun selectLatestCompleted(records: List<MediaImageRecord>): MediaImageRecord? {
        val completed = records
            .filter { !it.isPending && it.sizeBytes > 0L }
            .sortedWith(
                compareByDescending<MediaImageRecord> { it.effectiveTimestampSec }
                    .thenByDescending { it.dateModifiedSec }
                    .thenByDescending { it.dateAddedSec }
                    .thenByDescending { it.id }
            )
        if (completed.isEmpty()) return null
        return completed.firstOrNull { isScreenshotRecord(it) } ?: completed.first()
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
