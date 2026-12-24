package com.cuekey.keyboard.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

sealed class VoiceRecordingResult {
    data class Success(
        val wavBytes: ByteArray,
        val pcmBytes: ByteArray,
        val durationMs: Long,
        val energy: PcmSpeechEnergy
    ) : VoiceRecordingResult()
    data class TooShort(val durationMs: Long) : VoiceRecordingResult()
    data class SilentAudio(val durationMs: Long, val energy: PcmSpeechEnergy) : VoiceRecordingResult()
    data class Error(val message: String) : VoiceRecordingResult()
}

/**
 * Lightweight on-device 16kHz 16-bit mono PCM -> WAV voice recorder using Android AudioRecord.
 * Keeps audio strictly in memory (never writes to MediaStore or shared storage), enforces minimum
 * duration anti-mistap check, and discards immediately on cancel.
 */
class PcmWavVoiceRecorder {

    private val recording = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var workerThread: Thread? = null

    @Volatile
    private var startTimeMs: Long = 0L

    private val pcmLock = Any()
    private var pcmBuffer = ByteArrayOutputStream()

    val isRecording: Boolean
        get() = recording.get()

    @SuppressLint("MissingPermission")
    fun start(
        onProgress: (elapsedMs: Long, level01: Float, dbfs: Int) -> Unit = { _, _, _ -> }
    ): Result<Unit> {
        if (recording.get()) {
            return Result.failure(IllegalStateException("正在录音中"))
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            return Result.failure(IllegalStateException("当前设备不支持 16kHz 录音参数"))
        }
        val bufferSize = maxOf(minBuf * 2, 4096)

        val recorder = createAudioRecord(bufferSize)
            ?: return Result.failure(IllegalStateException("无法初始化麦克风录音，请检查麦克风权限或是否被其他应用占用"))

        synchronized(pcmLock) {
            pcmBuffer = ByteArrayOutputStream(32 * 1024)
        }
        cancelled.set(false)
        audioRecord = recorder
        startTimeMs = System.currentTimeMillis()

        return try {
            recorder.startRecording()
            recording.set(true)
            val thread = Thread({
                val chunk = ByteArray(2048)
                var lastReportMs = 0L
                var smoothedLevel = 0f
                var latestDbfs = -60
                while (recording.get()) {
                    val read = try {
                        recorder.read(chunk, 0, chunk.size)
                    } catch (_: Exception) {
                        -1
                    }
                    if (read > 0) {
                        val (chunkLevel, chunkDbfs) = VoiceActivityDetector.computeChunkLevel(chunk, read)
                        smoothedLevel = (smoothedLevel * 0.45f + chunkLevel * 0.55f).coerceIn(0f, 1f)
                        latestDbfs = chunkDbfs
                        synchronized(pcmLock) {
                            if (pcmBuffer.size() + read <= MAX_PCM_BYTES) {
                                pcmBuffer.write(chunk, 0, read)
                            } else {
                                recording.set(false)
                            }
                        }
                    }
                    val elapsed = (System.currentTimeMillis() - startTimeMs).coerceAtLeast(0L)
                    if (elapsed - lastReportMs >= 80L) {
                        lastReportMs = elapsed
                        onProgress(elapsed, smoothedLevel, latestDbfs)
                    }
                    if (elapsed >= MAX_DURATION_MS) {
                        recording.set(false)
                    }
                }
            }, "CueKey-PcmRecorder")
            workerThread = thread
            thread.start()
            Result.success(Unit)
        } catch (e: Exception) {
            releaseRecorderQuietly()
            Result.failure(IllegalStateException("启动录音失败：${e.message ?: "未知错误"}"))
        }
    }

    fun cancel() {
        cancelled.set(true)
        stopInternal()
        synchronized(pcmLock) {
            pcmBuffer.reset()
        }
    }

    fun stopAndEncodeWav(): VoiceRecordingResult {
        val elapsedMs = (System.currentTimeMillis() - startTimeMs).coerceAtLeast(0L)
        stopInternal()
        if (cancelled.get()) {
            synchronized(pcmLock) { pcmBuffer.reset() }
            return VoiceRecordingResult.Error("已取消录音")
        }

        val pcmBytes: ByteArray
        synchronized(pcmLock) {
            pcmBytes = pcmBuffer.toByteArray()
            pcmBuffer.reset()
        }

        if (elapsedMs < MIN_DURATION_MS || pcmBytes.size < MIN_PCM_BYTES) {
            return VoiceRecordingResult.TooShort(elapsedMs)
        }

        val energy = VoiceActivityDetector.analyzePcmSpeechEnergy(pcmBytes, SAMPLE_RATE)
        if (!energy.hasEffectiveSpeech) {
            return VoiceRecordingResult.SilentAudio(durationMs = elapsedMs, energy = energy)
        }

        val wavBytes = WavEncoder.encodePcm16MonoToWav(pcmBytes, SAMPLE_RATE)
        return VoiceRecordingResult.Success(
            wavBytes = wavBytes,
            pcmBytes = pcmBytes,
            durationMs = elapsedMs,
            energy = energy
        )
    }

    private fun stopInternal() {
        recording.set(false)
        try {
            workerThread?.join(500L)
        } catch (_: InterruptedException) {
        }
        workerThread = null
        releaseRecorderQuietly()
    }

    private fun releaseRecorderQuietly() {
        val rec = audioRecord
        audioRecord = null
        if (rec != null) {
            try {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            } catch (_: Exception) {
            }
            try {
                rec.release()
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferSize: Int): AudioRecord? {
        // Prefer MIC first: consistent hardware AGC & speech gain across Chinese OEM ROMs
        // (VOICE_RECOGNITION disables AGC on many devices, causing low-gain speech to look near-silent).
        val sources = listOf(
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        )
        for (source in sources) {
            val rec = try {
                AudioRecord(
                    source,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
            } catch (_: Exception) {
                null
            }
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                return rec
            }
            try {
                rec?.release()
            } catch (_: Exception) {
            }
        }
        return null
    }

    companion object {
        const val SAMPLE_RATE = WavEncoder.DEFAULT_SAMPLE_RATE
        const val MIN_DURATION_MS = 350L
        const val MAX_DURATION_MS = 60_000L
        private const val MIN_PCM_BYTES = 2_400 // ~75ms minimal valid PCM payload
        private const val MAX_PCM_BYTES = SAMPLE_RATE * 2 * 60 // 60s @ 16kHz 16-bit mono (~1.92 MB)
    }
}
