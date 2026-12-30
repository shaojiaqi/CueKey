package com.cuekey.keyboard.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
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
 * - Keeps audio strictly in memory (never writes to MediaStore or shared storage).
 * - Requests transient exclusive AudioFocus while recording and guarantees abandonment on stop/cancel.
 * - Stops AudioRecord BEFORE joining worker thread so blocking read() wakes immediately without stalling UI.
 * - Terminates cleanly on read() < 0 errors (zero CPU spin loops).
 */
class PcmWavVoiceRecorder(context: Context? = null) {

    private val appContext: Context? = context?.applicationContext
    private val recording = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val readErrorOccurred = AtomicBoolean(false)

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var workerThread: Thread? = null

    @Volatile
    private var startTimeMs: Long = 0L

    @Volatile
    private var activeFocusRequest: AudioFocusRequest? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { }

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
        readErrorOccurred.set(false)
        audioRecord = recorder
        startTimeMs = System.currentTimeMillis()
        requestTransientAudioFocus()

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
                    if (read < 0) {
                        // Microphone preempted or audio server error: exit immediately, never spin CPU
                        if (recording.get()) {
                            readErrorOccurred.set(true)
                            recording.set(false)
                        }
                        break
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
                    if (elapsed - lastReportMs >= 70L) {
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
            abandonAudioFocusQuietly()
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

    /**
     * Stops recording, releases microphone & audio focus, runs local VAD, and encodes WAV.
     * Safe and recommended to call from Dispatchers.IO so UI thread never waits on thread join or encoding.
     */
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

        if (readErrorOccurred.get() && pcmBytes.size < MIN_PCM_BYTES) {
            return VoiceRecordingResult.Error("麦克风被系统或其他应用中断，请重试")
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
        // Step 1: stop AudioRecord FIRST to unblock any pending native read() immediately
        val rec = audioRecord
        if (rec != null) {
            try {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            } catch (_: Exception) {
            }
        }
        // Step 2: join worker thread cleanly before releasing native AudioRecord handle
        val thread = workerThread
        workerThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join(350L)
            } catch (_: InterruptedException) {
            }
        }
        // Step 3: release native recorder & abandon audio focus
        releaseRecorderQuietly()
        abandonAudioFocusQuietly()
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

    private fun requestTransientAudioFocus() {
        val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .build()
                activeFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    focusChangeListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun abandonAudioFocusQuietly() {
        val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                activeFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(focusChangeListener)
            }
        } catch (_: Exception) {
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
