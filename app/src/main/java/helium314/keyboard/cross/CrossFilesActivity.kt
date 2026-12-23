// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs

/** File transfer tab: send files to a connected device, watch the progress. Also receives files shared from other apps. */
class CrossFilesActivity : CrossScreen() {
    override val heading = "File transfer"
    override val tab get() = 0
    private val handler = Handler(Looper.getMainLooper())
    private var selected: String? = null

    private class Pending(val uri: Uri, val name: String, val size: Long, val relPath: String = name)
    private class Row(val name: String, val size: Long, val state: Int, val done: Long, val cancelled: Boolean = false,
                      val item: CrossSync.QueueItem? = null, val waiting: Pending? = null)

    private var title: TextView? = null
    private var chip: TextView? = null
    private var ring: RingView? = null
    private var summary: TextView? = null
    private var eta: TextView? = null
    private var wave: WaveView? = null
    private var count: TextView? = null
    private var rows: LinearLayout? = null
    private var cancelButton: View? = null
    private var removeAllButton: View? = null
    private var sendButton: View? = null
    private var shownSending = true
    private var approvalDialogShown: CrossSync.ApprovalRequest? = null

    private fun checkPendingApproval() {
        val req = CrossSync.pendingApproval
        if (req == null || req === approvalDialogShown || isFinishing || isDestroyed) return
        approvalDialogShown = req
        val cb = android.widget.CheckBox(this).apply {
            text = "Always auto-save files from ${req.fromName}"
            setTextColor(TEXT)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
            addView(label("${req.fromName} wants to send:\n${req.summary}", 14f, TEXT))
            addView(cb, LinearLayout.LayoutParams(MATCH_PARENT_, WRAP_CONTENT_).apply { topMargin = dp(10) })
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Incoming file transfer")
            .setView(box)
            .setCancelable(false)
            .setPositiveButton("Accept") { _, _ ->
                CrossSync.answerApproval(true, cb.isChecked, this)
                approvalDialogShown = null
            }
            .setNegativeButton("Decline") { _, _ ->
                CrossSync.answerApproval(false, false, this)
                approvalDialogShown = null
            }
            .show()
    }

    private val ticker = object : Runnable {
        override fun run() {
            checkPendingApproval()
            if (CrossSync.busy && CrossSync.queueSending != shownSending) rebuild() else refresh()
            handler.postDelayed(this, 400)
        }
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !prefs().getBoolean("cross_notif_asked", false)) {
            prefs().edit().putBoolean("cross_notif_asked", true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 11)
        }
        takeShared(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); takeShared(intent) }

    private fun describe(uri: Uri): Pending {
        var name = uri.lastPathSegment ?: "file"
        var size = 0L
        try {
            contentResolver.query(uri, null, null, null, null)?.use {
                if (it.moveToFirst()) {
                    it.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { i -> i >= 0 }?.let { i -> name = it.getString(i) ?: name }
                    it.getColumnIndex(OpenableColumns.SIZE).takeIf { i -> i >= 0 }?.let { i -> size = it.getLong(i) }
                }
            }
        } catch (e: Exception) { /* the name from the address is good enough */ }
        return Pending(uri, name, size)
    }

    private fun handleChosenUris(uris: List<Uri>) = handleChosenEntries(uris.map { it to null })

    private fun handleChosenEntries(entries: List<Pair<Uri, String?>>) {
        if (entries.isEmpty()) return
        if (CrossSync.busy && CrossSync.queueSending) {
            CrossSync.appendFilesWithPaths(this, entries) { msg ->
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                if (!isFinishing) refresh()
            }
            return
        }
        val existing = pending.map { it.uri }.toMutableSet()
        var added = 0
        for ((uri, rel) in entries) {
            if (existing.add(uri)) {
                val p = describe(uri)
                val finalRel = if (!rel.isNullOrBlank()) SyncCore.cleanRelPath(rel) else p.name
                pending.add(Pending(p.uri, finalRel, p.size, finalRel))
                added++
            }
        }
        if (CrossSync.busy) Toast.makeText(this, "Wait for receiving to finish before sending", Toast.LENGTH_SHORT).show()
        else if (added == 0) Toast.makeText(this, "Selected file(s) are already in the queue", Toast.LENGTH_SHORT).show()
        rebuild()
    }

    private fun collectFolderFiles(treeUri: Uri, maxFiles: Int = 500, maxDepth: Int = 16): List<Pair<Uri, String>> {
        val result = mutableListOf<Pair<Uri, String>>()
        val rootId = android.provider.DocumentsContract.getTreeDocumentId(treeUri)
        var rootName = treeUri.lastPathSegment?.substringAfter(':')?.substringAfterLast('/')?.ifBlank { null } ?: "folder"
        try {
            val rootDoc = android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
            contentResolver.query(rootDoc, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() }?.let { rootName = it }
            }
        } catch (_: Exception) { }
        fun walk(docId: String, prefix: String, depth: Int) {
            if (depth > maxDepth || result.size >= maxFiles) return
            val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            try {
                contentResolver.query(
                    children,
                    arrayOf(
                        android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
                        android.provider.DocumentsContract.Document.COLUMN_SIZE
                    ),
                    null, null, null
                )?.use { c ->
                    while (c.moveToNext() && result.size < maxFiles) {
                        val cid = c.getString(0) ?: continue
                        val cname = c.getString(1) ?: "file"
                        val mime = c.getString(2) ?: ""
                        val rel = "$prefix/$cname"
                        if (mime == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) {
                            walk(cid, rel, depth + 1)
                        } else {
                            val fileUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, cid)
                            result.add(fileUri to SyncCore.cleanRelPath(rel))
                        }
                    }
                }
            } catch (_: Exception) { }
        }
        walk(rootId, SyncCore.cleanName(rootName), 0)
        return result
    }

    private fun takeShared(intent: Intent) {
        val uris: List<Uri> = try {
            when (intent.action) {
                Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM) as? Uri)
                Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<android.os.Parcelable>(Intent.EXTRA_STREAM)?.filterIsInstance<Uri>() ?: emptyList()
                else -> emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
        intent.getStringExtra("cross_target_ip")?.takeIf { it.isNotBlank() }?.let { selected = it }
        if (uris.isNotEmpty()) {
            intent.action = Intent.ACTION_MAIN // prevent re-adding on screen rotation
            handleChosenUris(uris)
        }
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == 6 && resultCode == Activity.RESULT_OK && data?.data != null) {
            val tree = data.data!!
            val oldTree = prefs().getString(CrossSync.PREF_SAVE_TREE, null)
            try {
                contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (e: SecurityException) {
                Toast.makeText(this, "Could not keep permission for that folder", Toast.LENGTH_SHORT).show()
                return
            }
            if (oldTree != null && oldTree != tree.toString()) {
                try {
                    contentResolver.releasePersistableUriPermission(Uri.parse(oldTree), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (_: Exception) { }
            }
            prefs().edit().putString(CrossSync.PREF_SAVE_TREE, tree.toString()).apply()
            rebuild()
            return
        }
        if (requestCode == 7 && resultCode == Activity.RESULT_OK && data?.data != null) {
            val tree = data.data!!
            try {
                contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) { }
            Toast.makeText(this, "Reading folder...", Toast.LENGTH_SHORT).show()
            Thread {
                val found = collectFolderFiles(tree)
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    if (found.isEmpty()) Toast.makeText(this, "No files found in folder", Toast.LENGTH_SHORT).show()
                    else handleChosenEntries(found)
                }
            }.start()
            return
        }
        if (requestCode != 5 || resultCode != Activity.RESULT_OK || data == null) return
        val uris = mutableListOf<Uri>()
        data.clipData?.let { clip -> for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) }
        data.data?.let { uris.add(it) }
        handleChosenUris(uris)
    }

    private fun duration(seconds: Long) = when {
        seconds >= 3600 -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
        seconds >= 60 -> "${seconds / 60} min ${seconds % 60} sec"
        else -> "$seconds seconds"
    }

    private fun currentDevice(): CrossSync.Saved? = CrossSync.saved(this).firstOrNull { it.ip == selected }

    override fun tabHeader(): View {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), 0, dp(4))
        }
        val leftCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val titleView = label("File transfer", 26f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }
        val chipView = pill("", 0xFF4CD27A.toInt(), 0x3322AA55)
        title = titleView
        chip = chipView
        leftCol.addView(titleView)
        leftCol.addView(chipView, LinearLayout.LayoutParams(WRAP_CONTENT_, WRAP_CONTENT_).apply { topMargin = dp(6) })
        row.addView(leftCol, LinearLayout.LayoutParams(0, WRAP_CONTENT_, 1f))

        // Compact Save location button in top-right corner
        val custom = prefs().getString(CrossSync.PREF_SAVE_TREE, null) != null
        val saveChip = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = glassDrawable(16, 0x221F4B8A, 0x663A82F7)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            isClickable = true
            isLongClickable = custom
            addView(icon(R.drawable.ic_cross_folder, 0xFF5EB8FF.toInt(), 16))
            addView(label("Save location", 12f, TEXT).apply {
                maxLines = 1
                isSingleLine = true
                setPadding(dp(6), 0, 0, 0)
            })
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), 6)
            }
            if (custom) {
                setOnLongClickListener {
                    val menu = PopupMenu(this@CrossFilesActivity, it)
                    menu.menu.add(0, 1, 0, "Use Downloads/CrossClipboard")
                    menu.setOnMenuItemClickListener {
                        prefs().edit().remove(CrossSync.PREF_SAVE_TREE).apply()
                        rebuild()
                        true
                    }
                    menu.show()
                    true
                }
            }
        }
        row.addView(saveChip, LinearLayout.LayoutParams(WRAP_CONTENT_, WRAP_CONTENT_).apply { leftMargin = dp(8) })
        return row
    }

    override fun content() {
        val devices = CrossSync.saved(this)
        val online = CrossSync.onlineIps()
        if (selected == null || devices.none { it.ip == selected }) {
            val defId = CrossSync.defaultDeviceId(this)
            val last = CrossSync.lastConnectedIp(this)
            selected = devices.firstOrNull { defId.isNotEmpty() && it.id == defId }?.ip
                ?: devices.firstOrNull { it.ip == last && it.ip in online }?.ip
                ?: devices.firstOrNull { it.ip in online }?.ip
                ?: devices.firstOrNull { it.ip == last }?.ip
                ?: devices.firstOrNull()?.ip
        }
        shownSending = CrossSync.queueSending

        // who gets the files (defaults to Default device; dropdown picks any device for this transfer only)
        if (devices.isEmpty()) card { note(if (CrossSync.running) "No saved devices yet. Pair a device in Devices." else "Clipboard sync is off. Switch it on in Settings or pair in Devices.") }
        else {
            val defId = CrossSync.defaultDeviceId(this)
            val cur = devices.firstOrNull { it.ip == selected } ?: devices.first()
            val curOn = cur.ip in online
            val curDef = defId.isNotEmpty() && cur.id == defId
            val selector = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = glassDrawable(18, 0x221F4B8A, 0x663A82F7)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                isClickable = true
                addView(label("Send to", 12.5f, 0xFF5EB8FF.toInt()).apply { setTypeface(typeface, Typeface.BOLD) })
                addView(label("  ${if (curOn) "●" else "○"}  ${cur.name}${if (curDef) "  ★" else ""}", 14f, TEXT).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT_, 1f))
                addView(icon(R.drawable.ic_cross_chevron, SECONDARY, 18))
                setOnClickListener { anchor ->
                    val pm = PopupMenu(this@CrossFilesActivity, anchor)
                    devices.forEachIndexed { idx, d ->
                        val isOn = d.ip in online
                        val isDef = defId.isNotEmpty() && d.id == defId
                        pm.menu.add(0, idx, idx, "${if (isOn) "●" else "○"}  ${d.name}${if (isDef) " (Default)" else ""}")
                    }
                    pm.setOnMenuItemClickListener { mi ->
                        selected = devices[mi.itemId].ip
                        rebuild()
                        true
                    }
                    pm.show()
                }
            }
            list.addSpaced(selector, 4)
        }

        // compact progress ring
        val ringHolder = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val ringView = RingView(this)
        ring = ringView
        ringHolder.addView(ringView, LinearLayout.LayoutParams(dp(156), dp(156)))
        list.addSpaced(ringHolder, 6)
        summary = label("", 15f, TEXT).apply { gravity = Gravity.CENTER }
        list.addSpaced(summary!!, 6)
        eta = label("", 12f, SECONDARY).apply { gravity = Gravity.CENTER }
        list.addSpaced(eta!!, 2)

        // phone <-> other device
        val sending = shownSending
        val local = iconTile(R.drawable.ic_cross_phone, size = 44)
        val remote = iconTile(R.drawable.ic_cross_laptop, size = 44)
        val waveView = WaveView(this)
        wave = waveView
        list.addSpaced(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(if (sending) local else remote)
            addView(waveView, LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(8), 0, dp(8), 0) })
            addView(if (sending) remote else local)
        }, 10)

        // Files + Folder + Send + Cancel all placed just above the Transferring list
        val buttons = LinearLayout(this)
        buttons.addView(fancyButton("Files", R.drawable.ic_cross_add) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"; putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }, 5)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT_, 1f).apply { rightMargin = dp(4) })
        buttons.addView(fancyButton("Folder", R.drawable.ic_cross_folder) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            ), 7)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT_, 1f).apply { leftMargin = dp(4); rightMargin = dp(4) })
        val sendView = fancyButton("Send", R.drawable.ic_cross_send) { send(devices) }
        sendButton = sendView
        buttons.addView(sendView, LinearLayout.LayoutParams(0, WRAP_CONTENT_, 1f).apply { leftMargin = dp(4) })
        list.addSpaced(buttons, 10)
        cancelButton = fancyButton("Cancel all", R.drawable.ic_cross_cancel, danger = true) { CrossSync.cancelAll(); refresh() }
        list.addSpaced(cancelButton!!, 8)

        // the files
        card {
            val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            head.addView(label("Transferring", 18f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            val countView = pill("0 files", SECONDARY, 0x33FFFFFF)
            count = countView
            head.addView(countView, LinearLayout.LayoutParams(WRAP_CONTENT_, WRAP_CONTENT_).apply { leftMargin = dp(10) })
            head.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            val removeAll = pill("Remove all", 0xFFFF7A7A.toInt(), 0x33FF5A5A, 12f).apply {
                isClickable = true
                setOnClickListener { removeAll() }
            }
            removeAllButton = removeAll
            head.addView(removeAll)
            addView(head)
            rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            addSpaced(rows!!, 8)
        }
        // the history box reaches down to the note below it, and grows (page scrolls) with a long history
        fillRemaining(list.getChildAt(list.childCount - 1))

        list.note("Files are encrypted and sent directly over WiFi. Incoming files ask before saving unless Auto-save is enabled for that device in Devices → ⋮.")
        refresh()
    }

    /** Empties the list in one tap (the files themselves stay). A running transfer is stopped with "Cancel all" first. */
    private fun removeAll() {
        if (CrossSync.busy) return
        pending.clear()
        CrossSync.queue.clear()
        refresh()
    }

    private fun send(devices: List<CrossSync.Saved>) {
        val device = devices.firstOrNull { it.ip == selected }
        when {
            !CrossSync.running -> Toast.makeText(this, "Switch sync on first", Toast.LENGTH_SHORT).show()
            device == null -> Toast.makeText(this, "Choose a device", Toast.LENGTH_SHORT).show()
            pending.isEmpty() -> Toast.makeText(this, "Choose files first", Toast.LENGTH_SHORT).show()
            CrossSync.busy && !CrossSync.queueSending -> Toast.makeText(this, "A transfer is already running", Toast.LENGTH_SHORT).show()
            else -> {
                val entries = pending.map { it.uri to it.relPath }
                pending.clear()
                CrossSync.sendFilesWithPaths(this, device, entries) {
                    Toast.makeText(this, it, Toast.LENGTH_LONG).show()
                    if (!isFinishing) refresh()
                }
                refresh()
            }
        }
    }

    private fun fileIcon(name: String): Int = when (name.substringAfterLast('.', "").lowercase()) {
        "mp4", "mkv", "avi", "mov", "webm", "3gp", "m4v" -> R.drawable.ic_cross_video
        "jpg", "jpeg", "png", "gif", "webp", "heic", "bmp" -> R.drawable.ic_cross_image
        else -> R.drawable.ic_cross_file
    }

    /** Updates the numbers and the list without rebuilding the whole screen. */
    private fun refresh() {
        val busy = CrossSync.busy
        val sending = CrossSync.queueSending
        val shown: List<Row> = if (!busy && pending.isNotEmpty()) pending.map { Row(it.name, it.size, 0, 0, waiting = it) }
            else CrossSync.queue.map { Row(it.name, it.size, it.state, it.done, it.cancelled, it) }
        removeAllButton?.visibility = if (!busy && shown.isNotEmpty()) View.VISIBLE else View.GONE
        val counted = shown.filter { !it.cancelled }
        val total = counted.sumOf { it.size }
        val done = counted.sumOf { if (it.state == 2) it.size else it.done }
        val percent = if (total > 0) done * 100f / total else if (counted.isNotEmpty() && counted.all { it.state == 2 }) 100f else 0f

        title?.text = when {
            busy && sending -> "Sending files"
            busy -> "Receiving files"
            else -> "File transfer"
        }
        val device = currentDevice()
        val peers = CrossSync.peers()
        val online = device != null && device.ip in CrossSync.onlineIps()
        chip?.apply {
            val name = if (busy) CrossSync.queueDevice.ifEmpty { device?.name ?: "" } else device?.name ?: peers.firstOrNull() ?: ""
            if (online || (busy && name.isNotEmpty())) {
                text = "●  Connected to $name"; setTextColor(0xFF4CD27A.toInt()); background = rounded(0x3322AA55, 14)
            } else {
                text = "●  Not connected"; setTextColor(0xFFFFB74D.toInt()); background = rounded(0x33FF9800, 14)
            }
        }
        ring?.percent = percent
        ring?.centerText = "${percent.toInt()}%"
        summary?.text = when {
            total > 0 -> "${CrossSync.formatSize(done)} of ${CrossSync.formatSize(total)}" +
                    (if (busy && CrossSync.speed > 0) "  ·  ${CrossSync.formatSize(CrossSync.speed)}/s" else "")
            sending -> "Choose files to send"
            else -> "Waiting for files"
        }
        eta?.text = when {
            busy && CrossSync.speed > 0 -> "Approx. ${duration(((total - done) / CrossSync.speed).coerceAtLeast(1))} remaining"
            busy && !sending -> "Receiving, keep the app and WiFi on"
            !busy && counted.isNotEmpty() && counted.all { it.state == 2 } && shown.none { it.cancelled } -> "Transfer complete"
            !busy && counted.isNotEmpty() && counted.all { it.state == 2 } && shown.any { it.cancelled } -> "Transfer complete (some cancelled)"
            !busy && shown.isNotEmpty() && counted.isEmpty() -> "Transfer cancelled"
            !busy && counted.any { it.state == 3 } -> "Some files did not finish"
            !busy && shown.any { it.cancelled } -> "Transfer cancelled"
            else -> ""
        }
        wave?.active = busy
        cancelButton?.visibility = if (busy) View.VISIBLE else View.GONE
        sendButton?.apply {
            val ready = pending.isNotEmpty() && !busy
            alpha = if (ready) 1f else 0.4f
            isEnabled = ready
            isClickable = ready
        }
        count?.text = "${shown.size} file${if (shown.size == 1) "" else "s"}"
        rows?.let { box ->
            box.removeAllViews()
            if (shown.isEmpty()) box.addView(label("No files yet. Tap Choose Files.", 14f, SECONDARY).apply { setPadding(0, dp(6), 0, dp(6)) })
            shown.take(30).forEach { box.addView(fileRow(it, sending)) }
            if (shown.size > 30) box.addView(label("+ ${shown.size - 30} more", 13f, SECONDARY))
        }
    }

    private fun fileRow(row: Row, sending: Boolean): View {
        val pct = if (row.cancelled) (if (row.size > 0) (row.done * 100 / row.size).toInt() else 0)
            else if (row.state == 2) 100
            else if (row.size > 0) (row.done * 100 / row.size).toInt() else 0
        val stateText = when {
            row.cancelled -> "Cancelled"
            row.state == 0 -> "Queued"
            row.state == 1 -> if (sending) "In progress" else "Receiving"
            row.state == 2 -> "Completed"
            else -> "Failed"
        }
        val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
        line.addView(iconTile(fileIcon(row.name), size = 40, round = false))
        val middle = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(label(row.name, 15f, TEXT).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE },
            LinearLayout.LayoutParams(0, WRAP_CONTENT_, 1f))
        if (!row.cancelled) {
            when (row.state) {
                2 -> {
                    top.addView(icon(R.drawable.ic_cross_check, 0xFF4CD27A.toInt(), 16))
                    top.addView(label(" 100%", 14f, 0xFF4CD27A.toInt()))
                }
                1 -> top.addView(label("$pct%", 14f, 0xFF6CB8FF.toInt()))
            }
        }
        val canOpen = row.state == 2 && row.item != null && (row.item.savedUri != null || row.item.savedPath != null)
        if (!row.cancelled && row.state <= 1 && (row.item != null || row.waiting != null)) {
            val dots = icon(R.drawable.ic_cross_more, SECONDARY, 34)
            dots.setPadding(dp(8), dp(6), dp(2), dp(6))
            dots.setOnClickListener { anchor ->
                val menu = PopupMenu(this, anchor)
                menu.menu.add(0, 1, 0, if (row.item != null) "Cancel" else "Remove")
                menu.setOnMenuItemClickListener {
                    val item = row.item
                    val waiting = row.waiting
                    if (item != null) CrossSync.cancelItem(item) else if (waiting != null) pending.remove(waiting)
                    refresh()
                    true
                }
                menu.show()
            }
            top.addView(dots)
        } else if (row.state == 3 && !row.cancelled && sending && row.item?.sourceUri != null) {
            val retryBtn = pill("Retry", 0xFF6CB8FF.toInt(), 0x223A82F7, 12f).apply {
                setPadding(dp(12), dp(5), dp(12), dp(5))
                background = glassDrawable(12, 0x2A3A82F7, 0xFF5EB8FF.toInt())
                isClickable = true
                setOnClickListener {
                    val target = CrossSync.saved(this@CrossFilesActivity).firstOrNull { it.ip == selected }
                        ?: CrossSync.saved(this@CrossFilesActivity).firstOrNull()
                    if (target == null) {
                        Toast.makeText(this@CrossFilesActivity, "No device selected", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val item = row.item
                    val srcUri = item.sourceUri ?: return@setOnClickListener
                    CrossSync.sendFilesWithPaths(this@CrossFilesActivity, target, listOf(srcUri to item.relPath)) { msg ->
                        Toast.makeText(this@CrossFilesActivity, msg, Toast.LENGTH_LONG).show()
                        if (!isFinishing) refresh()
                    }
                    Toast.makeText(this@CrossFilesActivity, "Retrying ${row.name}…", Toast.LENGTH_SHORT).show()
                }
            }
            top.addView(retryBtn, LinearLayout.LayoutParams(WRAP_CONTENT_, WRAP_CONTENT_).apply { leftMargin = dp(8) })
        } else if (canOpen) {
            val dots = icon(R.drawable.ic_cross_more, SECONDARY, 34)
            dots.setPadding(dp(8), dp(6), dp(2), dp(6))
            dots.setOnClickListener { anchor ->
                val menu = PopupMenu(this, anchor)
                menu.menu.add(0, 1, 0, "Open")
                menu.menu.add(0, 2, 1, "Share")
                menu.setOnMenuItemClickListener { mi ->
                    val item = row.item!!
                    if (mi.itemId == 1) CrossSync.openFile(this, item)
                    else CrossSync.shareFile(this, item)
                    true
                }
                menu.show()
            }
            top.addView(dots)
            line.isClickable = true
            line.setOnClickListener { CrossSync.openFile(this, row.item!!) }
        }
        middle.addView(top)
        middle.addView(label("${CrossSync.formatSize(row.size)}  •  $stateText", 12f, if (row.state == 3 && !row.cancelled) 0xFFFF6B6B.toInt() else SECONDARY))
        middle.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = pct
            progressTintList = ColorStateList.valueOf(
                when {
                    row.cancelled || row.state == 3 -> 0xFFFF5252.toInt()
                    row.state == 2 -> 0xFF35D6F5.toInt()
                    else -> 0xFF6A5CF5.toInt()
                }
            )
            progressBackgroundTintList = ColorStateList.valueOf(0x33FFFFFF)
        }, LinearLayout.LayoutParams(MATCH_PARENT_, dp(6)).apply { topMargin = dp(5) })
        line.addView(middle, LinearLayout.LayoutParams(0, WRAP_CONTENT_, 1f))
        return line
    }

    private companion object {
        const val WRAP_CONTENT_ = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        const val MATCH_PARENT_ = android.view.ViewGroup.LayoutParams.MATCH_PARENT
        val pending = mutableListOf<Pending>()
    }
}
