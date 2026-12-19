// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.ProgressBar
import helium314.keyboard.latin.utils.prefs
import android.widget.TextView
import android.widget.Toast

/** Send files to a connected device. Also receives files shared from other apps. */
class CrossFilesActivity : CrossScreen() {
    override val heading = "Send files"
    private val handler = Handler(Looper.getMainLooper())
    private var selected: String? = null
    private val pending = mutableListOf<Uri>()
    private var progress: TextView? = null
    private var detail: TextView? = null
    private var bar: ProgressBar? = null
    private var cancel: TextView? = null
    private var log: TextView? = null
    private val ticker = object : Runnable {
        override fun run() {
            val pct = CrossSync.transferPercent
            progress?.text = CrossSync.transfer.ifEmpty { "No transfer running" }
            detail?.text = CrossSync.transferDetail
            cancel?.visibility = if (pct == -1) android.view.View.GONE else android.view.View.VISIBLE
            bar?.apply {
                visibility = if (pct == -1) android.view.View.GONE else android.view.View.VISIBLE
                isIndeterminate = pct == -2
                if (pct >= 0) progress = pct
            }
            log?.text = CrossSync.fileLog.takeLast(8).reversed().joinToString("\n").ifEmpty { "Finished transfers appear here" }
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        takeShared(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); takeShared(intent) }

    private fun takeShared(intent: Intent) {
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) { pending.addAll(uris); rebuild() }
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == 6 && resultCode == Activity.RESULT_OK && data?.data != null) {
            val tree = data.data!!
            contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            prefs().edit().putString(CrossSync.PREF_SAVE_TREE, tree.toString()).apply()
            rebuild()
            return
        }
        if (requestCode != 5 || resultCode != Activity.RESULT_OK || data == null) return
        data.clipData?.let { clip -> for (i in 0 until clip.itemCount) pending.add(clip.getItemAt(i).uri) }
        data.data?.let { pending.add(it) }
        rebuild()
    }

    override fun content() {
        val devices = CrossSync.saved(this)
        val online = CrossSync.onlineIps()
        if (selected == null) selected = devices.firstOrNull { it.ip in online }?.ip ?: devices.firstOrNull()?.ip

        card("Send to") {
            if (!CrossSync.running) note("Clipboard sync is off. Switch it on in Clipboard sync first.")
            if (devices.isEmpty()) note("No saved devices yet. Pair a device in Clipboard sync.")
            devices.forEach { device ->
                val isOn = device.ip in online
                button("${if (selected == device.ip) "✓  " else ""}${device.name}  ·  ${if (isOn) "online" else "offline"}",
                    primary = selected == device.ip) { selected = device.ip; rebuild() }
            }
        }
        card("Files") {
            if (pending.isEmpty()) note("No files chosen.") else text("${pending.size} file(s) ready", 16f)
            button("Choose files") {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"; putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }, 5)
            }
            button("Send", primary = true) {
                val device = devices.firstOrNull { it.ip == selected }
                when {
                    device == null -> Toast.makeText(this@CrossFilesActivity, "Choose a device", Toast.LENGTH_SHORT).show()
                    pending.isEmpty() -> Toast.makeText(this@CrossFilesActivity, "Choose files first", Toast.LENGTH_SHORT).show()
                    else -> {
                        val list = pending.toList()
                        pending.clear()
                        CrossSync.sendFiles(this@CrossFilesActivity, device, list) {
                            Toast.makeText(this@CrossFilesActivity, it, Toast.LENGTH_LONG).show()
                            if (!isFinishing) rebuild()
                        }
                        rebuild()
                    }
                }
            }
            note("Files are encrypted and sent straight to the other device over your WiFi, as fast as the WiFi allows. " +
                    "Received files go to ${CrossSync.saveFolderName(this@CrossFilesActivity)}.")
            button("Choose folder for received files") {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), 6)
            }
            if (prefs().getString(CrossSync.PREF_SAVE_TREE, null) != null) button("Use Downloads/CrossClipboard again") {
                prefs().edit().remove(CrossSync.PREF_SAVE_TREE).apply(); rebuild()
            }
        }
        card("Progress") {
            progress = text("No transfer running", 15f)
            detail = note("")
            bar = ProgressBar(this@CrossFilesActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                visibility = android.view.View.GONE
                progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
                indeterminateTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            }
            addView(bar, android.widget.LinearLayout.LayoutParams(-1, dp(10)).apply { topMargin = dp(10) })
            cancel = button("Cancel transfer") { CrossSync.cancelTransfer() }.apply { visibility = android.view.View.GONE }
        }
        card("Recent") {
            log = note("")
        }
    }
}
