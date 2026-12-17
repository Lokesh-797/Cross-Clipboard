// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.UUID

/**
 * Keeps the clipboard in sync while the keyboard is running. Android allows the default
 * keyboard to read and write the clipboard in the background.
 */
object CrossSync {
    private const val TAG = "CrossSync"
    const val PREF_ENABLED = "cross_sync_enabled"
    const val PREF_CODE = "cross_sync_code"
    const val PREF_HOSTS = "cross_sync_hosts"
    private const val PREF_OWN_CODE = "cross_sync_own_code"
    private const val PREF_DEVICE = "cross_sync_device"
    private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

    private var core: SyncCore? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var listener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var lastText: String? = null
    private val main = Handler(Looper.getMainLooper())

    @Volatile var status = "Off"; private set

    fun peers(): List<String> = core?.peerNames() ?: emptyList()

    fun newCode(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()
        return (1..12).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("").chunked(4).joinToString("-")
    }

    /** This phone's own code, created on first use. It is also the active code until another one is entered. */
    fun ownCode(context: Context): String {
        val prefs = context.prefs()
        val current = prefs.getString(PREF_CODE, "") ?: ""
        val own = prefs.getString(PREF_OWN_CODE, null)
            ?: (if (SyncCore.normalizeCode(current).length >= 8) current else newCode())
                .also { prefs.edit().putString(PREF_OWN_CODE, it).apply() }
        if (SyncCore.normalizeCode(current).length < 8) prefs.edit().putString(PREF_CODE, own).apply()
        return own
    }

    fun replaceOwnCode(context: Context) {
        val code = newCode()
        context.prefs().edit().putString(PREF_OWN_CODE, code).putString(PREF_CODE, code).apply()
    }

    fun localAddresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }.mapNotNull { it.hostAddress }
    } catch (e: Exception) { emptyList() }

    /** Starts, restarts or stops syncing according to the settings. */
    @JvmStatic
    fun restart(context: Context) {
        val app = context.applicationContext
        stop(app)
        val prefs = app.prefs()
        if (!prefs.getBoolean(PREF_ENABLED, false)) return
        val code = prefs.getString(PREF_CODE, "") ?: ""
        if (SyncCore.normalizeCode(code).length < 8) {
            status = "Pairing code needs at least 8 letters or digits"
            return
        }
        val device = prefs.getString(PREF_DEVICE, null)
            ?: UUID.randomUUID().toString().also { prefs.edit().putString(PREF_DEVICE, it).apply() }
        val hosts = (prefs.getString(PREF_HOSTS, "") ?: "").split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
        status = "Starting"
        // key derivation and sockets must stay off the main thread
        Thread {
            try {
                val started = SyncCore(code, device, Build.MODEL, SyncCore.PORT, hosts, object : SyncCore.Listener {
                    override fun onClip(fromName: String, text: String) { main.post { receive(app, fromName, text) } }
                    override fun onStatus(message: String) { status = message; Log.i(TAG, message) }
                })
                started.start()
                main.post { attach(app, started) }
            } catch (e: Exception) {
                status = "Could not start: ${e.message}"
                Log.w(TAG, "could not start sync", e)
            }
        }.start()
    }

    private fun attach(context: Context, started: SyncCore) {
        stop(context) // in case restart was called twice
        core = started
        status = "Searching for devices"
        val wifi = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifi.createMulticastLock(TAG).apply { setReferenceCounted(false); acquire() }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        listener = ClipboardManager.OnPrimaryClipChangedListener { send(clipboard) }
            .also { clipboard.addPrimaryClipChangedListener(it) }
    }

    @JvmStatic
    fun stop(context: Context) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        listener?.let { clipboard.removePrimaryClipChangedListener(it) }
        listener = null
        core?.stop()
        core = null
        multicastLock?.release()
        multicastLock = null
        status = "Off"
    }

    private fun send(clipboard: ClipboardManager) {
        try {
            val clip = clipboard.primaryClip ?: return
            if (clip.description?.extras?.getBoolean(SENSITIVE) == true) return // passwords stay on this device
            val text = clip.getItemAt(0)?.text?.toString() ?: return
            if (text.isEmpty() || text == lastText) return
            lastText = text
            core?.send(text)
        } catch (e: Exception) {
            Log.w(TAG, "could not read clipboard", e)
        }
    }

    private fun receive(context: Context, from: String, text: String) {
        if (core == null) return
        lastText = text // don't send it back
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Cross Clipboard", text))
            status = "Copied from $from"
        } catch (e: Exception) {
            status = "Could not copy: ${e.message}"
        }
    }
}
