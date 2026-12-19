// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.view.View
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardView

/** What is being edited: one key of the real keyboard. */
class EditTarget(val name: String, val kind: String, val group: String, val original: String, val output: String, val page: Int) {
    val typable get() = kind == "map" || kind == "page" || kind == "extra"
}

/** Editor mode: a tap on a key of the real keyboard opens a small editor right above the keyboard. */
object CrossEdit {
    private var popup: CrossKeyPopup? = null

    /** Returns true if the tap was used for editing. */
    fun tapped(view: View, keyboard: Keyboard, key: Key): Boolean {
        popup?.takeIf { it.isShowing && it.capturing }?.let { return it.captureKey(key) }
        val target = describe(keyboard, key) ?: return true
        val shown = popup?.takeIf { it.isShowing } ?: CrossKeyPopup(view).also { popup = it }
        shown.show(target)
        return true
    }

    fun close() {
        popup?.dismiss()
        popup = null
    }

    private fun describe(keyboard: Keyboard, key: Key): EditTarget? {
        val element = keyboard.mId.element
        val label = key.label ?: ""
        if (key.crossExtraIndex >= 0) {
            val extra = CrossPrefs.extras.getOrNull(key.crossExtraIndex) ?: return null
            val prefix = if (extra.group == CrossPrefs.GROUP_NUMPAD) "np:" else ""
            return EditTarget(prefix + label.lowercase(), "extra", extra.group, key.crossExtraIndex.toString(), label, -1)
        }
        val functional = key.hasFunctionalBackground() || key.hasActionKeyBackground()
        val typable = label.isNotEmpty() && !functional
        val isDigit = label.length == 1 && label[0] in '0'..'9'
        var group = ""
        var page = -1
        val kind = when {
            !typable -> "fixed"
            element == KeyboardElement.NUMPAD -> { group = CrossPrefs.GROUP_NUMPAD; "map" }
            element.isAlphabet || (element.isAlphaOrSymbol && isDigit) -> { group = CrossPrefs.GROUP_ABC; "map" }
            element == KeyboardElement.SYMBOLS || element == KeyboardElement.SYMBOLS_SHIFTED -> {
                page = if (element == KeyboardElement.SYMBOLS) 0 else 1 + CrossPrefs.shiftedPage
                "page"
            }
            else -> "fixed"
        }
        val name = KeyboardView.crossColorName(key, keyboard) ?: label.lowercase().ifEmpty { return null }
        // arrows and other icon keys have a name from their code, so they can be resized and coloured too
        val original = if (kind == "map") CrossPrefs.originalOf(group, label.lowercase()) else label
        return EditTarget(name, kind, group, original, label, page)
    }
}
