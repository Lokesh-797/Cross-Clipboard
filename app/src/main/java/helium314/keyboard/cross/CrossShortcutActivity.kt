// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.view.View

/** A saved shortcut: its controls on top, a touchpad below. */
class CrossShortcutActivity : CrossRemoteScreen() {
    private var board: CrossShortcutBoard? = null
    private var touchpad: CrossTouchpadView? = null
    override val volumeBoard get() = board
    override val toolName: String
        get() = "shortcut " + CrossShortcutStore.load(this).firstOrNull { it.id == intent.getStringExtra("id") }?.name.orEmpty()

    override fun body(): View {
        val shortcut = CrossShortcutStore.load(this).firstOrNull { it.id == intent.getStringExtra("id") }
        val controls = CrossShortcutBoard(this) { link.command(it) }.also { board = it }
        val pad = CrossTouchpadView(this) { link.command(it) }.also { touchpad = it }
        if (shortcut == null) finish() else controls.show(shortcut.controls)
        return CrossPadSplit(this, controls, pad, shortcut?.pad ?: CrossPadSplit.AUTO) {
            if (shortcut != null) {
                shortcut.pad = it
                CrossShortcutStore.save(this, shortcut)
            }
        }
    }

    override fun onPause() {
        board?.release()
        touchpad?.release()
        super.onPause()
    }
}
