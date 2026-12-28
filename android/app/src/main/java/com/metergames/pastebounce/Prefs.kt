package com.metergames.pastebounce

import android.content.Context

class Prefs(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var host: String
        get() = p.getString("host", "")!!
        set(v) = p.edit().putString("host", v).apply()
    var port: Int
        get() = p.getInt("port", 45820)
        set(v) = p.edit().putInt("port", v).apply()
    var code: String
        get() = p.getString("code", "")!!
        set(v) = p.edit().putString("code", v).apply()
    var pcName: String
        get() = p.getString("pcName", "")!!
        set(v) = p.edit().putString("pcName", v).apply()

    var autoVpn: Boolean
        get() = p.getBoolean("autoVpn", false)
        set(v) = p.edit().putBoolean("autoVpn", v).apply()
    var vpnOffAfter: Boolean
        get() = p.getBoolean("vpnOffAfter", true)
        set(v) = p.edit().putBoolean("vpnOffAfter", v).apply()
    var vpnId: String
        get() = p.getString("vpnId", "")!!
        set(v) = p.edit().putString("vpnId", v).apply()
    var vpnName: String
        get() = p.getString("vpnName", "")!!
        set(v) = p.edit().putString("vpnName", v).apply()

    var askedNotifications: Boolean
        get() = p.getBoolean("askedNotifications", false)
        set(v) = p.edit().putBoolean("askedNotifications", v).apply()

    val isSetUp get() = host.isNotEmpty() && code.isNotEmpty()
}
