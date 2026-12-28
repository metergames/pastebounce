package com.metergames.pastebounce

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import de.blinkt.openvpn.api.IOpenVPNAPIService
import de.blinkt.openvpn.api.IOpenVPNStatusCallback
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Talks to "OpenVPN for Android" through the remote-control interface it offers to other apps. */
class VpnControl private constructor(
    private val context: Context,
    private val connection: ServiceConnection,
    val api: IOpenVPNAPIService,
) : Closeable {
    private val levels = LinkedBlockingQueue<String>()
    private val callback = object : IOpenVPNStatusCallback.Stub() {
        override fun newStatus(uuid: String?, state: String?, message: String?, level: String?) {
            levels.offer(level ?: "")
        }
    }

    /**
     * Turns the profile on and returns once the tunnel is up.
     * Returns false if it was already on, so the caller knows not to switch it off again.
     */
    fun connect(profileId: String, cancelled: () -> Boolean): Boolean {
        if (api.prepare(context.packageName) != null)
            throw IOException("OpenVPN no longer lets this app control it. Turn the VPN switch off and on again in PasteBounce.")

        api.registerStatusCallback(callback)
        // Registering reports the current state straight away.
        if (levels.poll(2, TimeUnit.SECONDS) == CONNECTED) return false
        levels.clear()

        try {
            api.startProfile(profileId)
        } catch (e: Exception) {
            throw IOException("OpenVPN couldn't start that profile. Pick it again in PasteBounce.", e)
        }

        try {
            var started = false
            var stoppedAt = 0L
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
            while (System.nanoTime() < deadline) {
                if (cancelled()) throw IOException("Cancelled.")
                // "Not connected" can also be left over from before, so it has to last a few seconds to count.
                if (stoppedAt != 0L && System.nanoTime() - stoppedAt > TimeUnit.SECONDS.toNanos(3))
                    throw IOException("The VPN stopped before it connected. Open OpenVPN to see why.")
                when (levels.poll(300, TimeUnit.MILLISECONDS)) {
                    null -> Unit
                    CONNECTED -> return true
                    "LEVEL_AUTH_FAILED" -> throw IOException("The VPN rejected the login. Open OpenVPN to fix it.")
                    "LEVEL_NOTCONNECTED" -> if (started) stoppedAt = System.nanoTime()
                    "LEVEL_WAITING_FOR_USER_INPUT" -> {
                        // OpenVPN is asking for a password. Give the person time to type it.
                        started = true
                        stoppedAt = 0L
                        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120)
                    }
                    else -> {
                        started = true
                        stoppedAt = 0L
                    }
                }
            }
            throw IOException("The VPN took too long to connect. Open OpenVPN to see why.")
        } catch (e: IOException) {
            disconnect()
            throw e
        }
    }

    fun disconnect() {
        runCatching { api.disconnect() }
    }

    override fun close() {
        runCatching { api.unregisterStatusCallback(callback) }
        runCatching { context.unbindService(connection) }
    }

    companion object {
        const val PACKAGE = "de.blinkt.openvpn"
        private const val CONNECTED = "LEVEL_CONNECTED"

        fun isInstalled(context: Context) = runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess

        /** Blocks until bound, so call it from a background thread. */
        fun open(context: Context): VpnControl {
            val app = context.applicationContext
            val bound = CompletableFuture<IOpenVPNAPIService>()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    bound.complete(IOpenVPNAPIService.Stub.asInterface(service))
                }
                override fun onServiceDisconnected(name: ComponentName) {}
            }
            var flags = Context.BIND_AUTO_CREATE
            // Lets OpenVPN show its own password or permission screen if it needs one.
            if (Build.VERSION.SDK_INT >= 34) flags = flags or Context.BIND_ALLOW_ACTIVITY_STARTS
            val intent = Intent(IOpenVPNAPIService::class.java.name).setPackage(PACKAGE)
            try {
                if (!app.bindService(intent, connection, flags)) throw IOException("OpenVPN for Android isn't installed.")
                return VpnControl(app, connection, bound.get(10, TimeUnit.SECONDS))
            } catch (e: TimeoutException) {
                runCatching { app.unbindService(connection) }
                throw IOException("OpenVPN for Android didn't respond.")
            } catch (e: Exception) {
                runCatching { app.unbindService(connection) }
                throw if (e is IOException) e else IOException("Couldn't reach OpenVPN for Android.", e)
            }
        }
    }
}
