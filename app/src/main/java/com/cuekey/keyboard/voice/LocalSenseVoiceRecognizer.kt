package com.cuekey.keyboard.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LocalAsrResult(
    val text: String,
    val elapsedMs: Long,
    val coldLoaded: Boolean
)

/**
 * Lazy-cached singleton wrapper around Sherpa-ONNX OfflineRecognizer running quantized
 * SenseVoice int8 completely on-device (0 tokens, supports ZH / EN / YUE + auto punctuation).
 */
object LocalSenseVoiceRecognizer {

    private val lock = Any()

    @Volatile
    private var cachedRecognizer: OfflineRecognizer? = null

    @Volatile
    private var cachedModelPath: String? = null

    val isLoaded: Boolean
        get() = cachedRecognizer != null

    suspend fun transcribePcm16(
        context: Context,
        pcmBytes: ByteArray,
        sampleRate: Int = WavEncoder.DEFAULT_SAMPLE_RATE,
        cleanFillers: Boolean = true,
        onLoadingModel: () -> Unit = {}
    ): Result<LocalAsrResult> = withContext(Dispatchers.Default) {
        val samples = WavEncoder.pcm16LeToFloatArray(pcmBytes)
        transcribeFloatSamples(
            context = context,
            samples = samples,
            sampleRate = sampleRate,
            cleanFillers = cleanFillers,
            onLoadingModel = onLoadingModel
        )
    }

    suspend fun transcribeFloatSamples(
        context: Context,
        samples: FloatArray,
        sampleRate: Int = WavEncoder.DEFAULT_SAMPLE_RATE,
        cleanFillers: Boolean = true,
        onLoadingModel: () -> Unit = {}
    ): Result<LocalAsrResult> = withContext(Dispatchers.Default) {
        if (samples.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("录音数据为空，请重试。"))
        }
        val modelDir = LocalAsrModelManager.getModelDir(context)
        if (!LocalAsrModelManager.isModelDirReady(modelDir)) {
            return@withContext Result.failure(
                IllegalStateException("请先在「模型与语音」下载本地 SenseVoice 模型")
            )
        }

        val modelFile = LocalAsrModelManager.getModelFile(modelDir)
        val tokensFile = LocalAsrModelManager.getTokensFile(modelDir)

        try {
            var coldLoaded = false
            val recognizer = synchronized(lock) {
                val existing = cachedRecognizer
                if (existing != null && cachedModelPath == modelFile.absolutePath) {
                    existing
                } else {
                    coldLoaded = true
                    onLoadingModel()
                    try {
                        existing?.release()
                    } catch (_: Exception) {
                    }
                    val numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                    val config = OfflineRecognizerConfig(
                        featConfig = FeatureConfig(
                            sampleRate = sampleRate,
                            featureDim = 80
                        ),
                        modelConfig = OfflineModelConfig(
                            senseVoice = OfflineSenseVoiceModelConfig(
                                model = modelFile.absolutePath,
                                language = "auto",
                                useInverseTextNormalization = true
                            ),
                            tokens = tokensFile.absolutePath,
                            numThreads = numThreads,
                            provider = "cpu",
                            debug = false
                        )
                    )
                    OfflineRecognizer(assetManager = null, config = config).also {
                        cachedRecognizer = it
                        cachedModelPath = modelFile.absolutePath
                    }
                }
            }

            val startNs = System.nanoTime()
            val rawText = synchronized(lock) {
                val stream = recognizer.createStream()
                try {
                    stream.acceptWaveform(samples, sampleRate)
                    recognizer.decode(stream)
                    recognizer.getResult(stream).text.orEmpty()
                } finally {
                    stream.release()
                }
            }
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)

            val finalText = if (cleanFillers) {
                VoiceFillerCleaner.clean(rawText)
            } else {
                VoiceFillerCleaner.stripAsrTagsOnly(rawText)
            }
            if (finalText.isBlank()) {
                Result.failure(IllegalStateException("本地模型未识别到清晰人声，请靠近麦克风重试。"))
            } else {
                Result.success(
                    LocalAsrResult(
                        text = finalText,
                        elapsedMs = elapsedMs,
                        coldLoaded = coldLoaded
                    )
                )
            }
        } catch (e: UnsatisfiedLinkError) {
            Result.failure(IllegalStateException("当前设备架构暂不支持本地 Sherpa-ONNX 推理库：${e.message}"))
        } catch (e: Exception) {
            Result.failure(IllegalStateException("本地语音识别失败：${e.message ?: "未知错误"}"))
        }
    }

    /**
     * Releases native ONNX runtime memory cleanly (called when deleting model).
     */
    fun release() {
        synchronized(lock) {
            try {
                cachedRecognizer?.release()
            } catch (_: Exception) {
            }
            cachedRecognizer = null
            cachedModelPath = null
        }
    }
}
