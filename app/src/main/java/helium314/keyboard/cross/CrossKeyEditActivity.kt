// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.widget.Toast
import helium314.keyboard.latin.utils.prefs

/** Edits the one key that was tapped on the keyboard while editor mode is on. */
class CrossKeyEditActivity : CrossScreen() {
    override val heading = "Edit key"
    private val name get() = intent.getStringExtra("name") ?: ""
    private val kind get() = intent.getStringExtra("kind") ?: "fixed"
    private val group get() = intent.getStringExtra("group") ?: ""
    private val original get() = intent.getStringExtra("original") ?: ""
    private val output get() = intent.getStringExtra("output") ?: ""
    private val page get() = intent.getIntExtra("page", -1)

    private fun changed() { CrossPrefs.load(this); rebuild() }

    private fun savePage(newSymbol: String?) {
        val text = CrossPrefs.page(page) ?: SymbolPages.defaultText(page)
        val symbols = text.lines().map { line -> line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList() }.filter { it.isNotEmpty() }
        for (row in symbols) {
            val i = row.indexOf(output)
            if (i >= 0) { if (newSymbol == null) row.removeAt(i) else row[i] = newSymbol; break }
        }
        prefs().edit().putString(CrossPrefs.PAGE_PREFIX + page, symbols.filter { it.isNotEmpty() }.joinToString("\n") { it.joinToString(" ") }).apply()
        CrossPrefs.load(this)
        finish()
    }

    override fun content() {
        val custom = CrossPrefs.keyColor(name)
        card {
            text(if (output.isEmpty()) name else output, 40f).apply { gravity = android.view.Gravity.CENTER }
            note("Changes apply to the keyboard at once. Tap other keys to edit them too.")
        }
        if (kind == "map" || kind == "page") card("What it types") {
            val field = field("Letter, symbol or text", output)
            button("Save", primary = true) {
                val value = field.text.toString().replace("\n", "").trim()
                if (value.isEmpty()) return@button
                if (kind == "page") savePage(value.replace(" ", ""))
                else {
                    CrossPrefs.setMapped(this@CrossKeyEditActivity, group, original, value)
                    Toast.makeText(this@CrossKeyEditActivity, "Saved", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
            if (kind == "map" && original != output) button("Back to ${original}") {
                CrossPrefs.setMapped(this@CrossKeyEditActivity, group, original, null)
                finish()
            }
            if (kind == "page") button("Remove this symbol") { savePage(null) }
        }
        card("Colours") {
            button("Key colour") { pickColor("Key colour") { CrossPrefs.setKeyColor(this@CrossKeyEditActivity, name, it, custom?.text ?: 0); changed() } }
            button("Label colour") { pickColor("Label colour") { CrossPrefs.setKeyColor(this@CrossKeyEditActivity, name, custom?.background ?: 0, it); changed() } }
            button("Reset colours of this key") { CrossPrefs.setKeyColor(this@CrossKeyEditActivity, name, 0, 0); changed() }
        }
        card {
            button("Done editing (turn editor mode off)", primary = true) {
                CrossPrefs.setEditMode(this@CrossKeyEditActivity, false)
                finish()
            }
        }
    }
}
