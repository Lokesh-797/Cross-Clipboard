// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import helium314.keyboard.latin.R

/** Ready made buttons offered under "Add controls". */
object CrossShortcutPresets {
    /** The button shows [icon]; [keys] is one keystroke entry. */
    class Preset(val icon: Int, val name: String, val keys: String, val confirm: Boolean = false,
                 val label: String = if (name == keys) name else "$name  ($keys)")

    private fun key(icon: Int, name: String, keys: String = name) = Preset(icon, name, keys, label = name)
    private fun power(icon: Int, name: String, action: String) = Preset(icon, name, "power $action", true, name)

    val GROUPS: List<Pair<String, List<Preset>>> = listOf(
        "Media & browser keys" to listOf(
            key(R.drawable.ic_cross_sc_play_pause, "Play/Pause"), key(R.drawable.ic_cross_sc_skip_next, "Next track"), key(R.drawable.ic_cross_sc_skip_previous, "Previous track"), key(R.drawable.ic_cross_sc_stop, "Stop"),
            key(R.drawable.ic_cross_sc_volume_plus, "Volume up"), key(R.drawable.ic_cross_sc_volume_minus, "Volume down"), key(R.drawable.ic_cross_sc_volume_off, "Mute"),
            key(R.drawable.ic_cross_sc_arrow_left, "Browser back"), key(R.drawable.ic_cross_sc_arrow_right, "Browser forward"), key(R.drawable.ic_cross_sc_refresh, "Browser refresh"), key(R.drawable.ic_cross_sc_close_octagon, "Browser stop"),
            key(R.drawable.ic_cross_sc_magnify, "Browser search"), key(R.drawable.ic_cross_sc_star, "Browser favorites"), key(R.drawable.ic_cross_sc_home, "Browser home"),
            key(R.drawable.ic_cross_sc_email, "Mail"), key(R.drawable.ic_cross_sc_music_box, "Media player"), key(R.drawable.ic_cross_sc_laptop, "My computer"), key(R.drawable.ic_cross_sc_calculator, "Calculator")),
        "Power keys" to listOf(
            power(R.drawable.ic_cross_sc_power_sleep, "Sleep", "sleep"), power(R.drawable.ic_cross_sc_power, "Shut down", "shutdown"), power(R.drawable.ic_cross_sc_restart, "Restart", "restart"),
            power(R.drawable.ic_cross_sc_snowflake, "Hibernate", "hibernate"), power(R.drawable.ic_cross_sc_lock, "Lock", "lock"), power(R.drawable.ic_cross_sc_logout, "Sign out", "signout"),
            power(R.drawable.ic_cross_sc_monitor_off, "Screen off", "screenoff")),
        "Default shortcuts" to listOf(
            Preset(R.drawable.ic_cross_sc_content_copy, "Copy", "Ctrl+C"), Preset(R.drawable.ic_cross_sc_content_paste, "Paste", "Ctrl+V"), Preset(R.drawable.ic_cross_sc_content_cut, "Cut", "Ctrl+X"), Preset(R.drawable.ic_cross_sc_undo, "Undo", "Ctrl+Z"),
            Preset(R.drawable.ic_cross_sc_redo, "Redo", "Ctrl+Y"), Preset(R.drawable.ic_cross_sc_select_all, "Select all", "Ctrl+A"), Preset(R.drawable.ic_cross_sc_content_save, "Save", "Ctrl+S"),
            Preset(R.drawable.ic_cross_sc_text_search, "Find", "Ctrl+F"), Preset(R.drawable.ic_cross_sc_printer, "Print", "Ctrl+P"), Preset(R.drawable.ic_cross_sc_file_plus, "New", "Ctrl+N"), Preset(R.drawable.ic_cross_sc_folder_open, "Open", "Ctrl+O"),
            Preset(R.drawable.ic_cross_sc_tab_plus, "New tab", "Ctrl+T"), Preset(R.drawable.ic_cross_sc_tab_remove, "Close tab", "Ctrl+W"), Preset(R.drawable.ic_cross_sc_history, "Reopen tab", "Ctrl+Shift+T"),
            Preset(R.drawable.ic_cross_sc_magnify_plus, "Zoom in", "Ctrl+="), Preset(R.drawable.ic_cross_sc_magnify_minus, "Zoom out", "Ctrl+-"), Preset(R.drawable.ic_cross_sc_magnify_close, "Zoom reset", "Ctrl+0"),
            Preset(R.drawable.ic_cross_sc_swap_horizontal, "Switch app", "Alt+Tab"), Preset(R.drawable.ic_cross_sc_close_box, "Close app", "Alt+F4"), Preset(R.drawable.ic_cross_sc_view_dashboard_outline, "Task view", "Win+Tab"),
            Preset(R.drawable.ic_cross_sc_monitor, "Desktop", "Win+D"), Preset(R.drawable.ic_cross_sc_folder, "Explorer", "Win+E"), Preset(R.drawable.ic_cross_sc_console_line, "Run", "Win+R"),
            Preset(R.drawable.ic_cross_sc_cog, "Settings", "Win+I"), Preset(R.drawable.ic_cross_sc_magnify, "Search", "Win+S"), Preset(R.drawable.ic_cross_sc_chart_box, "Task Manager", "Ctrl+Shift+Esc"),
            Preset(R.drawable.ic_cross_sc_monitor_screenshot, "Screenshot", "Win+Shift+S"), Preset(R.drawable.ic_cross_sc_clipboard_text, "Clipboard", "Win+V"), Preset(R.drawable.ic_cross_sc_emoticon_happy, "Emoji", "Win+."),
            Preset(R.drawable.ic_cross_sc_rename_box, "Rename", "F2"), Preset(R.drawable.ic_cross_sc_refresh, "Refresh", "F5"), Preset(R.drawable.ic_cross_sc_fullscreen, "Full screen", "F11")))

    /** The picture of a button that still has the name and key of a ready made one, else null. */
    fun iconFor(control: CrossControl): Int? {
        if (control.type != "button" || control.useScript || control.keys.size != 1) return null
        return GROUPS.asSequence().flatMap { it.second.asSequence() }
            .firstOrNull { it.name == control.name && it.keys == control.keys[0] }?.icon
    }
}
