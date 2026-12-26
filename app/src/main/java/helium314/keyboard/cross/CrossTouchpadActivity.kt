// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.view.View

class CrossTouchpadActivity : CrossRemoteScreen() {
    private var touchpad: CrossTouchpadView? = null
    override val toolName get() = "Touchpad"

    override fun body(): View = CrossTouchpadView(this) { link.command(it) }.also { touchpad = it }

    override fun onPause() {
        touchpad?.release()
        super.onPause()
    }
}
