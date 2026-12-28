package com.metergames.pastebounce

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView

/** The small sheet that appears after Share > PasteBounce. Closes itself once everything has arrived. */
class SendActivity : Activity() {
    private var id = 0L
    private var finished = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_send)
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        window.setGravity(Gravity.BOTTOM)
        setFinishOnTouchOutside(false)

        findViewById<Button>(R.id.cancel).setOnClickListener {
            if (!finished) Transfers.cancel(id)
            finish()
        }

        // After being recreated, only show the send that is already running. Never start it twice.
        id = state?.getLong(KEY_ID) ?: 0
        if (id != 0L) return
        id = System.currentTimeMillis()

        val uris = if (intent.getBooleanExtra(EXTRA_TEST, false)) emptyList() else sharedUris(intent)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotEmpty() }
        when {
            !Prefs(this).isSetUp -> {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                finish()
            }
            uris.isEmpty() && text == null && !intent.getBooleanExtra(EXTRA_TEST, false) ->
                show(Progress("Nothing to send", "That app didn't share a file or any text.", done = true, failed = true))
            else -> try {
                SendService.start(this, id, uris, text)
            } catch (e: SecurityException) {
                show(Progress("Not sent", "That app didn't give permission to read the file.", done = true, failed = true))
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Transfers.watch(id, ::show)
    }

    override fun onStop() {
        Transfers.unwatch(id)
        super.onStop()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putLong(KEY_ID, id)
    }

    private fun show(p: Progress) {
        if (isFinishing) return
        findViewById<TextView>(R.id.title).text = p.title
        findViewById<TextView>(R.id.detail).apply {
            text = p.detail
            visibility = if (p.detail.isEmpty()) View.GONE else View.VISIBLE
        }
        findViewById<ProgressBar>(R.id.progress).apply {
            visibility = if (p.failed) View.GONE else View.VISIBLE
            isIndeterminate = p.permille < 0
            if (p.permille >= 0) progress = p.permille
        }
        if (p.done && !finished) {
            finished = true
            findViewById<Button>(R.id.cancel).setText(R.string.close)
            if (!p.failed) window.decorView.postDelayed({ finish() }, 1600)
        }
    }

    @Suppress("DEPRECATION")
    private fun sharedUris(intent: Intent): List<Uri> {
        val sent = when (intent.action) {
            Intent.ACTION_SEND_MULTIPLE ->
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            else -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_STREAM)
            )
        }.orEmpty().filterNotNull()
        if (sent.isNotEmpty()) return sent
        val clip = intent.clipData ?: return emptyList()
        return (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
    }

    companion object {
        private const val KEY_ID = "id"
        private const val EXTRA_TEST = "com.metergames.pastebounce.TEST"

        fun forFiles(context: Context, uris: List<Uri>): Intent {
            val clip = ClipData.newRawUri(null, uris[0])
            uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            return Intent(context, SendActivity::class.java).apply {
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        fun forTest(context: Context): Intent = Intent(context, SendActivity::class.java).putExtra(EXTRA_TEST, true)
    }
}
