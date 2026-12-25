package com.cuekey.keyboard.media

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Base64
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import kotlin.math.max

enum class MediaPermissionState {
    FULL,
    PARTIAL,
    NONE
}

data class EncodedScreenshot(
    val uniqueKey: String,
    val displayName: String,
    val base64Jpeg: String,
    val width: Int,
    val height: Int,
    val isSameAsPrevious: Boolean = false,
    val capturedAtMs: Long = 0L
)

data class LoadedScreenshotBitmap(
    val uniqueKey: String,
    val displayName: String,
    val bitmap: Bitmap,
    val isSameAsPrevious: Boolean = false,
    val capturedAtMs: Long = 0L
)

data class SelectedScreenshotMeta(
    val id: Long,
    val uniqueKey: String,
    val displayName: String,
    val isSameAsPrevious: Boolean = false,
    val capturedAtMs: Long = 0L
)

/**
 * Reads the latest completed screenshot from MediaStore without Accessibility or Screen Capture permissions.
 * Handles:
 * - Android 14/15 READ_MEDIA_VISUAL_USER_SELECTED partial photo access detection & user guidance.
 * - IS_PENDING / SIZE=0 flush delay immediately after taking a new screenshot.
 * - Cross-ROM screenshot naming/folders (Screenshots, DCIM/Screenshots, 截屏, 屏幕截图).
 */
object ScreenshotReader {

    fun requiredPermission(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    fun getPermissionState(context: Context): MediaPermissionState {
        val fullGranted = ContextCompat.checkSelfPermission(context, requiredPermission()) ==
            PackageManager.PERMISSION_GRANTED
        if (fullGranted) return MediaPermissionState.FULL

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val partialGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            ) == PackageManager.PERMISSION_GRANTED
            if (partialGranted) return MediaPermissionState.PARTIAL
        }
        return MediaPermissionState.NONE
    }

    fun hasReadPermission(context: Context): Boolean {
        return getPermissionState(context) == MediaPermissionState.FULL
    }

    fun selectLatestScreenshotMeta(
        context: Context,
        previousScreenshotKey: String? = null
    ): SelectedScreenshotMeta {
        val permState = getPermissionState(context)
        if (permState == MediaPermissionState.NONE) {
            throw SecurityException("尚未授予相册读取权限，请先在主 App「引导」页授予「全部允许」后重试。")
        }

        val selected = ScreenshotSelector.selectWithPendingRetry(
            previousScreenshotKey = previousScreenshotKey,
            maxAttempts = if (previousScreenshotKey.isNullOrBlank()) 4 else 6,
            delayMs = 300L
        ) {
            queryRecentImages(context)
        }

        if (selected == null) {
            if (permState == MediaPermissionState.PARTIAL) {
                throw SecurityException("当前仅授予了「部分照片」权限，系统无法读取新截屏！请到主 App「引导」页重新授权并选择「全部允许」。")
            }
            throw IllegalStateException("相册中未找到可用截图，请先截一张聊天记录图。")
        }

        val isSameAsPrev = !previousScreenshotKey.isNullOrBlank() && selected.uniqueKey == previousScreenshotKey
        if (isSameAsPrev && permState == MediaPermissionState.PARTIAL) {
            throw SecurityException("当前仅授予了「部分照片」权限，无法看到你刚截的新图！请点「设置」→「引导」将相册权限改为「全部允许」。")
        }

        return SelectedScreenshotMeta(
            id = selected.id,
            uniqueKey = selected.uniqueKey,
            displayName = selected.displayName,
            isSameAsPrevious = isSameAsPrev,
            capturedAtMs = selected.effectiveTimestampMs
        )
    }

    fun decodeScreenshotBitmap(
        context: Context,
        meta: SelectedScreenshotMeta,
        maxDimension: Int = 1440
    ): LoadedScreenshotBitmap {
        val contentUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, meta.id)
        val bitmap = decodeDownscaledBitmapWithRetry(context, contentUri, maxDimension)
            ?: throw IllegalStateException("截图正在写入或无法解码（${meta.displayName}），请 1 秒后再点一次「读截图」。")

        return LoadedScreenshotBitmap(
            uniqueKey = meta.uniqueKey,
            displayName = meta.displayName,
            bitmap = bitmap,
            isSameAsPrevious = meta.isSameAsPrevious,
            capturedAtMs = meta.capturedAtMs
        )
    }

    fun readLatestScreenshotBitmap(
        context: Context,
        maxDimension: Int = 1440,
        previousScreenshotKey: String? = null
    ): LoadedScreenshotBitmap {
        val meta = selectLatestScreenshotMeta(context, previousScreenshotKey)
        return decodeScreenshotBitmap(context, meta, maxDimension)
    }

    fun encodeBitmapToBase64Jpeg(bitmap: Bitmap, quality: Int = 82): String {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    fun readLatestScreenshot(
        context: Context,
        maxDimension: Int = 1280,
        previousScreenshotKey: String? = null
    ): EncodedScreenshot {
        val loaded = readLatestScreenshotBitmap(context, maxDimension, previousScreenshotKey)
        try {
            val base64 = encodeBitmapToBase64Jpeg(loaded.bitmap)
            return EncodedScreenshot(
                uniqueKey = loaded.uniqueKey,
                displayName = loaded.displayName,
                base64Jpeg = base64,
                width = loaded.bitmap.width,
                height = loaded.bitmap.height,
                isSameAsPrevious = loaded.isSameAsPrevious,
                capturedAtMs = loaded.capturedAtMs
            )
        } finally {
            loaded.bitmap.recycle()
        }
    }

    private fun queryRecentImages(context: Context): List<MediaImageRecord> {
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = buildList {
            add(MediaStore.Images.Media._ID)
            add(MediaStore.Images.Media.DISPLAY_NAME)
            add(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            add(MediaStore.Images.Media.DATE_TAKEN)
            add(MediaStore.Images.Media.DATE_ADDED)
            add(MediaStore.Images.Media.DATE_MODIFIED)
            add(MediaStore.Images.Media.SIZE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Images.Media.RELATIVE_PATH)
                add(MediaStore.Images.Media.IS_PENDING)
            }
        }.toTypedArray()

        // Avoid SQL LIMIT in sortOrder (some Android 11+ Chinese ROMs ignore or scramble SQL LIMIT/multi-column sorts).
        // Use Bundle sort args without LIMIT and sort strictly in Kotlin by max(DATE_TAKEN, DATE_ADDED*1000, DATE_MODIFIED*1000) & _ID DESC.
        val queryArgs = Bundle().apply {
            putStringArray(
                ContentResolver.QUERY_ARG_SORT_COLUMNS,
                arrayOf(
                    MediaStore.Images.Media.DATE_ADDED,
                    MediaStore.Images.Media.DATE_MODIFIED,
                    MediaStore.Images.Media._ID
                )
            )
            putInt(
                ContentResolver.QUERY_ARG_SORT_DIRECTION,
                ContentResolver.QUERY_SORT_DIRECTION_DESCENDING
            )
        }

        val cursor = try {
            resolver.query(collection, projection, queryArgs, null)
        } catch (_: Exception) {
            resolver.query(
                collection,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC"
            )
        }

        val results = mutableListOf<MediaImageRecord>()
        cursor?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val bucketCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            val dateTakenCol = c.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
            val dateAddedCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val dateModCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            } else {
                -1
            }
            val pendingCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Images.Media.IS_PENDING)
            } else {
                -1
            }

            fun readRow(cur: Cursor): MediaImageRecord = MediaImageRecord(
                id = cur.getLong(idCol),
                displayName = cur.getString(nameCol) ?: "screenshot.png",
                bucketName = cur.getString(bucketCol) ?: "",
                relativePath = if (relPathCol >= 0) cur.getString(relPathCol) ?: "" else "",
                dateAddedSec = cur.getLong(dateAddedCol),
                dateModifiedSec = cur.getLong(dateModCol),
                sizeBytes = cur.getLong(sizeCol),
                isPending = pendingCol >= 0 && cur.getInt(pendingCol) != 0,
                dateTakenMs = if (dateTakenCol >= 0 && !cur.isNull(dateTakenCol)) cur.getLong(dateTakenCol) else 0L
            )

            val totalCount = c.count
            val headLimit = minOf(totalCount, 150)
            for (pos in 0 until headLimit) {
                if (c.moveToPosition(pos)) {
                    results.add(readRow(c))
                }
            }
            // Defensive tail scan: if a ROM ignored descending sort and returned rows ascending, newest rows sit at the tail
            if (totalCount > headLimit) {
                val tailStart = max(headLimit, totalCount - 100)
                for (pos in tailStart until totalCount) {
                    if (c.moveToPosition(pos)) {
                        results.add(readRow(c))
                    }
                }
            }
        }
        return results
    }

    private fun decodeDownscaledBitmapWithRetry(
        context: Context,
        uri: Uri,
        maxDimension: Int
    ): Bitmap? {
        for (attempt in 1..3) {
            val bmp = try {
                decodeDownscaledBitmap(context, uri, maxDimension)
            } catch (_: Exception) {
                null
            }
            if (bmp != null) return bmp
            if (attempt < 3) {
                Thread.sleep(250L)
            }
        }
        return null
    }

    private fun decodeDownscaledBitmap(context: Context, uri: Uri, maxDimension: Int): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        val rawWidth = bounds.outWidth
        val rawHeight = bounds.outHeight
        if (rawWidth <= 0 || rawHeight <= 0) return null

        var inSampleSize = 1
        while (max(rawWidth / inSampleSize, rawHeight / inSampleSize) > maxDimension * 2) {
            inSampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val maxSide = max(decoded.width, decoded.height)
        if (maxSide <= maxDimension) return decoded

        val scale = maxDimension.toFloat() / maxSide.toFloat()
        val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
        val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
        if (scaled != decoded) {
            decoded.recycle()
        }
        return scaled
    }
}
