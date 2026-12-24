package com.cuekey.keyboard.voice

import android.content.Context
import android.os.Build
import android.speech.SpeechRecognizer

enum class SystemVoiceSupportStatus {
    ON_DEVICE_AVAILABLE,
    SYSTEM_SERVICE_ONLY,
    UNAVAILABLE
}

/**
 * Probes Android 12+ on-device SpeechRecognizer availability vs standard system SpeechRecognizer.
 */
object SystemVoiceAvailability {

    fun probe(context: Context): SystemVoiceSupportStatus {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val onDevice = try {
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            } catch (_: Exception) {
                false
            }
            if (onDevice) return SystemVoiceSupportStatus.ON_DEVICE_AVAILABLE
        }
        val systemAvailable = try {
            SpeechRecognizer.isRecognitionAvailable(context)
        } catch (_: Exception) {
            false
        }
        return if (systemAvailable) {
            SystemVoiceSupportStatus.SYSTEM_SERVICE_ONLY
        } else {
            SystemVoiceSupportStatus.UNAVAILABLE
        }
    }

    fun createRecognizer(context: Context): Pair<SpeechRecognizer?, SystemVoiceSupportStatus> {
        val status = probe(context)
        val recognizer = when (status) {
            SystemVoiceSupportStatus.ON_DEVICE_AVAILABLE -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    try {
                        SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                    } catch (_: Exception) {
                        try {
                            SpeechRecognizer.createSpeechRecognizer(context)
                        } catch (_: Exception) {
                            null
                        }
                    }
                } else {
                    try {
                        SpeechRecognizer.createSpeechRecognizer(context)
                    } catch (_: Exception) {
                        null
                    }
                }
            }
            SystemVoiceSupportStatus.SYSTEM_SERVICE_ONLY -> {
                try {
                    SpeechRecognizer.createSpeechRecognizer(context)
                } catch (_: Exception) {
                    null
                }
            }
            SystemVoiceSupportStatus.UNAVAILABLE -> null
        }
        return recognizer to status
    }
}
