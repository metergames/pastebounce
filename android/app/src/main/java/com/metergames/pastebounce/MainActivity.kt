package com.metergames.pastebounce

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.InputFilter
import android.view.View
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.metergames.pastebounce.TransferService.Job

class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private var updating = false

    /** The connection settings are open by themselves until the first connection has worked. */
    private var showConnection = false
    private var showAway = false

    /** The first connection is made in a window on top of this one, which would otherwise still show the setup when that closes. */
    private val onConnected = OnSharedPreferenceChangeListener { _, key -> if (key == "pcName") refresh() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        prefs = Prefs(this)
        setContentView(R.layout.activity_main)
        padForSystemBars(findViewById(android.R.id.content), top = true)
        showConnection = state?.getBoolean("connection") ?: false
        showAway = state?.getBoolean("away") ?: false

        onTap(R.id.pickPhotos) { pick(photoPicker()) }
        onTap(R.id.writeText) { startActivity(Intent(this, TextActivity::class.java)) }
        onTap(R.id.pickFiles) { pick(filePicker()) }
        onTap(R.id.collect) { startActivity(TransferActivity.forJob(this, Job.COLLECT)) }
        onTap(R.id.addTile) { addTile() }
        onTap(R.id.sendLink) { sendLink() }
        onTap(R.id.help) { browse(getString(R.string.website)) }
        onTap(R.id.privacy) { browse(getString(R.string.privacy_page)) }
        onTap(R.id.source) { browse(getString(R.string.source_page)) }
        text(R.id.version, getString(R.string.version, packageManager.getPackageInfo(packageName, 0).versionName))
        onTap(R.id.connectionToggle) {
            showConnection = !showConnection
            refresh()
            if (showConnection) scrollTo(it)
        }
        onTap(R.id.awayToggle) {
            showAway = !showAway
            refresh()
            if (showAway) scrollTo(it)
        }
        onTap(R.id.getOpenVpn) { browse(PLAY_PAGE + VpnControl.PACKAGE) }
        onTap(R.id.vpnProfile) { setUpVpn() }
        onTap(R.id.save) { if (save()) startActivity(TransferActivity.forJob(this, Job.TEST)) }

        // So it looks like the one on the PC.
        field(R.id.code).filters = arrayOf(InputFilter.AllCaps())
        field(R.id.code).addTextChangedListener(CodeDashes())
        field(R.id.host).setText(prefs.host)
        val port = prefs.port.toString()
        field(R.id.port).setText(port)
        field(R.id.code).setText(prefs.code)

        onSwitch(R.id.receiveSwitch) {
            prefs.receiveAutomatically = it
            prefs.offeredReceive = true
            ReceiveService.sync(this)
        }
        onSwitch(R.id.vpnSwitch) { if (it) setUpVpn() else prefs.autoVpn = false }
        onSwitch(R.id.vpnOffSwitch) { prefs.vpnOffAfter = it }
        onSwitch(R.id.vpnAlwaysSwitch) { prefs.alwaysSwitchVpn = it }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean("connection", showConnection)
        out.putBoolean("away", showAway)
    }

    override fun onStart() {
        super.onStart()
        Transfers.forget(Transfers.QUIET) // What arrived last time is old news.
        show(R.id.arrived, false)
        if (prefs.isSetUp) {
            // Collects what is waiting, if the PC can be reached right now. Never turns on the VPN.
            if (prefs.pcName.isNotEmpty() && Connector(this).couldReachPc) TransferService.start(this, Transfers.QUIET, Job.LOOK)
            ReceiveService.sync(this)
        }
        Transfers.watch(Transfers.QUIET) {
            tell(it)
            refresh()
        }
        prefs.watch(onConnected)
    }

    override fun onStop() {
        prefs.unwatch(onConnected)
        Transfers.unwatch(Transfers.QUIET)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        if (prefs.pcName.isEmpty()) return
        // Both are asked once, after the first connection has worked.
        if (Build.VERSION.SDK_INT >= 33 && !prefs.askedNotifications && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            prefs.askedNotifications = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        } else if (!prefs.offeredReceive) {
            prefs.offeredReceive = true
            AlertDialog.Builder(this)
                .setTitle(R.string.receive_offer)
                .setMessage(R.string.receive_help)
                .setPositiveButton(R.string.turn_on) { _, _ ->
                    prefs.receiveAutomatically = true
                    ReceiveService.sync(this)
                    refresh()
                }
                .setNegativeButton(R.string.not_now, null)
                .show()
        }
    }

    // ---- What is on screen ----

    private fun refresh() {
        updating = true
        val connected = prefs.pcName.isNotEmpty()
        val vpnInstalled = VpnControl.isInstalled(this)
        text(R.id.status, if (connected) getString(R.string.paired_with, prefs.pcName) else getString(R.string.not_set_up))

        val ready = prefs.isSetUp && connected
        // The first connection has just worked. What can be done now starts at the top.
        if (ready && findViewById<View>(R.id.ready).visibility == View.GONE) findViewById<View>(R.id.scroll).scrollTo(0, 0)
        show(R.id.ready, ready)
        show(R.id.addTile, Build.VERSION.SDK_INT >= 33)
        check(R.id.receiveSwitch, prefs.receiveAutomatically)

        // Setting up comes first, and nobody has to hear about a VPN before the normal way works.
        show(R.id.connectionToggle, connected)
        show(R.id.connection, !connected || showConnection)
        show(R.id.firstTime, !connected)
        show(R.id.awayToggle, connected && !vpnInstalled)
        show(R.id.away, connected && (vpnInstalled || showAway))
        show(R.id.awayNoVpn, !vpnInstalled)
        show(R.id.getOpenVpn, !vpnInstalled)
        show(R.id.vpnSwitch, vpnInstalled)
        check(R.id.vpnSwitch, prefs.autoVpn)
        for (id in intArrayOf(R.id.vpnProfile, R.id.vpnOffSwitch, R.id.vpnAlwaysSwitch)) show(id, vpnInstalled && prefs.autoVpn)
        text(R.id.vpnProfile, getString(R.string.vpn_profile, prefs.vpnName))
        check(R.id.vpnOffSwitch, prefs.vpnOffAfter)
        check(R.id.vpnAlwaysSwitch, prefs.alwaysSwitchVpn)
        updating = false
    }

    private fun tell(p: Progress) {
        show(R.id.arrived, p.worthTelling)
        if (!p.worthTelling) return
        text(R.id.arrivedTitle, p.title)
        text(R.id.arrivedDetail, p.detail)
        val card = findViewById<View>(R.id.arrived)
        card.setOnClickListener { runCatching { startActivity(p.open) } }
        card.isClickable = p.open != null
        card.isFocusable = p.open != null
    }

    private fun save(): Boolean {
        val host = field(R.id.host).text.toString().trim()
        val port = field(R.id.port).text.toString().trim().toIntOrNull()
        val code = field(R.id.code).text.toString().trim().uppercase()
        when {
            host.isEmpty() -> complain(R.id.host, R.string.error_host)
            port == null || port !in 1..65535 -> complain(R.id.port, R.string.error_port)
            code.count { it.isLetterOrDigit() } != 16 -> complain(R.id.code, R.string.error_code)
            else -> {
                prefs.host = host
                prefs.port = port
                prefs.code = code
                ReceiveService.sync(this)
                return true
            }
        }
        return false
    }

    /** Android only shows the message at the field that has the cursor, and that field may be off the screen. */
    private fun complain(id: Int, message: Int) {
        field(id).requestFocus()
        field(id).error = getString(message)
    }

    private fun addTile() {
        if (Build.VERSION.SDK_INT < 33) return
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, CollectTile::class.java),
            getString(R.string.get_from_pc),
            Icon.createWithResource(this, R.drawable.ic_notification),
            mainExecutor
        ) { result ->
            if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) toast(getString(R.string.tile_already))
        }
    }

    // ---- Picking files ----

    private fun photoPicker(): Intent =
        if (Build.VERSION.SDK_INT >= 33) {
            Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, minOf(100, MediaStore.getPickImagesMaxLimit()))
        } else {
            filePicker().setType("image/*")
        }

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
                val uris: List<Uri> = if (clip != null) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } else listOfNotNull(data.data)
                if (uris.isNotEmpty()) startActivity(TransferActivity.forFiles(this, uris))
            }
            // Each approval leads back to the next step.
            VPN_APPROVAL -> if (result == RESULT_OK) askOpenVpn() else refresh()
        }
    }

    // ---- Automatic VPN ----

    /** Android may end another VPN as soon as OpenVPN asks for permission, so that is said first. */
    private fun setUpVpn() {
        if (Connector(this).someVpnIsOn && !prefs.autoVpn) {
            AlertDialog.Builder(this)
                .setTitle(R.string.other_vpn)
                .setMessage(R.string.vpn_setup_warning)
                .setPositiveButton(R.string.go_on) { _, _ -> askOpenVpn() }
                .setNegativeButton(R.string.cancel) { _, _ -> refresh() }
                .setOnCancelListener { refresh() }
                .show()
        } else {
            askOpenVpn()
        }
    }

    /** Asks OpenVPN for permission, then for the list of profiles. Called again after each approval. */
    private fun askOpenVpn() {
        Thread {
            try {
                VpnControl.open(this).use { vpn ->
                    val approval = vpn.api.prepare(packageName) ?: vpn.api.prepareVPNService()
                    val profiles = if (approval == null) vpn.api.profiles else emptyList()
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        when {
                            approval != null -> startActivityForResult(approval, VPN_APPROVAL)
                            profiles.isEmpty() -> {
                                toast(getString(R.string.vpn_no_profiles))
                                refresh()
                            }
                            profiles.size == 1 -> useProfile(profiles[0].mUUID, profiles[0].mName)
                            else -> AlertDialog.Builder(this)
                                .setTitle(R.string.vpn_pick)
                                .setItems(profiles.map { it.mName }.toTypedArray()) { _, i -> useProfile(profiles[i].mUUID, profiles[i].mName) }
                                .setOnCancelListener { refresh() }
                                .show()
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    toast(e.message ?: e.toString())
                    refresh()
                }
            }
        }.start()
    }

    private fun useProfile(id: String, name: String) {
        prefs.vpnId = id
        prefs.vpnName = name
        prefs.autoVpn = true
        refresh()
    }

    // ---- Small helpers ----

    private fun field(id: Int): EditText = findViewById(id)

    private fun text(id: Int, value: String) {
        findViewById<TextView>(id).text = value
    }

    private fun show(id: Int, visible: Boolean) {
        findViewById<View>(id).visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun check(id: Int, on: Boolean) {
        findViewById<Switch>(id).isChecked = on
    }

    private fun onTap(id: Int, action: (View) -> Unit) = findViewById<View>(id).setOnClickListener { action(it) }

    /** What a tap has just opened may be below the edge of the screen. */
    private fun scrollTo(view: View) {
        val scroll = findViewById<ScrollView>(R.id.scroll)
        scroll.post { scroll.smoothScrollTo(0, view.top) }
    }

    private fun onSwitch(id: Int, action: (Boolean) -> Unit) = findViewById<Switch>(id).setOnCheckedChangeListener { _, on ->
        if (!updating) {
            action(on)
            refresh()
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    /** By email or chat, for example. PasteBounce itself can't help with this one yet. */
    private fun sendLink() {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, getString(R.string.link_text, getString(R.string.website)))
        val ourselves = arrayOf(ComponentName(this, ShareActivity::class.java))
        startActivity(Intent.createChooser(send, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ourselves))
    }

    private fun browse(address: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address))) }.onFailure { toast(address) }
    }

    private companion object {
        const val PICK = 1
        const val VPN_APPROVAL = 2
    }
}
