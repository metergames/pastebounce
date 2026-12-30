package com.metergames.pastebounce

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.io.IOException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * "Receive automatically": keeps one quiet connection to the PC, so things arrive the moment they are sent.
 *
 * It never checks on a timer. It sleeps until the PC says something, the network changes or the phone is unlocked,
 * and it never touches the VPN.
 */
class ReceiveService : Service() {
    private val connector by lazy { Connector(this) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }

    /** Held only while connecting or collecting, never while waiting. */
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pastebounce:receive").apply { setReferenceCounted(false) }
    }

    /** Released whenever there is a reason to try again. */
    private val reasonToTry = Semaphore(0)

    @Volatile private var running = false

    @Volatile private var connection: PcClient? = null

    /** Since when nothing has been heard, or 0 while something is being collected. */
    @Volatile private var quietSince = 0L

    private val networkChanges = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = reconnect()

        override fun onLost(network: Network) = reconnect()
    }

    private val unlocked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // The PC may have been asleep in the meantime, and a dead connection looks just like a quiet one.
            val since = quietSince
            if (connection == null || (since != 0L && System.nanoTime() - since > TimeUnit.MINUTES.toNanos(1))) reconnect()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == TURN_OFF) {
            Prefs(this).receiveAutomatically = false
            stopSelf()
            return START_NOT_STICKY
        }
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.receive_automatically), NotificationManager.IMPORTANCE_MIN))
        try {
            startForeground(NOTIFICATION, notification(getString(R.string.receive_waiting)), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: IllegalStateException) {
            // Android restarted us at a moment when it doesn't allow this. Opening the app starts it again.
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            connectivity.registerDefaultNetworkCallback(networkChanges)
            registerReceiver(unlocked, IntentFilter(Intent.ACTION_USER_PRESENT))
            Thread(::work, "receive").start()
        } else {
            reasonToTry.release()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (running) {
            running = false
            connectivity.unregisterNetworkCallback(networkChanges)
            unregisterReceiver(unlocked)
            reconnect()
        }
        super.onDestroy()
    }

    private fun reconnect() {
        reasonToTry.release()
        connection?.let { Thread { runCatching { it.close() } }.start() }
    }

    private fun work() {
        while (running) {
            reasonToTry.drainPermits()
            if (connector.couldReachPc) tryAFewTimes()
            awake.release()
            if (!running) return
            if (reasonToTry.availablePermits() == 0) show(getString(R.string.receive_waiting))
            reasonToTry.acquire()
        }
    }

    /** A network that has just come up, or a PC that has just woken up, can need a few seconds. */
    private fun tryAFewTimes() {
        var attempt = 0
        while (running && attempt < PAUSES.size) {
            awake.acquire(TimeUnit.MINUTES.toMillis(1))
            if (reasonToTry.tryAcquire(PAUSES[attempt], TimeUnit.SECONDS)) attempt = 0
            try {
                connector.dial(4000).use {
                    connection = it
                    attempt = 0
                    stayConnected(it)
                }
            } catch (_: WrongCodeException) {
                return waitWith(getString(R.string.fail_wrong_code))
            } catch (e: TooOldException) {
                return waitWith(getString(if (e is PhoneTooOldException) R.string.phone_too_old else R.string.pc_too_old))
            } catch (_: PhoneSaveException) {
                return waitWith(getString(R.string.not_saved)) // Or it would fetch the same thing again and again.
            } catch (_: IOException) {
                if (!connector.couldReachPc) return
            } finally {
                connection = null
            }
            attempt++
        }
    }

    /** Trying again right away wouldn't help. */
    private fun waitWith(problem: String) {
        show(problem)
        awake.release()
        reasonToTry.acquire()
        reasonToTry.release()
    }

    private fun stayConnected(pc: PcClient) {
        show(getString(R.string.receive_connected, pc.pcName))
        while (running) {
            quietSince = 0
            awake.acquire(TimeUnit.HOURS.toMillis(1))
            val got = Collector(this).collect(pc) { show(it.title) }
            show(got.problem ?: getString(R.string.receive_connected, pc.pcName))
            quietSince = System.nanoTime()
            awake.release()
            pc.waitForChange(got.revision)
        }
    }

    @Volatile private var shown = ""
    private val main = Handler(Looper.getMainLooper())

    /** Android drops updates that come too fast, so the last one is repeated once it's quiet. */
    private val repeat = Runnable { if (running) notifications.notify(NOTIFICATION, notification(shown)) }

    private fun show(text: String) {
        if (!running || text == shown) return
        shown = text
        notifications.notify(NOTIFICATION, notification(text))
        main.removeCallbacks(repeat)
        main.postDelayed(repeat, 1500)
    }

    private fun notification(text: String): Notification {
        val off = Intent(this, ReceiveService::class.java).setAction(TURN_OFF)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.accent))
            .setContentTitle(text)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, getString(R.string.turn_off), PendingIntent.getService(this, 0, off, PendingIntent.FLAG_IMMUTABLE)).build())
            .setOngoing(true)
            .build()
    }

    /** Starts it again after the phone or the app has been restarted. */
    class Restarter : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) sync(context)
        }
    }

    companion object {
        private const val CHANNEL = "receive"
        private const val NOTIFICATION = 2
        private const val TURN_OFF = "off"
        private val PAUSES = longArrayOf(0, 2, 8)

        /** Makes the service match the setting. */
        fun sync(context: Context) {
            val prefs = Prefs(context)
            val intent = Intent(context, ReceiveService::class.java)
            if (prefs.receiveAutomatically && prefs.isSetUp) runCatching { context.startForegroundService(intent) } else context.stopService(intent)
        }
    }
}
