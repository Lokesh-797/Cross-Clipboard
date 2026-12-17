// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import helium314.keyboard.keyboard.internal.keyboard_parser.LayoutParser
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyData

/** Symbol pages given as text: rows on lines, keys separated by spaces. */
object SymbolPages {
    fun builtIn(page: Int): String? = when (page) {
        2 -> "→ ↗ ← ↑ ↓ ↕ ↙ ↖ ↘ π\n∧ ∨ ⇒ ⇔ ´ ″ ° ◁ ▷ ♤\n☜ ☞ ♬ ♪ ㏂ ㏘ √"
        3 -> "₹ € ¥ ₩ © ® ™ ℅ § ¶\n½ ⅓ ¼ ¾ ² ³ Δ Ω μ ∑\n✓ ✗ ♥ ♦ ♣ ☺ ☹"
        else -> null
    }

    fun parse(text: String): MutableList<MutableList<KeyData>> {
        val rows = text.lines().map { line -> line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() } }
            .filter { it.isNotEmpty() }
        return LayoutParser.parseSimpleString(rows.joinToString("\n\n") { it.joinToString("\n") })
            .mapTo(mutableListOf()) { it.toMutableList() }
    }
}
