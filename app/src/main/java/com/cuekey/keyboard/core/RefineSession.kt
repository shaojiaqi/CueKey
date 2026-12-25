package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.ReplyCandidate

data class RefineTurn(
    val instruction: String,
    val baseReply: String,
    val splitIntoTwo: Boolean = false
)

data class RefineSnapshot(
    val candidates: List<ReplyCandidate>,
    val activeTone: String,
    val targetBaseReply: String?,
    val historySize: Int
)

/**
 * Pure Kotlin state machine for continuous multi-turn candidate refinement + instant local undo.
 * - Tracks the explicitly locked target candidate (so tapping "微调" on card #2/#3 refines THAT card).
 * - Keeps up to [maxHistory] prior refine instructions to prevent the model from forgetting earlier constraints.
 * - Keeps up to [maxUndoDepth] local snapshots so "↩ 上一版" restores instantly with 0 network calls.
 */
class RefineSession(
    private val maxHistory: Int = DEFAULT_MAX_HISTORY,
    private val maxUndoDepth: Int = DEFAULT_MAX_UNDO_DEPTH
) {
    var targetBaseReply: String? = null
        private set

    private val history = ArrayDeque<RefineTurn>()
    private val undoStack = ArrayDeque<RefineSnapshot>()

    fun selectTarget(candidateText: String) {
        targetBaseReply = candidateText.trim().ifEmpty { null }
    }

    fun isTargetSelected(candidateText: String): Boolean {
        val clean = candidateText.trim()
        return clean.isNotEmpty() && targetBaseReply == clean
    }

    fun currentTarget(
        fallbackCandidates: List<ReplyCandidate>,
        fallbackInput: String = ""
    ): String {
        targetBaseReply?.takeIf { it.isNotBlank() }?.let { return it }
        fallbackCandidates.firstOrNull()?.text?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return fallbackInput.trim()
    }

    fun previousInstructions(): List<String> = history.map { it.instruction }

    fun lastTurn(): RefineTurn? = history.lastOrNull()

    fun roundCount(): Int = history.size

    fun isActive(): Boolean = history.isNotEmpty()

    fun canUndo(): Boolean = undoStack.isNotEmpty()

    fun undoDepth(): Int = undoStack.size

    fun recordCompletedRefine(
        previousCandidates: List<ReplyCandidate>,
        previousTone: String,
        turn: RefineTurn,
        newCandidates: List<ReplyCandidate>,
        recordAsNewTurn: Boolean = true
    ) {
        if (previousCandidates.isNotEmpty()) {
            undoStack.addLast(
                RefineSnapshot(
                    candidates = previousCandidates,
                    activeTone = previousTone,
                    targetBaseReply = targetBaseReply,
                    historySize = history.size
                )
            )
            while (undoStack.size > maxUndoDepth) {
                undoStack.removeFirst()
            }
        }

        if (recordAsNewTurn) {
            val cleanInstr = turn.instruction.trim()
            if (cleanInstr.isNotEmpty()) {
                history.addLast(turn.copy(instruction = cleanInstr))
                while (history.size > maxHistory) {
                    history.removeFirst()
                }
            }
        }

        targetBaseReply = newCandidates.firstOrNull()?.text?.trim()?.takeIf { it.isNotEmpty() }
            ?: turn.baseReply.trim().ifEmpty { targetBaseReply }
    }

    fun undo(): RefineSnapshot? {
        if (undoStack.isEmpty()) return null
        val snapshot = undoStack.removeLast()
        while (history.size > snapshot.historySize) {
            history.removeLast()
        }
        targetBaseReply = snapshot.targetBaseReply
        return snapshot
    }

    fun clear() {
        targetBaseReply = null
        history.clear()
        undoStack.clear()
    }

    companion object {
        const val DEFAULT_MAX_HISTORY = 5
        const val DEFAULT_MAX_UNDO_DEPTH = 8
    }
}
