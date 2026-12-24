package com.cuekey.keyboard.ime

/**
 * High-frequency punctuation & mention (`@`) symbol strip for CueKey IME.
 * `@` is placed first for instant group-chat mention triggering (WeChat / Feishu / DingTalk).
 */
enum class QuickSymbolKind {
    LITERAL,
    SPACE,
    NEWLINE
}

data class QuickSymbolItem(
    val commitText: String,
    val literalLabel: String? = null,
    val kind: QuickSymbolKind = QuickSymbolKind.LITERAL,
    val isPrimary: Boolean = false
)

object QuickSymbolCatalog {

    val items: List<QuickSymbolItem> = listOf(
        QuickSymbolItem(commitText = "@", literalLabel = "@", isPrimary = true),
        QuickSymbolItem(commitText = "，", literalLabel = "，"),
        QuickSymbolItem(commitText = "。", literalLabel = "。"),
        QuickSymbolItem(commitText = "？", literalLabel = "？"),
        QuickSymbolItem(commitText = "！", literalLabel = "！"),
        QuickSymbolItem(commitText = "、", literalLabel = "、"),
        QuickSymbolItem(commitText = "：", literalLabel = "："),
        QuickSymbolItem(commitText = "；", literalLabel = "；"),
        QuickSymbolItem(commitText = "……", literalLabel = "……"),
        QuickSymbolItem(commitText = "（", literalLabel = "（"),
        QuickSymbolItem(commitText = "）", literalLabel = "）"),
        QuickSymbolItem(commitText = "「", literalLabel = "「"),
        QuickSymbolItem(commitText = "」", literalLabel = "」"),
        QuickSymbolItem(commitText = " ", kind = QuickSymbolKind.SPACE),
        QuickSymbolItem(commitText = "\n", kind = QuickSymbolKind.NEWLINE)
    )

    /**
     * Commits a single quick symbol via InputConnection.commitText(symbol, 1) while preserving
     * any existing candidate/voice `lastCommittedText` undo buffer untouched.
     */
    fun commitPreservingUndoState(
        symbol: String,
        currentLastCommittedText: String,
        commitText: (CharSequence, Int) -> Boolean
    ): Pair<Boolean, String> {
        val ok = commitText(symbol, 1)
        return ok to currentLastCommittedText
    }
}
