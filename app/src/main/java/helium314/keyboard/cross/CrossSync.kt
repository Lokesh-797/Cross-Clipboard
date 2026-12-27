// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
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
    const val PREF_SAVE_TREE = "cross_save_tree"
    const val PREF_HOSTS = "cross_sync_hosts"
    const val PREF_SYNC_TEXT = "cross_sync_text"
    fun syncText(context: Context) = context.prefs().getBoolean(PREF_SYNC_TEXT, true)
    private const val PREF_SAVED = "cross_sync_saved"
    private const val PREF_DEFAULT_DEVICE = "cross_default_device"
    private const val PREF_PEER_KEYS = "cross_peer_keys"
    private const val PREF_REVOKED = "cross_revoked_ids"
    private const val PREF_LAST_IP = "cross_sync_last_ip"
    private const val PREF_DEVICE = "cross_sync_device"
    private const val KEYSTORE_ALIAS = "cross_clip_master_key"
    private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"
    private const val MAX_IMAGE = 12 * 1024 * 1024

    class Saved(val id: String, val name: String, val ip: String)

    private var core: SyncCore? = null
    private var pairHost: SyncCore.PairHost? = null
    private val pairLock = Any()
    @Volatile private var pairingGen = 0
    private val syncGen = java.util.concurrent.atomic.AtomicInteger(0)
    private val syncLock = Any()
    private val keyLock = Any()
    private val savedLock = Any()
    @Volatile private var cachedKey: ByteArray? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var listener: ClipboardManager.OnPrimaryClipChangedListener? = null
    @Volatile private var lastText: String? = null
    @Volatile private var lastImage: String? = null
    /** Own clipboard writes (received picture, new PIN) must not echo back; the skip expires so a failed write cannot swallow a real copy. */
    @Volatile private var skipUntil = 0L
    private val main = Handler(Looper.getMainLooper())

    /** Finished transfers, newest last, and the one running now. */
    val fileLog = CopyOnWriteArrayList<String>()
    /** Recent synced clipboard text entries (newest first, non-sensitive only). */
    class ClipEntry(val text: String, val from: String, val time: Long)
    val clipHistory = CopyOnWriteArrayList<ClipEntry>()
    private const val PREF_CLIP_HISTORY = "cross_clip_history"
    private const val PREF_SNIPPETS = "cross_snippets"
    private const val PREF_HIDDEN_SNIPPETS = "cross_hidden_snippets"
    private const val MAX_CLIP_HISTORY = 40
    @Volatile private var historyLoaded = false

    val DEFAULT_KAOMOJI = listOf(
        "¯\\_(ツ)_/¯", "(╯°□°)╯︵ ┻━┻", "ಠ_ಠ", "(づ｡◕‿‿◕｡)づ",
        "(^_^)", "(っ˘̩╭╮˘̩)っ", "♪~ ᕕ(ᐛ)ᕗ", "(☞ﾟヮﾟ)☞", "ʕ•ᴥ•ʔ", "✓ Done!", "🙏 Thanks!"
    )
    val DEFAULT_EMOJIS = listOf(
        "👍", "🔥", "❤️", "😂", "🎉", "🙏", "✅", "⚡", "🚀", "👀", "💯", "🤝", "📎", "📁", "🔗", "✨"
    )

    fun ensureHistoryLoaded(context: Context) {
        if (historyLoaded) return
        historyLoaded = true
        try {
            val raw = context.prefs().getString(PREF_CLIP_HISTORY, "") ?: ""
            if (raw.isEmpty()) return
            val arr = org.json.JSONArray(raw)
            clipHistory.clear()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("t")
                if (t.isNotEmpty()) clipHistory.add(ClipEntry(t, o.optString("f", "Device"), o.optLong("ts", 0L)))
            }
        } catch (_: Exception) { }
    }

    fun recordClipHistory(context: Context, from: String, text: String) {
        if (text.isEmpty() || text.length > 4000) return
        ensureHistoryLoaded(context)
        val existingIdx = clipHistory.indexOfFirst { it.text == text }
        if (existingIdx >= 0) clipHistory.removeAt(existingIdx)
        clipHistory.add(0, ClipEntry(text, from, System.currentTimeMillis()))
        while (clipHistory.size > MAX_CLIP_HISTORY) clipHistory.removeAt(clipHistory.size - 1)
        saveClipHistory(context)
    }

    fun clearClipHistory(context: Context) {
        clipHistory.clear()
        context.prefs().edit().remove(PREF_CLIP_HISTORY).apply()
    }

    private val historyWriter = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val historyDirty = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun saveClipHistory(context: Context) {
        if (!historyDirty.compareAndSet(false, true)) return // a write is already waiting and will see this entry
        val app = context.applicationContext
        historyWriter.execute {
            historyDirty.set(false)
            writeClipHistory(app)
        }
    }

    private fun writeClipHistory(context: Context) {
        try {
            val arr = org.json.JSONArray()
            clipHistory.take(MAX_CLIP_HISTORY).forEach { e ->
                arr.put(org.json.JSONObject().apply {
                    put("t", e.text)
                    put("f", e.from)
                    put("ts", e.time)
                })
            }
            context.prefs().edit().putString(PREF_CLIP_HISTORY, arr.toString()).apply()
        } catch (_: Exception) { }
    }

    fun loadSnippets(context: Context): List<String> {
        return try {
            val raw = context.prefs().getString(PREF_SNIPPETS, "") ?: ""
            if (raw.isEmpty()) return emptyList()
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        } catch (_: Exception) { emptyList() }
    }

    fun saveSnippets(context: Context, items: List<String>) {
        val arr = org.json.JSONArray()
        items.filter { it.isNotBlank() }.take(50).forEach { arr.put(it.take(500)) }
        context.prefs().edit().putString(PREF_SNIPPETS, arr.toString()).apply()
    }

    fun loadHiddenSnippets(context: Context): Set<String> =
        context.prefs().getStringSet(PREF_HIDDEN_SNIPPETS, emptySet())?.toSet() ?: emptySet()

    fun hideBuiltinSnippet(context: Context, item: String) {
        val next = loadHiddenSnippets(context).toMutableSet()
        next.add(item)
        context.prefs().edit().putStringSet(PREF_HIDDEN_SNIPPETS, next).apply()
    }

    fun unhideBuiltinSnippet(context: Context, item: String) {
        val next = loadHiddenSnippets(context).toMutableSet()
        if (next.remove(item)) {
            context.prefs().edit().putStringSet(PREF_HIDDEN_SNIPPETS, next).apply()
        }
    }

    fun restoreBuiltinSnippets(context: Context) {
        context.prefs().edit().remove(PREF_HIDDEN_SNIPPETS).apply()
    }

    fun peerKeyCount(context: Context): Int =
        (context.prefs().getString(PREF_PEER_KEYS, "") ?: "").lines().count { it.contains('\t') }

    fun revokedCount(context: Context): Int =
        context.prefs().getStringSet(PREF_REVOKED, emptySet())?.size ?: 0

    fun sendTextNow(text: String) {
        if (text.isEmpty()) return
        lastText = text
        core?.send(text)
    }

    fun sendImageNow(mime: String, data: ByteArray) {
        if (data.isEmpty() || data.size > MAX_IMAGE) return
        Thread { try { core?.sendImage(mime, data) } catch (_: Exception) { } }.start()
    }

    fun updateDirectShareShortcuts(context: Context) {
        if (Build.VERSION.SDK_INT < 25) return
        try {
            val sm = context.getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
            val devices = saved(context).take(4)
            val list = devices.mapIndexed { idx, d ->
                val intent = android.content.Intent(context, CrossFilesActivity::class.java).apply {
                    action = android.content.Intent.ACTION_SEND
                    type = "*/*"
                    putExtra("cross_target_ip", d.ip)
                }
                val builder = android.content.pm.ShortcutInfo.Builder(context, "peer_${d.id.replace(Regex("[^A-Za-z0-9_]"), "_").take(24)}")
                    .setShortLabel(d.name.take(20))
                    .setLongLabel("Send to ${d.name}")
                    .setIcon(android.graphics.drawable.Icon.createWithResource(context, helium314.keyboard.latin.R.drawable.ic_cross_transfer))
                    .setIntent(intent)
                    .setRank(idx)
                if (Build.VERSION.SDK_INT >= 29) {
                    builder.setCategories(setOf("com.lokesh.crossclipboard.SHARE_TARGET"))
                    builder.setLongLived(true)
                }
                builder.build()
            }
            sm.dynamicShortcuts = list
        } catch (_: Exception) { }
    }
    @Volatile var transfer = ""; private set
    /** -1 = nothing running, -2 = running but the size is not shown (receiving), 0..100 = sending. */
    @Volatile var transferPercent = -1; private set
    @Volatile var transferDetail = ""; private set
    class QueueItem(val name: String, val size: Long, val sending: Boolean, val relPath: String = name) {
        /** 0 queued, 1 running, 2 done, 3 failed or cancelled */
        @Volatile var state = 0
        @Volatile var done = 0L
        /** The user cancelled this file (it may still be waiting in state 0 on the receiving side). */
        @Volatile var cancelled = false
        /** Location of a completed received file for quick Open / Share actions. */
        @Volatile var savedUri: Uri? = null
        @Volatile var savedPath: String? = null
        /** Original content URI of an outgoing file so failed transfers can be retried. */
        @Volatile var sourceUri: Uri? = null
        /** Still going to be transferred or being transferred now. */
        val active get() = (state == 0 && !cancelled) || state == 1
    }
    /** The files of the current or last transfer. */
    val queue = CopyOnWriteArrayList<QueueItem>()
    @Volatile var busy = false; private set
    @Volatile var queueSending = true; private set
    @Volatile var queueDevice = ""; private set
    @Volatile private var queuePeerId = ""
    @Volatile private var queuePeerIp = ""
    @Volatile var speed = 0L; private set
    private val queueLock = Any()
    private val refusedFiles = HashSet<String>()
    private val streamItems = ConcurrentHashMap<OutputStream, QueueItem>()
    private val sendQueue = ArrayDeque<Pair<Uri, QueueItem>>()
    private val safFolderCache = HashMap<String, Uri>()
    private val resumeLock = Any()
    private const val PREF_RESUME = "cross_resume_map"
    private const val PREF_AUTO_SAVE = "cross_auto_save_"
    private const val PREF_CLIP_SYNC = "cross_clip_sync_"
    const val PREF_KEEP_IN_RECENTS = "cross_keep_in_recents"
    private const val SMALL_FILE_THRESHOLD = 25L * 1024 * 1024
    private const val MAX_PARALLEL_SMALL = 3
    @Volatile private var batchApprovedIp = ""
    class ApprovalRequest(val fromName: String, val fromId: String, val fromIp: String, val summary: String) {
        val latch = java.util.concurrent.CountDownLatch(1)
        @Volatile var approved = false
    }
    @Volatile var pendingApproval: ApprovalRequest? = null; private set
    @Volatile private var appCtx: Context? = null
    @Volatile private var senderAlive = false
    /** Bytes of the files that are not cancelled. */
    fun queueTotal() = queue.filter { !it.cancelled }.sumOf { it.size }
    fun queueDone() = queue.filter { !it.cancelled }.sumOf { if (it.state == 2) it.size else it.done }
    @Volatile private var stopAll = false          // sender: stop the loop
    @Volatile private var refuseUntil = 0L          // receiver: refuse headers until then (after "Cancel all")
    @Volatile private var lastActivity = 0L
    private var recvTime = 0L
    private var recvBytes = 0L

    private fun peerIp(): String? =
        queuePeerIp.ifEmpty { core?.peerIpById(queuePeerId) ?: core?.peerIpByName(queueDevice) }

    private fun refreshBusy() {
        val active = queue.any { it.active }
        if (!queueSending) busy = active
        if (!active) {
            speed = 0
            batchApprovedIp = ""
            transfer = ""; transferPercent = -1; transferDetail = ""
            appCtx?.let { CrossTransferService.update(it, false) }
        }
    }

    private fun updateServiceProgress() {
        val ctx = appCtx ?: return
        if (!busy) {
            CrossTransferService.update(ctx, false)
            return
        }
        val total = queueTotal()
        val done = queueDone()
        val pct = if (total > 0) ((done * 100L) / total).toInt().coerceIn(0, 100) else -1
        val title = if (queueSending) "Sending files to $queueDevice" else "Receiving files from $queueDevice"
        val text = if (total > 0) "${formatSize(done)} of ${formatSize(total)}" +
                (if (speed > 0) " · ${formatSize(speed)}/s" else "") else transfer
        CrossTransferService.update(ctx, true, title, text, pct)
    }

    private fun touch() {
        lastActivity = System.currentTimeMillis()
        main.postDelayed({ staleCheck() }, 20000)
    }

    /** A batch that was announced but never arrived (the other side stopped) must not keep the screen busy. */
    private fun staleCheck() {
        synchronized(queueLock) {
            if (queueSending || !busy || queue.any { it.state == 1 }) return
            if (System.currentTimeMillis() - lastActivity < 19000) return
            queue.filter { it.state == 0 }.forEach { it.cancelled = true; it.state = 3 }
            refreshBusy()
        }
    }

    /** Receiving side: the other device announced the files of a batch. */
    fun onQueue(from: String, names: Array<String>, sizes: LongArray, fromId: String = "", fromIp: String = "") {
        synchronized(queueLock) {
            if (busy && queueSending) return
            if (!busy) {
                queue.clear()
                refusedFiles.clear()
                queueSending = false
                queueDevice = from
                queuePeerId = fromId
                queuePeerIp = fromIp.ifEmpty { core?.peerIpById(fromId) ?: core?.peerIpByName(from) ?: "" }
                speed = 0
                recvTime = System.currentTimeMillis(); recvBytes = 0
            } else if (fromIp.isNotEmpty()) {
                queuePeerId = fromId
                queuePeerIp = fromIp
            }
            refuseUntil = 0
            names.forEachIndexed { i, name ->
                val clean = SyncCore.cleanRelPath(name)
                queue.add(QueueItem(clean, sizes[i], false, clean))
            }
            busy = true
            touch()
        }
        updateServiceProgress()
        main.post { onChange?.invoke() }
    }

    /** Cancels one file: a waiting one is skipped, the running one is aborted, the rest goes on. */
    fun cancelItem(item: QueueItem, notify: Boolean = true) {
        val targetIp: String?
        val cleanName = SyncCore.cleanRelPath(item.relPath)
        synchronized(queueLock) {
            if (item.state == 1) {
                item.cancelled = true
                item.state = 3
                core?.cancelFile(cleanName)
            } else if (item.state == 0) {
                item.cancelled = true
                item.state = 3
                if (!item.sending) refusedFiles.add(cleanName)
                else sendQueue.removeAll { it.second === item }
            }
            refreshBusy()
            if (queueSending && queue.none { it.active }) stopAll = true
            targetIp = if (notify) peerIp() else null
        }
        if (targetIp != null) core?.sendCancel(targetIp, cleanName)
        main.post { onChange?.invoke() }
    }

    /** Stops the running file and everything that waits. */
    fun cancelAll(notify: Boolean = true) {
        val targetIp: String?
        synchronized(queueLock) {
            stopAll = true
            sendQueue.clear()
            queue.forEach {
                if (it.state == 1 || it.state == 0) {
                    it.cancelled = true
                    it.state = 3
                    if (!queueSending) refusedFiles.add(SyncCore.cleanRelPath(it.relPath))
                }
            }
            if (!queueSending) refuseUntil = System.currentTimeMillis() + 8000
            core?.cancelAll()
            refreshBusy()
            targetIp = if (notify) peerIp() else null
        }
        if (targetIp != null) core?.sendCancel(targetIp, null)
        main.post { onChange?.invoke() }
    }

    private fun handleRemoteCancel(from: String, name: String?, fromId: String = "", fromIp: String = "") {
        val ignored = synchronized(queueLock) {
            if (busy && queuePeerIp.isNotEmpty() && fromIp.isNotEmpty() && queuePeerIp != fromIp &&
                (fromId.isEmpty() || queuePeerId.isEmpty() || queuePeerId != fromId)) {
                true
            } else {
                if (fromIp.isNotEmpty() && (!busy || queuePeerIp.isEmpty())) {
                    queuePeerId = fromId
                    queuePeerIp = fromIp
                }
                false
            }
        }
        if (ignored) return
        if (name == null) {
            cancelAll(notify = false)
            return
        }
        val clean = SyncCore.cleanRelPath(name)
        val match = synchronized(queueLock) {
            queue.firstOrNull { !it.cancelled && (it.state == 0 || it.state == 1) && SyncCore.cleanRelPath(it.relPath) == clean }
        }
        if (match != null) {
            cancelItem(match, notify = false)
        } else {
            synchronized(queueLock) {
                if (!queueSending) refusedFiles.add(clean)
                refreshBusy()
            }
            main.post { onChange?.invoke() }
        }
    }

    private class Incoming(
        val uri: Uri?, val file: File?, val stream: OutputStream, val queueItem: QueueItem,
        val tree: Boolean = false, val resumeKey: String = "", val fingerprint: String = "", val baseOffset: Long = 0L
    )
    private val incoming = HashMap<OutputStream, Incoming>()

    private fun autoSaveKey(idOrIp: String) = PREF_AUTO_SAVE + idOrIp.replace(Regex("[^A-Za-z0-9._:-]"), "_")

    fun isAutoSave(context: Context, deviceId: String, ip: String = ""): Boolean {
        val prefs = context.prefs()
        if (deviceId.isNotEmpty() && prefs.contains(autoSaveKey(deviceId))) return prefs.getBoolean(autoSaveKey(deviceId), false)
        if (ip.isNotEmpty() && prefs.contains(autoSaveKey(ip))) return prefs.getBoolean(autoSaveKey(ip), false)
        return false
    }

    private fun clipSyncKey(idOrIp: String) = PREF_CLIP_SYNC + idOrIp.replace(Regex("[^A-Za-z0-9._:-]"), "_")

    fun isClipSyncEnabled(context: Context, deviceId: String, ip: String = ""): Boolean {
        val prefs = context.prefs()
        if (deviceId.isNotEmpty() && prefs.contains(clipSyncKey(deviceId))) return prefs.getBoolean(clipSyncKey(deviceId), false)
        if (ip.isNotEmpty() && prefs.contains(clipSyncKey(ip))) return prefs.getBoolean(clipSyncKey(ip), false)
        return false
    }

    fun setClipSyncEnabled(context: Context, device: Saved, enabled: Boolean, notifyPeer: Boolean = true) {
        context.prefs().edit()
            .putBoolean(clipSyncKey(device.id), enabled)
            .putBoolean(clipSyncKey(device.ip), enabled)
            .apply()
        syncAllowedClipIdsToCore(context)
        if (notifyPeer) core?.sendClipSync(device.id, device.ip, enabled)
    }

    private fun handleRemoteClipSync(context: Context, fromId: String, fromName: String, fromIp: String, enabled: Boolean) {
        val id = fromId.ifEmpty { "pair:$fromIp" }
        context.prefs().edit()
            .putBoolean(clipSyncKey(id), enabled)
            .putBoolean(clipSyncKey(fromIp), enabled)
            .apply()
        syncAllowedClipIdsToCore(context)
        main.post {
            Toast.makeText(context, "Clipboard sync ${if (enabled) "on" else "off"} for $fromName", Toast.LENGTH_SHORT).show()
            onChange?.invoke()
        }
    }

    fun syncAllowedClipIdsToCore(context: Context) {
        val allowed = saved(context)
            .filter { isClipSyncEnabled(context, it.id, it.ip) }
            .map { it.id }
            .toSet()
        core?.setClipSyncAllowedIds(allowed)
    }

    fun setAutoSave(context: Context, device: Saved, autoSave: Boolean) {
        context.prefs().edit()
            .putBoolean(autoSaveKey(device.id), autoSave)
            .putBoolean(autoSaveKey(device.ip), autoSave)
            .apply()
    }

    fun answerApproval(approved: Boolean, rememberAutoSave: Boolean = false, context: Context? = null) {
        val req = pendingApproval ?: return
        pendingApproval = null
        req.approved = approved
        if (approved) {
            batchApprovedIp = req.fromIp
            if (rememberAutoSave && context != null) {
                context.prefs().edit()
                    .putBoolean(autoSaveKey(req.fromId), true)
                    .putBoolean(autoSaveKey(req.fromIp), true)
                    .apply()
            }
        }
        req.latch.countDown()
        main.post { onChange?.invoke() }
    }

    private fun awaitApprovalIfNeeded(context: Context, fromId: String, fromName: String, fromIp: String, fileName: String, size: Long): Boolean {
        if (isAutoSave(context, fromId, fromIp)) return true
        if (fromIp.isNotEmpty() && fromIp == batchApprovedIp) return true
        val req = ApprovalRequest(fromName, fromId, fromIp, "${fileName.substringAfterLast('/')} (${formatSize(size)})")
        pendingApproval = req
        main.post { onChange?.invoke() }
        return try {
            val answered = req.latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
            answered && req.approved
        } catch (_: InterruptedException) {
            false
        } finally {
            if (pendingApproval === req) pendingApproval = null
        }
    }

    private fun resumeKey(cleanPath: String, size: Long, fp: String): String =
        if (fp.isEmpty()) "" else sha("$cleanPath\t$size\t$fp".toByteArray()).take(24)

    private fun saveResumeEntry(context: Context, key: String, uriOrPath: String, isUri: Boolean, offset: Long, size: Long, fp: String) {
        if (key.isEmpty() || offset <= 0L) return
        synchronized(resumeLock) {
            val prefs = context.prefs()
            val lines = (prefs.getString(PREF_RESUME, "") ?: "").lines().filter { it.isNotBlank() && !it.startsWith("$key\t") }.toMutableList()
            lines.add("$key\t${if (isUri) "U" else "F"}\t$offset\t$size\t$fp\t$uriOrPath")
            val trimmed = if (lines.size > 40) lines.takeLast(40) else lines
            prefs.edit().putString(PREF_RESUME, trimmed.joinToString("\n")).apply()
        }
    }

    private class ResumeEntry(val isUri: Boolean, val offset: Long, val size: Long, val fp: String, val loc: String)

    private fun loadResumeEntry(context: Context, key: String, size: Long, fp: String): ResumeEntry? {
        if (key.isEmpty()) return null
        return synchronized(resumeLock) {
            val raw = context.prefs().getString(PREF_RESUME, "") ?: ""
            val line = raw.lines().firstOrNull { it.startsWith("$key\t") } ?: return@synchronized null
            val p = line.split('\t', limit = 6)
            if (p.size != 6) return@synchronized null
            val off = p[2].toLongOrNull() ?: return@synchronized null
            val sz = p[3].toLongOrNull() ?: return@synchronized null
            if (sz != size || p[4] != fp || off <= 0L || off > size) return@synchronized null
            ResumeEntry(p[1] == "U", off, sz, p[4], p[5])
        }
    }

    private fun clearResumeEntry(context: Context, key: String) {
        if (key.isEmpty()) return
        synchronized(resumeLock) {
            val prefs = context.prefs()
            val raw = prefs.getString(PREF_RESUME, "") ?: ""
            if (raw.isEmpty()) return
            val kept = raw.lines().filter { it.isNotBlank() && !it.startsWith("$key\t") }
            prefs.edit().putString(PREF_RESUME, kept.joinToString("\n")).apply()
        }
    }

    private fun computeFingerprint(app: Context, uri: Uri, size: Long): String {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            md.update(size.toString().toByteArray())
            app.contentResolver.openInputStream(uri)?.use { ins ->
                val buf = ByteArray(64 * 1024)
                var total = 0
                while (total < buf.size) {
                    val n = ins.read(buf, total, buf.size - total)
                    if (n < 0) break
                    total += n
                }
                if (total > 0) md.update(buf, 0, total)
            }
            md.digest().joinToString("") { "%02x".format(it) }.take(16)
        } catch (_: Exception) { "" }
    }

    @Volatile var status = "Off"; private set
    fun note(text: String) { status = text }
    @Volatile var pin = ""; private set
    @Volatile var onChange: (() -> Unit)? = null

    fun peers(): List<String> = core?.peerNames() ?: emptyList()
    fun onlineIps(): Set<String> = core?.peerList()?.map { it.ip }?.toSet() ?: emptySet()
    val running get() = core != null

    fun syncOn(context: Context) = context.prefs().getBoolean(PREF_ENABLED, false)

    /**
     * A live session to the PC (default device first) for the remote screens, with the device name.
     * Null while no device is online. Call off the main thread.
     */
    fun openRemote(context: Context, kind: String): Pair<SyncCore.Session, String>? {
        val current = core ?: return null
        val online = current.peerList()
        val preferred = defaultDeviceId(context)
        val peer = online.firstOrNull { it.id == preferred } ?: online.firstOrNull() ?: return null
        return current.openSession(peer.ip, kind) to peer.name
    }

    private fun ksSecretKey(): javax.crypto.SecretKey? {
        if (Build.VERSION.SDK_INT < 23) return null
        return try {
            val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(KEYSTORE_ALIAS, null) as? javax.crypto.SecretKey) ?: run {
                val gen = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                gen.init(
                    android.security.keystore.KeyGenParameterSpec.Builder(
                        KEYSTORE_ALIAS,
                        android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
                gen.generateKey()
            }
        } catch (e: Exception) {
            Log.w(TAG, "keystore unavailable", e)
            null
        }
    }

    private fun storeKey(prefs: android.content.SharedPreferences, rawKey: ByteArray) {
        val hex = SyncCore.toHex(rawKey)
        val sk = ksSecretKey()
        val existing = prefs.getString(PREF_KEY, null)
        val encoded = if (sk != null) {
            try {
                val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, sk)
                "ks:${SyncCore.toHex(cipher.iv)}:${SyncCore.toHex(cipher.doFinal(rawKey))}"
            } catch (e: Exception) {
                Log.w(TAG, "keystore encrypt failed", e)
                if (existing != null && existing.startsWith("ks:")) return
                hex
            }
        } else {
            if (existing != null && existing.startsWith("ks:")) return
            hex
        }
        prefs.edit().putString(PREF_KEY, encoded).apply()
    }

    private fun key(context: Context): ByteArray = synchronized(keyLock) {
        val prefs = context.prefs()
        val stored = prefs.getString(PREF_KEY, null)
        if (stored != null) {
            if (stored.startsWith("ks:")) {
                val parts = stored.split(':')
                val sk = ksSecretKey()
                if (parts.size == 3 && sk != null) {
                    try {
                        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(
                            javax.crypto.Cipher.DECRYPT_MODE,
                            sk,
                            javax.crypto.spec.GCMParameterSpec(128, SyncCore.fromHex(parts[1]))
                        )
                        val dec = cipher.doFinal(SyncCore.fromHex(parts[2]))
                        if (dec.size == 32) {
                            cachedKey = dec
                            return@synchronized dec
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "failed to unwrap stored key (preserving stored entry)", e)
                    }
                }
                // Keep ONE stable ephemeral key in memory so PairHost and SyncCore stay consistent
                return@synchronized cachedKey ?: SyncCore.newKey().also { cachedKey = it }
            } else {
                return@synchronized try {
                    SyncCore.fromHex(stored).also { raw ->
                        cachedKey = raw
                        // Transparently migrate legacy plaintext hex into Android Keystore on API 23+
                        if (Build.VERSION.SDK_INT >= 23 && raw.size == 32) storeKey(prefs, raw)
                    }
                } catch (e: Exception) {
                    SyncCore.newKey().also { cachedKey = it; storeKey(prefs, it) }
                }
            }
        }
        val created = SyncCore.newKey()
        cachedKey = created
        storeKey(prefs, created)
        created
    }

    private fun deviceId(context: Context): String {
        val prefs = context.prefs()
        return prefs.getString(PREF_DEVICE, null) ?: UUID.randomUUID().toString().also { prefs.edit().putString(PREF_DEVICE, it).apply() }
    }

    // ---- saved devices ----

    private fun cleanField(s: String) = s.replace(Regex("[\\t\\r\\n]+"), " ").trim()

    fun defaultDeviceId(context: Context): String = context.prefs().getString(PREF_DEFAULT_DEVICE, "") ?: ""

    fun setDefaultDevice(context: Context, deviceId: String) {
        val clean = cleanField(deviceId)
        context.prefs().edit().putString(PREF_DEFAULT_DEVICE, clean).apply()
        core?.setDefaultPeerId(clean)
    }

    fun saved(context: Context): List<Saved> = synchronized(savedLock) {
        (context.prefs().getString(PREF_SAVED, "") ?: "").lines().mapNotNull {
            val f = it.split('\t')
            if (f.size == 3) Saved(f[0], f[1], f[2]) else null
        }
    }

    fun lastConnectedIp(context: Context): String = context.prefs().getString(PREF_LAST_IP, "") ?: ""

    private fun markLastIp(context: Context, ip: String) {
        val clean = cleanField(ip)
        if (clean.isNotEmpty()) context.prefs().edit().putString(PREF_LAST_IP, clean).apply()
    }

    private fun writeSaved(context: Context, list: List<Saved>) =
        context.prefs().edit().putString(PREF_SAVED, list.joinToString("\n") {
            "${cleanField(it.id)}\t${cleanField(it.name)}\t${cleanField(it.ip)}"
        }).apply()

    private fun saveDevice(context: Context, id: String, name: String, ip: String, updateLastIp: Boolean = false) {
        synchronized(savedLock) {
            val cid = cleanField(id)
            val cname = cleanField(name).ifEmpty { "Device" }
            val cip = cleanField(ip)
            val current = (context.prefs().getString(PREF_SAVED, "") ?: "").lines().mapNotNull {
                val f = it.split('\t')
                if (f.size == 3) Saved(f[0], f[1], f[2]) else null
            }
            val list = current.filter { it.id != cid && it.ip != cip } + Saved(cid, cname, cip)
            writeSaved(context, list.sortedBy { it.name })
            if (updateLastIp) markLastIp(context, cip)
            if (defaultDeviceId(context).isEmpty() && cid.isNotEmpty()) {
                setDefaultDevice(context, cid)
            }
        }
        updateDirectShareShortcuts(context)
        core?.setHosts(hosts(context))
        core?.rememberAddress(id.let(::cleanField), ip.let(::cleanField))
    }

    private fun wrapKeyString(rawKey: ByteArray): String {
        val hex = SyncCore.toHex(rawKey)
        val sk = ksSecretKey() ?: return hex
        return try {
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, sk)
            "ks:${SyncCore.toHex(cipher.iv)}:${SyncCore.toHex(cipher.doFinal(rawKey))}"
        } catch (_: Exception) { hex }
    }

    private fun unwrapKeyString(stored: String): ByteArray? {
        return try {
            if (stored.startsWith("ks:")) {
                val parts = stored.split(':')
                val sk = ksSecretKey() ?: return null
                if (parts.size != 3) return null
                val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(javax.crypto.Cipher.DECRYPT_MODE, sk, javax.crypto.spec.GCMParameterSpec(128, SyncCore.fromHex(parts[1])))
                cipher.doFinal(SyncCore.fromHex(parts[2])).takeIf { it.size == 32 }
            } else {
                SyncCore.fromHex(stored).takeIf { it.size == 32 }
            }
        } catch (_: Exception) { null }
    }

    private fun loadPeerKeys(context: Context): Map<String, ByteArray> {
        val raw = context.prefs().getString(PREF_PEER_KEYS, "") ?: ""
        val out = HashMap<String, ByteArray>()
        raw.lines().forEach { line ->
            val p = line.split('\t', limit = 2)
            if (p.size == 2 && p[0].isNotEmpty()) {
                unwrapKeyString(p[1])?.let { out[p[0]] = it }
            }
        }
        return out
    }

    private fun savePeerKey(context: Context, peerId: String, rawKey: ByteArray) {
        if (peerId.isEmpty() || rawKey.size != 32) return
        synchronized(keyLock) {
            val prefs = context.prefs()
            val lines = (prefs.getString(PREF_PEER_KEYS, "") ?: "").lines()
                .filter { it.isNotBlank() && !it.startsWith("$peerId\t") }.toMutableList()
            lines.add("$peerId\t${wrapKeyString(rawKey)}")
            prefs.edit().putString(PREF_PEER_KEYS, lines.joinToString("\n")).apply()
            // Remove from revoked list if re-paired
            val rev = (prefs.getStringSet(PREF_REVOKED, emptySet()) ?: emptySet()).toMutableSet()
            if (rev.remove(peerId)) prefs.edit().putStringSet(PREF_REVOKED, rev).apply()
        }
        core?.setPeerKey(peerId, rawKey)
    }

    /** A device forgotten earlier but paired again on purpose must not stay on the blocked list. */
    private fun allowDevice(context: Context, id: String) {
        if (id.isEmpty()) return
        synchronized(keyLock) {
            val prefs = context.prefs()
            val rev = (prefs.getStringSet(PREF_REVOKED, emptySet()) ?: emptySet()).toMutableSet()
            if (rev.remove(id)) prefs.edit().putStringSet(PREF_REVOKED, rev).apply()
        }
        core?.allowDevice(id)
    }

    private fun loadRevokedIds(context: Context): Set<String> =
        context.prefs().getStringSet(PREF_REVOKED, emptySet()) ?: emptySet()

    fun disconnect(device: Saved) {
        core?.disconnectPeer(device.id)
        main.post { onChange?.invoke() }
    }

    private fun handleRemoteForget(context: Context, fromId: String, fromName: String, fromIp: String) {
        val id = fromId.ifEmpty { "pair:$fromIp" }
        synchronized(keyLock) {
            val prefs = context.prefs()
            val lines = (prefs.getString(PREF_PEER_KEYS, "") ?: "").lines()
                .filter { it.isNotBlank() && !it.startsWith("$id\t") }
            val rev = (prefs.getStringSet(PREF_REVOKED, emptySet()) ?: emptySet()).toMutableSet()
            rev.add(id)
            prefs.edit()
                .putString(PREF_PEER_KEYS, lines.joinToString("\n"))
                .putStringSet(PREF_REVOKED, rev)
                .apply()
        }
        core?.revokeDevice(id)
        if (defaultDeviceId(context) == id) setDefaultDevice(context, "")
        main.post {
            Toast.makeText(context, "$fromName unpaired — re-pair to reconnect", Toast.LENGTH_LONG).show()
            onChange?.invoke()
        }
    }

    fun forget(context: Context, device: Saved) {
        val app = context.applicationContext
        val runningCore = core
        val finishLocal = {
            synchronized(savedLock) {
                val current = (app.prefs().getString(PREF_SAVED, "") ?: "").lines().mapNotNull {
                    val f = it.split('\t')
                    if (f.size == 3) Saved(f[0], f[1], f[2]) else null
                }
                writeSaved(app, current.filter { it.id != device.id })
                if (lastConnectedIp(app) == device.ip) app.prefs().edit().remove(PREF_LAST_IP).apply()
                if (defaultDeviceId(app) == device.id) app.prefs().edit().remove(PREF_DEFAULT_DEVICE).apply()
            }
            synchronized(keyLock) {
                val prefs = app.prefs()
                val lines = (prefs.getString(PREF_PEER_KEYS, "") ?: "").lines()
                    .filter { it.isNotBlank() && !it.startsWith("${device.id}\t") }
                val rev = (prefs.getStringSet(PREF_REVOKED, emptySet()) ?: emptySet()).toMutableSet()
                rev.add(device.id)
                prefs.edit()
                    .putString(PREF_PEER_KEYS, lines.joinToString("\n"))
                    .putStringSet(PREF_REVOKED, rev)
                    .apply()
            }
            core?.revokeDevice(device.id)
            updateDirectShareShortcuts(app)
            core?.setHosts(hosts(app))
            main.post { onChange?.invoke() }
        }
        if (runningCore != null && device.ip.isNotEmpty()) {
            runningCore.sendForget(device.id, device.ip) { finishLocal() }
        } else {
            finishLocal()
        }
    }

    /** Prioritizes the last connected device first for fast background auto-connect. */
    private fun hosts(context: Context): List<String> {
        val last = lastConnectedIp(context)
        val manual = (context.prefs().getString(PREF_HOSTS, "") ?: "").split(Regex("[\\s,]+"))
        val savedIps = saved(context).map { it.ip }
        return (listOf(last) + manual + savedIps).filter { it.isNotEmpty() }.distinct()
    }

    fun localAddresses(): List<String> = SyncCore.bestLocalAddresses()

    // ---- pairing ----

    /** While the sync screen is open this phone shows a 6-digit PIN and lets other devices join. */
    fun startPairing(context: Context, done: () -> Unit) {
        val gen: Int
        val currentPin = SyncCore.newPin()
        synchronized(pairLock) {
            pairingGen++
            gen = pairingGen
            pairHost?.stop()
            pairHost = null
            pin = currentPin
        }
        val app = context.applicationContext
        Thread {
            try {
                var legacyPeerId = ""
                val host = SyncCore.PairHost(currentPin, key(app), deviceId(app), Build.MODEL, SyncCore.PORT, SyncCore.PAIR_PORT,
                    object : SyncCore.PairListener {
                        override fun onPaired(name: String, ip: String) {
                            if (legacyPeerId.isNotEmpty() && legacyPeerId == deviceId(app)) { legacyPeerId = ""; return } // our own join attempt
                            saveDevice(app, "pair:$ip", name, ip, updateLastIp = true)
                            synchronized(pairLock) {
                                if (gen == pairingGen) {
                                    pairHost = null
                                    pin = ""
                                }
                            }
                            main.post { status = "$name joined"; done() }
                        }
                        override fun supportsPerDeviceKey() = true
                        override fun onLegacyPeerId(deviceId: String) {
                            legacyPeerId = deviceId
                            if (deviceId != deviceId(app)) allowDevice(app, deviceId)
                        }
                        override fun onPairedWithKey(deviceId: String, name: String, ip: String, peerKey: ByteArray) {
                            if (deviceId.isNotEmpty() && deviceId == deviceId(app)) return // our own join attempt
                            val id = deviceId.ifEmpty { "pair:$ip" }
                            savePeerKey(app, id, peerKey)
                            saveDevice(app, id, name, ip, updateLastIp = true)
                            synchronized(pairLock) {
                                if (gen == pairingGen) {
                                    pairHost = null
                                    pin = ""
                                }
                            }
                            main.post { status = "$name joined (SPAKE2)"; done() }
                        }
                        override fun onLocked() {
                            main.post {
                                // Only regenerate PIN if the pairing screen is still active
                                val stillOpen = synchronized(pairLock) { gen == pairingGen }
                                if (stillOpen) {
                                    startPairing(app, done)
                                    done()
                                }
                            }
                        }
                    })
                synchronized(pairLock) {
                    if (gen != pairingGen) {
                        host.stop()
                        return@Thread
                    }
                    host.start()
                    pairHost = host
                }
            } catch (e: Exception) {
                synchronized(pairLock) {
                    if (gen == pairingGen) {
                        pairHost = null
                        pin = ""
                    }
                }
                Log.w(TAG, "pairing not available", e)
                main.post { done() }
            }
        }.start()
    }

    fun stopPairing() {
        synchronized(pairLock) {
            pairingGen++
            pairHost?.stop()
            pairHost = null
            pin = ""
        }
    }

    /** Enters the group of another device. Result is delivered on the main thread. */
    fun join(context: Context, code: String, result: (String?) -> Unit) {
        val app = context.applicationContext
        Thread {
            try {
                val joined = SyncCore.join(code, deviceId(app), Build.MODEL, hosts(app), SyncCore.PAIR_PORT, 12000)
                if (joined != null && joined.deviceId.isNotEmpty() && joined.deviceId == deviceId(app)) {
                    // entered this device's own code: never add ourselves as a peer
                    main.post { result(null) }
                    return@Thread
                }
                if (joined != null) {
                    if (joined.perDevice && joined.deviceId.isNotEmpty()) {
                        savePeerKey(app, joined.deviceId, joined.key)
                        app.prefs().edit().putBoolean(PREF_ENABLED, true).apply()
                        saveDevice(app, joined.deviceId, joined.name, joined.ip, updateLastIp = true)
                    } else {
                        allowDevice(app, joined.deviceId)
                        cachedKey = joined.key
                        storeKey(app.prefs(), joined.key)
                        app.prefs().edit().putBoolean(PREF_ENABLED, true).apply()
                        saveDevice(app, joined.deviceId.ifEmpty { "pair:${joined.ip}" }, joined.name, joined.ip, updateLastIp = true)
                    }
                }
                main.post {
                    if (joined == null) result(null)
                    else {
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
        appCtx = app
        stop(app)
        val gen = syncGen.incrementAndGet()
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
                    override fun onStatus(message: String) {
                        if (!message.startsWith("File ")) status = message
                        Log.i(TAG, message)
                    }
                    override fun openFile(from: String, name: String, size: Long): OutputStream? = openIncoming(app, from, name, size)
                    override fun openFile(fromId: String, fromName: String, fromIp: String, name: String, size: Long): OutputStream? =
                        openIncoming(app, fromName, name, size, fromId, fromIp)
                    override fun openFileResumable(fromId: String, fromName: String, fromIp: String, name: String, size: Long, fingerprint: String): SyncCore.Listener.ResumeHandle? =
                        openIncomingResumable(app, fromName, name, size, fromId, fromIp, fingerprint)
                    override fun onQueue(fromName: String, names: Array<String>, sizes: LongArray) = this@CrossSync.onQueue(fromName, names, sizes)
                    override fun onQueue(fromId: String, fromName: String, fromIp: String, names: Array<String>, sizes: LongArray) =
                        this@CrossSync.onQueue(fromName, names, sizes, fromId, fromIp)
                    override fun onCancel(fromName: String, name: String?) = handleRemoteCancel(fromName, name)
                    override fun onCancel(fromId: String, fromName: String, fromIp: String, name: String?) =
                        handleRemoteCancel(fromName, name, fromId, fromIp)
                    override fun onForgotten(fromId: String, fromName: String, fromIp: String) =
                        handleRemoteForget(app, fromId, fromName, fromIp)
                    override fun onClipSyncChanged(fromId: String, fromName: String, fromIp: String, enabled: Boolean) =
                        handleRemoteClipSync(app, fromId, fromName, fromIp, enabled)
                    override fun onPeerOffline(fromId: String, fromName: String, fromIp: String) {
                        main.post { onChange?.invoke() }
                    }
                    override fun fileProgress(fromName: String, name: String, got: Long, size: Long, stream: OutputStream) {
                        val active = streamItems[stream] ?: return
                        synchronized(queueLock) {
                            if (active.cancelled || active.state != 1) return@synchronized
                            active.done = got
                            val now = System.currentTimeMillis()
                            val totalDone = queueDone()
                            if (now - recvTime >= 300) {
                                val delta = (totalDone - recvBytes).coerceAtLeast(0L)
                                val instant = delta * 1000.0 / (now - recvTime)
                                speed = if (speed == 0L) instant.toLong() else (speed * 0.7 + instant * 0.3).toLong()
                                recvTime = now; recvBytes = totalDone
                            }
                            val pct = if (size > 0) (got * 100 / size).toInt() else 0
                            transfer = "Receiving $name"; transferPercent = pct
                            transferDetail = "$pct%  ·  ${formatSize(got)} of ${formatSize(size)}"
                        }
                        updateServiceProgress()
                    }
                    override fun fileDone(from: String, name: String, size: Long, ok: Boolean, stream: OutputStream) {
                        finishIncoming(app, from, name, size, ok, stream, got = -1L, cancelledFlag = false)
                    }
                    override fun fileDoneAndConfirm(from: String, name: String, size: Long, ok: Boolean, stream: OutputStream): Boolean =
                        finishIncoming(app, from, name, size, ok, stream, got = -1L, cancelledFlag = false)
                    override fun fileDoneResumable(from: String, name: String, size: Long, got: Long, ok: Boolean, cancelled: Boolean, stream: OutputStream): Boolean =
                        finishIncoming(app, from, name, size, ok, stream, got = got, cancelledFlag = cancelled)
                })
                loadPeerKeys(app).forEach { (pid, pk) -> started.setPeerKey(pid, pk) }
                loadRevokedIds(app).forEach { rid -> started.revokeDevice(rid) }
                started.setDefaultPeerId(defaultDeviceId(app))
                val allowed = saved(app).filter { isClipSyncEnabled(app, it.id, it.ip) }.map { it.id }.toSet()
                started.setClipSyncAllowedIds(allowed)
                saved(app).forEach { d -> started.rememberAddress(d.id, d.ip) }
                started.start()
                main.post { attach(app, started, gen) }
            } catch (e: Exception) {
                if (gen == syncGen.get()) status = "Could not start: ${e.message}"
                Log.w(TAG, "could not start sync", e)
            }
        }.start()
    }

    private fun attach(context: Context, started: SyncCore, gen: Int) {
        synchronized(syncLock) {
            if (gen != syncGen.get() || !context.prefs().getBoolean(PREF_ENABLED, false)) {
                started.stop()
                return@synchronized
            }
            stop(context, bumpGen = false)
            core = started
            status = "Searching for devices"
            val wifi = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock(TAG).apply { setReferenceCounted(false); acquire() }
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            listener = ClipboardManager.OnPrimaryClipChangedListener { send(context, clipboard) }
                .also { clipboard.addPrimaryClipChangedListener(it) }
            CrossKeepAliveService.start(context)
            CrossMdns.start(context, Build.MODEL, SyncCore.PORT) { ip ->
                core?.addDynamicHost(ip)
            }
            onChange?.invoke()
        }
    }

    @JvmStatic
    fun stop(context: Context) {
        stop(context, bumpGen = true)
        // keep the process alive while sync is on, even if the keyboard service itself is destroyed
        if (!context.applicationContext.prefs().getBoolean(PREF_ENABLED, false)) CrossKeepAliveService.stop(context)
    }

    /** Re-reads the clipboard (used by the keep-alive service as a safety net for missed callbacks). */
    fun checkClipboardNow(context: Context) {
        if (core == null) return
        send(context, context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
    }

    private fun stop(context: Context, bumpGen: Boolean) = synchronized(syncLock) {
        if (bumpGen) syncGen.incrementAndGet()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        listener?.let { clipboard.removePrimaryClipChangedListener(it) }
        listener = null
        val oldCore = core
        if (oldCore != null) {
            Thread { oldCore.sendByeToPeers() }.start()
            oldCore.cancelAll()
            oldCore.stop()
        }
        core = null
        CrossMdns.stop()
        multicastLock?.release()
        multicastLock = null
        pendingApproval?.let { req ->
            req.approved = false
            req.latch.countDown()
            pendingApproval = null
        }
        synchronized(queueLock) {
            stopAll = true
            sendQueue.clear()
            queue.filter { it.state == 0 || it.state == 1 }.forEach { it.cancelled = true; it.state = 3 }
            senderAlive = false
            busy = false
            speed = 0
            transfer = ""; transferPercent = -1; transferDetail = ""
        }
        CrossTransferService.update(context, false)
        status = "Off"
    }

    // ---- files ----

    private fun ensureSafDir(context: Context, tree: Uri, dirParts: List<String>): Uri {
        var current = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        if (dirParts.isEmpty()) return current
        val prefix = StringBuilder(tree.toString())
        for (part in dirParts) {
            val safe = SyncCore.cleanName(part)
            prefix.append('/').append(safe)
            val cacheKey = prefix.toString()
            val cached = synchronized(safFolderCache) { safFolderCache[cacheKey] }
            if (cached != null) {
                current = cached
                continue
            }
            var found: Uri? = null
            try {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(current))
                context.contentResolver.query(
                    children,
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE),
                    null, null, null
                )?.use { c ->
                    while (c.moveToNext()) {
                        val mime = c.getString(2)
                        val dname = c.getString(1)
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR && dname == safe) {
                            found = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                            break
                        }
                    }
                }
            } catch (_: Exception) { }
            val next = found ?: DocumentsContract.createDocument(context.contentResolver, current, DocumentsContract.Document.MIME_TYPE_DIR, safe)
                ?: throw java.io.IOException("cannot create folder $safe")
            synchronized(safFolderCache) { safFolderCache[cacheKey] = next }
            current = next
        }
        return current
    }

    private fun openIncoming(context: Context, from: String, name: String, size: Long, fromId: String = "", fromIp: String = ""): OutputStream? =
        openIncomingResumable(context, from, name, size, fromId, fromIp, "")?.stream

    private fun openIncomingResumable(context: Context, from: String, name: String, size: Long, fromId: String = "", fromIp: String = "", fingerprint: String = ""): SyncCore.Listener.ResumeHandle? {
        appCtx = context.applicationContext
        val clean = SyncCore.cleanRelPath(name)
        val parts = clean.split('/')
        val dirParts = if (parts.size > 1) parts.dropLast(1) else emptyList()
        val fileName = parts.last()
        // Per-device receive approval (auto-save ON by default; Ask first prompts once per batch)
        if (!awaitApprovalIfNeeded(context, fromId, from, fromIp, clean, size)) {
            synchronized(queueLock) {
                queue.firstOrNull { !it.sending && it.state == 0 && it.relPath == clean }?.let {
                    it.cancelled = true; it.state = 3
                }
                refreshBusy()
            }
            main.post { onChange?.invoke() }
            return null
        }
        val current: QueueItem
        synchronized(queueLock) {
            val waiting = queue.firstOrNull { !it.sending && it.state == 0 && it.relPath == clean && it.size == size }
                ?: queue.firstOrNull { !it.sending && it.state == 0 && it.relPath == clean }
            if (waiting != null && waiting.cancelled) { // the user skipped this one
                waiting.state = 3
                refreshBusy()
                return null
            }
            if (!busy && System.currentTimeMillis() >= refuseUntil) {
                refusedFiles.clear()
                synchronized(safFolderCache) { safFolderCache.clear() }
            }
            if (waiting == null && (clean in refusedFiles || System.currentTimeMillis() < refuseUntil)) {
                refusedFiles.remove(clean)
                return null
            }
            if (!busy) {
                queue.clear()
                busy = true
                queueSending = false
                queueDevice = from
                queuePeerId = fromId
                queuePeerIp = fromIp.ifEmpty { core?.peerIpById(fromId) ?: core?.peerIpByName(from) ?: "" }
                speed = 0
                recvTime = System.currentTimeMillis(); recvBytes = 0
                synchronized(safFolderCache) { safFolderCache.clear() }
            } else if (fromIp.isNotEmpty()) {
                queuePeerId = fromId
                queuePeerIp = fromIp
            } else if (queuePeerIp.isEmpty()) {
                queuePeerIp = core?.peerIpById(queuePeerId) ?: core?.peerIpByName(from) ?: ""
            }
            current = waiting ?: QueueItem(clean, size, false, clean).also { queue.add(it) }
            current.state = 1
            touch()
            transfer = "Receiving $clean"; transferPercent = -2; transferDetail = "Receiving, please keep the app and WiFi on"
        }
        updateServiceProgress()
        val rKey = resumeKey(clean, size, fingerprint)
        return try {
            val tree = context.prefs().getString(PREF_SAVE_TREE, null)?.let { Uri.parse(it) }
            val existing = loadResumeEntry(context, rKey, size, fingerprint)
            var resumedItem: Incoming? = null
            if (existing != null) {
                try {
                    if (existing.isUri) {
                        val u = Uri.parse(existing.loc)
                        val os = context.contentResolver.openOutputStream(u, "wa")
                        if (os != null) {
                            resumedItem = Incoming(u, null, java.io.BufferedOutputStream(os, 1 shl 20), current, tree != null, rKey, fingerprint, existing.offset)
                        }
                    } else {
                        val f = File(existing.loc)
                        if (f.exists() && f.length() == existing.offset) {
                            val os = java.io.BufferedOutputStream(java.io.FileOutputStream(f, true), 1 shl 20)
                            resumedItem = Incoming(null, f, os, current, false, rKey, fingerprint, existing.offset)
                        }
                    }
                } catch (_: Exception) {
                    clearResumeEntry(context, rKey)
                }
            }
            if (resumedItem == null && tree == null && size > 0) {
                val targetDir = if (Build.VERSION.SDK_INT >= 29) Environment.getExternalStorageDirectory()
                else context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: Environment.getExternalStorageDirectory()
                val free = try { android.os.StatFs(targetDir.path).availableBytes } catch (e: Exception) { Long.MAX_VALUE }
                val reserve = 64L * 1024 * 1024
                if (size > Long.MAX_VALUE - reserve || size + reserve > free) throw java.io.IOException("not enough free storage")
            }
            val item = resumedItem ?: if (tree != null) {
                val parent = ensureSafDir(context, tree, dirParts)
                val uri = DocumentsContract.createDocument(context.contentResolver, parent, "application/octet-stream", fileName)!!
                val os = context.contentResolver.openOutputStream(uri) ?: run {
                    try { DocumentsContract.deleteDocument(context.contentResolver, uri) } catch (_: Exception) { }
                    throw java.io.IOException("cannot open output stream")
                }
                Incoming(uri, null, java.io.BufferedOutputStream(os, 1 shl 20), current, true, rKey, fingerprint, 0L)
            } else if (Build.VERSION.SDK_INT >= 29) {
                val relDir = if (dirParts.isEmpty()) "Download/CrossClipboard"
                else "Download/CrossClipboard/${dirParts.joinToString("/")}"
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
                val os = context.contentResolver.openOutputStream(uri) ?: run {
                    try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) { }
                    throw java.io.IOException("cannot open output stream")
                }
                Incoming(uri, null, java.io.BufferedOutputStream(os, 1 shl 20), current, false, rKey, fingerprint, 0L)
            } else {
                val baseFolder = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "CrossClipboard").apply { mkdirs() }
                val folder = if (dirParts.isEmpty()) baseFolder else File(baseFolder, dirParts.joinToString("/")).apply { mkdirs() }
                if (!folder.canonicalPath.startsWith(baseFolder.canonicalPath)) throw java.io.IOException("invalid subfolder")
                val base = fileName.substringBeforeLast('.', fileName)
                val ext = if (fileName.contains('.')) ".${fileName.substringAfterLast('.')}" else ""
                var file = File(folder, "$fileName.part")
                var n = 1
                while (!file.createNewFile()) {
                    file = File(folder, "$base ($n)$ext.part")
                    n++
                }
                val os = try {
                    java.io.BufferedOutputStream(file.outputStream(), 1 shl 20)
                } catch (e: Exception) {
                    file.delete()
                    throw e
                }
                Incoming(null, file, os, current, false, rKey, fingerprint, 0L)
            }
            if (item.baseOffset > 0L) current.done = item.baseOffset
            synchronized(incoming) { incoming[item.stream] = item }
            streamItems[item.stream] = current
            // Cancel may have arrived while creating the file
            if (current.cancelled) {
                finishIncoming(context, from, clean, size, false, item.stream, got = item.baseOffset, cancelledFlag = true)
                return null
            }
            SyncCore.Listener.ResumeHandle(item.stream, item.baseOffset)
        } catch (e: Exception) {
            Log.w(TAG, "cannot store incoming file", e)
            synchronized(queueLock) {
                current.state = 3
                refreshBusy()
            }
            null
        }
    }

    private fun finishIncoming(context: Context, from: String, name: String, size: Long, ok: Boolean, stream: OutputStream, got: Long = -1L, cancelledFlag: Boolean = false): Boolean {
        streamItems.remove(stream)
        val item = synchronized(incoming) { incoming.remove(stream) } ?: return false
        val finished = item.queueItem
        val userCancelled = finished.cancelled || cancelledFlag
        var actuallyOk = ok && !userCancelled
        try {
            stream.close()
        } catch (e: Exception) {
            actuallyOk = false
            Log.w(TAG, "could not close incoming file", e)
        }
        val keepPart = !actuallyOk && !userCancelled && item.resumeKey.isNotEmpty() && got in 1 until size
        try {
            if (keepPart) {
                val loc = item.uri?.toString() ?: item.file?.absolutePath ?: ""
                if (loc.isNotEmpty()) saveResumeEntry(context, item.resumeKey, loc, item.uri != null, got, size, item.fingerprint)
            } else if (item.tree) {
                clearResumeEntry(context, item.resumeKey)
                if (actuallyOk) finished.savedUri = item.uri
                else DocumentsContract.deleteDocument(context.contentResolver, item.uri!!)
            } else if (item.uri != null) {
                clearResumeEntry(context, item.resumeKey)
                if (actuallyOk) {
                    val rows = context.contentResolver.update(item.uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    if (rows <= 0) {
                        actuallyOk = false
                        context.contentResolver.delete(item.uri, null, null)
                    } else {
                        finished.savedUri = item.uri
                    }
                } else context.contentResolver.delete(item.uri, null, null)
            } else if (item.file != null) {
                clearResumeEntry(context, item.resumeKey)
                if (actuallyOk && item.file.name.endsWith(".part")) {
                    var target = File(item.file.parentFile, item.file.name.removeSuffix(".part"))
                    if (target.exists()) {
                        val base = target.nameWithoutExtension
                        val ext = target.extension.let { if (it.isEmpty()) "" else ".$it" }
                        var n = 1
                        while (target.exists()) target = File(item.file.parentFile, "$base (${n++})$ext")
                    }
                    if (!item.file.renameTo(target)) {
                        actuallyOk = false
                        item.file.delete()
                    } else {
                        finished.savedPath = target.absolutePath
                    }
                } else if (!actuallyOk) {
                    item.file.delete()
                }
            }
        } catch (e: Exception) {
            actuallyOk = false
            Log.w(TAG, "could not finish file", e)
        }
        val peerIpToMark = synchronized(queueLock) { queuePeerIp }
        if (actuallyOk && peerIpToMark.isNotEmpty()) markLastIp(context, peerIpToMark)
        synchronized(queueLock) {
            finished.state = if (actuallyOk) 2 else 3
            if (actuallyOk) finished.done = finished.size
            else if (keepPart && got > 0) finished.done = got
            speed = 0
            refreshBusy()
            touch()
        }
        val shortName = name.substringAfterLast('/')
        val text = if (actuallyOk) "Received $shortName (${formatSize(size)}) from $from, saved in ${saveFolderName(context)}"
        else if (userCancelled) "Receiving $shortName cancelled"
        else if (keepPart) "Receiving $shortName paused (${formatSize(got)} saved for resume)"
        else "Receiving $shortName failed"
        fileLog.add(text)
        main.post { Toast.makeText(context, text, Toast.LENGTH_LONG).show(); onChange?.invoke() }
        return actuallyOk
    }

    fun formatSize(bytes: Long): String = when {
        bytes >= 1L shl 30 -> "%.1f GB".format(bytes / 1073741824.0)
        bytes >= 1L shl 20 -> "%.1f MB".format(bytes / 1048576.0)
        bytes >= 1024L -> "%d KB".format(bytes / 1024)
        else -> "%d B".format(bytes.coerceAtLeast(0))
    }

    /** Same as [cancelAll]. */
    fun cancelTransfer() = cancelAll()

    fun saveFolderName(context: Context): String {
        val tree = context.prefs().getString(PREF_SAVE_TREE, null) ?: return "Downloads/CrossClipboard"
        return Uri.parse(tree).lastPathSegment?.substringAfter(':')?.ifEmpty { null } ?: "chosen folder"
    }

    private fun mimeForName(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return "*/*"
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }

    private fun shareableUri(context: Context, item: QueueItem): Uri? {
        item.savedUri?.let { return it }
        val p = item.savedPath ?: return null
        val f = File(p)
        if (!f.exists()) return null
        return try {
            FileProvider.getUriForFile(context, context.getString(helium314.keyboard.latin.R.string.clipboard_provider_authority), f)
        } catch (_: Exception) { null }
    }

    /** Opens a completed received file in a matching app. */
    fun openFile(context: Context, item: QueueItem) {
        val uri = shareableUri(context, item) ?: run {
            Toast.makeText(context, "File location is no longer available", Toast.LENGTH_SHORT).show()
            return
        }
        val mime = try { context.contentResolver.getType(uri) } catch (_: Exception) { null } ?: mimeForName(item.name)
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, "No app found to open ${item.name.substringAfterLast('/')}", Toast.LENGTH_SHORT).show()
        }
    }

    /** Shares a completed received file via the Android share sheet. */
    fun shareFile(context: Context, item: QueueItem) {
        val uri = shareableUri(context, item) ?: run {
            Toast.makeText(context, "File location is no longer available", Toast.LENGTH_SHORT).show()
            return
        }
        val mime = try { context.contentResolver.getType(uri) } catch (_: Exception) { null } ?: mimeForName(item.name)
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = mime
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(android.content.Intent.createChooser(intent, "Share ${item.name.substringAfterLast('/')}"))
        } catch (_: Exception) {
            Toast.makeText(context, "Could not share file", Toast.LENGTH_SHORT).show()
        }
    }

    fun isKeyboardReady(context: Context): Boolean {
        return try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            helium314.keyboard.latin.utils.UncachedInputMethodManagerUtils.isThisImeEnabled(context, imm) &&
                helium314.keyboard.latin.utils.UncachedInputMethodManagerUtils.isThisImeCurrent(context, imm)
        } catch (_: Exception) { true }
    }

    private fun readItemInfo(app: Context, uri: Uri, relOverride: String? = null): QueueItem {
        var name = uri.lastPathSegment ?: "file"
        var size = -1L
        try {
            app.contentResolver.query(uri, null, null, null, null)?.use {
                if (it.moveToFirst()) {
                    it.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { i -> i >= 0 }?.let { i -> name = it.getString(i) ?: name }
                    it.getColumnIndex(OpenableColumns.SIZE).takeIf { i -> i >= 0 && !it.isNull(i) }?.let { i -> size = it.getLong(i) }
                }
            }
            if (size < 0) size = app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
        } catch (e: Exception) { Log.w(TAG, "cannot read file info", e) }
        val clean = if (!relOverride.isNullOrBlank()) SyncCore.cleanRelPath(relOverride) else SyncCore.cleanName(name)
        return QueueItem(clean, size.coerceAtLeast(0), true, clean).also { it.sourceUri = uri }
    }

    /** Appends files (optionally with relative folder paths) to the currently running send transfer. */
    fun appendFiles(context: Context, uris: List<Uri>, done: (String) -> Unit) =
        appendFilesWithPaths(context, uris.map { it to null }, done)

    fun appendFilesWithPaths(context: Context, entries: List<Pair<Uri, String?>>, done: (String) -> Unit) {
        val running = core
        val app = context.applicationContext
        appCtx = app
        if (running == null) { done("Switch sync on first"); return }
        if (entries.isEmpty()) return
        Thread {
            val read = entries.map { (u, rp) -> u to readItemInfo(app, u, rp) }
            val added = mutableListOf<Pair<Uri, QueueItem>>()
            var fallbackDevice: Saved? = null
            var targetIp = ""
            synchronized(queueLock) {
                if (queueSending && senderAlive && !stopAll) {
                    val existingUris = sendQueue.map { it.first }.toMutableSet()
                    for (pair in read) {
                        if (existingUris.add(pair.first)) {
                            queue.add(pair.second)
                            sendQueue.addLast(pair)
                            added.add(pair)
                        }
                    }
                    targetIp = peerIp() ?: ""
                } else if (!busy && queueSending) {
                    val ip = peerIp() ?: ""
                    if (ip.isNotEmpty()) fallbackDevice = Saved("active:$ip", queueDevice.ifEmpty { ip }, ip)
                }
            }
            if (added.isNotEmpty()) {
                if (targetIp.isNotEmpty()) {
                    running.sendQueue(targetIp, added.map { it.second.relPath }.toTypedArray(), added.map { it.second.size }.toLongArray())
                }
                main.post { onChange?.invoke(); done("Added ${added.size} file(s) to queue") }
            } else if (fallbackDevice != null) {
                main.post { sendFilesWithPaths(app, fallbackDevice!!, entries, done) }
            } else if (read.isNotEmpty() && senderAlive) {
                main.post { done("Selected file(s) are already in the queue") }
            } else {
                main.post { done("Could not add files to transfer") }
            }
        }.start()
    }

    /** Sends the files one after the other to a device. [done] gets a summary on the main thread. */
    fun sendFiles(context: Context, device: Saved, uris: List<Uri>, done: (String) -> Unit) =
        sendFilesWithPaths(context, device, uris.map { it to null }, done)

    /** Sends files (optionally with relative folder paths) to a device. */
    fun sendFilesWithPaths(context: Context, device: Saved, entries: List<Pair<Uri, String?>>, done: (String) -> Unit) {
        val running = core
        val app = context.applicationContext
        appCtx = app
        if (running == null) { done("Switch sync on first"); return }
        var shouldAppend = false
        var rejected = false
        synchronized(queueLock) {
            if (busy) {
                shouldAppend = queueSending
                if (!shouldAppend) rejected = true
            } else {
                shouldAppend = false
                stopAll = false
                busy = true
                queueSending = true
                queueDevice = device.name
                queuePeerIp = device.ip
                speed = 0
                senderAlive = true
                queue.clear()
                sendQueue.clear()
                refusedFiles.clear()
            }
        }
        if (rejected) { done("A transfer is already running"); return }
        if (shouldAppend) {
            appendFilesWithPaths(app, entries, done)
            return
        }
        updateServiceProgress()
        Thread {
            val sentCount = java.util.concurrent.atomic.AtomicInteger(0)
            val attemptedCount = java.util.concurrent.atomic.AtomicInteger(0)
            val activeSmall = java.util.concurrent.atomic.AtomicInteger(0)
            val activeLarge = java.util.concurrent.atomic.AtomicBoolean(false)
            val sendPool = java.util.concurrent.Executors.newFixedThreadPool(MAX_PARALLEL_SMALL)
            val doneLatch = Object()
            try {
                val items = entries.map { (u, rp) -> u to readItemInfo(app, u, rp) }
                synchronized(queueLock) {
                    items.forEach {
                        queue.add(it.second)
                        sendQueue.addLast(it)
                    }
                }
                main.post { onChange?.invoke() }
                running.sendQueue(device.ip, items.map { it.second.relPath }.toTypedArray(), items.map { it.second.size }.toLongArray())
                while (true) {
                    val next: Pair<Uri, QueueItem>? = synchronized(queueLock) {
                        if (stopAll) {
                            senderAlive = false
                            null
                        } else if (sendQueue.isEmpty()) {
                            if (activeSmall.get() == 0 && !activeLarge.get()) {
                                senderAlive = false
                                null
                            } else {
                                null // wait for running workers
                            }
                        } else {
                            val peek = sendQueue.first()
                            val isSmall = peek.second.size < SMALL_FILE_THRESHOLD
                            if (isSmall && !activeLarge.get() && activeSmall.get() < MAX_PARALLEL_SMALL) {
                                sendQueue.removeFirst()
                            } else if (!isSmall && activeSmall.get() == 0 && !activeLarge.get()) {
                                sendQueue.removeFirst()
                            } else {
                                null // wait for slot
                            }
                        }
                    }
                    if (next == null) {
                        val shouldExit = synchronized(queueLock) { !senderAlive }
                        if (shouldExit) break
                        synchronized(doneLatch) { try { doneLatch.wait(200) } catch (_: InterruptedException) { } }
                        continue
                    }
                    val (uri, item) = next
                    if (stopAll || item.cancelled) {
                        item.cancelled = true
                        item.state = 3
                        continue
                    }
                    val isSmall = item.size < SMALL_FILE_THRESHOLD
                    if (isSmall) activeSmall.incrementAndGet() else activeLarge.set(true)
                    attemptedCount.incrementAndGet()
                    item.state = 1
                    sendPool.execute {
                        try {
                            val fp = computeFingerprint(app, uri, item.size)
                            val stream = app.contentResolver.openInputStream(uri)
                            if (stream == null) { item.state = 3; return@execute }
                            if (synchronized(queueLock) { stopAll || item.cancelled }) {
                                try { stream.close() } catch (_: Exception) { }
                                item.cancelled = true
                                item.state = 3
                                return@execute
                            }
                            val begin = System.currentTimeMillis()
                            stream.use {
                                val ok = running.sendFileResumable(device.ip, item.relPath, item.size, fp, it) { doneBytes, total ->
                                    if (item.cancelled || stopAll) return@sendFileResumable
                                    val seconds = ((System.currentTimeMillis() - begin) / 1000.0).coerceAtLeast(0.1)
                                    item.done = doneBytes
                                    speed = (queueDone() / seconds).toLong().coerceAtLeast(speed / 2)
                                    val pct = if (total > 0) (doneBytes * 100 / total).toInt() else 0
                                    transfer = "Sending ${item.name.substringAfterLast('/')}"; transferPercent = pct
                                    transferDetail = "$pct%  ·  ${formatSize(doneBytes)} of ${formatSize(total)}  ·  ${formatSize(speed)}/s"
                                    updateServiceProgress()
                                }
                                val actuallyOk = ok && !item.cancelled && !stopAll
                                item.state = if (actuallyOk) 2 else 3
                                if (actuallyOk) { item.done = item.size; sentCount.incrementAndGet(); markLastIp(app, device.ip) }
                                else if (stopAll) item.cancelled = true
                                fileLog.add(if (actuallyOk) "Sent ${item.name} (${formatSize(item.size)}) to ${device.name}" else if (item.cancelled) "Sending ${item.name} cancelled" else "Sending ${item.name} to ${device.name} failed")
                            }
                        } catch (e: Exception) {
                            item.state = 3
                            fileLog.add("Sending ${item.name} failed: ${e.message}")
                        } finally {
                            if (isSmall) activeSmall.decrementAndGet() else activeLarge.set(false)
                            synchronized(doneLatch) { doneLatch.notifyAll() }
                        }
                    }
                }
            } finally {
                sendPool.shutdown()
                try { sendPool.awaitTermination(5, java.util.concurrent.TimeUnit.MINUTES) } catch (_: InterruptedException) { }
                synchronized(queueLock) {
                    senderAlive = false
                    queue.filter { it.state == 0 }.forEach { it.cancelled = true; it.state = 3 }
                    transfer = ""; transferPercent = -1; transferDetail = ""
                    speed = 0
                    busy = false
                }
                CrossTransferService.update(app, false)
                main.post { done("Sent ${sentCount.get()} of ${attemptedCount.get()} to ${device.name}") }
            }
        }.start()
    }

    private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    fun ignoreNextClipboardChange() { skipUntil = System.currentTimeMillis() + 3000 }

    private fun send(context: Context, clipboard: ClipboardManager) {
        if (System.currentTimeMillis() < skipUntil) { skipUntil = 0L; return }
        try {
            val clip = clipboard.primaryClip ?: return
            if (clip.description?.extras?.getBoolean(SENSITIVE) == true) return // passwords stay on this device
            val item = clip.getItemAt(0) ?: return
            val uri = item.uri
            val description = clip.description
            val mime = (0 until (description?.mimeTypeCount ?: 0)).map { description!!.getMimeType(it) }.firstOrNull { it.startsWith("image/") }
                ?: uri?.let { try { context.contentResolver.getType(it) } catch (e: Exception) { null } }?.takeIf { it.startsWith("image/") }
                ?: ""
            if (mime.startsWith("image/") && uri != null) {
                if (core == null) return
                Thread {
                    try {
                        val data = context.contentResolver.openInputStream(uri)?.use { stream ->
                            val out = java.io.ByteArrayOutputStream()
                            val buf = ByteArray(16 * 1024)
                            var total = 0
                            while (true) {
                                val n = stream.read(buf)
                                if (n < 0) break
                                total += n
                                if (total > MAX_IMAGE) return@use null
                                out.write(buf, 0, n)
                            }
                            out.toByteArray()
                        }
                        if (data == null) { status = "Picture too big to share"; return@Thread }
                        if (data.isEmpty()) return@Thread
                        val hash = sha(data)
                        if (hash == lastImage) return@Thread
                        lastImage = hash
                        lastText = null
                        core?.sendImage(mime, data)
                        status = "Picture sent (${formatSize(data.size.toLong())})"
                    } catch (e: Exception) {
                        status = "Could not read the picture: ${e.message}"
                        Log.w(TAG, "could not read picture", e)
                    }
                }.start()
                return
            }
            if (!syncText(context)) return
            val text = item.text?.toString() ?: return
            if (text.isEmpty() || text == lastText) return
            lastText = text
            recordClipHistory(context, "This phone", text)
            core?.send(text)
        } catch (e: Exception) {
            Log.w(TAG, "could not read clipboard", e)
        }
    }

    private fun receive(context: Context, from: String, text: String) {
        if (core == null || !syncText(context)) return
        lastText = text // don't send it back
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Cross Clipboard", text))
            recordClipHistory(context, from, text)
            status = "Copied from $from"
        } catch (e: Exception) {
            status = "Could not copy: ${e.message}"
        }
    }

    private fun receiveImage(context: Context, from: String, mime: String, data: ByteArray) {
        if (core == null) return
        try {
            val extension = when {
                mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
                mime.contains("webp") -> "webp"
                mime.contains("gif") -> "gif"
                mime.contains("heic") -> "heic"
                else -> "png"
            }
            val folder = File(context.filesDir, "sync").apply { mkdirs() }
            folder.listFiles()?.filter { it.name.startsWith("sync_") }?.sortedBy { it.lastModified() }?.dropLast(3)?.forEach { it.delete() }
            val file = File(folder, "sync_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(6)}.$extension")
            file.writeBytes(data)
            lastImage = sha(data)
            skipUntil = System.currentTimeMillis() + 3000
            val uri = FileProvider.getUriForFile(context, context.getString(helium314.keyboard.latin.R.string.clipboard_provider_authority), file)
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, "Cross Clipboard", uri))
            status = "Picture from $from copied"
        } catch (e: Exception) {
            status = "Could not copy picture: ${e.message}"
        }
    }
}
