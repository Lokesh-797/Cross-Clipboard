// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs

/** Clipboard sync tab: switches, status, clipboard history & snippets (pairing moved to Devices tab). */
class CrossSyncActivity : CrossScreen() {
    override val heading = "Clipboard sync"
    override val tab get() = 1
    private val handler = Handler(Looper.getMainLooper())
    private var chip: TextView? = null
    private var failedDevice: CrossSync.Saved? = null
    private var approvalDialogShown: CrossSync.ApprovalRequest? = null
    private var resumed = false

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
            addView(cb, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        AlertDialog.Builder(this)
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
            updateChip()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        CrossSync.onChange = { if (resumed && !isFinishing) updateChip() }
        rebuild()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        CrossSync.onChange = null
        handler.removeCallbacks(ticker)
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun requestNetworkPermission() {
        if (Build.VERSION.SDK_INT >= 37) {
            val permission = "android.permission.ACCESS_LOCAL_NETWORK"
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(permission), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted && prefs().getBoolean(CrossSync.PREF_ENABLED, false)) CrossSync.restart(this)
            else if (!granted) toast("Local network permission is needed for sync")
        } else if (requestCode == 2) {
            if (CrossScreenshots.allowed(this)) CrossScreenshots.restart(this)
            else { prefs().edit().putBoolean(CrossScreenshots.PREF, false).apply(); toast("Photo permission is needed"); rebuild() }
        }
    }

    private fun headerIcon(res: Int, size: Int = 24, action: (View) -> Unit) = icon(res, TEXT, size).apply {
        setPadding(dp(8), dp(8), dp(8), dp(8))
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
        setOnClickListener { action(this) }
    }

    override fun tabHeader(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(10), 0, dp(8))
        addView(label("Clipboard sync", 26f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(headerIcon(R.drawable.ic_cross_refresh) {
            CrossSync.restart(this@CrossSyncActivity); failedDevice = null; toast("Searching for devices…")
        })
        addView(headerIcon(R.drawable.ic_cross_help) { showHelp() })
        addView(headerIcon(R.drawable.ic_cross_more, 26) { menu(it) })
    }

    private fun showHelp() {
        AlertDialog.Builder(this).setTitle("Clipboard sync")
            .setMessage("Copy text or links on one device to paste them on the other.\n\n" +
                    "To pair a new device or manage saved devices, open the Devices tab below. " +
                    "Things marked as private (like passwords) are never sent.")
            .setPositiveButton("OK", null).show()
    }

    private fun showHistoryDialog() {
        CrossSync.ensureHistoryLoaded(this)
        val items = CrossSync.clipHistory.toList()
        if (items.isEmpty()) {
            AlertDialog.Builder(this).setTitle("Clipboard History")
                .setMessage("No synced clipboard items yet.")
                .setPositiveButton("Close", null).show()
            return
        }
        val labels = items.map { e ->
            val preview = e.text.replace('\n', ' ').take(48)
            "$preview\n(${e.from})"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Clipboard History (${items.size})")
            .setItems(labels) { _, which ->
                val chosen = items[which].text
                CrossSync.ignoreNextClipboardChange()
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("Cross Clipboard", chosen))
                CrossSync.sendTextNow(chosen)
                toast("Copied & sent to paired device")
            }
            .setNeutralButton("Clear all") { _, _ ->
                CrossSync.clearClipHistory(this)
                toast("Clipboard history cleared")
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showRestoreSnippetsDialog(hidden: Set<String>) {
        val list = hidden.sorted()
        AlertDialog.Builder(this)
            .setTitle("Restore snippet")
            .setItems(list.toTypedArray()) { _, which ->
                val item = list[which]
                CrossSync.unhideBuiltinSnippet(this, item)
                toast("Restored: $item")
                showSnippetsDialog()
            }
            .setNegativeButton("Close") { _, _ -> showSnippetsDialog() }
            .show()
    }

    private fun showSnippetsDialog() {
        val custom = CrossSync.loadSnippets(this).toMutableList()
        val hidden = CrossSync.loadHiddenSnippets(this)
        val builtins = (CrossSync.DEFAULT_KAOMOJI + CrossSync.DEFAULT_EMOJIS).filter { it !in hidden }
        val combined = mutableListOf<String>()
        combined.addAll(custom)
        combined.addAll(builtins)
        val builder = AlertDialog.Builder(this)
            .setTitle("Emoji, Kaomoji & Snippets")
            .setItems(combined.toTypedArray()) { _, which ->
                val text = combined[which]
                CrossSync.ignoreNextClipboardChange()
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("Cross Snippet", text))
                CrossSync.sendTextNow(text)
                toast("Copied & sent: $text")
            }
            .setPositiveButton("Add") { _, _ ->
                val input = EditText(this).apply {
                    hint = "Type custom snippet (e.g. email, address, reply)"
                    setTextColor(TEXT); setHintTextColor(SECONDARY)
                    background = glassDrawable(12, 0x22000000, 0x44FFFFFF)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                }
                AlertDialog.Builder(this)
                    .setTitle("New snippet")
                    .setView(input)
                    .setPositiveButton("Save") { _, _ ->
                        val s = input.text.toString().trim()
                        if (s.isNotEmpty()) {
                            custom.add(0, s)
                            CrossSync.saveSnippets(this, custom)
                            toast("Snippet saved")
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .setNegativeButton("Close", null)
        if (hidden.isNotEmpty()) {
            builder.setNeutralButton("Restore") { _, _ ->
                showRestoreSnippetsDialog(hidden)
            }
        }
        val snippetDialog = builder.create()
        snippetDialog.setOnShowListener {
            snippetDialog.listView.setOnItemLongClickListener { _, _, pos, _ ->
                val itemText = combined[pos]
                val isCustom = pos < custom.size
                AlertDialog.Builder(this)
                    .setTitle("Delete snippet?")
                    .setMessage(itemText)
                    .setPositiveButton("Delete") { _, _ ->
                        if (isCustom) {
                            custom.removeAt(pos)
                            CrossSync.saveSnippets(this, custom)
                        } else {
                            CrossSync.hideBuiltinSnippet(this, itemText)
                        }
                        snippetDialog.dismiss()
                        toast("Snippet deleted")
                        showSnippetsDialog()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
                true
            }
        }
        snippetDialog.show()
    }

    /** Clipboard-related actions only (pairing actions live on Devices tab). */
    private fun menu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Clipboard History")
            menu.add(0, 2, 1, "Emoji / Kaomoji / Snippets")
            menu.add(0, 3, 2, "Diagnostics & Backup")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> showHistoryDialog()
                    2 -> showSnippetsDialog()
                    3 -> startActivity(Intent(this@CrossSyncActivity, CrossDiagnosticsActivity::class.java))
                }
                true
            }
        }.show()
    }

    private fun styledSwitch(checked: Boolean, changed: (Boolean) -> Unit) = Switch(this).apply {
        isChecked = checked
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states, intArrayOf(Color.WHITE, 0xFFD0D0D4.toInt()))
        trackTintList = ColorStateList(states, intArrayOf(0xFF2E86E6.toInt(), 0xFF4A4F63.toInt()))
        trackTintMode = android.graphics.PorterDuff.Mode.SRC_IN
        setOnCheckedChangeListener { _, on -> changed(on) }
    }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = glassDrawable(20)
        setPadding(dp(14), dp(12), dp(14), dp(14))
    }

    private fun connect(device: CrossSync.Saved) {
        toast("Connecting to ${device.name}…")
        CrossSync.connectTo(device) { ok ->
            failedDevice = if (ok) null else device
            toast(if (ok) "${device.name} connected" else "${device.name} is offline")
            updateChip()
        }
    }

    private fun updateChip() {
        val view = chip ?: return
        val enabled = prefs().getBoolean(CrossSync.PREF_ENABLED, false)
        val peers = CrossSync.peers()
        val failed = failedDevice
        when {
            !enabled -> { view.text = "Sync is off"; view.setTextColor(SECONDARY); view.background = rounded(0x33FFFFFF, 12); view.setOnClickListener(null) }
            peers.isNotEmpty() -> {
                failedDevice = null
                view.text = "●  Connected to ${peers.joinToString()}"; view.setTextColor(0xFF4CD27A.toInt()); view.background = rounded(0x3322AA55, 12)
                view.setOnClickListener(null)
            }
            failed != null -> {
                view.text = "⚠  Connection failed to ${failed.name} (${failed.ip})  ·  Tap to retry  ⟳"
                view.setTextColor(0xFFFFC857.toInt()); view.background = glassDrawable(12, 0x33FFA000, 0xFFB8860B.toInt())
                view.setOnClickListener { connect(failed) }
            }
            else -> {
                view.text = "●  ${CrossSync.status}"; view.setTextColor(0xFF6CB8FF.toInt()); view.background = rounded(0x223A82F7, 12)
                view.setOnClickListener(null)
            }
        }
    }

    override fun content() {
        val prefs = prefs()

        // master clipboard sync card
        list.addSpaced(makeCard().apply {
            val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            head.addView(label("Clipboard Sync", 20f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(styledSwitch(prefs.getBoolean(CrossSync.PREF_ENABLED, false)) {
                prefs.edit().putBoolean(CrossSync.PREF_ENABLED, it).apply()
                requestNetworkPermission()
                CrossSync.restart(this@CrossSyncActivity)
                failedDevice = null
                updateChip()
            })
            addView(head)
            chip = label("", 13f, SECONDARY).apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
            addSpaced(chip!!, 10)
            addView(View(context).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1).apply { topMargin = dp(12); bottomMargin = dp(12) })
            val toggles = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            val left = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            left.addView(icon(R.drawable.ic_cross_link, 0xFF8FA6C9.toInt(), 22))
            left.addView(label("Sync Text & Links", 14f, TEXT).apply { setPadding(dp(8), 0, dp(6), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            left.addView(styledSwitch(prefs.getBoolean(CrossSync.PREF_SYNC_TEXT, true)) { prefs.edit().putBoolean(CrossSync.PREF_SYNC_TEXT, it).apply() })
            val right = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            right.addView(icon(R.drawable.ic_cross_screenshot, 0xFF8FA6C9.toInt(), 22))
            right.addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), 0, dp(6), 0)
                addView(label("Auto-Sync Screenshots", 14f, TEXT))
                addView(label("Shares new screenshots instantly", 11f, SECONDARY))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            right.addView(styledSwitch(prefs.getBoolean(CrossScreenshots.PREF, false)) {
                prefs.edit().putBoolean(CrossScreenshots.PREF, it).apply()
                if (it && !CrossScreenshots.allowed(this@CrossSyncActivity)) {
                    if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(CrossScreenshots.permission()), 2)
                }
                else CrossScreenshots.restart(this@CrossSyncActivity)
            })
            toggles.addView(left, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
            toggles.addView(right, LinearLayout.LayoutParams(0, -2, 1.2f))
            addView(toggles)
        }, 4)
        updateChip()

        // quick actions card for clipboard history & snippets
        list.addSpaced(makeCard().apply {
            addView(label("Clipboard Tools", 16f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            val histRow = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, dp(10))
                isClickable = true
                setOnClickListener { showHistoryDialog() }
                addView(iconTile(R.drawable.ic_cross_clipboard, size = 40, round = false))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, dp(6), 0)
                    addView(label("Clipboard History", 15f, TEXT))
                    addView(label("View and re-send recent copied items", 12f, SECONDARY))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(icon(R.drawable.ic_cross_chevron, SECONDARY, 20))
            }
            addView(histRow)
            addView(View(context).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1))
            val snipRow = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(4))
                isClickable = true
                setOnClickListener { showSnippetsDialog() }
                addView(iconTile(R.drawable.ic_cross_copy, size = 40, round = false))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, dp(6), 0)
                    addView(label("Emoji, Kaomoji & Snippets", 15f, TEXT))
                    addView(label("Quick phrases, symbols and custom replies", 12f, SECONDARY))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(icon(R.drawable.ic_cross_chevron, SECONDARY, 20))
            }
            addView(snipRow)
        }, 12)
    }
}
