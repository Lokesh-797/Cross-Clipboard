// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.latin.utils.prefs

/** Connecting devices: pair with a 6 digit code, saved devices, clipboard sync switch. */
class CrossSyncActivity : CrossScreen() {
    override val heading = "Clipboard sync"
    private val handler = Handler(Looper.getMainLooper())
    private var statusView: TextView? = null
    private var codeField: android.widget.EditText? = null
    private val deviceViews = mutableListOf<Pair<CrossSync.Saved, TextView>>()
    private val ticker = object : Runnable {
        override fun run() {
            val peers = CrossSync.peers()
            statusView?.text = if (peers.isEmpty()) CrossSync.status else "Connected: ${peers.joinToString()}"
            val online = CrossSync.onlineIps()
            deviceViews.forEach { (device, view) -> view.text = state(device, online) }
            handler.postDelayed(this, 1000)
        }
    }

    private fun state(device: CrossSync.Saved, online: Set<String>) =
        "${device.ip}  ·  ${if (device.ip in online) "online" else "offline"}"

    override fun onResume() {
        super.onResume()
        CrossSync.onChange = { if (!isFinishing && codeField?.text.isNullOrEmpty()) rebuild() }
        CrossSync.startPairing(this) { if (!isFinishing) rebuild() }
        rebuild() // shows the new code
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        CrossSync.onChange = null
        CrossSync.stopPairing() // the code is only valid while this screen is open
        handler.removeCallbacks(ticker)
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun requestNetworkPermission() {
        if (Build.VERSION.SDK_INT >= 37) { // Android 17 asks before apps may use the local network
            val permission = "android.permission.ACCESS_LOCAL_NETWORK"
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(permission), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2) {
            if (CrossScreenshots.allowed(this)) CrossScreenshots.restart(this)
            else { prefs().edit().putBoolean(CrossScreenshots.PREF, false).apply(); toast("Photo permission is needed"); rebuild() }
        }
    }

    override fun content() {
        val prefs = prefs()
        deviceViews.clear()

        card {
            toggle("Sync clipboard", prefs.getBoolean(CrossSync.PREF_ENABLED, false)) {
                prefs.edit().putBoolean(CrossSync.PREF_ENABLED, it).apply()
                requestNetworkPermission()
                CrossSync.restart(this@CrossSyncActivity)
            }
            statusView = note(CrossSync.status)
            note("Text and screenshots are shared.")
            toggle("Copy new screenshots automatically", prefs.getBoolean(CrossScreenshots.PREF, false)) {
                prefs.edit().putBoolean(CrossScreenshots.PREF, it).apply()
                if (it && !CrossScreenshots.allowed(this@CrossSyncActivity)) requestPermissions(arrayOf(CrossScreenshots.permission()), 2)
                else CrossScreenshots.restart(this@CrossSyncActivity)
            }
            note("Each screenshot you take is put on the clipboard, saved in the clipboard history and sent to your other devices. " +
                    "Needs permission to see photos.")
        }

        card("Pair a new device") {
            text(CrossSync.pin.ifEmpty { "······" }, 34f).apply {
                gravity = Gravity.CENTER; typeface = Typeface.MONOSPACE; letterSpacing = 0.2f
            }
            note("On the other phone or PC choose \"Join another device\" and enter this code. " +
                    "It works only while this screen is open.")
            button("New code") { CrossSync.startPairing(this@CrossSyncActivity) { rebuild() }; rebuild() }
        }

        card("Join another device") {
            val code = field("6 digit code of the other device", "")
            codeField = code
            code.inputType = InputType.TYPE_CLASS_NUMBER
            code.filters = arrayOf(android.text.InputFilter.LengthFilter(6))
            button("Join", primary = true) {
                val entered = code.text.toString()
                if (entered.length != 6) toast("Enter the 6 digit code")
                else {
                    toast("Looking for the device…")
                    requestNetworkPermission()
                    CrossSync.join(this@CrossSyncActivity, entered) { name ->
                        if (name == null) toast("No device found with this code")
                        else { toast("Connected with $name"); rebuild() }
                    }
                }
            }
        }

        card("Saved devices") {
            val devices = CrossSync.saved(this@CrossSyncActivity)
            if (devices.isEmpty()) note("Devices you connect with appear here.")
            val online = CrossSync.onlineIps()
            devices.forEach { device ->
                val summary = label(state(device, online), 13f, SECONDARY)
                deviceViews.add(device to summary)
                addView(android.widget.LinearLayout(context).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    background = rounded(BUTTON, 14)
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    addView(label(device.name, 16f, TEXT))
                    addView(summary)
                    setOnClickListener {
                        toast("Connecting to ${device.name}…")
                        CrossSync.connectTo(device) { ok ->
                            toast(if (ok) "${device.name} connected" else "${device.name} is offline")
                        }
                    }
                    setOnLongClickListener {
                        AlertDialog.Builder(this@CrossSyncActivity).setTitle("Forget ${device.name}?")
                            .setPositiveButton("Forget") { _, _ -> CrossSync.forget(this@CrossSyncActivity, device); rebuild() }
                            .setNegativeButton("Cancel", null).show()
                        true
                    }
                }, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            }
            if (devices.isNotEmpty()) note("Tap to connect. Hold to forget.")
        }

        card("If a device is not found") {
            val addresses = CrossSync.localAddresses()
            note("This phone's IP: ${if (addresses.isEmpty()) "not on WiFi" else addresses.joinToString()}")
            val hosts = field("Other device's IP", prefs.getString(CrossSync.PREF_HOSTS, "") ?: "")
            button("Save IP") {
                prefs.edit().putString(CrossSync.PREF_HOSTS, hosts.text.toString().trim()).apply()
                CrossSync.restart(this@CrossSyncActivity)
                toast("Saved")
            }
        }

        card {
            note("Both devices need the same WiFi or hotspot, and Cross Keyboard must be the default keyboard. " +
                    "Passwords marked as private are not sent.")
        }
    }
}
