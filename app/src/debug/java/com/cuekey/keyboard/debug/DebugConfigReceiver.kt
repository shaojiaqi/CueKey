package com.cuekey.keyboard.debug

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.util.Log
import com.cuekey.keyboard.BuildConfig
import com.cuekey.keyboard.storage.SecurePrefsRepository

/**
 * Debug-only configuration receiver allowing local ADB test harness to populate
 * EncryptedSharedPreferences from a local .env file without embedding or logging secrets.
 * Not included in release builds (lives under src/debug).
 */
class DebugConfigReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.DEBUG) return
        if (intent.action != ACTION_DEBUG_CONFIGURE) return

        val repo = SecurePrefsRepository(context)
        val current = repo.getConfig()

        val baseUrl = intent.getStringExtra("base_url")?.trim()
        val textModel = intent.getStringExtra("text_model")?.trim()
        val visionModel = intent.getStringExtra("vision_model")?.trim()
        val apiKey = intent.getStringExtra("api_key")?.trim()
        val jevBaseUrl = intent.getStringExtra("jev_base_url")?.trim()
        val jevModel = intent.getStringExtra("jev_model")?.trim()
        val jevApiKey = intent.getStringExtra("jev_api_key")?.trim()
        val enableJev = if (intent.hasExtra("enable_jev")) {
            intent.getBooleanExtra("enable_jev", current.enableJevTrackB)
        } else {
            current.enableJevTrackB
        }

        val keyboardHeightPercent = if (intent.hasExtra("keyboard_height_percent")) {
            intent.getIntExtra("keyboard_height_percent", current.keyboardHeightPercent)
        } else {
            current.keyboardHeightPercent
        }
        val themeMode = intent.getStringExtra("theme_mode")?.let { raw ->
            runCatching { com.cuekey.keyboard.model.ThemeMode.valueOf(raw.uppercase()) }.getOrNull()
        } ?: current.themeMode
        val colorPalette = intent.getStringExtra("color_palette")?.let { raw ->
            runCatching { com.cuekey.keyboard.model.ColorPalette.valueOf(raw.uppercase()) }.getOrNull()
        } ?: current.colorPalette
        val appLanguage = intent.getStringExtra("app_language")?.let { raw ->
            runCatching { com.cuekey.keyboard.model.AppLanguage.valueOf(raw.uppercase()) }.getOrNull()
        } ?: current.appLanguage
        val replyLanguage = intent.getStringExtra("reply_language")?.let { raw ->
            runCatching { com.cuekey.keyboard.model.ReplyLanguage.valueOf(raw.uppercase()) }.getOrNull()
        } ?: current.replyLanguage
        val voiceEngineType = intent.getStringExtra("voice_engine")?.let { raw ->
            runCatching { com.cuekey.keyboard.model.VoiceEngineType.valueOf(raw.uppercase()) }.getOrNull()
        } ?: current.voiceEngineType
        val localAsrModelType = intent.getStringExtra("local_asr_model")?.let { raw ->
            runCatching { com.cuekey.keyboard.model.LocalAsrModelType.valueOf(raw.uppercase()) }.getOrNull()
        } ?: current.localAsrModelType

        val updated = current.copy(
            baseUrl = baseUrl?.takeIf { it.isNotEmpty() } ?: current.baseUrl,
            textModel = textModel?.takeIf { it.isNotEmpty() } ?: current.textModel,
            visionModel = visionModel?.takeIf { it.isNotEmpty() } ?: current.visionModel,
            enableJevTrackB = enableJev,
            jevBaseUrl = jevBaseUrl ?: current.jevBaseUrl,
            jevModel = jevModel?.takeIf { it.isNotEmpty() } ?: current.jevModel,
            keyboardHeightPercent = keyboardHeightPercent,
            themeMode = themeMode,
            colorPalette = colorPalette,
            appLanguage = appLanguage,
            replyLanguage = replyLanguage,
            voiceEngineType = voiceEngineType,
            localAsrModelType = localAsrModelType
        ).withNormalizedKeyboardHeight()
        repo.saveConfig(updated)

        if (!apiKey.isNullOrEmpty()) {
            repo.setApiKey(apiKey)
        }
        if (!jevApiKey.isNullOrEmpty()) {
            repo.setJevApiKey(jevApiKey)
        }

        if (intent.hasExtra("self_facts") || intent.hasExtra("self_style") || intent.hasExtra("strict_no_fabrication")) {
            val currentSelf = repo.getSelfProfile()
            val updatedSelf = currentSelf.copy(
                facts = intent.getStringExtra("self_facts") ?: currentSelf.facts,
                styleAndTaboos = intent.getStringExtra("self_style") ?: currentSelf.styleAndTaboos,
                strictNoFabrication = if (intent.hasExtra("strict_no_fabrication")) {
                    intent.getBooleanExtra("strict_no_fabrication", currentSelf.strictNoFabrication)
                } else {
                    currentSelf.strictNoFabrication
                }
            )
            repo.saveSelfProfile(updatedSelf)
        }

        intent.getStringExtra("debug_clipboard")?.let { clipText ->
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("debug_test", clipText))
        }

        intent.getStringExtra("test_local_asr_wav")?.let { wavPath ->
            val pending = goAsync()
            Thread {
                try {
                    val file = java.io.File(wavPath)
                    if (!file.exists()) {
                        Log.e(TAG, "LOCAL_ASR_TEST missing wav file: $wavPath")
                    } else {
                        val samples = com.cuekey.keyboard.voice.WavEncoder.wavBytesToFloatArray(file.readBytes())
                        kotlinx.coroutines.runBlocking {
                            val coldStart = System.currentTimeMillis()
                            val r1 = com.cuekey.keyboard.voice.LocalSenseVoiceRecognizer.transcribeFloatSamples(
                                context = context.applicationContext,
                                samples = samples,
                                sampleRate = 16000,
                                cleanFillers = true,
                                modelType = updated.localAsrModelType
                            )
                            val coldWall = System.currentTimeMillis() - coldStart
                            val warmStart = System.currentTimeMillis()
                            val r2 = com.cuekey.keyboard.voice.LocalSenseVoiceRecognizer.transcribeFloatSamples(
                                context = context.applicationContext,
                                samples = samples,
                                sampleRate = 16000,
                                cleanFillers = true,
                                modelType = updated.localAsrModelType
                            )
                            val warmWall = System.currentTimeMillis() - warmStart
                            Log.i(
                                TAG,
                                "LOCAL_ASR_TEST coldSuccess=${r1.isSuccess} coldWallMs=$coldWall " +
                                    "coldDecodeMs=${r1.getOrNull()?.elapsedMs} coldText=${r1.getOrNull()?.text ?: r1.exceptionOrNull()?.message} | " +
                                    "warmSuccess=${r2.isSuccess} warmWallMs=$warmWall " +
                                    "warmDecodeMs=${r2.getOrNull()?.elapsedMs} warmText=${r2.getOrNull()?.text ?: r2.exceptionOrNull()?.message}"
                            )
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "LOCAL_ASR_TEST failed: ${e.message}", e)
                } finally {
                    pending.finish()
                }
            }.start()
        }

        // Security: never log the key or personal facts, only metadata
        Log.i(
            TAG,
            "Debug config applied: baseUrl=${updated.baseUrl}, textModel=${updated.textModel}, " +
                "visionModel=${updated.visionModel}, hasKey=${repo.hasApiKey()}, " +
                "strictNoFabrication=${repo.getSelfProfile().strictNoFabrication}"
        )
    }

    companion object {
        const val ACTION_DEBUG_CONFIGURE = "com.cuekey.keyboard.DEBUG_CONFIGURE"
        private const val TAG = "DebugConfigReceiver"
    }
}
