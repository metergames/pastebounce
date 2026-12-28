package com.metergames.pastebounce

import android.os.Handler
import android.os.Looper
import java.io.Closeable

/** Progress of one send, shared between the service doing it and the window showing it. */
data class Progress(
    val title: String,
    val detail: String = "",
    /** 0..1000, or -1 when there is nothing to measure yet. */
    val permille: Int = -1,
    val done: Boolean = false,
    val failed: Boolean = false,
)

object Transfers {
    private val main = Handler(Looper.getMainLooper())
    private val latest = HashMap<Long, Progress>()
    private val cancelled = HashSet<Long>()
    private val open = HashMap<Long, Closeable>()
    private var watchedId = 0L
    private var watcher: ((Progress) -> Unit)? = null

    fun watch(id: Long, onChange: (Progress) -> Unit) = synchronized(this) {
        watchedId = id
        watcher = onChange
        latest[id]?.let { main.post { onChange(it) } }
        Unit
    }

    fun unwatch(id: Long) = synchronized(this) { if (watchedId == id) watcher = null }

    fun isWatched(id: Long) = synchronized(this) { watcher != null && watchedId == id }

    fun report(id: Long, progress: Progress) = synchronized(this) {
        latest[id] = progress
        if (watchedId == id) watcher?.let { w -> main.post { w(progress) } }
        if (latest.size > 20) latest.keys.minOrNull()?.let(latest::remove)
        Unit
    }

    /** Closing the socket is what actually interrupts a transfer that is under way. */
    fun cancel(id: Long) {
        val socket = synchronized(this) { cancelled.add(id); open[id] }
        if (socket != null) Thread { runCatching { socket.close() } }.start()
    }

    fun isCancelled(id: Long) = synchronized(this) { id in cancelled }

    fun setOpen(id: Long, socket: Closeable?) = synchronized(this) {
        if (socket == null) open.remove(id) else open[id] = socket
        Unit
    }
}
