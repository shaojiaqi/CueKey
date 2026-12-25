package com.cuekey.keyboard.ime

/**
 * High-frequency punctuation, mention (`@`), and compact numeric strip for CueKey IME.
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
     * Compact inline numeric keys shown when switching the collapsible `@符` strip to `123` mode.
     * Commits via commitPreservingUndoState so candidate/voice undo buffer is never overwritten.
     */
    val numericItems: List<QuickSymbolItem> = listOf(
        QuickSymbolItem(commitText = "1", literalLabel = "1"),
        QuickSymbolItem(commitText = "2", literalLabel = "2"),
        QuickSymbolItem(commitText = "3", literalLabel = "3"),
        QuickSymbolItem(commitText = "4", literalLabel = "4"),
        QuickSymbolItem(commitText = "5", literalLabel = "5"),
        QuickSymbolItem(commitText = "6", literalLabel = "6"),
        QuickSymbolItem(commitText = "7", literalLabel = "7"),
        QuickSymbolItem(commitText = "8", literalLabel = "8"),
        QuickSymbolItem(commitText = "9", literalLabel = "9"),
        QuickSymbolItem(commitText = "0", literalLabel = "0"),
        QuickSymbolItem(commitText = ".", literalLabel = "."),
        QuickSymbolItem(commitText = ":", literalLabel = ":"),
        QuickSymbolItem(commitText = "-", literalLabel = "-"),
        QuickSymbolItem(commitText = "+", literalLabel = "+"),
        QuickSymbolItem(commitText = " ", kind = QuickSymbolKind.SPACE),
        QuickSymbolItem(commitText = "\n", kind = QuickSymbolKind.NEWLINE)
    )

    /**
     * Commits a single quick symbol or digit via InputConnection.commitText(symbol, 1) while preserving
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
