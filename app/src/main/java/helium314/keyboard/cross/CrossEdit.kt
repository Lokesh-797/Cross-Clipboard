// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.Intent
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardView
import helium314.keyboard.latin.utils.Log

/** Editor mode: a tap on a key of the real keyboard opens the editor for that key. */
object CrossEdit {
    /** Returns true if the tap was used for editing. */
    fun tapped(context: android.content.Context, keyboard: Keyboard, key: Key): Boolean {
        val element = keyboard.mId.element
        val label = key.label ?: ""
        val single = label.codePointCount(0, label.length) == 1
        val isDigit = single && label[0] in '0'..'9'
        val kind: String
        var group = ""
        var page = -1
        when {
            element == KeyboardElement.NUMPAD && !key.hasFunctionalBackground() && single && label[0] != '%' -> { kind = "map"; group = CrossPrefs.GROUP_NUMPAD }
            element.isAlphabet && single && !key.hasFunctionalBackground() -> { kind = "map"; group = CrossPrefs.GROUP_ABC }
            element.isAlphaOrSymbol && isDigit -> { kind = "map"; group = CrossPrefs.GROUP_ABC }
            (element == KeyboardElement.SYMBOLS || element == KeyboardElement.SYMBOLS_SHIFTED) && label.isNotEmpty()
                    && key.code > 0 || (element == KeyboardElement.SYMBOLS || element == KeyboardElement.SYMBOLS_SHIFTED) && single -> {
                kind = "page"
                page = if (element == KeyboardElement.SYMBOLS) 0 else 1 + CrossPrefs.shiftedPage
            }
            else -> kind = "fixed"
        }
        val name = KeyboardView.crossColorName(key, keyboard) ?: label.lowercase().ifEmpty { return false }
        val original = if (kind == "map") CrossPrefs.originalOf(group, label.lowercase()) else label
        try {
            context.startActivity(Intent(context, CrossKeyEditActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("name", name).putExtra("kind", kind).putExtra("group", group)
                .putExtra("original", original).putExtra("output", label).putExtra("page", page))
        } catch (e: Exception) {
            Log.w("CrossEdit", "could not open editor", e)
            return false
        }
        return true
    }
}
