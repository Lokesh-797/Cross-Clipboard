// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

/** Names of PC keys and their Windows virtual key codes, shared by the remote keyboard and shortcuts. */
object CrossRemoteKeys {
    const val SHIFT = 16
    const val CTRL = 17
    const val ALT = 18
    const val WIN = 91
    val MODIFIERS = setOf(SHIFT, CTRL, ALT, WIN)

    /** Whether holding the key should repeat it: not Esc, Caps, Print Screen, F keys, toggles or app keys. */
    fun repeats(code: Int) = code !in MODIFIERS && code !in 112..123 &&
        code !in setOf(20, 27, 44, 168, 170, 171, 172, 173, 178, 179, 180, 181, 182, 183)

    /** Keys a shortcut can use, in the order of the picker. */
    val NAMED: LinkedHashMap<String, Int> = linkedMapOf<String, Int>().apply {
        ('A'..'Z').forEach { put(it.toString(), it.code) }
        ('0'..'9').forEach { put(it.toString(), it.code) }
        (1..12).forEach { put("F$it", 111 + it) }
        put("Enter", 13); put("Space", 32); put("Tab", 9); put("Esc", 27); put("Backspace", 8); put("Delete", 46)
        put("Insert", 45); put("Home", 36); put("End", 35); put("Page Up", 33); put("Page Down", 34)
        put("Left", 37); put("Up", 38); put("Right", 39); put("Down", 40)
        put("Print Screen", 44); put("Caps Lock", 20)
        put("`", 192); put("-", 189); put("=", 187); put("[", 219); put("]", 221); put("\\", 220)
        put(";", 186); put("'", 222); put(",", 188); put(".", 190); put("/", 191)
        put("Play/Pause", 179); put("Next track", 176); put("Previous track", 177); put("Stop", 178)
        put("Volume up", 175); put("Volume down", 174); put("Mute", 173)
        put("Browser back", 166); put("Browser forward", 167); put("Browser refresh", 168); put("Browser stop", 169)
        put("Browser search", 170); put("Browser favorites", 171); put("Browser home", 172)
        put("F24", 135)
        put("Mail", 180); put("Media player", 181); put("My computer", 182); put("Calculator", 183)
    }
    val MOUSE = linkedMapOf("Left click" to "l", "Right click" to "r", "Middle click" to "m")

    /** Entries that are not keys: the PC app carries them out, except "phone " which opens an app here. */
    fun isPcCommand(entry: String) = listOf("power ", "fn ", "app ", "phone ").any { entry.startsWith(it) }

    /** "Ctrl+Shift+I" (or a mouse action) as the commands that press and release it. */
    fun commands(combo: String): Pair<List<String>, List<String>> {
        MOUSE[combo]?.let { return listOf("bd $it") to listOf("bu $it") }
        val codes = mutableListOf<Int>()
        var rest = combo
        val modifiers = listOf("Ctrl" to CTRL, "Shift" to SHIFT, "Alt" to ALT, "Win" to WIN)
        while (true) {
            val (name, code) = modifiers.firstOrNull { rest.startsWith(it.first + "+") } ?: break
            codes.add(code)
            rest = rest.substring(name.length + 1)
        }
        val last = when (rest) {
            "Ctrl" -> CTRL
            "Shift" -> SHIFT
            "Alt" -> ALT
            "Win" -> WIN
            else -> NAMED[rest]
        }
        last?.let { codes.add(it) }
        return codes.map { "kd $it" } to codes.asReversed().map { "ku $it" }
    }
}
