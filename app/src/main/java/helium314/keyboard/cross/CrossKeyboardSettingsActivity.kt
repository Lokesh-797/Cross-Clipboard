// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.SubtypeLocaleUtils.displayName
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.SettingsDestination

/** Keyboard settings tab: the keyboard editor and shortcuts to the other settings screens. */
class CrossKeyboardSettingsActivity : CrossScreen() {
    override val heading = "Keyboard settings"
    override val tab get() = 2

    private fun openSettings(route: String?) {
        val intent = Intent(this, SettingsActivity::class.java)
        if (route != null) intent.putExtra(SettingsActivity.EXTRA_ROUTE, route)
        startActivity(intent)
    }

    override fun tabHeader(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(10), 0, dp(8))
        addView(label("Keyboard settings", 26f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(icon(R.drawable.ic_cross_settings, TEXT, 24).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener { openSettings(null) } // everything, as in HeliBoard
        })
        addView(icon(R.drawable.ic_cross_help, TEXT, 24).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener {
                AlertDialog.Builder(this@CrossKeyboardSettingsActivity).setTitle("Keyboard settings")
                    .setMessage("Open the keyboard editor to change keys, colours and sizes right on the keyboard. " +
                            "The gear opens the complete list of settings.")
                    .setPositiveButton("OK", null).show()
            }
        })
    }

    private fun activeLayoutName(): String = try {
        SubtypeSettings.getEnabledSubtypes(true).firstOrNull()?.displayName() ?: "Keyboard"
    } catch (e: Exception) { "Keyboard" }

    private fun section(title: String) = list.addSpaced(label(title, 14f, 0xFF8FB4E8.toInt()).apply {
        setPadding(dp(6), 0, 0, 0)
        setTypeface(typeface, Typeface.BOLD)
    }, 18)

    private fun group(vararg rows: Row) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glassDrawable(20)
        }
        rows.forEachIndexed { index, row ->
            if (index > 0) box.addView(View(this).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1).apply { leftMargin = dp(70) })
            val line = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                isClickable = true
                setOnClickListener { openSettings(row.route) }
            }
            line.addView(iconTile(row.icon, size = 42, round = false))
            val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(6), 0) }
            text.addView(label(row.title, 17f, TEXT))
            text.addView(label(row.summary, 13f, SECONDARY))
            line.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            if (row.badge != null) line.addView(pill(row.badge, 0xFF6CB8FF.toInt(), 0x223A82F7, 12f).apply {
                background = glassDrawable(12, 0x223A82F7, 0xFF3A82F7.toInt())
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
            line.addView(icon(R.drawable.ic_cross_chevron, SECONDARY, 22))
            box.addView(line)
        }
        list.addSpaced(box, 8)
    }

    private class Row(val title: String, val summary: String, val icon: Int, val route: String, val badge: String? = null)

    override fun content() {
        // preview of the active keyboard and the editor
        list.addSpaced(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glassDrawable(22, 0x99142347.toInt(), 0x883A82F7.toInt())
            setPadding(dp(16), dp(16), dp(16), dp(16))
            val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            val names = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            names.addView(label("Active Keyboard Preview", 19f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            names.addView(label("${activeLayoutName()} · Cross Keyboard theme", 13f, SECONDARY).apply { setPadding(0, dp(4), 0, 0) })
            top.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
            top.addView(MiniKeyboardView(context), LinearLayout.LayoutParams(dp(120), dp(64)))
            addView(top)
            val editor = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = glassDrawable(14, 0x33FFFFFF, 0x44FFFFFF)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                isClickable = true
                setOnClickListener { startActivity(Intent(this@CrossKeyboardSettingsActivity, CrossEditorActivity::class.java)) }
            }
            editor.addView(iconTile(R.drawable.ic_cross_edit, size = 40, round = false))
            val text = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
            text.addView(label("Keyboard editor", 16f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            text.addView(label("Keys, colours, sizes, symbol screens →", 12f, SECONDARY))
            editor.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            editor.addView(label("✎  Customize", 13f, Color_WHITE).apply {
                setPadding(dp(12), dp(9), dp(12), dp(9))
                setTypeface(typeface, Typeface.BOLD)
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF2E86E6.toInt(), 0xFF22B8EA.toInt())).apply { cornerRadius = dp(12).toFloat() }
            })
            addSpaced(editor, 14)
        }, 4)

        section("Layout & Input")
        group(
            Row("Languages & Layouts", "${activeLayoutName()} · QWERTY", R.drawable.ic_cross_globe, SettingsDestination.Languages, "Primary"),
            Row("Secondary layouts", "Symbols, numbers, emoji, split keyboard", R.drawable.ic_cross_keyboard, SettingsDestination.Layouts),
        )
        section("Preferences & Style")
        group(
            Row("Appearance", "Themes, font styles, dark mode, key borders", R.drawable.ic_settings_appearance, SettingsDestination.Appearance),
            Row("Preferences", "Keypress sound, vibration, row options", R.drawable.ic_settings_preferences, SettingsDestination.Preferences),
            Row("Toolbar", "Quick actions, shortcuts, clipboard bar", R.drawable.ic_settings_toolbar, SettingsDestination.Toolbar),
        )
        section("Smart Typing & Tools")
        group(
            Row("Text correction", "Autocorrect, predictive text, spell check", R.drawable.ic_settings_correction, SettingsDestination.TextCorrection),
            Row("Dictionaries", "Personal dictionary, multilingual", R.drawable.ic_cross_dictionary, SettingsDestination.Dictionaries),
        )
        section("System")
        group(
            Row("Advanced", "Key hold delay, input features, reset", R.drawable.ic_settings_advanced, SettingsDestination.Advanced),
            Row("About", "Version, privacy and terms", R.drawable.ic_settings_about, SettingsDestination.About),
        )
        list.addSpaced(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = glassDrawable(20)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            setOnClickListener { startActivity(Intent(this@CrossKeyboardSettingsActivity, CrossDiagnosticsActivity::class.java)) }
            addView(iconTile(R.drawable.ic_cross_settings, size = 42, round = false))
            val txt = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(6), 0) }
            txt.addView(label("Diagnostics & Backup", 17f, TEXT))
            txt.addView(label("Network status, export/import settings, reset", 13f, SECONDARY))
            addView(txt, LinearLayout.LayoutParams(0, -2, 1f))
            addView(icon(R.drawable.ic_cross_chevron, SECONDARY, 22))
        }, 8)
    }

    private companion object { const val Color_WHITE = 0xFFFFFFFF.toInt() }
}
