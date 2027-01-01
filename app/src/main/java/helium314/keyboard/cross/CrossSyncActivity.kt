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
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs

/** Settings tab (4th): collapsible Clipboard Sync, collapsible Clipboard Tools, Keep in recents, Diagnostics & Backup. */
class CrossSyncActivity : CrossScreen() {
    override val heading = "Settings"
    override val tab get() = 3
    private val handler = Handler(Looper.getMainLooper())
    private var chip: TextView? = null
    private var syncSubBox: LinearLayout? = null
    private var toolsSubBox: LinearLayout? = null
    private var syncChevron: android.widget.ImageView? = null
    private var toolsChevron: android.widget.ImageView? = null
    private var syncExpanded = false
    private var toolsExpanded = false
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
            .showGlass()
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
        CrossBankMode.sync(this) // brings the watcher back after the system stopped it
        resumed = true
        CrossSync.onChange = { if (resumed && !isFinishing) updateChip() }
        refreshOnReturn()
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

    override fun tabHeader(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(10), 0, dp(8))
        addView(label("Settings", 26f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun copyAndMaybeSend(labelName: String, text: String) {
        CrossSync.ignoreNextClipboardChange()
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText(labelName, text))
        val syncOn = prefs().getBoolean(CrossSync.PREF_ENABLED, false)
        if (syncOn) {
            CrossSync.sendTextNow(text)
            toast("Copied & sent")
        } else {
            toast("Clipboard sync is off — copied locally only")
        }
    }

    private fun showHistoryDialog() {
        CrossSync.ensureHistoryLoaded(this)
        val items = CrossSync.clipHistory.toList()
        if (items.isEmpty()) {
            AlertDialog.Builder(this).setTitle("Clipboard History")
                .setMessage("No synced clipboard items yet.")
                .setPositiveButton("Close", null).showGlass()
            return
        }
        val labels = items.map { e ->
            val preview = e.text.replace('\n', ' ').take(48)
            "$preview\n(${e.from})"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Clipboard History (${items.size})")
            .setItems(labels) { _, which ->
                copyAndMaybeSend("Cross Clipboard", items[which].text)
            }
            .setNeutralButton("Clear all") { _, _ ->
                CrossSync.clearClipHistory(this)
                toast("Clipboard history cleared")
            }
            .setNegativeButton("Close", null)
            .showGlass()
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
            .showGlass()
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
                copyAndMaybeSend("Cross Snippet", combined[which])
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
                    .showGlass()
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
                    .showGlass()
                true
            }
        }
        snippetDialog.show()
        snippetDialog.dressUp()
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
        background = glassDrawable(20, bordered = false)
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
        val syncOn = prefs.getBoolean(CrossSync.PREF_ENABLED, false)

        // 1. Clipboard Sync card (tapping the "Clipboard Sync" label expands/collapses sub-toggles when ON)
        list.addSpaced(makeCard().apply {
            val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            val titleArea = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                addView(label("Clipboard Sync", 19f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
                val chev = icon(R.drawable.ic_cross_chevron, SECONDARY, 20).apply {
                    rotation = if (syncOn && syncExpanded) -90f else 90f
                }
                syncChevron = chev
                addView(chev, LinearLayout.LayoutParams(dp(20), dp(20)).apply { leftMargin = dp(8) })
                setOnClickListener {
                    if (!prefs.getBoolean(CrossSync.PREF_ENABLED, false)) {
                        toast("Turn on Clipboard Sync first")
                        return@setOnClickListener
                    }
                    syncExpanded = !syncExpanded
                    syncSubBox?.visibility = if (syncExpanded) View.VISIBLE else View.GONE
                    syncChevron?.rotation = if (syncExpanded) -90f else 90f
                }
            }
            head.addView(titleArea, LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(styledSwitch(syncOn) { on ->
                if (on && !CrossSync.isKeyboardReady(this@CrossSyncActivity)) {
                    promptKeyboardSetup("Clipboard Sync")
                }
                prefs.edit().putBoolean(CrossSync.PREF_ENABLED, on).apply()
                requestNetworkPermission()
                CrossSync.restart(this@CrossSyncActivity)
                failedDevice = null
                if (!on) {
                    syncExpanded = false
                    syncSubBox?.visibility = View.GONE
                    syncChevron?.rotation = 90f
                }
                updateChip()
            })
            addView(head)
            chip = label("", 13f, SECONDARY).apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
            addSpaced(chip!!, 10)

            val subBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = if (syncOn && syncExpanded) View.VISIBLE else View.GONE
                addView(View(context).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1).apply { topMargin = dp(12); bottomMargin = dp(12) })
                val row1 = LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(4), 0, dp(8))
                    addView(icon(R.drawable.ic_cross_link, 0xFF8FA6C9.toInt(), 22))
                    addView(label("Sync Text & Links", 15f, TEXT).apply { setPadding(dp(10), 0, dp(6), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(styledSwitch(prefs.getBoolean(CrossSync.PREF_SYNC_TEXT, true)) { prefs.edit().putBoolean(CrossSync.PREF_SYNC_TEXT, it).apply() })
                }
                addView(row1)
                val row2 = LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(4), 0, dp(2))
                    addView(icon(R.drawable.ic_cross_screenshot, 0xFF8FA6C9.toInt(), 22))
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(10), 0, dp(6), 0)
                        addView(label("Auto-Sync Screenshots", 15f, TEXT))
                        addView(label("Shares new screenshots instantly", 12f, SECONDARY))
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(styledSwitch(prefs.getBoolean(CrossScreenshots.PREF, false)) {
                        prefs.edit().putBoolean(CrossScreenshots.PREF, it).apply()
                        if (it && !CrossScreenshots.allowed(this@CrossSyncActivity)) {
                            if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(CrossScreenshots.permission()), 2)
                        }
                        else CrossScreenshots.restart(this@CrossSyncActivity)
                    })
                }
                addView(row2)
            }
            syncSubBox = subBox
            addView(subBox)
        }, 4)
        updateChip()

        // 2. Clipboard Tools card (tap to expand/collapse; does NOT send when Clipboard Sync is OFF)
        list.addSpaced(makeCard().apply {
            val head = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setPadding(0, dp(2), 0, dp(2))
                addView(label("Clipboard Tools", 18f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
                val chev = icon(R.drawable.ic_cross_chevron, SECONDARY, 20).apply {
                    rotation = if (toolsExpanded) -90f else 90f
                }
                toolsChevron = chev
                addView(chev, LinearLayout.LayoutParams(dp(20), dp(20)))
                setOnClickListener {
                    toolsExpanded = !toolsExpanded
                    toolsSubBox?.visibility = if (toolsExpanded) View.VISIBLE else View.GONE
                    toolsChevron?.rotation = if (toolsExpanded) -90f else 90f
                }
            }
            addView(head)
            val tSub = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = if (toolsExpanded) View.VISIBLE else View.GONE
                addView(View(context).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1).apply { topMargin = dp(10); bottomMargin = dp(4) })
                val histRow = LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(10), 0, dp(10))
                    isClickable = true
                    setOnClickListener { showHistoryDialog() }
                    addView(iconTile(R.drawable.ic_cross_clipboard, size = 40, round = false, bordered = false))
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
                    setPadding(0, dp(10), 0, dp(2))
                    isClickable = true
                    setOnClickListener { showSnippetsDialog() }
                    addView(iconTile(R.drawable.ic_cross_copy, size = 40, round = false, bordered = false))
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(12), 0, dp(6), 0)
                        addView(label("Emoji, Kaomoji & Snippets", 15f, TEXT))
                        addView(label("Quick phrases, symbols and custom replies", 12f, SECONDARY))
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(icon(R.drawable.ic_cross_chevron, SECONDARY, 20))
                }
                addView(snipRow)
            }
            toolsSubBox = tSub
            addView(tSub)
        }, 12)

        // 3. Keyboard Settings (moved from bottom navigation bar)
        list.addSpaced(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = glassDrawable(20, bordered = false)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            setOnClickListener {
                if (!CrossSync.isKeyboardReady(this@CrossSyncActivity)) {
                    promptKeyboardSetup("Keyboard Settings")
                    return@setOnClickListener
                }
                startActivity(Intent(this@CrossSyncActivity, CrossKeyboardSettingsActivity::class.java))
            }
            addView(iconTile(R.drawable.ic_cross_keyboard, size = 42, round = false, bordered = false))
            val txt = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(6), 0) }
            txt.addView(label("Keyboard Settings", 17f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            txt.addView(label("Editor, languages, appearance & typing", 12.5f, SECONDARY))
            addView(txt, LinearLayout.LayoutParams(0, -2, 1f))
            addView(icon(R.drawable.ic_cross_chevron, SECONDARY, 22))
        }, 12)

        // Auto Banking mode: the keyboard steps aside for banking apps
        list.addSpaced(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = glassDrawable(20, bordered = false)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            setOnClickListener { startActivity(Intent(this@CrossSyncActivity, CrossBankActivity::class.java)) }
            addView(iconTile(R.drawable.ic_cross_keyboard, size = 42, round = false, bordered = false))
            val txt = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(6), 0) }
            txt.addView(label("Auto Banking mode", 17f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            txt.addView(label("Switch the keyboard off while banking apps are open", 12.5f, SECONDARY))
            addView(txt, LinearLayout.LayoutParams(0, -2, 1f))
            addView(icon(R.drawable.ic_cross_chevron, SECONDARY, 22))
        }, 12)

        // 4. Merged Preferences card (Keep in recents, Remote notifications, Remote keys vibration)
        list.addSpaced(makeCard().apply {
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, dp(10))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label("Keep in recents", 16.5f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
                    addView(label("Show Cross Clipboard in recent apps list", 12.5f, SECONDARY))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(styledSwitch(prefs.getBoolean(CrossSync.PREF_KEEP_IN_RECENTS, true)) { keep ->
                    prefs.edit().putBoolean(CrossSync.PREF_KEEP_IN_RECENTS, keep).apply()
                    applyRecentsPreference()
                })
            })
            addView(View(context).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label("Remote notifications", 16.5f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
                    addView(label("Notify the connected device when a remote tool or shortcut opens", 12.5f, SECONDARY))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(styledSwitch(prefs.getBoolean(CrossRemoteLink.PREF_NOTIFY, true)) { on ->
                    prefs.edit().putBoolean(CrossRemoteLink.PREF_NOTIFY, on).apply()
                })
            })
            addView(View(context).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, dp(2))
                val key = CrossVibration.PREF
                var ms = prefs.getInt(key, CrossVibration.DEFAULT)
                fun shown() = "Keyboard and shortcut keys · " + if (ms == 0) "Off" else "$ms ms"
                val value = label(shown(), 12.5f, SECONDARY)
                addView(label("Remote keys vibration duration", 16.5f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
                addView(value)
                addView(android.widget.SeekBar(context).apply {
                    max = 100
                    progress = ms
                    setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(bar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                            ms = progress
                            value.text = shown()
                        }
                        override fun onStartTrackingTouch(bar: android.widget.SeekBar?) {}
                        override fun onStopTrackingTouch(bar: android.widget.SeekBar?) {
                            prefs.edit().putInt(key, ms).apply()
                        }
                    })
                })
            })
        }, 12)

        // 5. Merged System & Info card (Diagnostics, Backup & Restore, About)
        list.addSpaced(makeCard().apply {
            setPadding(dp(14), dp(4), dp(14), dp(4))
            val entries = listOf(
                Triple("Diagnostics", "Network status, keys & sync report", R.drawable.ic_cross_settings to CrossDiagnosticsActivity::class.java),
                Triple("Backup & Restore", "Save or restore full app & keyboard settings", R.drawable.ic_cross_folder to CrossBackupActivity::class.java),
                Triple("About", "Version, privacy and source code", R.drawable.ic_settings_about to CrossAboutActivity::class.java)
            )
            entries.forEachIndexed { idx, (title, summary, iconAndTarget) ->
                if (idx > 0) addView(View(context).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1).apply { leftMargin = dp(56) })
                addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(10), 0, dp(10))
                    isClickable = true
                    setOnClickListener { startActivity(Intent(this@CrossSyncActivity, iconAndTarget.second)) }
                    addView(iconTile(iconAndTarget.first, size = 42, round = false, bordered = false))
                    val txt = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(6), 0) }
                    txt.addView(label(title, 17f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
                    txt.addView(label(summary, 12.5f, SECONDARY))
                    addView(txt, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(icon(R.drawable.ic_cross_chevron, SECONDARY, 22))
                })
            }
        }, 12)
    }
}
