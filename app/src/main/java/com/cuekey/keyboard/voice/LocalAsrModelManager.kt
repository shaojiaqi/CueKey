package com.cuekey.keyboard.voice

import android.content.Context
import com.cuekey.keyboard.update.ApkUpdateDownloader
import com.cuekey.keyboard.update.GitHubReleaseUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

enum class ModelDownloadPhase {
    DOWNLOADING,
    EXTRACTING,
    READY
}

data class LocalModelDownloadUiBanner(
    val isIndeterminate: Boolean,
    val progressPercent: Int,
    val statusText: String
)

object LocalModelDownloadUiFormatter {

    fun connecting(connectingLabel: String): LocalModelDownloadUiBanner {
        return LocalModelDownloadUiBanner(
            isIndeterminate = true,
            progressPercent = 0,
            statusText = connectingLabel
        )
    }

    fun downloading(downloadedBytes: Long, totalBytes: Long, percent: Int): LocalModelDownloadUiBanner {
        return if (totalBytes > 0L && percent in 0..100) {
            LocalModelDownloadUiBanner(
                isIndeterminate = false,
                progressPercent = percent,
                statusText = "下载中：${ApkUpdateDownloader.formatBytes(downloadedBytes)} / ${ApkUpdateDownloader.formatBytes(totalBytes)} ($percent%)"
            )
        } else {
            LocalModelDownloadUiBanner(
                isIndeterminate = true,
                progressPercent = 0,
                statusText = "下载中：已接收 ${ApkUpdateDownloader.formatBytes(downloadedBytes)}…"
            )
        }
    }

    fun extracting(extractingLabel: String): LocalModelDownloadUiBanner {
        return LocalModelDownloadUiBanner(
            isIndeterminate = true,
            progressPercent = 100,
            statusText = extractingLabel
        )
    }

    fun failureGuidance(detail: String): String {
        val clean = detail.trim().ifEmpty { "连接超时或网络异常" }
        return "下载离线模型失败：$clean。可切换网络或在「外观与系统」填写 GitHub 下载加速前缀后重试。"
    }
}

/**
 * Manages on-demand downloading, streaming tar.bz2 extraction, integrity validation,
 * and deletion of the quantized Sherpa-ONNX SenseVoice int8 offline ASR model
 * strictly under app-private filesDir/asr_models/sensevoice/.
 */
object LocalAsrModelManager {

    const val MODEL_SUBDIR = "asr_models/sensevoice"
    const val MODEL_FILE_NAME = "model.int8.onnx"
    const val TOKENS_FILE_NAME = "tokens.txt"
    const val ARCHIVE_FILE_NAME = "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2"
    const val DEFAULT_MODEL_DOWNLOAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$ARCHIVE_FILE_NAME"
    const val APPROX_DOWNLOAD_SIZE_MB = 155

    const val MIN_MODEL_BYTES = 10L * 1024L * 1024L // >= 10 MB (real int8 SenseVoice is ~228 MB)
    const val MIN_TOKENS_BYTES = 1024L // >= 1 KB (real tokens.txt is ~300 KB)

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun getModelDir(context: Context): File = File(context.filesDir, MODEL_SUBDIR)

    fun getModelFile(dir: File): File = File(dir, MODEL_FILE_NAME)

    fun getTokensFile(dir: File): File = File(dir, TOKENS_FILE_NAME)

    fun resolveDownloadUrl(mirrorPrefix: String): String {
        return GitHubReleaseUpdater.applyMirrorPrefix(DEFAULT_MODEL_DOWNLOAD_URL, mirrorPrefix)
    }

    /**
     * Pure-JVM testable integrity validator checking both required files exist and exceed sane size floors.
     */
    fun isModelDirReady(
        dir: File,
        minModelBytes: Long = MIN_MODEL_BYTES,
        minTokensBytes: Long = MIN_TOKENS_BYTES
    ): Boolean {
        val modelFile = getModelFile(dir)
        val tokensFile = getTokensFile(dir)
        return modelFile.exists() && modelFile.isFile && modelFile.length() >= minModelBytes &&
            tokensFile.exists() && tokensFile.isFile && tokensFile.length() >= minTokensBytes
    }

    fun isModelReady(context: Context): Boolean = isModelDirReady(getModelDir(context))

    fun computeModelSizeBytes(dir: File): Long {
        if (!dir.exists() || !dir.isDirectory) return 0L
        return (getModelFile(dir).takeIf { it.exists() }?.length() ?: 0L) +
            (getTokensFile(dir).takeIf { it.exists() }?.length() ?: 0L)
    }

    fun formattedInstalledSize(context: Context): String {
        return ApkUpdateDownloader.formatBytes(computeModelSizeBytes(getModelDir(context)))
    }

    /**
     * Extracts ONLY model.int8.onnx and tokens.txt from a .tar.bz2 archive into targetDir
     * (flattened safely with zero path traversal) and validates integrity.
     */
    fun extractTarBz2KeepingRequired(
        archiveFile: File,
        targetDir: File,
        minModelBytes: Long = MIN_MODEL_BYTES,
        minTokensBytes: Long = MIN_TOKENS_BYTES,
        isActiveCheck: () -> Boolean = { true }
    ): Result<Unit> {
        if (!archiveFile.exists() || archiveFile.length() <= 0L) {
            return Result.failure(IllegalStateException("压缩包文件不存在或为空"))
        }
        if (!targetDir.exists()) targetDir.mkdirs()

        val tempModel = File(targetDir, "$MODEL_FILE_NAME.tmp")
        val tempTokens = File(targetDir, "$TOKENS_FILE_NAME.tmp")
        runCatching { tempModel.delete() }
        runCatching { tempTokens.delete() }

        return try {
            FileInputStream(archiveFile).use { fis ->
                BufferedInputStream(fis, 64 * 1024).use { bis ->
                    BZip2CompressorInputStream(bis).use { bz2 ->
                        TarArchiveInputStream(bz2).use { tar ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                if (!isActiveCheck()) {
                                    throw CancellationException("已取消解压")
                                }
                                val entry = tar.nextEntry ?: break
                                if (entry.isDirectory) continue
                                val baseName = File(entry.name).name
                                val outFile = when (baseName) {
                                    MODEL_FILE_NAME -> tempModel
                                    TOKENS_FILE_NAME -> tempTokens
                                    else -> null
                                } ?: continue

                                FileOutputStream(outFile).use { fos ->
                                    while (true) {
                                        if (!isActiveCheck()) {
                                            throw CancellationException("已取消解压")
                                        }
                                        val read = tar.read(buffer)
                                        if (read < 0) break
                                        fos.write(buffer, 0, read)
                                    }
                                    fos.flush()
                                }
                            }
                        }
                    }
                }
            }

            if (!tempModel.exists() || tempModel.length() < minModelBytes ||
                !tempTokens.exists() || tempTokens.length() < minTokensBytes
            ) {
                runCatching { tempModel.delete() }
                runCatching { tempTokens.delete() }
                return Result.failure(
                    IllegalStateException("解压校验失败：未找到完整的 $MODEL_FILE_NAME 与 $TOKENS_FILE_NAME")
                )
            }

            val finalModel = getModelFile(targetDir)
            val finalTokens = getTokensFile(targetDir)
            runCatching { finalModel.delete() }
            runCatching { finalTokens.delete() }
            if (!tempModel.renameTo(finalModel)) {
                tempModel.copyTo(finalModel, overwrite = true)
                runCatching { tempModel.delete() }
            }
            if (!tempTokens.renameTo(finalTokens)) {
                tempTokens.copyTo(finalTokens, overwrite = true)
                runCatching { tempTokens.delete() }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            runCatching { tempModel.delete() }
            runCatching { tempTokens.delete() }
            throw e
        } catch (e: Exception) {
            runCatching { tempModel.delete() }
            runCatching { tempTokens.delete() }
            Result.failure(IllegalStateException("解压模型失败：${e.message ?: "格式异常"}"))
        }
    }

    suspend fun downloadAndInstallModel(
        context: Context,
        mirrorPrefix: String,
        onProgress: (phase: ModelDownloadPhase, downloadedBytes: Long, totalBytes: Long, percent: Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val targetDir = getModelDir(context)
        if (!targetDir.exists()) targetDir.mkdirs()

        val archiveFile = File(targetDir, "$ARCHIVE_FILE_NAME.part")
        runCatching { archiveFile.delete() }

        val url = resolveDownloadUrl(mirrorPrefix)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", GitHubReleaseUpdater.USER_AGENT)
            .get()
            .build()

        val call = downloadClient.newCall(request)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException(
                            LocalModelDownloadUiFormatter.failureGuidance("HTTP ${response.code}")
                        )
                    )
                }
                val body = response.body
                    ?: return@withContext Result.failure(
                        IllegalStateException(LocalModelDownloadUiFormatter.failureGuidance("下载响应为空"))
                    )
                val contentLen = body.contentLength()
                val totalBytes = if (contentLen > 0L) contentLen else -1L
                var downloaded = 0L
                var lastReportMs = 0L

                // Immediately notify UI once HTTP 200 headers arrive
                onProgress(ModelDownloadPhase.DOWNLOADING, 0L, totalBytes, if (totalBytes > 0L) 0 else -1)

                body.byteStream().use { input ->
                    FileOutputStream(archiveFile).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            if (!coroutineContext.isActive) {
                                call.cancel()
                                throw CancellationException("已取消模型下载")
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 120L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                lastReportMs = now
                                val pct = if (totalBytes > 0L) {
                                    ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                } else {
                                    -1
                                }
                                onProgress(ModelDownloadPhase.DOWNLOADING, downloaded, totalBytes, pct)
                            }
                        }
                        output.flush()
                    }
                }
            }

            // Release any previously loaded native instance before replacing weights
            LocalSenseVoiceRecognizer.release()
            onProgress(ModelDownloadPhase.EXTRACTING, 0L, 0L, 100)

            val extractResult = extractTarBz2KeepingRequired(
                archiveFile = archiveFile,
                targetDir = targetDir,
                isActiveCheck = { coroutineContext.isActive }
            )
            // Always delete compressed archive to reclaim ~155MB immediately
            runCatching { archiveFile.delete() }

            extractResult.fold(
                onSuccess = {
                    onProgress(ModelDownloadPhase.READY, computeModelSizeBytes(targetDir), computeModelSizeBytes(targetDir), 100)
                    Result.success(targetDir)
                },
                onFailure = { err -> Result.failure(err) }
            )
        } catch (e: CancellationException) {
            runCatching { call.cancel() }
            runCatching { archiveFile.delete() }
            throw e
        } catch (e: Exception) {
            runCatching { archiveFile.delete() }
            Result.failure(
                IllegalStateException(
                    LocalModelDownloadUiFormatter.failureGuidance(e.message ?: "连接超时或网络异常")
                )
            )
        }
    }

    /**
     * Releases native Sherpa-ONNX resources first, then deletes all cached SenseVoice files.
     */
    fun deleteModel(context: Context) {
        LocalSenseVoiceRecognizer.release()
        val dir = getModelDir(context)
        if (!dir.exists()) return
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        runCatching { dir.delete() }
    }
}
