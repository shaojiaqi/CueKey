package com.cuekey.keyboard.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * Streams APK releases into app-private cacheDir/updates/, verifies ZIP/APK magic bytes
 * (PK\x03\x04) and non-empty size, cleans stale installers on startup, and builds a safe
 * FileProvider installation intent.
 */
object ApkUpdateDownloader {

    private const val UPDATES_SUBDIR = "updates"
    private const val MIN_VALID_APK_BYTES = 1024L
    private val APK_MAGIC_BYTES = byteArrayOf(0x50, 0x4B, 0x03, 0x04) // "PK\x03\x04"

    private val downloadClient: OkHttpClient by lazy {
        com.cuekey.keyboard.core.SharedHttpClients.apiClient
            .newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun getUpdatesDir(context: Context): File {
        val dir = File(context.cacheDir, UPDATES_SUBDIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /**
     * Deletes any cached APK or partial download files left from previous sessions.
     */
    fun cleanupCachedApks(context: Context) {
        val dir = File(context.cacheDir, UPDATES_SUBDIR)
        if (!dir.exists() || !dir.isDirectory) return
        dir.listFiles()?.forEach { file ->
            runCatching { file.delete() }
        }
    }

    /**
     * Verifies file exists, exceeds minimal non-empty threshold, and starts with ZIP/APK magic bytes PK\x03\x04.
     */
    fun isValidApkFile(file: File, minBytes: Long = MIN_VALID_APK_BYTES): Boolean {
        if (!file.exists() || !file.isFile || file.length() < minBytes) return false
        val header = ByteArray(4)
        return try {
            FileInputStream(file).use { input ->
                val read = input.read(header)
                read == 4 && header.contentEquals(APK_MAGIC_BYTES)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun sanitizeFileName(rawName: String): String {
        val cleaned = rawName.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (cleaned.endsWith(".apk", ignoreCase = true) && cleaned.length > 4) {
            cleaned
        } else {
            "CueKey-update.apk"
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return String.format("%.1f MB", mb)
    }

    suspend fun downloadApk(
        context: Context,
        downloadUrl: String,
        assetName: String,
        expectedSizeBytes: Long,
        onProgress: (downloadedBytes: Long, totalBytes: Long, percent: Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val updatesDir = getUpdatesDir(context)
        val safeName = sanitizeFileName(assetName)
        val targetFile = File(updatesDir, safeName)
        val partFile = File(updatesDir, "$safeName.part")
        runCatching { partFile.delete() }
        runCatching { targetFile.delete() }

        val request = Request.Builder()
            .url(downloadUrl)
            .header("User-Agent", GitHubReleaseUpdater.USER_AGENT)
            .get()
            .build()

        val call = downloadClient.newCall(request)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("下载失败（HTTP ${response.code}），可尝试配置下载加速前缀或用浏览器打开 Release")
                    )
                }
                val body = response.body
                    ?: return@withContext Result.failure(IllegalStateException("下载响应为空"))
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: expectedSizeBytes
                var downloaded = 0L
                var lastReportMs = 0L
                onProgress(0L, totalBytes, if (totalBytes > 0L) 0 else -1)

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            if (!coroutineContext.isActive) {
                                call.cancel()
                                throw CancellationException("下载已取消")
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 120L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                lastReportMs = now
                                val percent = if (totalBytes > 0L) {
                                    ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                } else {
                                    -1
                                }
                                onProgress(downloaded, totalBytes, percent)
                            }
                        }
                        output.flush()
                    }
                }

                if (!isValidApkFile(partFile)) {
                    runCatching { partFile.delete() }
                    return@withContext Result.failure(
                        IllegalStateException("安装包校验失败（非有效 APK 文件，可能是镜像返回了错误页），请改用直连或浏览器下载")
                    )
                }

                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    runCatching { partFile.delete() }
                }
                onProgress(targetFile.length(), targetFile.length(), 100)
                Result.success(targetFile)
            }
        } catch (e: CancellationException) {
            runCatching { call.cancel() }
            runCatching { partFile.delete() }
            throw e
        } catch (e: Exception) {
            runCatching { partFile.delete() }
            Result.failure(
                IllegalStateException("下载安装包失败：${e.message ?: "网络异常"}，可在「外观与系统」配置下载加速前缀或改用浏览器打开")
            )
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
