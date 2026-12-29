package com.metergames.pastebounce

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Size
import java.util.concurrent.atomic.AtomicInteger

/** Says what arrived. Nothing is ever opened or installed without a tap. */
object Arrivals {
    private const val CHANNEL = "arrived"
    private const val SHORT_TEXT = 120
    private const val RECENT = 2 * 60_000L
    private val nextId = AtomicInteger((System.currentTimeMillis() / 1000).toInt())

    private var recent = emptyList<Arrived>()
    private var recentAt = 0L

    /** What came in the last two minutes and hasn't been asked for yet. Each thing is only handed out once. */
    fun takeRecent(): List<Arrived> = synchronized(this) {
        val items = if (SystemClock.elapsedRealtime() - recentAt < RECENT) recent else emptyList()
        recent = emptyList()
        items
    }

    fun announce(context: Context, pcName: String, items: List<Arrived>) {
        synchronized(this) {
            recent = takeRecent() + items
            recentAt = SystemClock.elapsedRealtime()
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.channel_arrived), NotificationManager.IMPORTANCE_DEFAULT))
        val id = nextId.incrementAndGet()
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.accent))
            .setContentTitle(title(context, pcName, items))
            .setAutoCancel(true)
            // It may be a password, so it stays hidden on a locked screen.
            .setVisibility(Notification.VISIBILITY_PRIVATE)

        val only = items.singleOrNull()
        if (only?.text != null) {
            val shown = if (only.text.length <= SHORT_TEXT) context.getString(R.string.arrived_text_short, only.text) else context.getString(R.string.arrived_text)
            builder.setContentText(shown).setStyle(Notification.BigTextStyle().bigText(shown))
        } else {
            builder.setContentText(where(context, items))
            opener(context, items)?.let { builder.setContentIntent(activity(context, id, it)) }
            val files = items.mapNotNull { it.uri }
            if (only != null && canOpen(only)) {
                builder.addAction(action(context, R.string.open, activity(context, id, opener(context, items)!!)))
            }
            if (files.isNotEmpty()) builder.addAction(action(context, R.string.share, activity(context, id + SHARE, sharer(context, items))))
            if (only?.uri != null) {
                val copy = Intent(context, CopyReceiver::class.java).setData(only.uri).putExtra(CopyReceiver.NAME, only.name)
                builder.addAction(action(context, R.string.copy, PendingIntent.getBroadcast(context, id, copy, PendingIntent.FLAG_IMMUTABLE)))
                if (only.mime.startsWith("image/") || only.mime.startsWith("video/")) {
                    runCatching { context.contentResolver.loadThumbnail(only.uri, Size(640, 640), null) }.getOrNull()?.let {
                        builder.setLargeIcon(it).setStyle(Notification.BigPictureStyle().bigPicture(it).bigLargeIcon(null as android.graphics.Bitmap?))
                    }
                }
            }
        }
        manager.notify(id, builder.build())
    }

    fun title(context: Context, pcName: String, items: List<Arrived>): String = when {
        items.size == 1 && items[0].text != null -> context.getString(R.string.arrived_text_from, pcName)
        items.size == 1 -> items[0].name
        else -> context.resources.getQuantityString(R.plurals.arrived_n, items.size, items.size, pcName)
    }

    fun where(context: Context, items: List<Arrived>): String {
        val gallery = items.any { it.uri != null && inGallery(it) }
        val downloads = items.any { it.uri != null && !inGallery(it) }
        val saved = when {
            gallery && downloads -> context.getString(R.string.saved_both)
            gallery -> context.getString(R.string.saved_gallery)
            downloads -> context.getString(R.string.saved_downloads)
            else -> ""
        }
        val copied = if (items.any { it.text != null }) context.getString(R.string.arrived_text) else ""
        return listOf(saved, copied).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** Shows the only file, or the place where several of them are. */
    fun opener(context: Context, items: List<Arrived>): Intent? {
        val file = items.singleOrNull() ?: items.lastOrNull { it.uri != null }?.takeIf { items.all(::inGallery) }
        return when {
            items.all { it.uri == null } -> null
            file != null && canOpen(file) -> Intent(Intent.ACTION_VIEW).setDataAndType(file.uri, file.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            else -> Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun sharer(context: Context, items: List<Arrived>): Intent {
        val files = items.filter { it.uri != null }
        val uris = ArrayList(files.map { it.uri!! })
        val send = if (files.size == 1) {
            Intent(Intent.ACTION_SEND).setType(files[0].mime).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).setType(if (files.all(::inGallery)) "image/*" else "*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        send.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, context.getString(R.string.share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun inGallery(item: Arrived) = item.mime.startsWith("image/") || item.mime.startsWith("video/")

    /** Apps are only ever installed from the Downloads app, never from here. */
    private fun canOpen(item: Arrived) = item.uri != null && item.mime != "application/vnd.android.package-archive"

    private fun activity(context: Context, id: Int, intent: Intent) =
        PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun action(context: Context, label: Int, intent: PendingIntent) =
        Notification.Action.Builder(null, context.getString(label), intent).build()

    private const val SHARE = 1 shl 28
}

/** The Copy button in the notification. */
class CopyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri: Uri = intent.data ?: return
        val clip = ClipData.newUri(context.contentResolver, intent.getStringExtra(NAME), uri)
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }

    companion object {
        const val NAME = "name"
    }
}
