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

data class EncodedScreenshot(
    val displayName: String,
    val base64Jpeg: String,
    val width: Int,
    val height: Int
)

/**
 * Reads the latest screenshot from MediaStore without requiring Accessibility or Screen Capture permissions.
 */
object ScreenshotReader {

    fun requiredPermission(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    fun hasReadPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, requiredPermission()) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun readLatestScreenshot(context: Context, maxDimension: Int = 1280): EncodedScreenshot {
        if (!hasReadPermission(context)) {
            throw SecurityException("尚未授予相册读取权限，请先在主 App「引导」页授权后重试。")
        }

        val uriAndName = findLatestScreenshotUri(context)
            ?: throw IllegalStateException("相册中未找到截图，请先截一张聊天记录图。")

        val (uri, displayName) = uriAndName
        val bitmap = decodeDownscaledBitmap(context, uri, maxDimension)
            ?: throw IllegalStateException("无法读取最新截图：$displayName")

        try {
            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 82, baos)
            val bytes = baos.toByteArray()
            val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            return EncodedScreenshot(
                displayName = displayName,
                base64Jpeg = base64,
                width = bitmap.width,
                height = bitmap.height
            )
        } finally {
            bitmap.recycle()
        }
    }

    private fun findLatestScreenshotUri(context: Context): Pair<Uri, String>? {
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED
        )
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        // First try matching screenshots folder/name
        var fallback: Pair<Uri, String>? = null
        resolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)

            var scanned = 0
            while (cursor.moveToNext() && scanned < 25) {
                scanned++
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol) ?: "screenshot.png"
                val bucket = cursor.getString(bucketCol) ?: ""
                val contentUri = ContentUris.withAppendedId(collection, id)
                if (fallback == null) {
                    fallback = contentUri to name
                }
                val isScreenshot = bucket.contains("screenshot", ignoreCase = true) ||
                    bucket.contains("截屏") ||
                    name.contains("screenshot", ignoreCase = true) ||
                    name.contains("截屏")
                if (isScreenshot) {
                    return contentUri to name
                }
            }
        }
        return fallback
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
