// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.createPrefKeyForBooleanSettings
import helium314.keyboard.latin.utils.prefs
import kotlin.math.roundToInt

/** Keyboard editor: a menu, and one screen for every part of the keyboard. */
class CrossEditorActivity : CrossScreen() {
    private val screen get() = intent.getStringExtra(SCREEN) ?: MENU
    private var page = 0

    override val heading: String
        get() = when (screen) {
            ABC -> "ABC keys"
            FUNCTION -> "Function keys"
            ACTION -> "Action key"
            NUMPAD -> "Numpad"
            SYMBOLS -> "Symbol screens"
            SIZE -> "Size and theme"
            MEMORY -> "Typing memory"
            else -> "Keyboard editor"
        }

    override fun content() {
        when (screen) {
            ABC -> abcScreen()
            FUNCTION -> functionScreen()
            ACTION -> actionScreen()
            NUMPAD -> numpadScreen()
            SYMBOLS -> symbolScreen()
            SIZE -> sizeScreen()
            MEMORY -> memoryScreen()
            else -> menu()
        }
        if (screen != MENU && screen != MEMORY) card("Try it") { field("Tap here to open the keyboard", "") }
    }

    private fun changed() {
        CrossPrefs.load(this)
        KeyboardSwitcher.getInstance().setThemeNeedsReload()
        rebuild()
    }

    private fun open(target: String) = startActivity(Intent(this, CrossEditorActivity::class.java).putExtra(SCREEN, target))

    private fun menu() {
        card("Keys") {
            entry("ABC keys", "Letters and number row") { open(ABC) }
            entry("Function keys", "Shift, delete, language, D-pad, comma, space") { open(FUNCTION) }
            entry("Action key", "Enter / search / send") { open(ACTION) }
            entry("Numpad", "Keys, colours and height") { open(NUMPAD) }
            entry("Symbol screens", "2 to 4 screens, any symbol on any key") { open(SYMBOLS) }
        }
        card("Look and typing") {
            entry("Size and theme", "Height, corner shape, main colours") { open(SIZE) }
            entry("Typing memory", "Words learned from your typing") { open(MEMORY) }
        }
    }

    // ---- previews ----

    private class PreviewKey(val name: String, val shown: String = name, val width: Float = 1f, val kind: Int = LETTER,
                             val onClick: () -> Unit)

    private fun LinearLayout.keyRow(keys: List<PreviewKey>) {
        val line = LinearLayout(context)
        keys.forEach { key ->
            val custom = CrossPrefs.keyColor(key.name)
            val background = custom?.background?.takeIf { it != 0 } ?: when (key.kind) {
                NUMBER -> CrossPrefs.numbers
                FUNCTIONAL -> CrossPrefs.functional
                ENTER -> CrossPrefs.action()
                else -> CrossPrefs.letters
            }
            val textColor = custom?.text?.takeIf { it != 0 } ?: CrossPrefs.text.takeIf { it != 0 } ?: 0xFFFFFBD0.toInt()
            line.addView(label(key.shown, if (key.shown.length > 1) 12f else 18f, textColor).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                this.background = rounded(background, if (CrossPrefs.radius >= 0) CrossPrefs.radius else 8)
                setOnClickListener { key.onClick() }
            }, LinearLayout.LayoutParams(0, dp(46), key.width).apply { setMargins(dp(2), dp(3), dp(2), dp(3)) })
        }
        addView(line)
    }

    // ---- editing one key ----

    private fun keyDialog(title: String, colorKey: String, typed: String?, setTyped: ((String?) -> Unit)?) {
        val old = CrossPrefs.keyColor(colorKey)
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (setTyped != null) options.add("Change what it types" to { textDialog("Key types", typed ?: "", setTyped) })
        options.add("Key colour" to {
            pickColor("Key colour") { CrossPrefs.setKeyColor(this, colorKey, it, old?.text ?: 0); changed() }
        })
        options.add("Label colour" to {
            pickColor("Label colour") { CrossPrefs.setKeyColor(this, colorKey, old?.background ?: 0, it); changed() }
        })
        options.add("Reset this key" to {
            CrossPrefs.setKeyColor(this, colorKey, 0, 0)
            if (setTyped != null) setTyped(null) else changed()
        })
        AlertDialog.Builder(this).setTitle(title).setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }.show()
    }

    private fun textDialog(title: String, value: String, done: (String?) -> Unit) {
        val edit = EditText(this).apply { setText(value); textSize = 20f; isSingleLine = true; selectAll() }
        AlertDialog.Builder(this).setTitle(title).setView(edit)
            .setPositiveButton("Save") { _, _ ->
                val text = edit.text.toString().replace("\t", "").replace("\n", "").trim()
                if (text.isNotEmpty()) done(text)
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** A key of the letter layout or numpad, whose output can be remapped. */
    private fun mappedKey(group: String, original: String, kind: Int, width: Float = 1f): PreviewKey {
        val output = CrossPrefs.mapped(group, original) ?: original
        val prefix = if (group == CrossPrefs.GROUP_NUMPAD) "np:" else ""
        val colorKey = prefix + output.lowercase()
        return PreviewKey(colorKey, output, width, kind) {
            keyDialog("Key: $output", colorKey, output) {
                CrossPrefs.setMapped(this, group, original, it)
                changed()
            }
        }
    }

    private fun fixedKey(colorKey: String, shown: String, kind: Int, width: Float = 1f) =
        PreviewKey(colorKey, shown, width, kind) { keyDialog("Key: $shown", colorKey, null, null) }

    // ---- screens ----

    private fun abcScreen() {
        card("Tap a key to change it") {
            keyRow("1234567890".map { mappedKey(CrossPrefs.GROUP_ABC, it.toString(), NUMBER) })
            for (row in listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"))
                keyRow(row.map { mappedKey(CrossPrefs.GROUP_ABC, it.toString(), LETTER) })
            note("A key can type one letter, a symbol or a whole text such as an email address. " +
                    "To switch to another layout (AZERTY, Hindi …) use Languages & Layouts in the main settings.")
        }
        card("Colours of all keys") {
            colorButton("Letter keys", CrossPrefs.COLOR_LETTERS)
            colorButton("Number row", CrossPrefs.COLOR_NUMBERS)
            colorButton("All key labels", CrossPrefs.COLOR_TEXT)
            button("Reset letter mapping") {
                "1234567890qwertyuiopasdfghjklzxcvbnm".forEach {
                    CrossPrefs.setMapped(this@CrossEditorActivity, CrossPrefs.GROUP_ABC, it.toString(), null)
                }
                changed()
            }
        }
    }

    private fun functionScreen() {
        card("Tap a key to change its colours") {
            keyRow(listOf(fixedKey("shift", "shift", FUNCTIONAL), fixedKey("delete", "delete", FUNCTIONAL)))
            keyRow(listOf(fixedKey("lang", "lang", FUNCTIONAL),
                mappedKey(CrossPrefs.GROUP_ABC, ",", LETTER),
                fixedKey("space", "space", LETTER, 3f),
                mappedKey(CrossPrefs.GROUP_ABC, ".", LETTER)))
            note("Comma and full stop can also type something else.")
            colorButton("All function keys", CrossPrefs.COLOR_FUNCTIONAL)
        }
        card("Show on the keyboard") {
            settingToggle("Language switch key", Settings.PREF_SHOW_LANGUAGE_SWITCH_KEY, true)
            settingToggle("D-pad key", Settings.PREF_SHOW_DPAD_KEY, false)
            settingToggle("Emoji key", Settings.PREF_SHOW_EMOJI_KEY, helium314.keyboard.latin.settings.Defaults.PREF_SHOW_EMOJI_KEY)
            settingToggle("Number row", Settings.PREF_SHOW_NUMBER_ROW, helium314.keyboard.latin.settings.Defaults.PREF_SHOW_NUMBER_ROW)
        }
    }

    private fun LinearLayout.settingToggle(name: String, key: String, default: Boolean) {
        toggle(name, prefs().getBoolean(key, default)) {
            prefs().edit().putBoolean(key, it).apply()
            KeyboardSwitcher.getInstance().setThemeNeedsReload()
        }
    }

    private fun actionScreen() {
        card("Preview") {
            keyRow(listOf(fixedKey("enter", "enter ⏎", ENTER)))
            note("This key changes its icon with the app: enter, search, send or done.")
            button("Key colour") {
                pickColor("Key colour") { color ->
                    CrossPrefs.setKeyColor(this@CrossEditorActivity, "enter", 0, CrossPrefs.keyColor("enter")?.text ?: 0)
                    saveColor(CrossPrefs.COLOR_ACTION, color)
                }
            }
            button("Icon colour") {
                pickColor("Icon colour") {
                    CrossPrefs.setKeyColor(this@CrossEditorActivity, "enter", CrossPrefs.keyColor("enter")?.background ?: 0, it)
                    changed()
                }
            }
        }
    }

    private fun numpadScreen() {
        card("Tap a key to change it") {
            val np = CrossPrefs.GROUP_NUMPAD
            fun digit(c: String) = mappedKey(np, c, LETTER)
            keyRow(listOf(digit("1"), digit("2"), digit("3"), fixedKey("np:delete", "delete", FUNCTIONAL)))
            keyRow(listOf(digit("4"), digit("5"), digit("6"), fixedKey("np:enter", "enter", ENTER)))
            keyRow(listOf(digit("7"), digit("8"), digit("9"), mappedKey(np, ".", FUNCTIONAL)))
            keyRow(listOf(digit("0"), fixedKey("np:space", "space", LETTER), mappedKey(np, "%", FUNCTIONAL)))
            button("Reset numpad keys") {
                "1234567890.%".forEach { CrossPrefs.setMapped(this@CrossEditorActivity, np, it.toString(), null) }
                changed()
            }
        }
        card("Size") {
            slider("Numpad height", 70, 140, (CrossPrefs.numpadScale * 100).roundToInt(), { "$it% of keyboard" }) {
                prefs().edit().putFloat(CrossPrefs.NUMPAD_SCALE, it / 100f).apply()
                CrossPrefs.load(this@CrossEditorActivity)
                KeyboardSwitcher.getInstance().setThemeNeedsReload()
            }
        }
    }

    private fun pageRows(index: Int): List<MutableList<String>> =
        (CrossPrefs.page(index) ?: SymbolPages.defaultText(index)).lines()
            .map { line -> line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList() }
            .filter { it.isNotEmpty() }

    private fun savePage(index: Int, text: String?) {
        if (text.isNullOrBlank()) prefs().edit().remove(CrossPrefs.PAGE_PREFIX + index).apply()
        else prefs().edit().putString(CrossPrefs.PAGE_PREFIX + index, text).apply()
        changed()
    }

    private fun symbolScreen() {
        val count = CrossPrefs.pageCount
        page = page.coerceIn(0, count - 1)
        card("Number of screens") {
            val line = LinearLayout(context)
            for (n in 2..CrossPrefs.MAX_PAGES) line.addView(chip("$n", n == count) {
                prefs().edit().putInt(CrossPrefs.PAGE_COUNT, n).apply()
                changed()
            }, chipParams())
            addView(line)
        }
        card("Choose a screen, then tap a key") {
            val tabs = LinearLayout(context)
            for (i in 0 until count) tabs.addView(chip("Screen ${i + 1}", i == page) { page = i; rebuild() }, chipParams())
            addView(tabs)
            val rows = pageRows(page)
            rows.forEachIndexed { r, row ->
                keyRow(row.mapIndexed { c, symbol ->
                    PreviewKey(symbol.lowercase(), symbol) {
                        keyDialog("Key: $symbol", symbol.lowercase(), symbol) { replacement ->
                            val edited = pageRows(page)
                            val value = replacement?.replace(" ", "")
                                ?: SymbolPages.defaultText(page).lines()[r].split(" ").getOrNull(c) ?: symbol
                            edited[r][c] = value
                            savePage(page, edited.joinToString("\n") { it.joinToString(" ") })
                        }
                    }
                })
            }
            button("Edit whole screen as text (add or remove keys)") {
                val edit = EditText(this@CrossEditorActivity).apply {
                    setText(pageRows(page).joinToString("\n") { it.joinToString(" ") }); textSize = 18f; minLines = 3
                }
                AlertDialog.Builder(this@CrossEditorActivity).setTitle("One line per row, space between keys").setView(edit)
                    .setPositiveButton("Save") { _, _ -> savePage(page, edit.text.toString().trim()) }
                    .setNegativeButton("Cancel", null).show()
            }
            button("Reset this screen") { savePage(page, null) }
        }
    }

    private fun chip(text: String, selected: Boolean, action: () -> Unit): TextView =
        label(text, 14f, TEXT).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(10))
            background = rounded(if (selected) ACCENT else BUTTON, 20)
            setOnClickListener { action() }
        }

    private fun chipParams() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        .apply { setMargins(dp(3), dp(6), dp(3), dp(6)) }

    private fun sizeScreen() {
        card("Size and shape") {
            val prefs = prefs()
            val heightKey = createPrefKeyForBooleanSettings(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 0, 2)
            slider("Keyboard height", 70, 140, (prefs.getFloat(heightKey, 1.05f) * 100).roundToInt(), { "$it%" }) {
                prefs.edit().putFloat(heightKey, it / 100f).apply()
                KeyboardSwitcher.getInstance().setThemeNeedsReload()
            }
            slider("Key corner roundness", -1, 24, CrossPrefs.radius, { if (it < 0) "from style" else "$it" }) {
                prefs.edit().putInt(CrossPrefs.RADIUS, it).apply()
                CrossPrefs.load(this@CrossEditorActivity)
                KeyboardSwitcher.getInstance().setThemeNeedsReload()
            }
        }
        card("Main colours") {
            note("These apply with the One UI Dark theme, in every style.")
            colorButton("Letter keys", CrossPrefs.COLOR_LETTERS)
            colorButton("Function keys", CrossPrefs.COLOR_FUNCTIONAL)
            colorButton("Number row", CrossPrefs.COLOR_NUMBERS)
            colorButton("Action key", CrossPrefs.COLOR_ACTION)
            colorButton("All key labels", CrossPrefs.COLOR_TEXT)
            button("Reset all colours") {
                prefs().edit().remove(CrossPrefs.KEY_COLORS).remove(CrossPrefs.COLOR_LETTERS).remove(CrossPrefs.COLOR_FUNCTIONAL)
                    .remove(CrossPrefs.COLOR_NUMBERS).remove(CrossPrefs.COLOR_TEXT).remove(CrossPrefs.COLOR_ACTION).apply()
                changed()
            }
        }
    }

    private fun memoryScreen() {
        card {
            text("Learned words: ${CrossPrefs.learned.size()}")
            note("A word you type twice is suggested, also the word that usually comes next. Stays on this phone.")
            button("Forget learned words") {
                CrossPrefs.learned.clear()
                CrossPrefs.saveLearned(true)
                rebuild()
            }
        }
    }

    // ---- colours ----

    private fun saveColor(key: String, color: Int) {
        if (color == 0) prefs().edit().remove(key).apply() else prefs().edit().putInt(key, color).apply()
        changed()
    }

    private fun LinearLayout.colorButton(name: String, key: String) {
        button(name) { pickColor(name) { saveColor(key, it) } }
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

    companion object {
        private const val SCREEN = "screen"
        private const val MENU = "menu"
        private const val ABC = "abc"
        private const val FUNCTION = "function"
        private const val ACTION = "action"
        private const val NUMPAD = "numpad"
        private const val SYMBOLS = "symbols"
        private const val SIZE = "size"
        private const val MEMORY = "memory"
        private const val LETTER = 0
        private const val NUMBER = 1
        private const val FUNCTIONAL = 2
        private const val ENTER = 3
    }
}
