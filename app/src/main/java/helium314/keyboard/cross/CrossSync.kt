// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.util.UUID

/**
 * Keeps the clipboard (text and pictures) in sync while the keyboard is running. Android allows the
 * default keyboard to read and write the clipboard in the background.
 */
object CrossSync {
    private const val TAG = "CrossSync"
    const val PREF_ENABLED = "cross_sync_enabled"
    const val PREF_KEY = "cross_sync_key"
    const val PREF_HOSTS = "cross_sync_hosts"
    private const val PREF_SAVED = "cross_sync_saved"
    private const val PREF_DEVICE = "cross_sync_device"
    private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"
    private const val MAX_IMAGE = 25 * 1024 * 1024

    class Saved(val id: String, val name: String, val ip: String)

    private var core: SyncCore? = null
    private var pairHost: SyncCore.PairHost? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var listener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var lastText: String? = null
    private var lastImage: String? = null
    private val main = Handler(Looper.getMainLooper())

    @Volatile var status = "Off"; private set
    @Volatile var pin = ""; private set
    @Volatile var onChange: (() -> Unit)? = null

    fun peers(): List<String> = core?.peerNames() ?: emptyList()
    fun onlineIps(): Set<String> = core?.peerList()?.map { it.ip }?.toSet() ?: emptySet()
    val running get() = core != null

    private fun key(context: Context): ByteArray {
        val prefs = context.prefs()
        prefs.getString(PREF_KEY, null)?.let { return SyncCore.fromHex(it) }
        val created = SyncCore.newKey()
        prefs.edit().putString(PREF_KEY, SyncCore.toHex(created)).apply()
        return created
    }

    private fun deviceId(context: Context): String {
        val prefs = context.prefs()
        return prefs.getString(PREF_DEVICE, null) ?: UUID.randomUUID().toString().also { prefs.edit().putString(PREF_DEVICE, it).apply() }
    }

    // ---- saved devices ----

    fun saved(context: Context): List<Saved> = (context.prefs().getString(PREF_SAVED, "") ?: "").lines().mapNotNull {
        val f = it.split('\t')
        if (f.size == 3) Saved(f[0], f[1], f[2]) else null
    }

    private fun writeSaved(context: Context, list: List<Saved>) =
        context.prefs().edit().putString(PREF_SAVED, list.joinToString("\n") { "${it.id}\t${it.name}\t${it.ip}" }).apply()

    private fun saveDevice(context: Context, id: String, name: String, ip: String) {
        val list = saved(context).filter { it.id != id && it.ip != ip } + Saved(id, name, ip)
        writeSaved(context, list.sortedBy { it.name })
    }

    fun forget(context: Context, device: Saved) = writeSaved(context, saved(context).filter { it.id != device.id })

    private fun hosts(context: Context): List<String> =
        ((context.prefs().getString(PREF_HOSTS, "") ?: "").split(Regex("[\\s,]+")) + saved(context).map { it.ip })
            .filter { it.isNotEmpty() }.distinct()

    fun localAddresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }.mapNotNull { it.hostAddress }
    } catch (e: Exception) { emptyList() }

    // ---- pairing ----

    /** While the sync screen is open this phone shows a PIN and lets other devices join. */
    fun startPairing(context: Context, done: () -> Unit) {
        stopPairing()
        val app = context.applicationContext
        pin = SyncCore.newPin()
        Thread {
            try {
                val host = SyncCore.PairHost(pin, key(app), deviceId(app), Build.MODEL, SyncCore.PORT, SyncCore.PAIR_PORT,
                    object : SyncCore.PairListener {
                        override fun onPaired(name: String, ip: String) {
                            saveDevice(app, "pair:$ip", name, ip)
                            main.post { status = "$name joined"; done() }
                        }
                        override fun onLocked() { main.post { startPairing(app, done); done() } }
                    })
                host.start()
                pairHost = host
            } catch (e: Exception) {
                Log.w(TAG, "pairing not available", e)
            }
        }.start()
    }

    fun stopPairing() {
        pairHost?.stop()
        pairHost = null
        pin = ""
    }

    /** Enters the group of another device. Result is delivered on the main thread. */
    fun join(context: Context, code: String, result: (String?) -> Unit) {
        val app = context.applicationContext
        Thread {
            try {
                val joined = SyncCore.join(code, deviceId(app), Build.MODEL, hosts(app), SyncCore.PAIR_PORT, 12000)
                main.post {
                    if (joined == null) result(null)
                    else {
                        app.prefs().edit().putString(PREF_KEY, SyncCore.toHex(joined.key)).putBoolean(PREF_ENABLED, true).apply()
                        saveDevice(app, "pair:${joined.ip}", joined.name, joined.ip)
                        restart(app)
                        result(joined.name)
                    }
                }
            } catch (e: Exception) {
                main.post { result(null) }
            }
        }.start()
    }

    /** Checks whether a saved device answers right now. */
    fun connectTo(device: Saved, result: (Boolean) -> Unit) {
        val running = core
        Thread {
            val ok = running?.probe(device.ip, 3500) ?: false
            main.post { result(ok) }
        }.start()
    }

    // ---- sync ----

    /** Starts, restarts or stops syncing according to the settings. */
    @JvmStatic
    fun restart(context: Context) {
        val app = context.applicationContext
        stop(app)
        val prefs = app.prefs()
        if (!prefs.getBoolean(PREF_ENABLED, false)) return
        val groupKey = key(app)
        val device = deviceId(app)
        val hosts = hosts(app)
        status = "Starting"
        Thread {
            try {
                val started = SyncCore(groupKey, device, Build.MODEL, SyncCore.PORT, hosts, object : SyncCore.Listener {
                    override fun onClip(fromName: String, text: String) { main.post { receive(app, fromName, text) } }
                    override fun onImage(fromName: String, mime: String, data: ByteArray) { main.post { receiveImage(app, fromName, mime, data) } }
                    override fun onPeer(id: String, name: String, ip: String) { saveDevice(app, id, name, ip); main.post { onChange?.invoke() } }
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
        listener = ClipboardManager.OnPrimaryClipChangedListener { send(context, clipboard) }
            .also { clipboard.addPrimaryClipChangedListener(it) }
        onChange?.invoke()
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

    private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    private fun send(context: Context, clipboard: ClipboardManager) {
        try {
            val clip = clipboard.primaryClip ?: return
            if (clip.description?.extras?.getBoolean(SENSITIVE) == true) return // passwords stay on this device
            val item = clip.getItemAt(0) ?: return
            val mime = clip.description?.takeIf { it.mimeTypeCount > 0 }?.getMimeType(0) ?: ""
            val uri = item.uri
            if (mime.startsWith("image/") && uri != null) {
                Thread {
                    try {
                        val data = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@Thread
                        if (data.isEmpty() || data.size > MAX_IMAGE) return@Thread
                        val hash = sha(data)
                        if (hash == lastImage) return@Thread
                        lastImage = hash
                        lastText = null
                        core?.sendImage(mime, data)
                    } catch (e: Exception) {
                        Log.w(TAG, "could not read picture", e)
                    }
                }.start()
                return
            }
            val text = item.text?.toString() ?: return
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

    private fun receiveImage(context: Context, from: String, mime: String, data: ByteArray) {
        if (core == null) return
        try {
            val extension = if (mime.contains("jpeg")) "jpg" else "png"
            val folder = File(context.filesDir, "sync").apply { mkdirs() }
            folder.listFiles()?.filter { it.name.startsWith("sync_") }?.sortedBy { it.lastModified() }?.dropLast(3)?.forEach { it.delete() }
            val file = File(folder, "sync_${System.currentTimeMillis()}.$extension")
            file.writeBytes(data)
            lastImage = sha(data)
            val uri = FileProvider.getUriForFile(context, context.getString(helium314.keyboard.latin.R.string.clipboard_provider_authority), file)
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, "Cross Clipboard", uri))
            status = "Picture from $from copied"
        } catch (e: Exception) {
            status = "Could not copy picture: ${e.message}"
        }
    }
}
