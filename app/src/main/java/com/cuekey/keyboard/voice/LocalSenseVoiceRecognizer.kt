package com.cuekey.keyboard.voice

import android.content.Context
import com.cuekey.keyboard.model.LocalAsrModelType
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineWenetCtcModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LocalAsrResult(
    val text: String,
    val elapsedMs: Long,
    val coldLoaded: Boolean,
    val modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI
)

/**
 * Lazy-cached singleton wrapper around Sherpa-ONNX OfflineRecognizer supporting dual on-demand
 * quantized models completely on-device (0 tokens):
 * - SENSEVOICE_MULTI: SenseVoice int8 (Mandarin / English / Cantonese + auto punctuation)
 * - WENETSPEECH_WU: WenetSpeech-Wu u2pp Conformer CTC int8 (Shanghainese / Wu dialect)
 */
object LocalSenseVoiceRecognizer {

    private val lock = Any()

    @Volatile
    private var cachedRecognizer: OfflineRecognizer? = null

    @Volatile
    private var cachedModelPath: String? = null

    @Volatile
    private var cachedModelType: LocalAsrModelType? = null

    private var inFlightCount: Int = 0
    private var pendingRelease: Boolean = false

    val isLoaded: Boolean
        get() = cachedRecognizer != null

    fun isLoadedFor(modelType: LocalAsrModelType): Boolean =
        cachedRecognizer != null && cachedModelType == modelType

    /**
     * Pure-JVM testable Sherpa-ONNX recognizer config factory for both supported offline models.
     */
    fun buildRecognizerConfig(
        modelType: LocalAsrModelType,
        modelPath: String,
        tokensPath: String,
        sampleRate: Int = WavEncoder.DEFAULT_SAMPLE_RATE,
        numThreads: Int = 2
    ): OfflineRecognizerConfig {
        val safeThreads = numThreads.coerceIn(1, 4)
        val featConfig = FeatureConfig(
            sampleRate = sampleRate,
            featureDim = 80
        )
        return when (modelType) {
            LocalAsrModelType.SENSEVOICE_MULTI -> OfflineRecognizerConfig(
                featConfig = featConfig,
                modelConfig = OfflineModelConfig(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        model = modelPath,
                        language = "auto",
                        useInverseTextNormalization = true
                    ),
                    tokens = tokensPath,
                    numThreads = safeThreads,
                    provider = "cpu",
                    debug = false
                )
            )
            LocalAsrModelType.WENETSPEECH_WU -> OfflineRecognizerConfig(
                featConfig = featConfig,
                modelConfig = OfflineModelConfig(
                    wenetCtc = OfflineWenetCtcModelConfig(
                        model = modelPath
                    ),
                    tokens = tokensPath,
                    numThreads = safeThreads,
                    provider = "cpu",
                    debug = false
                ),
                decodingMethod = "greedy_search"
            )
        }
    }

    suspend fun transcribePcm16(
        context: Context,
        pcmBytes: ByteArray,
        sampleRate: Int = WavEncoder.DEFAULT_SAMPLE_RATE,
        cleanFillers: Boolean = true,
        modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI,
        onLoadingModel: () -> Unit = {}
    ): Result<LocalAsrResult> = withContext(Dispatchers.Default) {
        val samples = WavEncoder.pcm16LeToFloatArray(pcmBytes)
        transcribeFloatSamples(
            context = context,
            samples = samples,
            sampleRate = sampleRate,
            cleanFillers = cleanFillers,
            modelType = modelType,
            onLoadingModel = onLoadingModel
        )
    }

    suspend fun transcribeFloatSamples(
        context: Context,
        samples: FloatArray,
        sampleRate: Int = WavEncoder.DEFAULT_SAMPLE_RATE,
        cleanFillers: Boolean = true,
        modelType: LocalAsrModelType = LocalAsrModelType.SENSEVOICE_MULTI,
        onLoadingModel: () -> Unit = {}
    ): Result<LocalAsrResult> = withContext(Dispatchers.Default) {
        if (samples.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("录音数据为空，请重试。"))
        }
        val spec = LocalAsrModelManager.specFor(modelType)
        val modelDir = LocalAsrModelManager.getModelDir(context, modelType)
        if (!LocalAsrModelManager.isModelDirReady(modelDir, spec.minModelBytes, spec.minTokensBytes, modelType)) {
            val missingName = when (modelType) {
                LocalAsrModelType.SENSEVOICE_MULTI -> "本地 SenseVoice 通用模型"
                LocalAsrModelType.WENETSPEECH_WU -> "本地 WenetSpeech-Wu 沪语离线模型"
            }
            return@withContext Result.failure(
                IllegalStateException("请先在「模型与语音」下载$missingName")
            )
        }

        val modelFile = LocalAsrModelManager.getModelFile(modelDir, modelType)
        val tokensFile = LocalAsrModelManager.getTokensFile(modelDir, modelType)

        var acquiredRecognizer: OfflineRecognizer? = null
        try {
            var coldLoaded = false
            val recognizer = synchronized(lock) {
                pendingRelease = false
                val existing = cachedRecognizer
                val chosen = if (existing != null &&
                    cachedModelType == modelType &&
                    cachedModelPath == modelFile.absolutePath
                ) {
                    existing
                } else {
                    coldLoaded = true
                    onLoadingModel()
                    try {
                        existing?.release()
                    } catch (_: Exception) {
                    }
                    val numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                    val config = buildRecognizerConfig(
                        modelType = modelType,
                        modelPath = modelFile.absolutePath,
                        tokensPath = tokensFile.absolutePath,
                        sampleRate = sampleRate,
                        numThreads = numThreads
                    )
                    OfflineRecognizer(assetManager = null, config = config).also {
                        cachedRecognizer = it
                        cachedModelPath = modelFile.absolutePath
                        cachedModelType = modelType
                    }
                }
                inFlightCount++
                chosen
            }
            acquiredRecognizer = recognizer

            val startNs = System.nanoTime()
            val rawText = synchronized(decodeLock) {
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
                        coldLoaded = coldLoaded,
                        modelType = modelType
                    )
                )
            }
        } catch (e: UnsatisfiedLinkError) {
            Result.failure(IllegalStateException("当前设备架构暂不支持本地 Sherpa-ONNX 推理库：${e.message}"))
        } catch (e: Exception) {
            Result.failure(IllegalStateException("本地语音识别失败：${e.message ?: "未知错误"}"))
        } finally {
            acquiredRecognizer?.let { releaseRecognizerRef(it) }
        }
    }

    private val decodeLock = Any()

    private fun releaseRecognizerRef(recognizer: OfflineRecognizer) {
        val toRelease: OfflineRecognizer? = synchronized(lock) {
            inFlightCount = (inFlightCount - 1).coerceAtLeast(0)
            if (pendingRelease && inFlightCount == 0 && cachedRecognizer === recognizer) {
                pendingRelease = false
                cachedRecognizer = null
                cachedModelPath = null
                cachedModelType = null
                recognizer
            } else {
                null
            }
        }
        try {
            toRelease?.release()
        } catch (_: Exception) {
        }
    }

    /**
     * Releases native ONNX runtime memory cleanly without blocking on an in-flight decode.
     * If recognition is currently active, defers native release until decoding finishes.
     */
    fun release() {
        val toRelease: OfflineRecognizer? = synchronized(lock) {
            if (inFlightCount > 0) {
                pendingRelease = true
                null
            } else {
                pendingRelease = false
                val rec = cachedRecognizer
                cachedRecognizer = null
                cachedModelPath = null
                cachedModelType = null
                rec
            }
        }
        try {
            toRelease?.release()
        } catch (_: Exception) {
        }
    }
}
