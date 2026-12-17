// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.latin.utils.prefs

/** Connecting devices: every phone has its own code, or joins another one by entering its code. */
class CrossSyncActivity : CrossScreen() {
    override val heading = "Clipboard sync"
    private val handler = Handler(Looper.getMainLooper())
    private var statusView: TextView? = null
    private val ticker = object : Runnable {
        override fun run() {
            val peers = CrossSync.peers()
            statusView?.text = if (peers.isEmpty()) CrossSync.status else "Connected: ${peers.joinToString()}"
            handler.postDelayed(this, 1000)
        }
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun apply() {
        if (Build.VERSION.SDK_INT >= 37) { // Android 17 asks before apps may use the local network
            val permission = "android.permission.ACCESS_LOCAL_NETWORK"
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(permission), 1)
        }
        CrossSync.restart(this)
    }

    override fun content() {
        val prefs = prefs()
        val own = CrossSync.ownCode(this)
        val active = prefs.getString(CrossSync.PREF_CODE, own) ?: own
        val joined = SyncCore.normalizeCode(active) != SyncCore.normalizeCode(own)

        card {
            toggle("Sync clipboard", prefs.getBoolean(CrossSync.PREF_ENABLED, false)) {
                prefs.edit().putBoolean(CrossSync.PREF_ENABLED, it).apply()
                apply()
            }
            statusView = note(CrossSync.status)
        }

        card("This phone's code") {
            text(own, 30f).apply { gravity = Gravity.CENTER; typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }
            note("Enter this code on your Windows PC or other phone to connect it here.")
            button("Copy code") {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("code", own))
            }
            button("Make a new code") {
                CrossSync.replaceOwnCode(this@CrossSyncActivity)
                apply()
                rebuild()
            }
        }

        card("Connect to another device") {
            if (joined) {
                text("Connected with code $active")
                button("Disconnect and use my own code") {
                    prefs.edit().putString(CrossSync.PREF_CODE, own).apply()
                    apply()
                    rebuild()
                }
            }
            note("Enter the code shown on the other phone or PC. Sync must be on there too.")
            val code = field("XXXX-XXXX-XXXX", "")
            button("Connect", primary = true) {
                val entered = code.text.toString().trim().uppercase()
                if (SyncCore.normalizeCode(entered).length < 8) toast("Enter the full code")
                else {
                    prefs.edit().putString(CrossSync.PREF_CODE, entered).putBoolean(CrossSync.PREF_ENABLED, true).apply()
                    apply()
                    rebuild()
                }
            }
        }

        card("If the device is not found") {
            val addresses = CrossSync.localAddresses()
            note("This phone's IP: ${if (addresses.isEmpty()) "not on WiFi" else addresses.joinToString()}")
            val hosts = field("Other device's IP", prefs.getString(CrossSync.PREF_HOSTS, "") ?: "")
            button("Save IP") {
                prefs.edit().putString(CrossSync.PREF_HOSTS, hosts.text.toString().trim()).apply()
                apply()
                toast("Saved")
            }
        }

        card {
            note("Both devices need the same WiFi or hotspot, and Cross Keyboard must be the default keyboard. " +
                    "Text only; passwords marked as private are not sent.")
        }
    }
}
