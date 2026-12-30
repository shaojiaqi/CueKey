package com.cuekey.keyboard.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.os.LocaleListCompat
import com.cuekey.keyboard.R
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AppLanguage
import com.cuekey.keyboard.model.ColorPalette
import com.cuekey.keyboard.model.ThemeMode
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import java.util.Locale

/**
 * Shared Material 3 DayNight + DynamicColors + Trilingual Locale helper for both
 * MainActivity and AiReplyInputMethodService so both surfaces share one visual language.
 */
object ThemeAndLocaleHelper {

    fun baseThemeRes(palette: ColorPalette): Int = when (palette) {
        ColorPalette.WARM_PAPER -> R.style.Theme_CueKey_WarmPaper
        ColorPalette.SLATE_BLUE, ColorPalette.DYNAMIC -> R.style.Theme_CueKey_SlateBlue
    }

    fun applyNightMode(themeMode: ThemeMode) {
        val target = when (themeMode) {
            ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
        }
        if (AppCompatDelegate.getDefaultNightMode() != target) {
            AppCompatDelegate.setDefaultNightMode(target)
        }
    }

    fun applyAppLanguage(language: AppLanguage) {
        val desired = LocaleListCompat.forLanguageTags(language.languageTag)
        val current = AppCompatDelegate.getApplicationLocales()
        if (current.toLanguageTags() != desired.toLanguageTags()) {
            AppCompatDelegate.setApplicationLocales(desired)
        }
    }

    fun applyActivityTheme(activity: Activity, config: AiConfig) {
        applyNightMode(config.themeMode)
        activity.setTheme(baseThemeRes(config.colorPalette))
        applyDynamicColorsOverlay(activity, config)
    }

    /**
     * Re-applies Material You dynamic color overlay AFTER super.onCreate() so AppCompat's
     * night-mode theme re-initialization never strips DynamicColors in Dark Mode.
     */
    fun applyDynamicColorsOverlay(activity: Activity, config: AiConfig) {
        if (config.colorPalette == ColorPalette.DYNAMIC && DynamicColors.isDynamicColorAvailable()) {
            DynamicColors.applyToActivityIfAvailable(activity)
        }
    }

    fun isNightActive(config: AiConfig, systemUiMode: Int): Boolean = when (config.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> (systemUiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    /**
     * Builds a themed & localized Context for InputMethodService inflation so the keyboard
     * dynamically adopts Material You colors, Dark/Light mode, and ZH_CN / ZH_HK / EN strings.
     */
    fun createThemedImeContext(baseContext: Context, config: AiConfig): Context {
        val baseConfig = Configuration(baseContext.resources.configuration)
        val locale = Locale.forLanguageTag(config.appLanguage.languageTag)
        baseConfig.setLocale(locale)
        val nightBit = when (config.themeMode) {
            ThemeMode.DARK -> Configuration.UI_MODE_NIGHT_YES
            ThemeMode.LIGHT -> Configuration.UI_MODE_NIGHT_NO
            ThemeMode.SYSTEM -> baseContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        }
        baseConfig.uiMode = (baseConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightBit

        val localizedContext = baseContext.createConfigurationContext(baseConfig)
        val themedContext = ContextThemeWrapper(localizedContext, baseThemeRes(config.colorPalette))
        return if (config.colorPalette == ColorPalette.DYNAMIC && DynamicColors.isDynamicColorAvailable()) {
            DynamicColors.wrapContextIfAvailable(themedContext)
        } else {
            themedContext
        }
    }

    fun resolveColor(context: Context, attrRes: Int, fallback: Int = 0): Int {
        return MaterialColors.getColor(context, attrRes, fallback)
    }

    fun themeSignature(config: AiConfig, systemUiMode: Int): String {
        val nightBit = systemUiMode and Configuration.UI_MODE_NIGHT_MASK
        return "${config.themeMode.name}|${config.colorPalette.name}|${config.appLanguage.name}|$nightBit"
    }
}
