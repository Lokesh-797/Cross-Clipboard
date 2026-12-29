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

/** Devices tab: pairing (6-digit code + QR + join) and saved devices. */
class CrossDevicesActivity : CrossScreen() {
    override val heading = "Devices"
    override val tab get() = 1
    private val handler = Handler(Looper.getMainLooper())
    private var codeBoxes: DigitBoxes? = null
    private var devicesBox: LinearLayout? = null
    private var devicesSignature = ""
    private var joinGen = 0
    private var qrDialog: AlertDialog? = null
    private var resumed = false

    private val ticker = object : Runnable {
        override fun run() {
            val signature = CrossSync.onlineIps().sorted().joinToString() + "|" + CrossSync.defaultDeviceId(this@CrossDevicesActivity) + "|" + CrossSync.saved(this@CrossDevicesActivity).joinToString { it.id + it.ip }
            if (signature != devicesSignature) fillDevices()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        CrossSync.onChange = {
            if (resumed && !isFinishing) {
                qrDialog?.dismiss()
                qrDialog = null
                if (codeBoxes?.code().isNullOrEmpty()) rebuild()
            }
        }
        CrossSync.startPairing(this) { if (resumed && !isFinishing && codeBoxes?.code().isNullOrEmpty()) rebuild() }
        rebuild()
        handlePairingDeepLink(intent)
        handler.post(ticker)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairingDeepLink(intent)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        CrossSync.onChange = null
        CrossSync.stopPairing() // pairing mode stays active only while Devices screen is open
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
        }
    }

    private fun handlePairingDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "crossclip" || data.host != "pair") return
        val pin = data.getQueryParameter("pin")?.replace(Regex("[^0-9]"), "") ?: return
        val ip = data.getQueryParameter("ip")?.trim().orEmpty()
        intent.data = null
        if (pin.length != 6) return
        if (ip.isNotEmpty()) {
            val existing = prefs().getString(CrossSync.PREF_HOSTS, "") ?: ""
            if (!existing.contains(ip)) {
                val merged = if (existing.isBlank()) ip else "$ip $existing"
                prefs().edit().putString(CrossSync.PREF_HOSTS, merged).apply()
            }
        }
        if (ip.isNotEmpty() && ip in CrossSync.onlineIps() && CrossSync.saved(this).any { it.ip == ip }) {
            toast("Device already connected")
            return
        }
        val wasOnline = CrossSync.onlineIps()
        toast("Pairing via QR link…")
        requestNetworkPermission()
        CrossSync.join(this, pin) { name ->
            if (isFinishing || isDestroyed) return@join
            if (name == null) toast("Connection failed — check that both devices are on the same WiFi")
            else {
                val already = ip.isNotEmpty() && ip in wasOnline
                toast(if (already) "Device already connected" else "Connected with $name")
                if (resumed) rebuild()
            }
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
            gravity = Gravity.CENTER
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(8), 0, 0)
        }, LinearLayout.LayoutParams(-1, -2))
        qrDialog?.dismiss()
        qrDialog = AlertDialog.Builder(this)
            .setTitle("QR Code Pairing")
            .setView(box)
            .setPositiveButton("Close", null)
            .setOnDismissListener { qrDialog = null }
            .show().also { it.centreLoneButton() }
    }

    private fun launchQrScanner() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, CrossScanActivity::class.java), 21)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 21 && resultCode == RESULT_OK) {
            val content = data?.getStringExtra("SCAN_RESULT") ?: return
            val uri = try { android.net.Uri.parse(content) } catch (_: Exception) { return }
            if (uri.scheme != "crossclip" || uri.host != "pair" || uri.getQueryParameter("pin")?.count { it.isDigit() } != 6) {
                toast("Connection failed: not a Cross Clipboard QR code")
                return
            }
            setIntent(Intent(Intent.ACTION_VIEW, uri)) // onResume, which follows, pairs with it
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
        addView(label("Devices", 26f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(headerIcon(R.drawable.ic_cross_refresh) {
            CrossSync.restart(this@CrossDevicesActivity); toast("Searching for devices…")
        })
        addView(headerIcon(R.drawable.ic_cross_help) { showHelp() })
        addView(headerIcon(R.drawable.ic_cross_more, 26) { menu(it) })
    }

    private fun showHelp() {
        AlertDialog.Builder(this).setTitle("How to pair")
            .setMessage("1. Put both devices on the same WiFi or hotspot.\n" +
                    "2. On one device keep this Devices screen open: it shows a 6 digit code.\n" +
                    "3. On the other device enter the code under \"Join Another Device\" or scan the QR code.\n\n" +
                    "Pairing only works while this screen is open. Already paired devices connect automatically in the background.")
            .setPositiveButton("OK", null).show().centreLoneButton()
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
            hint = "Optional 6-digit code (to pair directly via IP)"
            textSize = 14f
            setTextColor(TEXT); setHintTextColor(SECONDARY)
            inputType = InputType.TYPE_CLASS_NUMBER
            background = glassDrawable(12, 0x22000000, 0x44FFFFFF)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        box.addView(pinInput, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        box.addView(label(
            "Enter the PC's IP above.\n• Already paired: tap Connect.\n• Not paired yet: also enter its 6-digit code and tap Pair via IP.",
            12f, SECONDARY
        ).apply { setPadding(0, dp(8), 0, 0) })
        AlertDialog.Builder(this)
            .setTitle("Troubleshoot / Connect via IP")
            .setView(box)
            .setPositiveButton("Connect") { _, _ ->
                val text = hosts.text.toString().trim()
                prefs.edit().putString(CrossSync.PREF_HOSTS, text).putBoolean(CrossSync.PREF_ENABLED, true).apply()
                requestNetworkPermission()
                CrossSync.restart(this@CrossDevicesActivity)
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
                CrossSync.join(this@CrossDevicesActivity, pinCode) { name ->
                    if (isFinishing || isDestroyed) return@join
                    if (name == null) toast("Could not pair via IP — check IP, code & WiFi")
                    else { toast("Connected with $name"); if (resumed) rebuild() }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    /** Pairing-related actions only (clipboard actions live on Settings tab). */
    private fun menu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Troubleshoot / Connect via IP")
            menu.add(0, 2, 1, "Forget all devices")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> showTroubleshootDialog()
                    2 -> AlertDialog.Builder(this@CrossDevicesActivity).setTitle("Forget all saved devices?")
                        .setPositiveButton("Forget") { _, _ ->
                            CrossSync.saved(this@CrossDevicesActivity).forEach { d -> CrossSync.forget(this@CrossDevicesActivity, d) }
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

    private fun connect(device: CrossSync.Saved) {
        toast("Connecting to ${device.name}…")
        CrossSync.connectTo(device) { ok ->
            toast(if (ok) "${device.name} connected" else "${device.name} is offline")
            fillDevices()
        }
    }

    private fun looksLikePhone(name: String) = Regex("^(SM-|Pixel|Galaxy|Redmi|POCO|CPH|RMX|moto|OnePlus|vivo|TECNO|Infinix)", RegexOption.IGNORE_CASE).containsMatchIn(name) ||
            Regex("^[A-Z]{1,3}\\d{2,}").containsMatchIn(name)

    private fun showDeviceMenu(anchor: View, device: CrossSync.Saved, isOn: Boolean) {
        val autoSave = CrossSync.isAutoSave(this, device.id, device.ip)
        val clipSync = CrossSync.isClipSyncEnabled(this, device.id, device.ip)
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
        addToggleRow("Clipboard sync", clipSync) { on ->
            if (on && !CrossSync.isKeyboardReady(this@CrossDevicesActivity)) {
                promptKeyboardSetup("Clipboard sync")
            }
            CrossSync.setClipSyncEnabled(this, device, on)
            toast(if (on) "Clipboard sync on for ${device.name}" else "Clipboard sync off for ${device.name}")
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
            val moreBtn = icon(R.drawable.ic_cross_more, SECONDARY, 36).apply {
                setPadding(dp(8), dp(8), dp(4), dp(8))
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

    override fun content() {
        codeBoxes = null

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
                CrossSync.startPairing(this@CrossDevicesActivity) { if (resumed && !isFinishing) rebuild() }; rebuild()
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
            val qrTile = android.widget.FrameLayout(context).apply {
                background = glassDrawable(14, 0xFF0A1633.toInt(), 0xFF2D5190.toInt())
                isClickable = true
                setOnClickListener { showQrDialog(pin) }
                val dummyBmp = QrCode.bitmap("crossclip://preview/$pin", dp(160))
                if (dummyBmp != null) {
                    addView(android.widget.ImageView(context).apply {
                        setImageBitmap(dummyBmp)
                        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                        setPadding(dp(8), dp(8), dp(8), dp(8))
                        alpha = 0.24f
                    }, android.widget.FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
                }
                addView(label("Show QR", 14f, TEXT).apply {
                    setTypeface(typeface, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setBackgroundColor(0x44081228)
                }, android.widget.FrameLayout.LayoutParams(-1, -1))
            }
            addView(qrTile, LinearLayout.LayoutParams(-1, dp(122)).apply { topMargin = dp(10) })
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
                    val wasOnlineNames = CrossSync.peers().toSet()
                    val gen = ++joinGen
                    val done = java.util.concurrent.atomic.AtomicBoolean(false)
                    toast("Looking for the device…")
                    requestNetworkPermission()
                    handler.postDelayed({
                        if (gen == joinGen && done.compareAndSet(false, true) && !isFinishing && !isDestroyed) {
                            boxes.clear()
                            toast("Pairing timed out — no device responded. Check code & WiFi.")
                        }
                    }, 5000)
                    CrossSync.join(this@CrossDevicesActivity, entered) { name ->
                        if (gen != joinGen || !done.compareAndSet(false, true) || isFinishing || isDestroyed) return@join
                        if (name == null) {
                            boxes.clear()
                            toast("No device found with this code")
                        } else {
                            toast(if (name in wasOnlineNames) "Device already connected" else "Connected with $name")
                            boxes.clear()
                            if (resumed) rebuild()
                        }
                    }
                }
            }, 16)
            val scan = smallButton("Scan QR code", textSizeSp = 11.5f, padH = 8) { launchQrScanner() }.apply {
                orientation = LinearLayout.VERTICAL
                addView(icon(R.drawable.ic_cross_camera, TEXT, 24).apply { (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(4) }, 0)
            }
            // side by side: take the rest of the card, so the box ends level with the QR tile of the pairing card
            addView(scan, LinearLayout.LayoutParams(-1, if (sideBySide) 0 else -2, if (sideBySide) 1f else 0f).apply { topMargin = dp(8) })
        }
        if (sideBySide) {
            list.addSpaced(LinearLayout(this).apply {
                addView(pairCard, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
                addView(joinCard, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = dp(6) }) // same height as the pairing card
            }, 14)
        } else {
            list.addSpaced(pairCard, 14)
            list.addSpaced(joinCard, 12)
        }

        val saved = makeCard()
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(label("Saved Devices (${CrossSync.saved(this).size})", 17f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
        saved.addView(head)
        devicesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        saved.addSpaced(devicesBox!!, 4)
        list.addSpaced(saved, 14)
        fillRemaining(saved)
        fillDevices()
    }
}
