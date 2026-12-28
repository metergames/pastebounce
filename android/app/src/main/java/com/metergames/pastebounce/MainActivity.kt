package com.metergames.pastebounce

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var settingsPanel: View
    private lateinit var vpnSwitch: Switch
    private lateinit var vpnOffSwitch: Switch
    private var updating = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        prefs = Prefs(this)
        setContentView(R.layout.activity_main)

        findViewById<View>(R.id.pickPhotos).setOnClickListener { pick(photoPicker()) }
        findViewById<View>(R.id.pickFiles).setOnClickListener { pick(filePicker()) }

        settingsPanel = findViewById(R.id.settingsPanel)
        settingsPanel.visibility = if (prefs.isSetUp) View.GONE else View.VISIBLE
        findViewById<View>(R.id.settingsToggle).setOnClickListener {
            settingsPanel.visibility = if (settingsPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        field(R.id.host).setText(prefs.host)
        field(R.id.port).setText(prefs.port.toString())
        field(R.id.code).setText(prefs.code)
        findViewById<View>(R.id.save).setOnClickListener { if (save()) startActivity(SendActivity.forTest(this)) }

        vpnSwitch = findViewById(R.id.vpnSwitch)
        vpnOffSwitch = findViewById(R.id.vpnOffSwitch)
        vpnSwitch.setOnCheckedChangeListener { _, on ->
            if (updating) return@setOnCheckedChangeListener
            if (on) setUpVpn() else prefs.autoVpn = false
            refresh()
        }
        vpnOffSwitch.setOnCheckedChangeListener { _, on -> if (!updating) prefs.vpnOffAfter = on }
        findViewById<View>(R.id.vpnProfile).setOnClickListener { setUpVpn() }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        // Asked once, after the first successful connection. Only used for progress and failed sends.
        if (Build.VERSION.SDK_INT >= 33 && prefs.pcName.isNotEmpty() && !prefs.askedNotifications) {
            prefs.askedNotifications = true
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
    }

    private fun field(id: Int): EditText = findViewById(id)

    private fun refresh() {
        updating = true
        findViewById<TextView>(R.id.status).text = when {
            !prefs.isSetUp -> getString(R.string.not_set_up)
            prefs.pcName.isEmpty() -> prefs.host
            else -> "${prefs.pcName}  ·  ${prefs.host}"
        }
        findViewById<Button>(R.id.pickPhotos).isEnabled = prefs.isSetUp
        findViewById<Button>(R.id.pickFiles).isEnabled = prefs.isSetUp
        vpnSwitch.isChecked = prefs.autoVpn
        vpnOffSwitch.isChecked = prefs.vpnOffAfter
        vpnOffSwitch.visibility = if (prefs.autoVpn) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.vpnProfile).apply {
            visibility = if (prefs.autoVpn) View.VISIBLE else View.GONE
            text = getString(R.string.vpn_profile, prefs.vpnName)
        }
        updating = false
    }

    private fun save(): Boolean {
        val host = field(R.id.host).text.toString().trim()
        val port = field(R.id.port).text.toString().trim().toIntOrNull()
        val code = field(R.id.code).text.toString().trim().uppercase()
        when {
            host.isEmpty() -> field(R.id.host).error = getString(R.string.error_host)
            port == null || port !in 1..65535 -> field(R.id.port).error = getString(R.string.error_port)
            code.count { it.isLetterOrDigit() } != 16 -> field(R.id.code).error = getString(R.string.error_code)
            else -> {
                if (host != prefs.host) prefs.pcName = ""
                prefs.host = host
                prefs.port = port
                prefs.code = code
                refresh()
                return true
            }
        }
        return false
    }

    // ---- Picking files ----

    private fun photoPicker(): Intent =
        if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES)
            .putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, minOf(100, MediaStore.getPickImagesMaxLimit()))
        else filePicker().setType("image/*")

    private fun filePicker(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("*/*")
        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)

    private fun pick(intent: Intent) = startActivityForResult(intent, PICK)

    @Deprecated("Plain Activity has no replacement")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        when (request) {
            PICK -> {
                if (result != RESULT_OK || data == null) return
                val clip = data.clipData
                val uris: List<Uri> =
                    if (clip != null) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                    else listOfNotNull(data.data)
                if (uris.isNotEmpty()) startActivity(SendActivity.forFiles(this, uris))
            }
            // Each approval leads back to the next step.
            VPN_APPROVAL -> if (result == RESULT_OK) setUpVpn() else refresh()
        }
    }

    // ---- Automatic VPN ----

    /** Asks OpenVPN for permission, then for the list of profiles. Called again after each approval. */
    private fun setUpVpn() {
        if (!VpnControl.isInstalled(this)) {
            Toast.makeText(this, R.string.vpn_missing, Toast.LENGTH_LONG).show()
            return
        }
        Thread {
            try {
                VpnControl.open(this).use { vpn ->
                    val approval = vpn.api.prepare(packageName) ?: vpn.api.prepareVPNService()
                    val profiles = if (approval == null) vpn.api.profiles else emptyList()
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        when {
                            approval != null -> startActivityForResult(approval, VPN_APPROVAL)
                            profiles.isEmpty() -> Toast.makeText(this, R.string.vpn_no_profiles, Toast.LENGTH_LONG).show()
                            profiles.size == 1 -> useProfile(profiles[0].mUUID, profiles[0].mName)
                            else -> AlertDialog.Builder(this)
                                .setTitle(R.string.vpn_pick)
                                .setItems(profiles.map { it.mName }.toTypedArray()) { _, i -> useProfile(profiles[i].mUUID, profiles[i].mName) }
                                .show()
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, e.message ?: e.toString(), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun useProfile(id: String, name: String) {
        prefs.vpnId = id
        prefs.vpnName = name
        prefs.autoVpn = true
        refresh()
    }

    private companion object {
        const val PICK = 1
        const val VPN_APPROVAL = 2
    }
}
