package com.aireply.keyboard.media

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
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
    val isSameAsPrevious: Boolean = false
)

data class LoadedScreenshotBitmap(
    val uniqueKey: String,
    val displayName: String,
    val bitmap: Bitmap,
    val isSameAsPrevious: Boolean = false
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

    fun readLatestScreenshotBitmap(
        context: Context,
        maxDimension: Int = 1440,
        previousScreenshotKey: String? = null
    ): LoadedScreenshotBitmap {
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

        val contentUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, selected.id)
        val bitmap = decodeDownscaledBitmapWithRetry(context, contentUri, maxDimension)
            ?: throw IllegalStateException("截图正在写入或无法解码（${selected.displayName}），请 1 秒后再点一次「读截图」。")

        return LoadedScreenshotBitmap(
            uniqueKey = selected.uniqueKey,
            displayName = selected.displayName,
            bitmap = bitmap,
            isSameAsPrevious = isSameAsPrev
        )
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
                isSameAsPrevious = loaded.isSameAsPrevious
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
            add(MediaStore.Images.Media.DATE_ADDED)
            add(MediaStore.Images.Media.DATE_MODIFIED)
            add(MediaStore.Images.Media.SIZE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Images.Media.RELATIVE_PATH)
                add(MediaStore.Images.Media.IS_PENDING)
            }
        }.toTypedArray()

        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC, " +
            "${MediaStore.Images.Media.DATE_MODIFIED} DESC, " +
            "${MediaStore.Images.Media._ID} DESC"

        val results = mutableListOf<MediaImageRecord>()
        resolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            val dateAddedCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val dateModCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            } else {
                -1
            }
            val pendingCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Images.Media.IS_PENDING)
            } else {
                -1
            }

            var scanned = 0
            while (cursor.moveToNext() && scanned < 40) {
                scanned++
                results.add(
                    MediaImageRecord(
                        id = cursor.getLong(idCol),
                        displayName = cursor.getString(nameCol) ?: "screenshot.png",
                        bucketName = cursor.getString(bucketCol) ?: "",
                        relativePath = if (relPathCol >= 0) cursor.getString(relPathCol) ?: "" else "",
                        dateAddedSec = cursor.getLong(dateAddedCol),
                        dateModifiedSec = cursor.getLong(dateModCol),
                        sizeBytes = cursor.getLong(sizeCol),
                        isPending = pendingCol >= 0 && cursor.getInt(pendingCol) != 0
                    )
                )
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
