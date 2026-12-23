package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AppLanguage
import com.cuekey.keyboard.model.ReplyCandidate
import com.cuekey.keyboard.model.ReplyLanguage

/**
 * Pure-Kotlin cross-lingual resolution helper driving CueKey V2.0:
 * - Always renders Judge analysis & back-translations in the user's native UI language (`AppLanguage`).
 * - Resolves target reply language from explicit override or Judge's `detectedOtherLanguage`.
 * - Guarantees `commitPayloadFor(candidate)` NEVER includes `backTranslation`.
 */
object CrossLingualResolver {

    fun uiLanguageDisplayName(appLanguage: AppLanguage): String = when (appLanguage) {
        AppLanguage.ZH_CN -> "简体中文"
        AppLanguage.ZH_HK -> "地道港式廣東話（香港繁體）"
        AppLanguage.EN -> "English"
    }

    fun normalizeLanguageCode(raw: String?): String {
        val clean = raw?.trim()?.uppercase().orEmpty()
        if (clean.isEmpty()) return ""
        return when {
            clean == "EN" || clean.contains("ENG") || clean.contains("英文") || clean.contains("英语") -> "EN"
            clean == "ZH_HK" || clean == "ZH-HK" || clean == "YUE" || clean.contains("CANTON") ||
                clean.contains("粤") || clean.contains("粵") || clean.contains("廣東") || clean.contains("广东") -> "ZH_HK"
            clean == "ZH_CN" || clean == "ZH-CN" || clean == "ZH" || clean.contains("MANDARIN") ||
                clean.contains("中文") || clean.contains("普通话") || clean.contains("简中") -> "ZH_CN"
            else -> ""
        }
    }

    fun resolveTargetReplyLanguage(
        configured: ReplyLanguage,
        detectedOtherLanguage: String?,
        uiLanguage: AppLanguage
    ): ReplyLanguage {
        if (configured != ReplyLanguage.AUTO) return configured
        return when (normalizeLanguageCode(detectedOtherLanguage)) {
            "EN" -> ReplyLanguage.EN
            "ZH_HK" -> ReplyLanguage.ZH_HK
            "ZH_CN" -> ReplyLanguage.ZH
            else -> when (uiLanguage) {
                AppLanguage.EN -> ReplyLanguage.EN
                AppLanguage.ZH_HK -> ReplyLanguage.ZH_HK
                AppLanguage.ZH_CN -> ReplyLanguage.ZH
            }
        }
    }

    fun needsBackTranslation(
        targetReplyLanguage: ReplyLanguage,
        uiLanguage: AppLanguage
    ): Boolean {
        return when (uiLanguage) {
            AppLanguage.ZH_CN -> targetReplyLanguage == ReplyLanguage.EN || targetReplyLanguage == ReplyLanguage.ZH_HK
            AppLanguage.ZH_HK -> targetReplyLanguage == ReplyLanguage.EN
            AppLanguage.EN -> targetReplyLanguage == ReplyLanguage.ZH || targetReplyLanguage == ReplyLanguage.ZH_HK
        }
    }

    /**
     * Strict commit invariant: ONLY the target-language `candidate.text` is ever inserted into
     * the host app's InputConnection; `backTranslation` is display-only for user verification.
     */
    fun commitPayloadFor(candidate: ReplyCandidate): String = candidate.text
}
