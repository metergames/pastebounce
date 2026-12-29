package com.metergames.pastebounce

import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.io.Closeable

/** Progress of one transfer, shared between the service doing it and the window showing it. */
data class Progress(
    val title: String,
    val detail: String = "",
    /** 0..1000, or -1 when there is nothing to measure yet. */
    val permille: Int = -1,
    val done: Boolean = false,
    val failed: Boolean = false,
    /** Another VPN is on. Only the person holding the phone can say whether to replace it. */
    val askToSwitchVpn: Boolean = false,
    /** Also shown on the main screen: something came from the PC, or one of the two apps has to be updated. */
    val worthTelling: Boolean = false,
    /** Opens what arrived, or after a failure the page with the newest version. */
    val open: Intent? = null
)

object Transfers {
    /** The silent look at the waiting list whenever the app is opened. */
    const val QUIET = 1L

    private val main = Handler(Looper.getMainLooper())
    private val latest = HashMap<Long, Progress>()
    private val cancelled = HashSet<Long>()
    private val connections = HashMap<Long, Closeable>()
    private val watchers = HashMap<Long, (Progress) -> Unit>()

    fun watch(id: Long, onChange: (Progress) -> Unit) = synchronized(this) {
        watchers[id] = onChange
        latest[id]?.let { main.post { onChange(it) } }
        Unit
    }

    fun unwatch(id: Long) = synchronized(this) {
        watchers.remove(id)
        Unit
    }

    fun forget(id: Long) = synchronized(this) {
        latest.remove(id)
        Unit
    }

    fun isWatched(id: Long) = synchronized(this) { id in watchers }

    fun report(id: Long, progress: Progress) = synchronized(this) {
        latest[id] = progress
        main.post { synchronized(this) { watchers[id] }?.invoke(progress) }
        if (latest.size > 20) latest.keys.filter { it != QUIET }.minOrNull()?.let(latest::remove)
        Unit
    }

    /** Closing the connection is what actually interrupts a transfer that is under way. */
    fun cancel(id: Long) {
        val connection = synchronized(this) {
            cancelled.add(id)
            connections[id]
        }
        if (connection != null) Thread { runCatching { connection.close() } }.start()
    }

    fun cancelAll() = synchronized(this) { connections.keys.toList() }.forEach(::cancel)

    fun isCancelled(id: Long) = synchronized(this) { id in cancelled }

    fun setConnection(id: Long, connection: Closeable?) = synchronized(this) {
        if (connection == null) connections.remove(id) else connections[id] = connection
        Unit
    }
}
