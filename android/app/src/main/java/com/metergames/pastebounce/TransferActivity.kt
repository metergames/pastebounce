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
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.TextView
import com.metergames.pastebounce.TransferService.Job

/** What other apps reach through Share. It can only ever send. */
class ShareActivity : TransferActivity() {
    override val job get() = Job.SEND
}

/** The small sheet that shows how a transfer is going. Closes itself once everything has arrived. */
open class TransferActivity : Activity() {
    private var transferId = 0L
    private var finished = false

    private lateinit var titleView: TextView
    private lateinit var detailView: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var always: CheckBox
    private lateinit var cancelButton: Button
    private lateinit var actionButton: Button

    protected open val job: Job get() = Job.valueOf(intent.getStringExtra(EXTRA_JOB) ?: Job.SEND.name)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_transfer)
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        window.setGravity(Gravity.BOTTOM)
        setFinishOnTouchOutside(false)
        padForSystemBars(findViewById(R.id.sheet), top = false)

        titleView = findViewById(R.id.title)
        detailView = findViewById(R.id.detail)
        progressBar = findViewById(R.id.progress)
        always = findViewById(R.id.always)
        cancelButton = findViewById(R.id.cancel)
        actionButton = findViewById(R.id.action)
        cancelButton.setOnClickListener {
            if (!finished) Transfers.cancel(transferId)
            finish()
        }

        // After being recreated, only show the transfer that is already running. Never start it twice.
        transferId = state?.getLong(KEY_ID) ?: 0
        if (transferId != 0L) return
        if (Prefs(this).isSetUp) {
            begin(VpnUse.IF_NEEDED)
        } else {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }
    }

    private fun begin(vpn: VpnUse) {
        transferId = System.currentTimeMillis()
        finished = false
        val job = job
        val uris = if (job == Job.SEND) sharedUris(intent) else emptyList()
        val text = if (job == Job.SEND) intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotEmpty() } else null
        if (job == Job.SEND && uris.isEmpty() && text == null) {
            show(Progress(getString(R.string.nothing_to_send), getString(R.string.nothing_to_send_detail), done = true, failed = true))
            return
        }
        try {
            TransferService.start(this, transferId, job, vpn, uris, text)
        } catch (_: SecurityException) {
            show(Progress(getString(R.string.not_sent), getString(R.string.fail_no_permission), done = true, failed = true))
        }
    }

    override fun onStart() {
        super.onStart()
        Transfers.watch(transferId, ::show)
    }

    override fun onStop() {
        Transfers.unwatch(transferId)
        super.onStop()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putLong(KEY_ID, transferId)
    }

    private fun show(p: Progress) {
        if (isFinishing) return
        titleView.text = p.title
        detailView.text = p.detail
        detailView.visibility = if (p.detail.isEmpty()) View.GONE else View.VISIBLE
        progressBar.visibility = if (p.failed) View.GONE else View.VISIBLE
        progressBar.isIndeterminate = p.permille < 0
        if (p.permille >= 0) progressBar.progress = p.permille

        always.visibility = if (p.askToSwitchVpn) View.VISIBLE else View.GONE
        actionButton.visibility = if (p.askToSwitchVpn || p.open != null) View.VISIBLE else View.GONE
        if (p.askToSwitchVpn) {
            actionButton.setText(if (job == Job.SEND) R.string.switch_and_send else R.string.switch_and_get)
            actionButton.setOnClickListener { switchVpn() }
        } else if (p.open != null) {
            actionButton.setText(if (p.failed) R.string.update else R.string.open)
            actionButton.setOnClickListener {
                runCatching { startActivity(p.open) }
                finish()
            }
        }

        if (p.done && !finished) {
            finished = true
            if (!p.failed) setResult(RESULT_OK)
            cancelButton.setText(if (p.askToSwitchVpn) R.string.cancel else R.string.close)
            if (!p.failed && p.open == null) titleView.postDelayed(::finish, if (job == Job.COLLECT) 4000 else 1600)
        }
    }

    /** The same transfer once more, now with permission to replace the other VPN. */
    private fun switchVpn() {
        if (always.isChecked) Prefs(this).alwaysSwitchVpn = true
        Transfers.unwatch(transferId)
        cancelButton.setText(R.string.cancel)
        begin(VpnUse.SWITCH_IF_NEEDED)
        Transfers.watch(transferId, ::show)
    }

    @Suppress("DEPRECATION")
    private fun sharedUris(intent: Intent): List<Uri> {
        val sent = when (intent.action) {
            Intent.ACTION_SEND_MULTIPLE ->
                if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
            else -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM)
            )
        }.orEmpty().filterNotNull()
        if (sent.isNotEmpty()) return sent
        val clip = intent.clipData ?: return emptyList()
        return (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
    }

    companion object {
        private const val KEY_ID = "id"
        private const val EXTRA_JOB = "job"

        fun forFiles(context: Context, uris: List<Uri>): Intent = forJob(context, Job.SEND).apply {
            clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        fun forText(context: Context, text: String): Intent = forJob(context, Job.SEND).putExtra(Intent.EXTRA_TEXT, text)

        fun forJob(context: Context, job: Job): Intent = Intent(context, TransferActivity::class.java).putExtra(EXTRA_JOB, job.name)
    }
}
