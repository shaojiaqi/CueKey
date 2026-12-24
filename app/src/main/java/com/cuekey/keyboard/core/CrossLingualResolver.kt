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
            clean == "ZH_SH" || clean == "ZH-SH" || clean == "WUU" || clean == "WU" || clean == "SH" ||
                clean.contains("SHANGHAI") || clean.contains("上海") || clean.contains("沪") ||
                clean.contains("滬") || clean.contains("吴语") || clean.contains("吳語") -> "ZH_SH"
            clean == "ZH_HK" || clean == "ZH-HK" || clean == "YUE" || clean.contains("CANTON") ||
                clean.contains("粤") || clean.contains("粵") || clean.contains("廣東") || clean.contains("广东") -> "ZH_HK"
            clean == "ZH_CN" || clean == "ZH-CN" || clean == "ZH_TW" || clean == "ZH-TW" || clean == "ZH" ||
                clean.contains("MANDARIN") || clean.contains("中文") || clean.contains("普通话") ||
                clean.contains("普通話") || clean.contains("国语") || clean.contains("國語") ||
                clean.contains("简中") || clean.contains("簡中") || clean.contains("繁体") || clean.contains("繁體") -> "ZH_CN"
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
            "ZH_SH" -> ReplyLanguage.ZH_SH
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
            AppLanguage.ZH_CN -> targetReplyLanguage == ReplyLanguage.EN ||
                targetReplyLanguage == ReplyLanguage.ZH_HK ||
                targetReplyLanguage == ReplyLanguage.ZH_SH
            AppLanguage.ZH_HK -> targetReplyLanguage == ReplyLanguage.EN ||
                targetReplyLanguage == ReplyLanguage.ZH_SH
            AppLanguage.EN -> targetReplyLanguage == ReplyLanguage.ZH ||
                targetReplyLanguage == ReplyLanguage.ZH_HK ||
                targetReplyLanguage == ReplyLanguage.ZH_SH
        }
    }

    /**
     * Suppresses redundant "原意：" gist banners when the other party's detected language
     * already matches the user's native UI language (e.g., Traditional Mandarin classified as
     * ZH_CN under a ZH_CN UI).
     */
    fun shouldDisplayOriginalGist(
        detectedOtherLanguage: String?,
        originalGistInUiLang: String,
        uiLanguage: AppLanguage
    ): Boolean {
        if (originalGistInUiLang.isBlank()) return false
        val normalizedOther = normalizeLanguageCode(detectedOtherLanguage)
        if (normalizedOther.isEmpty()) return true
        return when (uiLanguage) {
            AppLanguage.ZH_CN -> normalizedOther != "ZH_CN"
            AppLanguage.ZH_HK -> normalizedOther != "ZH_HK" && normalizedOther != "ZH_CN"
            AppLanguage.EN -> normalizedOther != "EN"
        }
    }

    /**
     * Strict commit invariant: ONLY the target-language `candidate.text` is ever inserted into
     * the host app's InputConnection; `backTranslation` is display-only for user verification.
     */
    fun commitPayloadFor(candidate: ReplyCandidate): String = candidate.text
}
