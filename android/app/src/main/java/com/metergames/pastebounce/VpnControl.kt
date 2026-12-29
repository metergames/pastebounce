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
    val api: IOpenVPNAPIService
) : Closeable {
    private class Status(val profileId: String?, val level: String)

    private val news = LinkedBlockingQueue<Status>()
    private val callback = object : IOpenVPNStatusCallback.Stub() {
        override fun newStatus(uuid: String?, state: String?, message: String?, level: String?) {
            news.offer(Status(uuid, level.orEmpty()))
        }
    }

    /**
     * Turns the profile on and returns once the tunnel is up. Returns true only if it was off before, so the caller
     * knows whether to switch it off again.
     */
    fun connect(profileId: String, someVpnIsOn: Boolean, maySwitch: Boolean, cancelled: () -> Boolean): Boolean {
        if (api.prepare(context.packageName) != null) throw IOException(context.getString(R.string.vpn_no_permission))

        // Registering reports the current state straight away.
        api.registerStatusCallback(callback)
        val now = news.poll(2, TimeUnit.SECONDS)
        val isOurs = now?.profileId == null || now.profileId == profileId
        when {
            isOurs && now?.level == CONNECTED -> return false
            isOurs && now?.level == PAUSED -> {
                news.clear()
                api.resume()
                waitUntilConnected(cancelled)
                return false
            }
            // Android allows one VPN at a time, so starting this one ends the other one.
            someVpnIsOn && !maySwitch -> throw OtherVpnException()
        }

        news.clear()
        try {
            api.startProfile(profileId)
        } catch (e: Exception) {
            throw IOException(context.getString(R.string.vpn_cant_start), e)
        }
        try {
            waitUntilConnected(cancelled)
            return true
        } catch (e: IOException) {
            disconnect()
            throw e
        }
    }

    private fun waitUntilConnected(cancelled: () -> Boolean) {
        var started = false
        var stoppedAt = 0L
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
        while (System.nanoTime() < deadline) {
            if (cancelled()) throw CancelledException()
            // "Not connected" can also be left over from before, so it has to last a few seconds to count.
            if (stoppedAt != 0L && System.nanoTime() - stoppedAt > TimeUnit.SECONDS.toNanos(3)) {
                throw IOException(context.getString(R.string.vpn_stopped))
            }
            when (news.poll(300, TimeUnit.MILLISECONDS)?.level) {
                null -> Unit
                CONNECTED -> return
                "LEVEL_AUTH_FAILED" -> throw IOException(context.getString(R.string.vpn_login))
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
        throw IOException(context.getString(R.string.vpn_timeout))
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

        /** Written out in full, because release builds rename classes and OpenVPN only knows this name. */
        private const val SERVICE = "de.blinkt.openvpn.api.IOpenVPNAPIService"
        private const val CONNECTED = "LEVEL_CONNECTED"
        private const val PAUSED = "LEVEL_VPNPAUSED"

        fun isInstalled(context: Context) = runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess

        /** Blocks until bound, so call it from a background thread. */
        fun open(context: Context): VpnControl {
            val app = context.applicationContext
            val bound = CompletableFuture<IOpenVPNAPIService>()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    bound.complete(IOpenVPNAPIService.Stub.asInterface(service))
                }

                override fun onServiceDisconnected(name: ComponentName) = Unit
            }
            var flags = Context.BIND_AUTO_CREATE
            // Lets OpenVPN show its own password or permission screen if it needs one.
            if (Build.VERSION.SDK_INT >= 34) flags = flags or Context.BIND_ALLOW_ACTIVITY_STARTS
            val intent = Intent(SERVICE).setPackage(PACKAGE)
            try {
                if (!app.bindService(intent, connection, flags)) throw IOException(app.getString(R.string.vpn_missing))
                return VpnControl(app, connection, bound.get(10, TimeUnit.SECONDS))
            } catch (e: TimeoutException) {
                runCatching { app.unbindService(connection) }
                throw IOException(app.getString(R.string.vpn_silent), e)
            } catch (e: Exception) {
                runCatching { app.unbindService(connection) }
                throw e as? IOException ?: IOException(app.getString(R.string.vpn_silent), e)
            }
        }
    }
}
