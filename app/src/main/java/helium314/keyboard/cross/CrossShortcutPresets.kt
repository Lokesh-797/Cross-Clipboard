// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

/** Ready made buttons offered under "Add controls". */
object CrossShortcutPresets {
    /** [name] goes on the button, [keys] is one keystroke entry. */
    class Preset(val name: String, val keys: String, val confirm: Boolean = false,
                 val label: String = if (name == keys) name else "$name  ($keys)")

    private fun key(name: String, keys: String = name) = Preset(name, keys, label = name)
    private fun power(name: String, action: String) = Preset(name, "power $action", true, name)

    val GROUPS: List<Pair<String, List<Preset>>> = listOf(
        "Media & browser keys" to listOf(
            key("Play/Pause"), key("Next track"), key("Previous track"), key("Stop"),
            key("Volume up"), key("Volume down"), key("Mute"),
            key("Browser back"), key("Browser forward"), key("Browser refresh"), key("Browser stop"),
            key("Browser search"), key("Browser favorites"), key("Browser home"),
            key("Mail"), key("Media player"), key("My computer"), key("Calculator")),
        "Power keys" to listOf(
            power("Sleep", "sleep"), power("Shut down", "shutdown"), power("Restart", "restart"),
            power("Hibernate", "hibernate"), power("Lock", "lock"), power("Sign out", "signout"),
            power("Screen off", "screenoff")),
        "Default shortcuts" to listOf(
            Preset("Copy", "Ctrl+C"), Preset("Paste", "Ctrl+V"), Preset("Cut", "Ctrl+X"), Preset("Undo", "Ctrl+Z"),
            Preset("Redo", "Ctrl+Y"), Preset("Select all", "Ctrl+A"), Preset("Save", "Ctrl+S"),
            Preset("Find", "Ctrl+F"), Preset("Print", "Ctrl+P"), Preset("New", "Ctrl+N"), Preset("Open", "Ctrl+O"),
            Preset("New tab", "Ctrl+T"), Preset("Close tab", "Ctrl+W"), Preset("Reopen tab", "Ctrl+Shift+T"),
            Preset("Zoom in", "Ctrl+="), Preset("Zoom out", "Ctrl+-"), Preset("Zoom reset", "Ctrl+0"),
            Preset("Switch app", "Alt+Tab"), Preset("Close app", "Alt+F4"), Preset("Task view", "Win+Tab"),
            Preset("Desktop", "Win+D"), Preset("Explorer", "Win+E"), Preset("Run", "Win+R"),
            Preset("Settings", "Win+I"), Preset("Search", "Win+S"), Preset("Task Manager", "Ctrl+Shift+Esc"),
            Preset("Screenshot", "Win+Shift+S"), Preset("Clipboard", "Win+V"), Preset("Emoji", "Win+."),
            Preset("Rename", "F2"), Preset("Refresh", "F5"), Preset("Full screen", "F11")))
}
