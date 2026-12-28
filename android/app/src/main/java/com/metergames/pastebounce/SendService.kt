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
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.IOException
import java.net.ConnectException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Does the work: VPN on, send, VPN off. Keeps going if you leave the app. */
class SendService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val waiting = AtomicInteger()
    private val prefs by lazy { Prefs(this) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    /** Open only while a VPN that we switched on ourselves is up. */
    private var vpn: VpnControl? = null

    private class Item(val name: String, val size: Long, val uri: Uri)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Sending", NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(NotificationChannel(CHANNEL_FAILED, "Failed sends", NotificationManager.IMPORTANCE_DEFAULT))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION, notification(Progress("PasteBounce")), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val id = intent.getLongExtra(EXTRA_ID, 0)
        waiting.incrementAndGet()
        worker.execute {
            val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pastebounce:send")
            lock.acquire(TimeUnit.HOURS.toMillis(1))
            try {
                run(id, intent)
            } finally {
                if (lock.isHeld) lock.release()
                if (waiting.decrementAndGet() == 0) closeVpn()
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    private fun run(id: Long, intent: Intent) {
        fun report(p: Progress) {
            Transfers.report(id, p)
            if (!p.done) notifications.notify(NOTIFICATION, notification(p))
            // The window already shows errors. Only notify when nobody is looking at it.
            else if (p.failed && !Transfers.isWatched(id)) notifications.notify(id.toInt(), notification(p, CHANNEL_FAILED))
        }

        try {
            if (Transfers.isCancelled(id)) throw IOException("Cancelled.")
            val clip = intent.clipData
            val uris = (0 until (clip?.itemCount ?: 0)).mapNotNull { clip!!.getItemAt(it).uri }
            val text = intent.getStringExtra(EXTRA_TEXT)
            val items = uris.map(::describe)

            openConnection(id, ::report).use { pc ->
                Transfers.setOpen(id, pc)
                if (Transfers.isCancelled(id)) throw IOException("Cancelled.")
                prefs.pcName = pc.pcName
                pc.begin(if (text != null) 1 else items.size)
                when {
                    text != null -> {
                        report(Progress("Sending text"))
                        pc.sendText(text)
                    }
                    items.isNotEmpty() -> sendFiles(pc, items, ::report)
                }
                val outcome = pc.finish()
                report(success(pc.pcName, outcome, items, text != null))
            }
        } catch (e: Throwable) {
            val message = when {
                Transfers.isCancelled(id) -> "Cancelled."
                e is IOException && e.message != null -> friendly(e)
                e is SecurityException -> "Android didn't let PasteBounce read that file. Try sharing it again."
                else -> e.message ?: e.javaClass.simpleName
            }
            report(Progress("Not sent", message, done = true, failed = true))
        } finally {
            Transfers.setOpen(id, null)
        }
    }

    // ---- Getting through to the PC ----

    private fun openConnection(id: Long, report: (Progress) -> Unit): PcClient {
        if (!prefs.isSetUp) throw IOException("Open PasteBounce first and fill in the connection settings.")
        if (getSystemService(ConnectivityManager::class.java).activeNetwork == null)
            throw IOException("Your phone has no internet connection right now.")
        val cancelled = { Transfers.isCancelled(id) }

        // On mobile data without a VPN the home address can't work, so don't waste time trying it.
        val vpnIsOff = !hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val direct = !prefs.autoVpn || !vpnIsOff || !hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        var problem: IOException? = null
        if (direct) {
            report(Progress("Connecting to your PC"))
            try {
                return dial(if (prefs.autoVpn && vpnIsOff) 1500 else 6000)
            } catch (e: IOException) {
                if (e is WrongCodeException) throw e
                problem = e
            }
        }
        // Looked at again here because the VPN may have been on its way down a moment ago.
        if (problem != null && (!prefs.autoVpn || hasTransport(NetworkCapabilities.TRANSPORT_VPN))) throw problem

        report(Progress("Turning on the VPN", prefs.vpnName))
        val control = vpn ?: VpnControl.open(this)
        val startedByUs = try {
            control.connect(prefs.vpnId, cancelled)
        } catch (e: Exception) {
            control.close()
            vpn = null
            throw e
        }
        if (startedByUs) vpn = control else if (vpn == null) control.close()

        // The first moments after "connected" can still drop packets, so allow a few attempts.
        report(Progress("Connecting to your PC"))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (true) {
            if (cancelled()) throw IOException("Cancelled.")
            try {
                return dial(4000)
            } catch (e: IOException) {
                if (e is WrongCodeException || e is NotPasteBounceException || System.nanoTime() > deadline) throw e
                Thread.sleep(400)
            }
        }
    }

    private fun dial(timeoutMs: Int): PcClient {
        val client = PcClient(prefs.host, prefs.port, prefs.code)
        try {
            client.connect(timeoutMs)
            return client
        } catch (e: IOException) {
            client.close()
            throw e
        }
    }

    private fun closeVpn() {
        vpn?.let {
            if (prefs.vpnOffAfter) it.disconnect()
            it.close()
        }
        vpn = null
    }

    private fun hasTransport(transport: Int): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(transport) == true
    }

    private fun friendly(e: IOException): String {
        val text = e.message ?: ""
        return when {
            e is ConnectException && "ECONNREFUSED" in text ->
                "Your PC is on, but PasteBounce isn't running on it."
            e is ConnectException || e is java.net.SocketTimeoutException || e is java.net.NoRouteToHostException ->
                "Your PC didn't answer at ${prefs.host}. Check that it's awake and that the VPN lets TCP port ${prefs.port} through."
            e is java.net.UnknownHostException -> "\"${prefs.host}\" isn't a valid address. Check it in Connection settings."
            e is java.net.SocketException || e is java.io.EOFException -> "The connection dropped partway. Try again."
            else -> text
        }
    }

    // ---- Sending ----

    private fun sendFiles(pc: PcClient, items: List<Item>, report: (Progress) -> Unit) {
        val total = if (items.all { it.size >= 0 }) items.sumOf { it.size } else -1L
        var before = 0L
        var lastShown = 0L
        items.forEachIndexed { index, item ->
            val title = if (items.size == 1) "Sending" else "Sending ${index + 1} of ${items.size}"
            fun show(bytes: Long) {
                val permille = if (total > 0) ((before + bytes) * 1000 / total).toInt().coerceIn(0, 1000) else -1
                report(Progress(title, item.name, permille))
            }
            show(0)
            val stream = contentResolver.openInputStream(item.uri) ?: throw IOException("Couldn't open ${item.name}.")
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
    }

    private fun success(pc: String, outcome: Outcome, items: List<Item>, isText: Boolean): Progress {
        if (items.isEmpty() && !isText) return Progress("Connected to $pc", "Everything works.", 1000, done = true)
        val what = if (isText) "Text" else if (items.size == 1) items[0].name else "${items.size} files"
        return if (outcome == Outcome.SAVED_ONLY) Progress("Sent to $pc", "$what saved on your PC.", 1000, done = true)
        else Progress("Ready to paste", "$what copied on $pc. Press Ctrl+V.", 1000, done = true)
    }

    private fun describe(uri: Uri): Item {
        if (uri.scheme != "content") throw IOException("That app shared the file in an old way that Android blocks. Use Choose files instead.")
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

    // ---- Notification ----

    private fun notification(p: Progress, channel: String = CHANNEL): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(p.title)
            .setContentText(p.detail)
            .setStyle(Notification.BigTextStyle().bigText(p.detail))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .apply { if (!p.done) setProgress(1000, maxOf(p.permille, 0), p.permille < 0) }
            .build()
    }

    companion object {
        private const val CHANNEL = "sending"
        private const val CHANNEL_FAILED = "failed"
        private const val NOTIFICATION = 1
        private const val EXTRA_ID = "id"
        private const val EXTRA_TEXT = "text"

        /** No files and no text means "just test the connection". */
        fun start(context: Context, id: Long, uris: List<Uri>, text: String?) {
            val intent = Intent(context, SendService::class.java).putExtra(EXTRA_ID, id)
            if (uris.isNotEmpty()) {
                val clip = ClipData.newRawUri(null, uris[0])
                uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                intent.clipData = clip
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else if (text != null) intent.putExtra(EXTRA_TEXT, text)
            context.startForegroundService(intent)
        }
    }
}
