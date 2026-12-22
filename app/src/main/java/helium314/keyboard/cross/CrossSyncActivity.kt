// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.text.InputType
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

/** Clipboard sync tab: switches, pairing with a 6 digit code, saved devices. */
class CrossSyncActivity : CrossScreen() {
    override val heading = "Clipboard sync"
    override val tab get() = 1
    private val handler = Handler(Looper.getMainLooper())
    private var chip: TextView? = null
    private var codeBoxes: DigitBoxes? = null
    private var devicesBox: LinearLayout? = null
    private var devicesSignature = ""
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
            val signature = CrossSync.onlineIps().sorted().joinToString() + "|" + CrossSync.saved(this@CrossSyncActivity).joinToString { it.id + it.ip }
            if (signature != devicesSignature) fillDevices()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        CrossSync.onChange = { if (resumed && !isFinishing && codeBoxes?.code().isNullOrEmpty()) rebuild() }
        CrossSync.startPairing(this) { if (resumed && !isFinishing && codeBoxes?.code().isNullOrEmpty()) rebuild() }
        rebuild() // shows the new code
        handlePairingDeepLink(intent)
        handler.post(ticker)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairingDeepLink(intent)
    }

    private fun handlePairingDeepLink(intent: android.content.Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "crossclip" || data.host != "pair") return
        val pin = data.getQueryParameter("pin")?.replace(Regex("[^0-9]"), "") ?: return
        val ip = data.getQueryParameter("ip")?.trim().orEmpty()
        intent.data = null // consume once
        if (pin.length != 6) return
        if (ip.isNotEmpty()) {
            val existing = prefs().getString(CrossSync.PREF_HOSTS, "") ?: ""
            if (!existing.contains(ip)) {
                val merged = if (existing.isBlank()) ip else "$ip $existing"
                prefs().edit().putString(CrossSync.PREF_HOSTS, merged).apply()
            }
        }
        toast("Pairing via QR link…")
        requestNetworkPermission()
        CrossSync.join(this, pin) { name ->
            if (isFinishing || isDestroyed) return@join
            if (name == null) toast("Could not pair via QR code")
            else { toast("Connected with $name"); if (resumed) rebuild() }
        }
    }

    private fun showQrDialog(pin: String) {
        if (pin.length != 6) {
            toast("Wait for pairing code first")
            return
        }
        val ip = CrossSync.localAddresses().firstOrNull() ?: ""
        val link = "crossclip://pair?ip=${android.net.Uri.encode(ip)}&port=${SyncCore.PAIR_PORT}&pin=$pin&n=${android.net.Uri.encode(Build.MODEL.take(20))}"
        val bmp = QrCode.bitmap(link, dp(240))
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(18), dp(20), dp(10))
        }
        if (bmp != null) {
            box.addView(android.widget.ImageView(this).apply {
                setImageBitmap(bmp)
                adjustViewBounds = true
            }, LinearLayout.LayoutParams(dp(240), dp(240)))
        } else {
            box.addView(label("Could not generate QR code", 14f, TEXT))
        }
        box.addView(label("Scan with your phone's Camera app\nor another device to pair securely (SPAKE2).", 12f, SECONDARY).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        })
        box.addView(label("PIN: ${pin.substring(0, 3)} ${pin.substring(3)}", 15f, 0xFF4FD8FF.toInt()).apply {
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(8), 0, 0)
        })
        AlertDialog.Builder(this)
            .setTitle("QR Code Pairing")
            .setView(box)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun launchQrScanner() {
        val scanIntent = android.content.Intent("com.google.zxing.client.android.SCAN").apply {
            putExtra("SCAN_MODE", "QR_CODE_MODE")
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(scanIntent, 21)
        } catch (_: Exception) {
            toast("Scan the QR code with your Camera app to pair automatically")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 21 && resultCode == RESULT_OK) {
            val content = data?.getStringExtra("SCAN_RESULT") ?: return
            val uri = try { android.net.Uri.parse(content) } catch (_: Exception) { return }
            handlePairingDeepLink(android.content.Intent(android.content.Intent.ACTION_VIEW, uri))
        }
    }

    override fun onPause() {
        super.onPause()
        resumed = false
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
        if (requestCode == 1) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted && prefs().getBoolean(CrossSync.PREF_ENABLED, false)) CrossSync.restart(this)
            else if (!granted) toast("Local network permission is needed for sync")
        } else if (requestCode == 2) {
            if (CrossScreenshots.allowed(this)) CrossScreenshots.restart(this)
            else { prefs().edit().putBoolean(CrossScreenshots.PREF, false).apply(); toast("Photo permission is needed"); rebuild() }
        }
    }

    // ---- pieces ----

    private fun headerIcon(res: Int, action: (View) -> Unit) = icon(res, TEXT, 24).apply {
        setPadding(dp(8), dp(8), dp(8), dp(8))
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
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
        addView(headerIcon(R.drawable.ic_cross_more) { menu(it) })
    }

    private fun showHelp() {
        AlertDialog.Builder(this).setTitle("How to connect")
            .setMessage("1. Put both devices on the same WiFi or hotspot.\n" +
                    "2. On one device keep this screen open: it shows a 6 digit code.\n" +
                    "3. On the other device enter the code under \"Join Another Device\".\n\n" +
                    "After that the devices connect by themselves. Cross Keyboard must be the default keyboard on the phone. " +
                    "Things marked as private (like passwords) are never sent.")
            .setPositiveButton("OK", null).show()
    }

    private fun showTroubleshootDialog() {
        val prefs = prefs()
        val addresses = CrossSync.localAddresses()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(4))
        }
        box.addView(label("Phone IP: ${addresses.firstOrNull() ?: "none"}", 14f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
        box.addView(label(if (addresses.isEmpty()) "Not on Wi-Fi" else "On Wi-Fi", 12f, SECONDARY).apply { setPadding(0, dp(2), 0, dp(10)) })
        val hosts = EditText(this).apply {
            hint = "Other device IP (e.g. 10.132.197.41)"
            setText(prefs.getString(CrossSync.PREF_HOSTS, "") ?: "")
            textSize = 14f
            setTextColor(TEXT); setHintTextColor(SECONDARY)
            inputType = InputType.TYPE_CLASS_TEXT
            background = glassDrawable(12, 0x22000000, 0x44FFFFFF)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        box.addView(hosts, LinearLayout.LayoutParams(-1, -2))
        val pinInput = EditText(this).apply {
            hint = "6-digit code (optional, to pair a new device)"
            textSize = 14f
            setTextColor(TEXT); setHintTextColor(SECONDARY)
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(6))
            background = glassDrawable(12, 0x22000000, 0x44FFFFFF)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        box.addView(pinInput, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        box.addView(label("Already paired? Tap Connect. New device? Enter its IP + 6-digit code and tap Pair via IP.", 12f, SECONDARY).apply {
            setPadding(0, dp(10), 0, 0)
        })
        AlertDialog.Builder(this)
            .setTitle("Troubleshoot / Connect via IP")
            .setView(box)
            .setPositiveButton("Connect") { _, _ ->
                val text = hosts.text.toString().trim()
                val pinCode = pinInput.text.toString().replace(Regex("[^0-9]"), "")
                prefs.edit().putString(CrossSync.PREF_HOSTS, text).putBoolean(CrossSync.PREF_ENABLED, true).apply()
                if (pinCode.length == 6) {
                    toast("Pairing via IP…")
                    requestNetworkPermission()
                    CrossSync.join(this@CrossSyncActivity, pinCode) { name ->
                        if (isFinishing || isDestroyed) return@join
                        if (name == null) toast("Could not pair via IP — check IP, code & WiFi")
                        else { toast("Connected with $name"); if (resumed) rebuild() }
                    }
                    return@setPositiveButton
                }
                CrossSync.restart(this@CrossSyncActivity)
                toast("Saved, looking for the device…")
                text.split(Regex("[\\s,]+")).filter { it.isNotEmpty() }.forEach { ip ->
                    handler.postDelayed({ if (!isFinishing) connect(CrossSync.Saved("manual:$ip", ip, ip)) }, 1800)
                }
            }
            .setNeutralButton("Pair via IP") { _, _ ->
                val text = hosts.text.toString().trim()
                val pinCode = pinInput.text.toString().replace(Regex("[^0-9]"), "")
                if (text.isEmpty() || pinCode.length != 6) {
                    toast("Enter both IP address and 6-digit code")
                    return@setNeutralButton
                }
                prefs.edit().putString(CrossSync.PREF_HOSTS, text).putBoolean(CrossSync.PREF_ENABLED, true).apply()
                toast("Pairing via IP…")
                requestNetworkPermission()
                CrossSync.join(this@CrossSyncActivity, pinCode) { name ->
                    if (isFinishing || isDestroyed) return@join
                    if (name == null) toast("Could not pair via IP — check IP, code & WiFi")
                    else { toast("Connected with $name"); if (resumed) rebuild() }
                }
            }
            .setNegativeButton("Close", null)
            .show()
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

    private fun menu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 3, 0, "Troubleshoot / Connect via IP")
            menu.add(0, 4, 1, "Clipboard History")
            menu.add(0, 5, 2, "Emoji / Kaomoji / Snippets")
            menu.add(0, 6, 3, "Diagnostics & Backup")
            menu.add(0, 1, 4, "New pairing code")
            menu.add(0, 2, 5, "Forget all devices")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    3 -> showTroubleshootDialog()
                    4 -> showHistoryDialog()
                    5 -> showSnippetsDialog()
                    6 -> startActivity(android.content.Intent(this@CrossSyncActivity, CrossDiagnosticsActivity::class.java))
                    1 -> { CrossSync.startPairing(this@CrossSyncActivity) { if (resumed && !isFinishing) rebuild() }; rebuild() }
                    2 -> AlertDialog.Builder(this@CrossSyncActivity).setTitle("Forget all saved devices?")
                        .setPositiveButton("Forget") { _, _ ->
                            CrossSync.saved(this@CrossSyncActivity).forEach { d -> CrossSync.forget(this@CrossSyncActivity, d) }
                            rebuild()
                        }.setNegativeButton("Cancel", null).show()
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

    private fun smallButton(text: String, iconRes: Int? = null, textSizeSp: Float = 13f, padH: Int = 8, action: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        setPadding(dp(padH), dp(8), dp(padH), dp(8))
        background = glassDrawable(12, 0x33FFFFFF, 0x44FFFFFF)
        isClickable = true
        setOnClickListener { action() }
        addView(label(text, textSizeSp, TEXT).apply { maxLines = 1; isSingleLine = true })
        if (iconRes != null) addView(icon(iconRes, TEXT, 14).apply { (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(4) })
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

    private fun connect(device: CrossSync.Saved) {
        toast("Connecting to ${device.name}…")
        CrossSync.connectTo(device) { ok ->
            failedDevice = if (ok) null else device
            toast(if (ok) "${device.name} connected" else "${device.name} is offline")
            updateChip(); fillDevices()
        }
    }

    private fun looksLikePhone(name: String) = Regex("^(SM-|Pixel|Galaxy|Redmi|POCO|CPH|RMX|moto|OnePlus|vivo|TECNO|Infinix)", RegexOption.IGNORE_CASE).containsMatchIn(name) ||
            Regex("^[A-Z]{1,3}\\d{2,}").containsMatchIn(name)

    private fun showDeviceMenu(anchor: View, device: CrossSync.Saved, isOn: Boolean) {
        val autoSave = CrossSync.isAutoSave(this, device.id, device.ip)
        val isDefault = CrossSync.defaultDeviceId(this) == device.id
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glassDrawable(14, 0xFF101D3B.toInt(), 0xFF2D5190.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val popup = android.widget.PopupWindow(container, dp(200), android.view.ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            elevation = dp(8).toFloat()
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
        }
        fun addActionRow(text: String, textColor: Int, onClick: () -> Unit) {
            container.addView(label(text, 13.5f, textColor).apply {
                setPadding(dp(4), dp(8), dp(4), dp(8))
                isClickable = true
                setOnClickListener { popup.dismiss(); onClick() }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        fun addToggleRow(text: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
            val r = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(4), dp(2), dp(4))
            }
            r.addView(label(text, 13f, TEXT), LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(styledSwitch(checked) { onToggle(it) })
            container.addView(r, LinearLayout.LayoutParams(-1, -2))
        }
        fun addDivider() {
            container.addView(View(this).apply { setBackgroundColor(0x28FFFFFF) }, LinearLayout.LayoutParams(-1, 1))
        }

        addActionRow(if (isOn) "Disconnect" else "Connect", 0xFF5EB8FF.toInt()) {
            if (isOn) { CrossSync.disconnect(device); toast("${device.name} disconnected"); fillDevices() }
            else connect(device)
        }
        addDivider()
        addToggleRow("Set default", isDefault) { on ->
            CrossSync.setDefaultDevice(this, if (on) device.id else "")
            toast(if (on) "${device.name} set as default" else "Default device cleared")
            fillDevices()
        }
        addDivider()
        addToggleRow("Auto-save", autoSave) { on ->
            CrossSync.setAutoSave(this, device, on)
            fillDevices()
        }
        addDivider()
        addActionRow("Forget", 0xFFFF6B6B.toInt()) {
            AlertDialog.Builder(this).setTitle("Forget ${device.name}?")
                .setMessage("This device will be disconnected on both sides until re-paired.")
                .setPositiveButton("Forget") { _, _ -> CrossSync.forget(this, device); rebuild() }
                .setNegativeButton("Cancel", null).show()
        }
        container.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val xOff = anchor.width - container.measuredWidth
        val yOff = -(anchor.height + container.measuredHeight - dp(6))
        popup.showAsDropDown(anchor, xOff, yOff)
    }

    private fun fillDevices() {
        val box = devicesBox ?: return
        val devices = CrossSync.saved(this)
        val online = CrossSync.onlineIps()
        val defId = CrossSync.defaultDeviceId(this)
        devicesSignature = online.sorted().joinToString() + "|" + defId + "|" + devices.joinToString { it.id + it.ip }
        box.removeAllViews()
        if (devices.isEmpty()) box.addView(label("Devices you connect with appear here.", 13f, SECONDARY).apply { setPadding(0, dp(8), 0, 0) })
        devices.forEachIndexed { index, device ->
            val isOn = device.ip in online
            val isDefault = defId.isNotEmpty() && defId == device.id
            val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, dp(10)) }
            line.addView(iconTile(if (looksLikePhone(device.name)) R.drawable.ic_cross_phone else R.drawable.ic_cross_laptop, size = 46))
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(6), 0) }
            info.addView(label(device.name, 16f, TEXT).apply { setTypeface(typeface, Typeface.BOLD); maxLines = 1 })
            val sub = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            sub.addView(label("${device.ip}  ·  ", 11.5f, SECONDARY).apply { maxLines = 1; isSingleLine = true })
            sub.addView((if (isOn) pill("Online", 0xFF4CD27A.toInt(), 0x3322AA55, 11f) else pill("Offline", 0xFFFF6B6B.toInt(), 0x33B00020, 11f)).apply {
                maxLines = 1; isSingleLine = true
            })
            if (isDefault) {
                sub.addView(pill("★ Default", 0xFF5EB8FF.toInt(), 0x223A82F7, 10.5f).apply {
                    maxLines = 1; isSingleLine = true
                }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) })
            }
            info.addView(sub)
            line.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
            val moreBtn = icon(R.drawable.ic_cross_more, SECONDARY, 24).apply {
                setPadding(dp(10), dp(8), dp(6), dp(8))
                isClickable = true
                setOnClickListener { anchor -> showDeviceMenu(anchor, device, isOn) }
            }
            line.addView(moreBtn)
            if (index > 0) box.addView(View(this).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1))
            box.addView(line)
        }
        (box.parent as? LinearLayout)?.let { parent ->
            (parent.getChildAt(0) as? LinearLayout)?.let { head -> (head.getChildAt(0) as? TextView)?.text = "Saved Devices (${devices.size})" }
        }
    }

    // ---- screen ----

    override fun content() {
        val prefs = prefs()
        codeBoxes = null

        // master card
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

        // pairing: code on this device, code from the other one
        val sideBySide = resources.configuration.screenWidthDp >= 400
        val pairCard = makeCard().apply {
            val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            head.addView(label("Your Pairing Code", 16f, 0xFF4FD8FF.toInt()).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(icon(R.drawable.ic_cross_link, 0xFF4FD8FF.toInt(), 20))
            addView(head)
            val pin = CrossSync.pin
            val shown = if (pin.length == 6) pin.substring(0, 3) + "  " + pin.substring(3) else "······"
            addSpaced(label(shown, 30f, 0xFF4FD8FF.toInt()).apply {
                gravity = Gravity.CENTER; typeface = Typeface.MONOSPACE
                setPadding(0, dp(12), 0, dp(12))
                background = glassDrawable(14, 0x22406CFF, 0xFF3A82F7.toInt())
            }, 10)
            val buttons = LinearLayout(context)
            buttons.addView(smallButton("New code", R.drawable.ic_cross_refresh, textSizeSp = 11.5f, padH = 5) {
                CrossSync.startPairing(this@CrossSyncActivity) { if (resumed && !isFinishing) rebuild() }; rebuild()
            }, LinearLayout.LayoutParams(0, -2, 1.35f).apply { rightMargin = dp(4) })
            buttons.addView(smallButton("Copy", R.drawable.ic_cross_copy, textSizeSp = 11.5f, padH = 5) {
                if (pin.isEmpty()) return@smallButton
                CrossSync.ignoreNextClipboardChange()
                val clip = ClipData.newPlainText("Cross pairing code", pin)
                if (Build.VERSION.SDK_INT >= 24) clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
                toast("Code copied")
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4) })
            addSpaced(buttons, 10)
            addSpaced(smallButton("Show QR code", textSizeSp = 11.5f, padH = 8) { showQrDialog(pin) }, 6)
            addSpaced(label("Enter this code or scan QR to link securely (SPAKE2). Works only while open.", 11.5f, SECONDARY), 8)
        }
        val joinCard = makeCard().apply {
            val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            head.addView(label("Join Another Device", 16f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(icon(R.drawable.ic_cross_link, SECONDARY, 20))
            addView(head)
            addSpaced(label("6-digit code of the other device", 12f, SECONDARY), 8)
            val boxes = DigitBoxes(context)
            codeBoxes = boxes
            addSpaced(boxes, 12)
            addSpaced(fancyButton("Join Device  →") {
                val entered = boxes.code()
                if (entered.length != 6) toast("Enter the 6 digit code")
                else {
                    toast("Looking for the device…")
                    requestNetworkPermission()
                    CrossSync.join(this@CrossSyncActivity, entered) { name ->
                        if (isFinishing || isDestroyed) return@join
                        if (name == null) toast("No device found with this code")
                        else { toast("Connected with $name"); boxes.clear(); if (resumed) rebuild() }
                    }
                }
            }, 16)
            addSpaced(smallButton("Scan QR code", textSizeSp = 11.5f, padH = 8) { launchQrScanner() }, 8)
        }
        if (sideBySide) {
            list.addSpaced(LinearLayout(this).apply {
                addView(pairCard, LinearLayout.LayoutParams(0, -1, 1f).apply { rightMargin = dp(6) })
                addView(joinCard, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = dp(6) })
            }, 14)
        } else {
            list.addSpaced(pairCard, 14)
            list.addSpaced(joinCard, 12)
        }

        // saved devices
        val saved = makeCard()
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(label("Saved Devices (${CrossSync.saved(this).size})", 17f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
        saved.addView(head)
        devicesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        saved.addSpaced(devicesBox!!, 4)
        list.addSpaced(saved, 14)
        fillDevices()
    }
}
