package com.metergames.pastebounce

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** The VPN is only ever touched for something the user has just tapped. */
enum class VpnUse { NEVER, IF_NEEDED, SWITCH_IF_NEEDED }

class OtherVpnException : IOException("Another VPN is on.")

class CancelledException : IOException("Cancelled.")

/** Gets through to the PC: directly if possible, otherwise with the VPN if the user has set that up. */
class Connector(private val context: Context) {
    private val prefs = Prefs(context)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /** Open only while a VPN that we switched on ourselves is up. */
    private var vpn: VpnControl? = null

    /** On mobile data without a VPN, the PC's home address can't work. */
    val couldReachPc: Boolean
        get() {
            val now = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
            return now.hasTransport(NetworkCapabilities.TRANSPORT_VPN) || !now.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        }

    /** Also sees a VPN that leaves this app out, because starting ours would still disconnect it. */
    @Suppress("DEPRECATION")
    val someVpnIsOn: Boolean
        get() = connectivity.allNetworks.any { connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }

    fun dial(timeoutMs: Int): PcClient {
        val client = PcClient(prefs.host, prefs.port, prefs.code, prefs.phoneId, prefs.phoneName)
        try {
            client.connect(timeoutMs)
            prefs.pcName = client.pcName
            return client
        } catch (e: IOException) {
            client.close()
            throw e
        }
    }

    fun open(use: VpnUse, cancelled: () -> Boolean, report: (Progress) -> Unit): PcClient {
        if (!prefs.isSetUp) throw IOException(context.getString(R.string.fail_not_set_up))
        if (connectivity.activeNetwork == null) throw IOException(context.getString(R.string.fail_offline))
        val connecting = Progress(context.getString(R.string.connecting))
        val mayUseVpn = use != VpnUse.NEVER && prefs.autoVpn && prefs.vpnId.isNotEmpty()

        // Whatever VPN is on may lead home too, so the PC is always tried first. Only when it can't work is that skipped.
        if (couldReachPc || !mayUseVpn) {
            report(connecting)
            try {
                return dial(if (mayUseVpn && !someVpnIsOn) 1500 else 5000)
            } catch (e: IOException) {
                val somethingAnswered = e is WrongCodeException || e is TooOldException
                if (!mayUseVpn || somethingAnswered || cancelled()) throw e
            }
        }

        report(Progress(context.getString(R.string.vpn_starting), prefs.vpnName))
        val control = vpn ?: VpnControl.open(context)
        try {
            val startedByUs = control.connect(prefs.vpnId, someVpnIsOn, use == VpnUse.SWITCH_IF_NEEDED || prefs.alwaysSwitchVpn, cancelled)
            if (startedByUs) vpn = control else if (vpn == null) control.close()
        } catch (e: Exception) {
            control.close()
            vpn = null
            throw e
        }

        // The first moments after "connected" can still drop packets, so allow a few attempts.
        report(connecting)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (true) {
            if (cancelled()) throw CancelledException()
            try {
                return dial(4000)
            } catch (e: IOException) {
                if (e is WrongCodeException || e is TooOldException || System.nanoTime() > deadline) throw e
                Thread.sleep(400)
            }
        }
    }

    /** Leaves everything the way it was. A VPN that was already on stays on. */
    fun close() {
        vpn?.let {
            if (prefs.vpnOffAfter) it.disconnect()
            it.close()
        }
        vpn = null
    }

    fun explain(e: Throwable): String {
        val text = e.message.orEmpty()
        return when (e) {
            is CancelledException -> context.getString(R.string.cancelled)
            is WrongCodeException -> context.getString(R.string.fail_wrong_code)
            is NotPasteBounceException -> context.getString(R.string.fail_not_pastebounce)
            is PhoneSaveException -> context.getString(R.string.not_saved_detail)
            is PhoneTooOldException -> context.getString(R.string.phone_too_old_detail)
            is PcTooOldException -> context.getString(R.string.pc_too_old_detail)
            is OtherVpnException -> context.getString(R.string.other_vpn_detail, prefs.vpnName)
            is ConnectException, is SocketTimeoutException, is NoRouteToHostException -> when {
                "ECONNREFUSED" in text -> context.getString(R.string.fail_refused, prefs.port)
                prefs.autoVpn -> context.getString(R.string.fail_unreachable_vpn, prefs.host, prefs.port)
                else -> context.getString(R.string.fail_unreachable, prefs.host)
            }
            is UnknownHostException -> context.getString(R.string.fail_bad_address, prefs.host)
            is SocketException, is EOFException -> context.getString(R.string.fail_dropped)
            is SecurityException -> context.getString(R.string.fail_no_permission)
            else -> text.ifEmpty { e.javaClass.simpleName }
        }
    }
}
