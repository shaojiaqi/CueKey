package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.PersonaProfile

data class ContactMatchResult(
    val detectedName: String?,
    val matchedPersona: PersonaProfile?
)

enum class OcrContactBindingAction {
    /** OCR did not detect a usable top-bar contact name; keep current binding untouched. */
    NO_CONTACT_DETECTED,
    /** Detected contact matches the currently active saved persona; keep binding. */
    KEEP_MATCHED,
    /** Detected contact matches a different saved persona; auto-switch to it. */
    SWITCH_TO_MATCHED,
    /** Detected contact does NOT match any saved persona while a specific persona was bound; auto-unbind to GENERIC. */
    UNBIND_TO_GENERIC,
    /** Detected contact does NOT match any saved persona and active mode is already GENERIC; stay unbound. */
    KEEP_GENERIC_UNMATCHED
}

data class OcrContactBindingResolution(
    val action: OcrContactBindingAction,
    val detectedName: String?,
    val targetPersona: PersonaProfile,
    val previousPersonaName: String? = null,
    val allowFactMemoryWrite: Boolean
)

/**
 * Matches a top-bar detected contact name (from offline OCR) against local PersonaProfiles.
 * Never forces a bad match; returns null when no clear match exists so the user can create a profile,
 * and auto-unbinds back to [PersonaProfile.GENERIC] whenever the screenshot clearly switched to a
 * different person to prevent cross-talk and dirty profile writes.
 */
object ContactPersonaMatcher {

    private val parenTagRegex = Regex("[（(][^）)]*[）)]")
    private val whitespaceRegex = Regex("\\s+")

    fun matchesPersona(detectedContactName: String?, persona: PersonaProfile): Boolean {
        if (persona.isGeneric) return false
        val raw = detectedContactName?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val normDetected = normalizeCore(raw)
        if (normDetected.isEmpty()) return false

        if (normalizeFull(persona.name) == normDetected || normalizeCore(persona.name) == normDetected) {
            return true
        }
        if (normDetected.length >= 2) {
            val core = normalizeCore(persona.name)
            if (core.length >= 2 && (core.contains(normDetected) || normDetected.contains(core))) {
                return true
            }
        }
        return false
    }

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

    /**
     * Resolves the safe persona binding decision for an OCR-detected top-bar contact name.
     * Guarantees that when the chat header clearly switches to an unmatched person, any previously
     * bound persona is automatically unbound back to [PersonaProfile.GENERIC] and fact writes are blocked.
     */
    fun resolveOcrContactBinding(
        detectedContactName: String?,
        currentPersona: PersonaProfile,
        personas: List<PersonaProfile>
    ): OcrContactBindingResolution {
        val matchResult = match(detectedContactName, personas)
        val detected = matchResult.detectedName
        if (detected.isNullOrBlank()) {
            return OcrContactBindingResolution(
                action = OcrContactBindingAction.NO_CONTACT_DETECTED,
                detectedName = null,
                targetPersona = currentPersona,
                allowFactMemoryWrite = !currentPersona.isGeneric
            )
        }

        val matched = matchResult.matchedPersona
        if (matched != null) {
            val action = if (!currentPersona.isGeneric && currentPersona.id == matched.id) {
                OcrContactBindingAction.KEEP_MATCHED
            } else {
                OcrContactBindingAction.SWITCH_TO_MATCHED
            }
            return OcrContactBindingResolution(
                action = action,
                detectedName = detected,
                targetPersona = matched,
                previousPersonaName = if (action == OcrContactBindingAction.SWITCH_TO_MATCHED) currentPersona.name else null,
                allowFactMemoryWrite = true
            )
        }

        // Unmatched contact detected in chat header!
        // If current active persona is a specific person (not GENERIC), auto-unbind to GENERIC immediately.
        return if (!currentPersona.isGeneric) {
            OcrContactBindingResolution(
                action = OcrContactBindingAction.UNBIND_TO_GENERIC,
                detectedName = detected,
                targetPersona = PersonaProfile.GENERIC,
                previousPersonaName = currentPersona.name,
                allowFactMemoryWrite = false
            )
        } else {
            OcrContactBindingResolution(
                action = OcrContactBindingAction.KEEP_GENERIC_UNMATCHED,
                detectedName = detected,
                targetPersona = PersonaProfile.GENERIC,
                allowFactMemoryWrite = false
            )
        }
    }

    /**
     * Defense-in-depth gate before displaying or persisting "发现对象新信息" facts:
     * Never allow writing facts when active persona is GENERIC or when the latest screenshot's
     * detected header contact does not match the active persona.
     */
    fun canWriteFactsToPersona(
        activePersona: PersonaProfile,
        lastDetectedContactName: String?
    ): Boolean {
        if (activePersona.isGeneric) return false
        val detected = lastDetectedContactName?.trim().orEmpty()
        if (detected.isEmpty()) return true
        return matchesPersona(detected, activePersona)
    }

    fun normalizeKey(name: String?): String {
        val raw = name?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        return normalizeCore(raw).ifEmpty { normalizeFull(raw) }
    }

    private fun normalizeCore(name: String): String {
        val noParens = parenTagRegex.replace(name, "")
        return whitespaceRegex.replace(noParens, "").lowercase()
    }

    private fun normalizeFull(name: String): String {
        return whitespaceRegex.replace(name, "").lowercase()
    }
}
