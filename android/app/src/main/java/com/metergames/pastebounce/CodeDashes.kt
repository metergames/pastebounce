package com.metergames.pastebounce

import android.text.Editable
import android.text.Selection
import android.text.TextWatcher

/** Adds the dashes of a pairing code while it is typed, so that it looks like the one on the PC. */
class CodeDashes : TextWatcher {
    private var erasing = false
    private var busy = false

    override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
        if (!busy) erasing = after < count
    }

    override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit

    override fun afterTextChanged(s: Editable) {
        if (busy) return
        val cursor = Selection.getSelectionEnd(s).let { if (it < 0) s.length else it }
        val (code, place) = withDashes(s, cursor, erasing)
        if (code.contentEquals(s)) return
        busy = true
        s.replace(0, s.length, code)
        busy = false
        Selection.setSelection(s, place)
    }

    companion object {
        private const val LENGTH = 16
        private const val GROUP = 4

        /**
         * The code with its dashes, and where the cursor belongs in it. The dash after a full group comes by itself,
         * except while erasing: it would come back every time.
         */
        fun withDashes(typed: CharSequence, cursor: Int, erasing: Boolean): Pair<String, Int> {
            var code = typed.filter { it.isLetterOrDigit() }
            var before = typed.take(cursor).count { it.isLetterOrDigit() }
            val extra = code.length - LENGTH
            if (extra > 0) {
                // The code is full, so what was typed last goes, not the end of the code.
                val from = maxOf(before - extra, 0)
                code = code.removeRange(from, from + extra)
                before = from
            }
            val dash = !erasing && code.isNotEmpty() && code.length < LENGTH && code.length % GROUP == 0
            val dashed = code.chunked(GROUP).joinToString("-") + if (dash) "-" else ""
            val dashes = if (erasing) maxOf(before - 1, 0) / GROUP else before / GROUP
            return dashed to minOf(before + dashes, dashed.length)
        }
    }
}
