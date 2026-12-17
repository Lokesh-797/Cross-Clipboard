// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.createPrefKeyForBooleanSettings
import helium314.keyboard.latin.utils.prefs
import kotlin.math.roundToInt

/** Clipboard sync and keyboard customisation. Plain views to keep it small. */
class CrossSettingsActivity : Activity() {
    private lateinit var list: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var statusView: TextView? = null
    private val ticker = object : Runnable {
        override fun run() {
            val peers = CrossSync.peers()
            statusView?.text = "Status: ${CrossSync.status}\nConnected: ${if (peers.isEmpty()) "none" else peers.joinToString()}"
            handler.postDelayed(this, 1000)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar)
        CrossPrefs.load(this)
        CrossPrefs.loadLearned(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(32)) }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(list) })
        build()
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
        KeyboardSwitcher.getInstance().setThemeNeedsReload()
    }

    private fun build() {
        list.removeAllViews()
        syncSection()
        sizeSection()
        colorSection()
        symbolSection()
        memorySection()
    }

    private fun title(text: String) = list.addView(TextView(this).apply {
        this.text = text; textSize = 20f; setPadding(0, dp(24), 0, dp(8))
    })

    private fun note(text: String) = TextView(this).apply { this.text = text; textSize = 14f; alpha = 0.75f }.also { list.addView(it) }

    private fun button(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; setOnClickListener { action() }
    }.also { list.addView(it) }

    private fun field(hint: String, value: String) = EditText(this).apply { this.hint = hint; setText(value) }.also { list.addView(it) }

    private fun syncSection() {
        title("Clipboard sync (same WiFi or hotspot)")
        val prefs = prefs()
        val toggle = Switch(this).apply { text = "Sync clipboard"; isChecked = prefs.getBoolean(CrossSync.PREF_ENABLED, false) }
        list.addView(toggle)
        note("Pairing code: enter the SAME code on every device")
        val code = field("XXXX-XXXX-XXXX", prefs.getString(CrossSync.PREF_CODE, "") ?: "")
        button("Create a new code") { code.setText(CrossSync.newCode()) }
        button("Copy code") {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("code", code.text.toString()))
        }
        val hosts = field("Other device IP (only if not found automatically)", prefs.getString(CrossSync.PREF_HOSTS, "") ?: "")
        fun apply() {
            prefs.edit().putBoolean(CrossSync.PREF_ENABLED, toggle.isChecked)
                .putString(CrossSync.PREF_CODE, code.text.toString().trim())
                .putString(CrossSync.PREF_HOSTS, hosts.text.toString().trim()).apply()
            if (Build.VERSION.SDK_INT >= 37) { // Android 17 asks before apps may use the local network
                val permission = "android.permission.ACCESS_LOCAL_NETWORK"
                if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(permission), 1)
            }
            CrossSync.restart(this)
        }
        toggle.setOnCheckedChangeListener { _, _ -> apply() }
        button("Save and connect") { apply() }
        statusView = note("")
        note("Cross Keyboard must be the default keyboard. Text only; passwords marked as private are not sent.")
    }

    private fun slider(label: String, min: Int, max: Int, value: Int, shown: (Int) -> String, save: (Int) -> Unit) {
        val view = note("$label: ${shown(value)}")
        list.addView(SeekBar(this).apply {
            this.max = max - min
            progress = value.coerceIn(min, max) - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    view.text = "$label: ${shown(p + min)}"
                    if (fromUser) { save(p + min); CrossPrefs.load(this@CrossSettingsActivity) }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
    }

    private fun sizeSection() {
        title("Size and shape")
        val prefs = prefs()
        val heightKey = createPrefKeyForBooleanSettings(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 0, 2)
        slider("Keyboard height", 70, 140, (prefs.getFloat(heightKey, 1.05f) * 100).roundToInt(), { "$it%" }) {
            prefs.edit().putFloat(heightKey, it / 100f).apply()
        }
        slider("Numpad height", 70, 140, (CrossPrefs.numpadScale * 100).roundToInt(), { "$it% of keyboard" }) {
            prefs.edit().putFloat(CrossPrefs.NUMPAD_SCALE, it / 100f).apply()
        }
        slider("Key corner roundness", -1, 24, CrossPrefs.radius, { if (it < 0) "from style" else "$it" }) {
            prefs.edit().putInt(CrossPrefs.RADIUS, it).apply()
        }
    }

    private val palette = intArrayOf(
        0xFF666666.toInt(), 0xFF374550.toInt(), 0xFF005C25.toInt(), 0xFF3A7BD5.toInt(), 0xFF000000.toInt(),
        0xFF2B2B2B.toInt(), 0xFFB00020.toInt(), 0xFFE65100.toInt(), 0xFF6A1B9A.toInt(), 0xFF00796B.toInt(),
        0xFFFFFBD0.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFD600.toInt(), 0xFF00E676.toInt(), 0xFF40C4FF.toInt())

    private fun swatch(color: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(8).toFloat(); setStroke(dp(1), Color.GRAY)
    }

    /** Palette plus #RRGGBB input. 0 means default. */
    private fun pickColor(title: String, done: (Int) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        var dialog: AlertDialog? = null
        palette.toList().chunked(5).forEach { row ->
            val line = LinearLayout(this)
            row.forEach { color ->
                line.addView(View(this).apply {
                    background = swatch(color)
                    setOnClickListener { dialog?.dismiss(); done(color) }
                }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            box.addView(line)
        }
        val hex = EditText(this).apply { hint = "#RRGGBB" }
        box.addView(hex)
        dialog = AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("Use #") { _, _ ->
                try { done(Color.parseColor(hex.text.toString().trim()) or 0xFF000000.toInt()) }
                catch (e: IllegalArgumentException) { Toast.makeText(this, "Not a colour", Toast.LENGTH_SHORT).show() }
            }
            .setNeutralButton("Default") { _, _ -> done(0) }
            .show()
    }

    private fun colorSection() {
        title("Colours")
        note("These apply with the One UI Dark theme, in every style.")
        for ((key, label) in listOf(CrossPrefs.COLOR_LETTERS to "Letter keys", CrossPrefs.COLOR_FUNCTIONAL to "Function keys",
                CrossPrefs.COLOR_NUMBERS to "Number row", CrossPrefs.COLOR_TEXT to "All key labels")) {
            button(label) {
                pickColor(label) { color ->
                    if (color == 0) prefs().edit().remove(key).apply() else prefs().edit().putInt(key, color).apply()
                    CrossPrefs.load(this); build()
                }
            }
        }
        note("Single key: tap a key below")
        val rows = listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm")
            .map { r -> r.map { it.toString() } } + listOf(listOf("shift", "delete"), listOf("lang", ",", "space", ".", "enter"))
        rows.forEach { row ->
            val line = LinearLayout(this)
            row.forEach { name ->
                val custom = CrossPrefs.keyColor(name)
                line.addView(TextView(this).apply {
                    text = name
                    gravity = Gravity.CENTER
                    textSize = if (name.length > 1) 12f else 18f
                    setTextColor(custom?.text?.takeIf { it != 0 } ?: 0xFFFFFBD0.toInt())
                    background = swatch(custom?.background?.takeIf { it != 0 }
                        ?: if (name[0].isDigit()) CrossPrefs.numbers else if (name.length > 1 && name != "space") CrossPrefs.functional else CrossPrefs.letters)
                    setOnClickListener { editKey(name) }
                }, LinearLayout.LayoutParams(0, dp(44), if (name == "space") 3f else 1f).apply { setMargins(dp(1), dp(2), dp(1), dp(2)) })
            }
            list.addView(line)
        }
        button("Reset all colours") {
            prefs().edit().remove(CrossPrefs.KEY_COLORS).remove(CrossPrefs.COLOR_LETTERS).remove(CrossPrefs.COLOR_FUNCTIONAL)
                .remove(CrossPrefs.COLOR_NUMBERS).remove(CrossPrefs.COLOR_TEXT).apply()
            CrossPrefs.load(this); build()
        }
    }

    private fun editKey(name: String) {
        val old = CrossPrefs.keyColor(name)
        AlertDialog.Builder(this).setTitle("Key: $name").setItems(arrayOf("Key colour", "Label colour", "Reset")) { _, which ->
            if (which == 2) { CrossPrefs.setKeyColor(this, name, 0, 0); build() }
            else pickColor(name) { color ->
                CrossPrefs.setKeyColor(this, name, if (which == 0) color else old?.background ?: 0,
                    if (which == 1) color else old?.text ?: 0)
                build()
            }
        }.show()
    }

    private val pageDefaults = arrayOf(
        "+ × ÷ = / \\ | £ - _\n! * # $ % ^ & @ ( )\n< > ' \" : ; ?",
        "` ~ · • ° ‥ { } [ ]\n‖ ± ≠ ≤ ≥ « » ∞ ∴ ≡\n☆ ≈ ★ ○ ● ≪ ≫",
        "→ ↗ ← ↑ ↓ ↕ ↙ ↖ ↘ π\n∧ ∨ ⇒ ⇔ ´ ″ ° ◁ ▷ ♤\n☜ ☞ ♬ ♪ ㏂ ㏘ √",
        "₹ € ¥ ₩ © ® ™ ℅ § ¶\n½ ⅓ ¼ ¾ ² ³ Δ Ω μ ∑\n✓ ✗ ♥ ♦ ♣ ☺ ☹")

    private fun symbolSection() {
        title("Symbol screens")
        slider("Number of screens", 2, CrossPrefs.MAX_PAGES, CrossPrefs.pageCount, { "$it" }) {
            prefs().edit().putInt(CrossPrefs.PAGE_COUNT, it).apply()
        }
        for (i in 0 until CrossPrefs.MAX_PAGES) {
            button("Edit screen ${i + 1}") {
                val edit = EditText(this).apply {
                    setText(CrossPrefs.page(i) ?: pageDefaults[i]); textSize = 18f; minLines = 3
                }
                AlertDialog.Builder(this).setTitle("3 lines: 10, 10 and 7 keys, space between keys").setView(edit)
                    .setPositiveButton("Save") { _, _ ->
                        prefs().edit().putString(CrossPrefs.PAGE_PREFIX + i, edit.text.toString().trim()).apply()
                        CrossPrefs.load(this)
                    }
                    .setNeutralButton("Default") { _, _ ->
                        prefs().edit().remove(CrossPrefs.PAGE_PREFIX + i).apply()
                        CrossPrefs.load(this)
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        }
        note("Letter layout and numpad keys: main settings, Languages & Layouts and Secondary layouts.")
    }

    private fun memorySection() {
        title("Typing memory")
        val count = note("Learned words: ${CrossPrefs.learned.size()}")
        note("A word you type twice is suggested, also the word that usually comes next. Stays on this phone.")
        button("Forget learned words") {
            CrossPrefs.learned.clear()
            CrossPrefs.saveLearned(true)
            count.text = "Learned words: 0"
        }
    }
}
