package com.cuekey.keyboard.voice

import android.content.Context
import com.cuekey.keyboard.model.LocalAsrModelType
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

data class LocalAsrModelSpec(
    val type: LocalAsrModelType,
    val subdir: String,
    val archiveFileName: String,
    val downloadUrl: String,
    val modelFileName: String,
    val tokensFileName: String,
    val approxDownloadSizeMb: Int,
    val minModelBytes: Long,
    val minTokensBytes: Long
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
 * and deletion of quantized Sherpa-ONNX offline ASR models under app-private filesDir/asr_models/:
 * 1) SenseVoice int8 (Mandarin / English / Cantonese, ~155 MB archive)
 * 2) WenetSpeech-Wu u2pp Conformer CTC int8 (Shanghainese / Wu dialect, ~111 MB archive)
 */
object LocalAsrModelManager {

    const val MODEL_SUBDIR = "asr_models/sensevoice"
    const val WENET_WU_MODEL_SUBDIR = "asr_models/wenetspeech_wu"
    const val MODEL_FILE_NAME = "model.int8.onnx"
    const val TOKENS_FILE_NAME = "tokens.txt"

    const val ARCHIVE_FILE_NAME = "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2"
    const val DEFAULT_MODEL_DOWNLOAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$ARCHIVE_FILE_NAME"
    const val APPROX_DOWNLOAD_SIZE_MB = 155

    const val WENET_WU_ARCHIVE_FILE_NAME =
        "sherpa-onnx-wenetspeech-wu-u2pp-conformer-ctc-zh-int8-2026-02-03.tar.bz2"
    const val WENET_WU_DOWNLOAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$WENET_WU_ARCHIVE_FILE_NAME"
    const val WENET_WU_APPROX_DOWNLOAD_SIZE_MB = 111

    const val MIN_MODEL_BYTES = 10L * 1024L * 1024L // >= 10 MB (SenseVoice ~228 MB, WenetSpeech-Wu ~127 MB)
    const val MIN_TOKENS_BYTES = 1024L // >= 1 KB (SenseVoice ~300 KB, WenetSpeech-Wu ~51 KB)

    val SENSEVOICE_SPEC = LocalAsrModelSpec(
        type = LocalAsrModelType.SENSEVOICE_MULTI,
        subdir = MODEL_SUBDIR,
        archiveFileName = ARCHIVE_FILE_NAME,
        downloadUrl = DEFAULT_MODEL_DOWNLOAD_URL,
        modelFileName = MODEL_FILE_NAME,
        tokensFileName = TOKENS_FILE_NAME,
        approxDownloadSizeMb = APPROX_DOWNLOAD_SIZE_MB,
        minModelBytes = MIN_MODEL_BYTES,
        minTokensBytes = MIN_TOKENS_BYTES
    )

    val WENETSPEECH_WU_SPEC = LocalAsrModelSpec(
        type = LocalAsrModelType.WENETSPEECH_WU,
        subdir = WENET_WU_MODEL_SUBDIR,
        archiveFileName = WENET_WU_ARCHIVE_FILE_NAME,
        downloadUrl = WENET_WU_DOWNLOAD_URL,
        modelFileName = MODEL_FILE_NAME,
        tokensFileName = TOKENS_FILE_NAME,
        approxDownloadSizeMb = WENET_WU_APPROX_DOWNLOAD_SIZE_MB,
        minModelBytes = MIN_MODEL_BYTES,
        minTokensBytes = MIN_TOKENS_BYTES
    )

    private val downloadClient: OkHttpClient by lazy {
        com.cuekey.keyboard.core.SharedHttpClients.apiClient
            .newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun specFor(modelType: LocalAsrModelType): LocalAsrModelSpec = when (modelType) {
        LocalAsrModelType.SENSEVOICE_MULTI -> SENSEVOICE_SPEC
        LocalAsrModelType.WENETSPEECH_WU -> WENETSPEECH_WU_SPEC
    }

    fun getModelDir(
        context: Context,
        modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI
    ): File = File(context.filesDir, specFor(modelType).subdir)

    fun getModelFile(
        dir: File,
        modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI
    ): File = File(dir, specFor(modelType).modelFileName)

    fun getTokensFile(
        dir: File,
        modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI
    ): File = File(dir, specFor(modelType).tokensFileName)

    fun resolveDownloadUrl(
        mirrorPrefix: String,
        modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI
    ): String {
        return GitHubReleaseUpdater.applyMirrorPrefix(specFor(modelType).downloadUrl, mirrorPrefix)
    }

    /**
     * Pure-JVM testable integrity validator checking both required files exist and exceed sane size floors.
     */
    fun isModelDirReady(
        dir: File,
        minModelBytes: Long = MIN_MODEL_BYTES,
        minTokensBytes: Long = MIN_TOKENS_BYTES,
        modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI
    ): Boolean {
        val modelFile = getModelFile(dir, modelType)
        val tokensFile = getTokensFile(dir, modelType)
        return modelFile.exists() && modelFile.isFile && modelFile.length() >= minModelBytes &&
            tokensFile.exists() && tokensFile.isFile && tokensFile.length() >= minTokensBytes
    }

    fun isModelReady(
        context: Context,
        modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI
    ): Boolean {
        val spec = specFor(modelType)
        return isModelDirReady(
            dir = getModelDir(context, modelType),
            minModelBytes = spec.minModelBytes,
            minTokensBytes = spec.minTokensBytes,
            modelType = modelType
        )
    }

    fun computeModelSizeBytes(
        dir: File,
        modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI
    ): Long {
        if (!dir.exists() || !dir.isDirectory) return 0L
        return (getModelFile(dir, modelType).takeIf { it.exists() }?.length() ?: 0L) +
            (getTokensFile(dir, modelType).takeIf { it.exists() }?.length() ?: 0L)
    }

    fun formattedInstalledSize(
        context: Context,
        modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI
    ): String {
        return ApkUpdateDownloader.formatBytes(
            computeModelSizeBytes(getModelDir(context, modelType), modelType)
        )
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
        modelFileName: String = MODEL_FILE_NAME,
        tokensFileName: String = TOKENS_FILE_NAME,
        isActiveCheck: () -> Boolean = { true }
    ): Result<Unit> {
        if (!archiveFile.exists() || archiveFile.length() <= 0L) {
            return Result.failure(IllegalStateException("压缩包文件不存在或为空"))
        }
        if (!targetDir.exists()) targetDir.mkdirs()

        val tempModel = File(targetDir, "$modelFileName.tmp")
        val tempTokens = File(targetDir, "$tokensFileName.tmp")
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
                                    modelFileName -> tempModel
                                    tokensFileName -> tempTokens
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
                    IllegalStateException("解压校验失败：未找到完整的 $modelFileName 与 $tokensFileName")
                )
            }

            val finalModel = File(targetDir, modelFileName)
            val finalTokens = File(targetDir, tokensFileName)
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
        modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI,
        onProgress: (phase: ModelDownloadPhase, downloadedBytes: Long, totalBytes: Long, percent: Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val spec = specFor(modelType)
        val targetDir = getModelDir(context, modelType)
        if (!targetDir.exists()) targetDir.mkdirs()

        val archiveFile = File(targetDir, "${spec.archiveFileName}.part")
        runCatching { archiveFile.delete() }

        val url = resolveDownloadUrl(mirrorPrefix, modelType)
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

            // Release any previously loaded native instance of this model before replacing weights
            if (LocalSenseVoiceRecognizer.isLoadedFor(modelType)) {
                LocalSenseVoiceRecognizer.release()
            }
            onProgress(ModelDownloadPhase.EXTRACTING, 0L, 0L, 100)

            val extractResult = extractTarBz2KeepingRequired(
                archiveFile = archiveFile,
                targetDir = targetDir,
                minModelBytes = spec.minModelBytes,
                minTokensBytes = spec.minTokensBytes,
                modelFileName = spec.modelFileName,
                tokensFileName = spec.tokensFileName,
                isActiveCheck = { coroutineContext.isActive }
            )
            // Always delete compressed archive to reclaim disk space immediately
            runCatching { archiveFile.delete() }

            extractResult.fold(
                onSuccess = {
                    val installedBytes = computeModelSizeBytes(targetDir, modelType)
                    onProgress(ModelDownloadPhase.READY, installedBytes, installedBytes, 100)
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
     * Releases native Sherpa-ONNX resources if this model is loaded, then deletes all cached files for it.
     */
    fun deleteModel(
        context: Context,
        modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI
    ) {
        if (LocalSenseVoiceRecognizer.isLoadedFor(modelType)) {
            LocalSenseVoiceRecognizer.release()
        }
        val dir = getModelDir(context, modelType)
        if (!dir.exists()) return
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        runCatching { dir.delete() }
    }
}
