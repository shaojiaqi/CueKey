package com.aireply.keyboard.core

import com.aireply.keyboard.model.PersonaProfile

data class ContactMatchResult(
    val detectedName: String?,
    val matchedPersona: PersonaProfile?
)

/**
 * Matches a top-bar detected contact name (from offline OCR) against local PersonaProfiles.
 * Never forces a bad match; returns null when no clear match exists so the user can create a profile.
 */
object ContactPersonaMatcher {

    private val parenTagRegex = Regex("[（(][^）)]*[）)]")
    private val whitespaceRegex = Regex("\\s+")

    fun match(detectedContactName: String?, personas: List<PersonaProfile>): ContactMatchResult {
        val raw = detectedContactName?.trim().orEmpty()
        if (raw.isEmpty()) return ContactMatchResult(null, null)

        val realPersonas = personas.filterNot { it.isGeneric }
        if (realPersonas.isEmpty()) return ContactMatchResult(raw, null)

        val normDetected = normalizeCore(raw)
        if (normDetected.isEmpty()) return ContactMatchResult(raw, null)

        // 1. Exact match on full normalized name or core name (e.g. "林晚" == "林晚（好感期）")
        realPersonas.firstOrNull { persona ->
            normalizeFull(persona.name) == normDetected || normalizeCore(persona.name) == normDetected
        }?.let { return ContactMatchResult(raw, it) }

        // 2. Containment match (requires >= 2 chars to avoid accidental single-char collisions)
        if (normDetected.length >= 2) {
            realPersonas.firstOrNull { persona ->
                val core = normalizeCore(persona.name)
                core.length >= 2 && (core.contains(normDetected) || normDetected.contains(core))
            }?.let { return ContactMatchResult(raw, it) }
        }

        return ContactMatchResult(raw, null)
    }

    private fun normalizeCore(name: String): String {
        val noParens = parenTagRegex.replace(name, "")
        return whitespaceRegex.replace(noParens, "").lowercase()
    }

    private fun normalizeFull(name: String): String {
        return whitespaceRegex.replace(name, "").lowercase()
    }
}
