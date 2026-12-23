package com.aireply.keyboard.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.aireply.keyboard.BuildConfig
import com.aireply.keyboard.storage.SecurePrefsRepository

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

        val updated = current.copy(
            baseUrl = baseUrl?.takeIf { it.isNotEmpty() } ?: current.baseUrl,
            textModel = textModel?.takeIf { it.isNotEmpty() } ?: current.textModel,
            visionModel = visionModel?.takeIf { it.isNotEmpty() } ?: current.visionModel,
            enableJevTrackB = enableJev,
            jevBaseUrl = jevBaseUrl ?: current.jevBaseUrl,
            jevModel = jevModel?.takeIf { it.isNotEmpty() } ?: current.jevModel
        )
        repo.saveConfig(updated)

        if (!apiKey.isNullOrEmpty()) {
            repo.setApiKey(apiKey)
        }
        if (!jevApiKey.isNullOrEmpty()) {
            repo.setJevApiKey(jevApiKey)
        }

        // Security: never log the key itself, only metadata
        Log.i(
            TAG,
            "Debug config applied: baseUrl=${updated.baseUrl}, textModel=${updated.textModel}, " +
                "visionModel=${updated.visionModel}, hasKey=${repo.hasApiKey()}"
        )
    }

    companion object {
        const val ACTION_DEBUG_CONFIGURE = "com.aireply.keyboard.DEBUG_CONFIGURE"
        private const val TAG = "DebugConfigReceiver"
    }
}
