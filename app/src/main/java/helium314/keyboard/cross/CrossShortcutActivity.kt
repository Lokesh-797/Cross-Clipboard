// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout

/** A saved shortcut: its controls on top, a touchpad below. */
class CrossShortcutActivity : CrossRemoteScreen() {
    private var board: CrossShortcutBoard? = null
    private var touchpad: CrossTouchpadView? = null

    override fun body(): View {
        val shortcut = CrossShortcutStore.load(this).firstOrNull { it.id == intent.getStringExtra("id") }
        val controls = CrossShortcutBoard(this) { link.command(it) }.also { board = it }
        val pad = CrossTouchpadView(this) { link.command(it) }.also { touchpad = it }
        if (shortcut == null) finish() else controls.show(shortcut.controls)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, 0, CONTROLS))
            addView(pad, LinearLayout.LayoutParams(MATCH_PARENT, 0, TOUCHPAD))
        }
    }

    override fun onPause() {
        board?.release()
        touchpad?.release()
        super.onPause()
    }

    companion object {
        const val CONTROLS = 7f
        const val TOUCHPAD = 3f
    }
}
