package com.cuekey.keyboard.voice

/**
 * Layer 1 (< 1 ms) deterministic local hotword & misrecognition replacement engine.
 * Supports free vocabulary entries (e.g. `CueKey, Odoo, Orca`) and explicit replacement rules
 * (`分词=分寸`, `库key=CueKey`, `奥多=>Odoo`, `酷K→CueKey`), separated by newlines, commas, or semicolons.
 * Works across all 3 voice engines (Cloud ASR, System On-Device, Local Sherpa-ONNX) at zero token cost.
 */
data class HotwordReplacementRule(
    val wrong: String,
    val right: String
)

data class ParsedHotwordConfig(
    val hotwords: List<String>,
    val rules: List<HotwordReplacementRule>
) {
    fun isEmpty(): Boolean = hotwords.isEmpty() && rules.isEmpty()

    /**
     * All preferred target terms (explicit free hotwords + right-hand side of replacement rules)
     * suitable for injecting into Voice Polish & Layer-2 Typo-Fix prompts.
     */
    fun allPromptVocabulary(): List<String> {
        val merged = LinkedHashSet<String>()
        merged.addAll(hotwords)
        for (rule in rules) {
            if (rule.right.isNotBlank()) merged.add(rule.right)
        }
        return merged.toList()
    }
}

object VoiceHotwordReplacer {

    private val entrySeparatorRegex = Regex("[\\r\\n,，;；、]+")
    private val ruleOperatorRegex = Regex("\\s*(?:=>|->|→|=|＝)\\s*")

    fun parse(rawConfig: String?): ParsedHotwordConfig {
        if (rawConfig.isNullOrBlank()) {
            return ParsedHotwordConfig(emptyList(), emptyList())
        }
        val hotwords = LinkedHashSet<String>()
        val rulesByKey = LinkedHashMap<String, HotwordReplacementRule>()

        for (rawEntry in rawConfig.split(entrySeparatorRegex)) {
            val entry = rawEntry.trim()
            if (entry.isEmpty()) continue
            val match = ruleOperatorRegex.find(entry)
            if (match != null) {
                val left = entry.substring(0, match.range.first).trim()
                val right = entry.substring(match.range.last + 1).trim()
                if (left.isNotEmpty() && right.isNotEmpty() && !left.equals(right, ignoreCase = false)) {
                    rulesByKey[left.lowercase()] = HotwordReplacementRule(wrong = left, right = right)
                }
            } else {
                hotwords.add(entry)
            }
        }

        // Longest `wrong` phrase first so multi-char rules win before shorter substrings
        val sortedRules = rulesByKey.values.sortedByDescending { it.wrong.length }
        return ParsedHotwordConfig(
            hotwords = hotwords.toList(),
            rules = sortedRules
        )
    }

    /**
     * Applies deterministic Layer-1 replacements in < 1ms:
     * 1. Explicit `wrong=right` rules (case-insensitive for ASCII/mixed tokens).
     * 2. Case normalization for pure-ASCII free hotwords (e.g. `cuekey` -> `CueKey`, `odoo` -> `Odoo`).
     */
    fun applyLocalReplacements(text: String, rawConfig: String?): String {
        if (text.isBlank() || rawConfig.isNullOrBlank()) return text
        val parsed = parse(rawConfig)
        if (parsed.isEmpty()) return text
        return applyLocalReplacements(text, parsed)
    }

    fun applyLocalReplacements(text: String, parsed: ParsedHotwordConfig): String {
        if (text.isBlank() || parsed.isEmpty()) return text
        var result = text

        for (rule in parsed.rules) {
            val pattern = if (isPureAsciiWord(rule.wrong)) {
                Regex("(?<![A-Za-z0-9_])${Regex.escape(rule.wrong)}(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)
            } else {
                Regex(Regex.escape(rule.wrong), RegexOption.IGNORE_CASE)
            }
            result = pattern.replace(result) { rule.right }
        }

        // Normalize casing of ASCII/brand hotwords when matched as standalone Latin tokens
        for (word in parsed.hotwords) {
            if (word.length >= 2 && isPureAsciiWord(word)) {
                val regex = Regex("(?<![A-Za-z0-9_])${Regex.escape(word)}(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)
                result = regex.replace(result) { word }
            }
        }
        return result
    }

    private fun isPureAsciiWord(s: String): Boolean {
        return s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }
    }
}
