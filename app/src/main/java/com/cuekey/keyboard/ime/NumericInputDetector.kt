package com.cuekey.keyboard.ime

import android.text.InputType

/**
 * Pure Kotlin helper for automatic numeric keypad detection and key definitions.
 * Automatically activates when host EditorInfo requests NUMBER or PHONE input classes
 * (including numeric password, decimal, signed number, dial/phone fields).
 */
object NumericInputDetector {

    fun shouldAutoShowNumericPad(inputType: Int): Boolean {
        if (inputType == InputType.TYPE_NULL) return false
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        return inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_PHONE
    }

    /**
     * Compact 4x4 grid definition: digits 0-9, `.`, `:`, `-`, `+`, backspace, and done.
     */
    val padRows: List<List<String>> = listOf(
        listOf("1", "2", "3", "-"),
        listOf("4", "5", "6", "+"),
        listOf("7", "8", "9", ":"),
        listOf(".", "0", KEY_BACKSPACE, KEY_DONE)
    )

    const val KEY_BACKSPACE = "⌫"
    const val KEY_DONE = "DONE"
}
