package com.metergames.pastebounce

import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText

/** Text to look over and change before it goes to the PC. It starts with what was copied last. */
class TextActivity : Activity() {
    private lateinit var field: EditText

    /** Android only shows the clipboard to the window that is in front, so this has to wait for that. */
    private var wantsClipboard = false
    private var sending = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_text)
        padForSystemBars(findViewById(android.R.id.content), top = true)
        field = findViewById(R.id.text)
        val send = findViewById<Button>(R.id.send)
        field.filters = arrayOf(lengthLimit())
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable) {
                send.isEnabled = s.isNotEmpty()
            }
        })
        send.isEnabled = false
        send.setOnClickListener { send() }
        findViewById<View>(R.id.cancel).setOnClickListener { close() }
        field.requestFocus()

        val kept = draft
        when {
            // The phone was turned, for example. Android puts back what was in the field.
            state != null -> if (state.getBoolean(KEY_SENDING)) hide(true)
            kept != null -> {
                field.setText(kept)
                field.setSelection(field.length())
            }
            else -> wantsClipboard = true
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !wantsClipboard) return
        wantsClipboard = false
        copied = copiedText()
        field.setText(copied)
        // So that typing, or choosing something else from the keyboard's clipboard, replaces it.
        field.selectAll()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean(KEY_SENDING, sending)
    }

    override fun onStop() {
        // Going back to the app from the home screen closes this window. What someone wrote must survive that, until it is on the PC.
        val arrived = sending && onItsWay == null
        draft = field.text.toString().takeIf { !isFinishing && !arrived && it.isNotEmpty() && it != copied }
        super.onStop()
    }

    private fun send() {
        val text = field.text.toString()
        onItsWay = text
        hide(true)
        startActivityForResult(TransferActivity.forText(this, text), 0)
    }

    @Deprecated("Plain Activity has no replacement")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (result == RESULT_OK) close() else hide(false)
    }

    private fun close() {
        draft = null
        copied = ""
        finish()
    }

    /** While the window with the progress is open. If it couldn't be sent, the text is still here. */
    private fun hide(hidden: Boolean) {
        sending = hidden
        window.decorView.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        if (hidden) window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND) else window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    }

    /** Pictures and files have their own buttons. Apps mark passwords as sensitive, and those don't belong on the screen unasked. */
    private fun copiedText(): String {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val what = clipboard.primaryClipDescription ?: return ""
        if (!what.hasMimeType("text/*") || what.extras?.getBoolean(SENSITIVE) == true) return ""
        return clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
    }

    /** Android can't hand over more than about 1 MB from one window to another. Nothing is ever cut off without saying so. */
    private fun lengthLimit() = InputFilter { source, start, end, dest, from, to ->
        if (dest.length - (to - from) + (end - start) <= MAX_LENGTH) return@InputFilter null
        field.post { field.error = getString(R.string.text_too_long) }
        dest.subSequence(from, to)
    }

    companion object {
        const val MAX_LENGTH = 100_000
        private const val KEY_SENDING = "sending"

        /** ClipDescription.EXTRA_IS_SENSITIVE, which has a name only since Android 13. */
        private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

        /** Only in memory, because they may contain a password. The second one tells whether anything was changed. */
        private var draft: String? = null
        private var copied = ""
        private var onItsWay: String? = null

        /** Nobody may be looking any more, or they are already writing the next text. That one has to stay. */
        fun arrived(text: String) {
            if (draft == text) draft = null
            if (onItsWay == text) onItsWay = null
        }
    }
}
