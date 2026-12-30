package com.metergames.pastebounce

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDateTime

/** Something that is now stored on this phone, under this [name]. Text has no [uri]: it is on the clipboard. */
class Arrived(val name: String, val mime: String, val uri: Uri?, val text: String?)

class Collected(val items: List<Arrived>, val problem: String?, val revision: Long)

/** Takes what is waiting on the PC and stores it here. */
class Collector(private val context: Context) {
    private val prefs = Prefs(context)

    /** One at a time, or the app and "Receive automatically" could both take the same item. */
    fun collect(pc: PcClient, report: (Progress) -> Unit): Collected = synchronized(ONE_AT_A_TIME) {
        val waiting = pc.list()
        val arrived = ArrayList<Arrived>()
        var problem: String? = null
        try {
            waiting.items.forEachIndexed { index, item ->
                if (item.size > freeSpace() && !prefs.isSaved(item.id)) {
                    problem = context.getString(R.string.no_space, item.name) // The others may still fit.
                    return@forEachIndexed
                }
                try {
                    if (!prefs.isSaved(item.id)) {
                        val title = if (waiting.items.size == 1) {
                            context.getString(R.string.getting)
                        } else {
                            context.getString(R.string.getting_n, index + 1, waiting.items.size)
                        }
                        arrived += if (item.isText) takeText(pc, item) else takeFile(pc, item, title, report)
                        prefs.rememberSaved(item.id)
                    }
                    // Only now does it leave the list on the PC.
                    pc.done(item.id)
                } catch (e: PcProblemException) {
                    problem = e.message
                }
            }
        } finally {
            // Even if the connection dropped, whatever did arrive is announced.
            if (arrived.isNotEmpty()) Arrivals.announce(context, pc.pcName, arrived)
        }
        return Collected(arrived, problem, waiting.revision)
    }

    /** What Android suggests instead keeps a big reserve, so a phone that is nearly full would refuse even a small file. */
    @SuppressLint("UsableSpace")
    @Suppress("DEPRECATION")
    private fun freeSpace(): Long = Environment.getExternalStorageDirectory().usableSpace

    private fun takeText(pc: PcClient, item: WaitingItem): Arrived {
        val bytes = ByteArrayOutputStream()
        pc.get(item.id, bytes) { if (it > MAX_TEXT) throw IOException("Too much text.") }
        val text = bytes.toString("UTF-8")
        if (text.length <= MAX_CLIPBOARD) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(context.getString(R.string.app_name), text))
            return Arrived(context.getString(R.string.text), "text/plain", null, text)
        }
        // Android can't put this much on the clipboard.
        val name = context.getString(R.string.text_file_name)
        val uri = save(name, "text/plain") { it.write(bytes.toByteArray()) }
        return Arrived(nameOf(uri) ?: name, "text/plain", uri, null)
    }

    private fun takeFile(pc: PcClient, item: WaitingItem, title: String, report: (Progress) -> Unit): Arrived {
        val name = cleanName(item.name)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
        var lastShown = 0L
        report(Progress(title, name, 0))
        val uri = save(name, mime) { target ->
            pc.get(item.id, target) { bytes ->
                val now = System.nanoTime()
                if (now - lastShown > 200_000_000) {
                    lastShown = now
                    report(Progress(title, name, if (item.size > 0) (bytes * 1000 / item.size).toInt().coerceIn(0, 1000) else -1))
                }
            }
        }
        return Arrived(nameOf(uri) ?: name, mime, uri, null)
    }

    /**
     * Pictures and videos go where the gallery shows them, everything else to Downloads. Files stay invisible to
     * other apps until they are complete, and nothing that is already there is ever replaced. Needs no permission.
     */
    private fun save(name: String, mime: String, write: (OutputStream) -> Unit): Uri {
        val picture = mime.startsWith("image/") && mime != "image/svg+xml" && !mime.startsWith("image/vnd.")
        val video = mime.startsWith("video/")
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val collection = when {
            picture -> MediaStore.Images.Media.getContentUri(volume)
            video -> MediaStore.Video.Media.getContentUri(volume)
            else -> MediaStore.Downloads.getContentUri(volume)
        }
        val folder = if (picture || video) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/$FOLDER")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = try {
            resolver.insert(collection, values) ?: throw IOException("no space or no access")
        } catch (e: IOException) {
            throw PhoneSaveException(e)
        } catch (e: RuntimeException) {
            throw PhoneSaveException(IOException(e.message, e))
        }
        try {
            (resolver.openOutputStream(uri, "w") ?: throw PhoneSaveException(IOException("no access"))).use(write)
            publish(uri, name)
            return uri
        } catch (e: Exception) {
            // Never leave half a file behind.
            runCatching { resolver.delete(uri, null, null) }
            throw if (e is RuntimeException) PhoneSaveException(IOException(e.message, e)) else e
        }
    }

    /** Android adds " (1)" and so on if the name is taken, but gives up after about 30. Then the time goes into the name. */
    private fun publish(uri: Uri, name: String) {
        val finished = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        try {
            context.contentResolver.update(uri, finished, null, null)
        } catch (_: RuntimeException) {
            finished.put(MediaStore.MediaColumns.DISPLAY_NAME, withTime(name, LocalDateTime.now()))
            context.contentResolver.update(uri, finished, null, null)
        }
    }

    /** The name it really got. */
    private fun nameOf(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    companion object {
        const val FOLDER = "PasteBounce"
        private const val MAX_TEXT = 4 shl 20
        private const val MAX_CLIPBOARD = 100_000
        private val ONE_AT_A_TIME = Any()
    }
}
