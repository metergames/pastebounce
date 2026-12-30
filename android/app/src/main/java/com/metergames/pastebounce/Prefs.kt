package com.metergames.pastebounce

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.os.Build
import android.provider.Settings
import java.util.UUID

class Prefs(private val context: Context) {
    private val p = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // ---- The PC ----

    var host by Text("host")
    var port by Number("port", DEFAULT_PORT)
    var code by Text("code")
    var pcName by Text("pcName")
    val isSetUp get() = host.isNotEmpty() && code.isNotEmpty()

    /** Android forgets a listener that nobody else holds on to. */
    fun watch(listener: OnSharedPreferenceChangeListener) = p.registerOnSharedPreferenceChangeListener(listener)

    fun unwatch(listener: OnSharedPreferenceChangeListener) = p.unregisterOnSharedPreferenceChangeListener(listener)

    // ---- This phone ----

    /** Random, and only ever told to the paired PC. It lets the PC tell two phones apart. */
    val phoneId: String
        get() = synchronized(LOCK) {
            p.getString("phoneId", null) ?: UUID.randomUUID().toString().replace("-", "").also { p.edit().putString("phoneId", it).apply() }
        }

    /** The name from Android's settings, such as "Sam's phone". */
    val phoneName: String
        get() = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL

    // ---- Options ----

    var receiveAutomatically by Flag("receiveAutomatically", false)
    var autoVpn by Flag("autoVpn", false)
    var vpnOffAfter by Flag("vpnOffAfter", true)
    var alwaysSwitchVpn by Flag("alwaysSwitchVpn", false)
    var vpnId by Text("vpnId")
    var vpnName by Text("vpnName")
    var askedNotifications by Flag("askedNotifications", false)
    var offeredReceive by Flag("offeredReceive", false)

    // ---- What has already been collected ----

    /** IDs of items that are stored on this phone, in case the PC never heard the confirmation. */
    fun isSaved(id: String) = id in savedIds()

    @SuppressLint("ApplySharedPref") // Written straight away: if the app is stopped now, the item must not be collected twice.
    fun rememberSaved(id: String) = synchronized(LOCK) {
        p.edit().putString("saved", (savedIds() + id).takeLast(MAX_SAVED).joinToString(",")).commit()
        Unit
    }

    private fun savedIds() = p.getString("saved", "")!!.split(',').filter { it.isNotEmpty() }

    // ---- Small helpers ----

    private inner class Text(private val key: String) {
        operator fun getValue(o: Any?, k: kotlin.reflect.KProperty<*>): String = p.getString(key, "")!!
        operator fun setValue(o: Any?, k: kotlin.reflect.KProperty<*>, v: String) = p.edit().putString(key, v).apply()
    }

    private inner class Number(private val key: String, private val default: Int) {
        operator fun getValue(o: Any?, k: kotlin.reflect.KProperty<*>): Int = p.getInt(key, default)
        operator fun setValue(o: Any?, k: kotlin.reflect.KProperty<*>, v: Int) = p.edit().putInt(key, v).apply()
    }

    private inner class Flag(private val key: String, private val default: Boolean) {
        operator fun getValue(o: Any?, k: kotlin.reflect.KProperty<*>): Boolean = p.getBoolean(key, default)
        operator fun setValue(o: Any?, k: kotlin.reflect.KProperty<*>, v: Boolean) = p.edit().putBoolean(key, v).apply()
    }

    private companion object {
        const val DEFAULT_PORT = 45820
        const val MAX_SAVED = 200
        val LOCK = Any()
    }
}
