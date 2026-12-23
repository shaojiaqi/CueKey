package com.aireply.keyboard.core

/**
 * Lightweight multi-turn clipboard history buffer (retains latest 5 distinct messages).
 */
class ClipboardContextBuffer(private val maxTurns: Int = 5) {

    private val turns = ArrayDeque<String>()

    fun append(rawText: String): Boolean {
        val clean = rawText.trim()
        if (clean.isEmpty()) return false
        if (turns.lastOrNull() == clean) return false
        turns.addLast(clean)
        while (turns.size > maxTurns) {
            turns.removeFirst()
        }
        return true
    }

    fun formatForPrompt(): String {
        if (turns.isEmpty()) return ""
        if (turns.size == 1) return "对方：${turns.first()}"
        return turns.mapIndexed { index, msg ->
            "第${index + 1}条（对方）：$msg"
        }.joinToString("\n")
    }

    fun count(): Int = turns.size

    fun latest(): String? = turns.lastOrNull()

    fun clear() {
        turns.clear()
    }
}
