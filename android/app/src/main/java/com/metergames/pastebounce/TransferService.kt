package com.metergames.pastebounce

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Does the work: VPN on if needed, send, collect, VPN off. Keeps going if you leave the app. */
class TransferService : Service() {
    /** TEST and LOOK also collect. LOOK is the silent check when the app is opened. */
    enum class Job { SEND, COLLECT, TEST, LOOK }

    private val worker = Executors.newSingleThreadExecutor()
    private val waiting = AtomicInteger()
    private val connector by lazy { Connector(this) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    private class Item(val name: String, val size: Long, val uri: Uri)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_progress), NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(NotificationChannel(CHANNEL_FAILED, getString(R.string.channel_failed), NotificationManager.IMPORTANCE_DEFAULT))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION, notification(Progress(getString(R.string.connecting))), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        waiting.incrementAndGet()
        worker.execute {
            val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pastebounce:transfer")
            lock.acquire(TimeUnit.HOURS.toMillis(1))
            try {
                run(intent.getLongExtra(EXTRA_ID, 0), intent)
            } finally {
                if (waiting.decrementAndGet() == 0) connector.close()
                if (lock.isHeld) lock.release()
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    /** Android allows six hours a day of this in the background. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Transfers.cancelAll()
        stopSelf()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    private fun run(id: Long, intent: Intent) {
        val job = Job.valueOf(intent.getStringExtra(EXTRA_JOB) ?: return)
        fun report(p: Progress) {
            Transfers.report(id, p)
            when {
                !p.done -> notifications.notify(NOTIFICATION, notification(p))
                // The window already shows errors. Only notify when nobody is looking at it.
                p.failed && job != Job.LOOK && !Transfers.isWatched(id) -> notifications.notify(id.hashCode(), notification(p, CHANNEL_FAILED))
            }
        }

        var sent = false
        try {
            if (Transfers.isCancelled(id)) throw CancelledException()
            val clip = intent.clipData
            val items = (0 until (clip?.itemCount ?: 0)).mapNotNull { clip!!.getItemAt(it).uri }.map(::describe)
            val text = intent.getStringExtra(EXTRA_TEXT)
            val use = if (job == Job.LOOK) VpnUse.NEVER else VpnUse.valueOf(intent.getStringExtra(EXTRA_VPN) ?: VpnUse.IF_NEEDED.name)

            connector.open(use, { Transfers.isCancelled(id) }, ::report).use { pc ->
                Transfers.setConnection(id, pc)
                if (Transfers.isCancelled(id)) throw CancelledException()
                if (job == Job.SEND) {
                    val outcome = send(pc, items, text, ::report)
                    // Said before collecting, because now is when they want to press Ctrl+V.
                    sent = true
                    if (text != null) mainExecutor.execute { TextActivity.arrived(text) }
                    report(sentMessage(pc.pcName, outcome, items, text != null))
                }
                var got = Collector(this).collect(pc) { if (sent) notifications.notify(NOTIFICATION, notification(it)) else report(it) }
                // Opening the app has often collected it a moment before the tap. Then "nothing is waiting" would be wrong.
                if (job == Job.COLLECT || job == Job.TEST) {
                    val recent = Arrivals.takeRecent() // Also when there is something new, or the next tap would show this again.
                    if (job == Job.COLLECT && got.items.isEmpty()) got = Collected(recent, got.problem, got.revision)
                }
                if (!sent) report(collectedMessage(job, pc.pcName, got))
            }
        } catch (e: Exception) {
            // What was sent has arrived. Anything that couldn't be collected is still waiting on the PC.
            if (sent) return
            val cancelled = Transfers.isCancelled(id)
            val title = when {
                cancelled -> if (job == Job.SEND) R.string.not_sent else R.string.no_connection
                e is OtherVpnException -> R.string.other_vpn
                e is PhoneSaveException -> R.string.not_saved
                e is PhoneTooOldException -> R.string.phone_too_old
                e is PcTooOldException -> R.string.pc_too_old
                job == Job.SEND -> R.string.not_sent
                else -> R.string.no_connection
            }
            report(
                Progress(
                    getString(title),
                    if (cancelled) getString(R.string.cancelled) else connector.explain(e),
                    done = true,
                    failed = true,
                    askToSwitchVpn = e is OtherVpnException && !cancelled,
                    worthTelling = e is TooOldException && !cancelled,
                    open = if (e is PhoneTooOldException && !cancelled) newestVersion(this) else null
                )
            )
        } finally {
            Transfers.setConnection(id, null)
        }
    }

    // ---- Sending ----

    private fun send(pc: PcClient, items: List<Item>, text: String?, report: (Progress) -> Unit): Outcome {
        pc.begin(if (text != null) 1 else items.size)
        if (text != null) {
            report(Progress(getString(R.string.sending)))
            pc.sendText(text)
            return pc.finish()
        }
        val total = if (items.all { it.size >= 0 }) items.sumOf { it.size } else -1L
        var before = 0L
        var lastShown = 0L
        items.forEachIndexed { index, item ->
            val title = if (items.size == 1) getString(R.string.sending) else getString(R.string.sending_n, index + 1, items.size)
            fun show(bytes: Long) = report(Progress(title, item.name, if (total > 0) ((before + bytes) * 1000 / total).toInt().coerceIn(0, 1000) else -1))
            show(0)
            val stream = contentResolver.openInputStream(item.uri) ?: throw IOException(getString(R.string.fail_cant_open, item.name))
            stream.use {
                pc.sendFile(item.name, item.size, it) { bytes ->
                    val now = System.nanoTime()
                    if (now - lastShown > 200_000_000) {
                        lastShown = now
                        show(bytes)
                    }
                }
            }
            before += maxOf(item.size, 0)
        }
        return pc.finish()
    }

    private fun describe(uri: Uri): Item {
        if (uri.scheme != "content") throw IOException(getString(R.string.fail_old_share))
        var name: String? = null
        var size = -1L
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val s = c.getColumnIndex(OpenableColumns.SIZE)
                if (n >= 0) name = c.getString(n)
                if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
            }
        }
        var result = name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        if ('.' !in result) {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(contentResolver.getType(uri))?.let { result += ".$it" }
        }
        return Item(result, size, uri)
    }

    // ---- What to say ----

    private fun sentMessage(pc: String, outcome: Outcome, items: List<Item>, isText: Boolean): Progress {
        val what = when {
            isText -> getString(R.string.text)
            items.size == 1 -> items[0].name
            else -> resources.getQuantityString(R.plurals.n_files, items.size, items.size)
        }
        return if (outcome == Outcome.SAVED_ONLY) {
            Progress(getString(R.string.sent_to, pc), getString(R.string.sent_saved, what), 1000, done = true)
        } else {
            Progress(getString(R.string.ready_to_paste), getString(R.string.sent_copied, what, pc), 1000, done = true)
        }
    }

    private fun collectedMessage(job: Job, pc: String, got: Collected): Progress = when {
        got.items.isNotEmpty() -> Progress(
            Arrivals.title(this, pc, got.items),
            listOfNotNull(Arrivals.where(this, got.items), got.problem).joinToString("\n"),
            1000,
            done = true,
            worthTelling = true,
            open = Arrivals.opener(this, got.items)
        )
        got.problem != null -> Progress(getString(R.string.not_collected), got.problem, done = true, failed = true)
        job == Job.TEST -> Progress(getString(R.string.connected_to, pc), getString(R.string.test_worked), 1000, done = true)
        else -> Progress(getString(R.string.nothing_waiting, pc), getString(R.string.nothing_waiting_detail), 1000, done = true)
    }

    private fun notification(p: Progress, channel: String = CHANNEL): Notification =
        Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.accent))
            .setContentTitle(p.title)
            .setContentText(p.detail)
            .setStyle(Notification.BigTextStyle().bigText(p.detail))
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .apply { if (!p.done) setProgress(1000, maxOf(p.permille, 0), p.permille < 0) }
            .build()

    companion object {
        private const val CHANNEL = "progress"
        private const val CHANNEL_FAILED = "failed"
        private const val NOTIFICATION = 1
        private const val EXTRA_ID = "id"
        private const val EXTRA_JOB = "job"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_VPN = "vpn"

        fun start(context: Context, id: Long, job: Job, vpn: VpnUse = VpnUse.IF_NEEDED, uris: List<Uri> = emptyList(), text: String? = null) {
            val intent = Intent(context, TransferService::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_JOB, job.name).putExtra(EXTRA_VPN, vpn.name)
            if (uris.isNotEmpty()) {
                intent.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else if (text != null) {
                intent.putExtra(EXTRA_TEXT, text)
            }
            context.startForegroundService(intent)
        }
    }
}
