// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/** Full screen remote control: a status line, the controls, and the link that lives while visible. */
abstract class CrossRemoteScreen : Activity() {
    protected lateinit var link: CrossRemoteLink
    private lateinit var status: TextView
    protected lateinit var header: LinearLayout

    protected fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    /** Name shown in the PC notification, null for none. */
    protected open val toolName: String? get() = null

    /** A board whose volume slider should follow the PC's volume. */
    protected open val volumeBoard: CrossShortcutBoard? get() = null

    /** A remote keyboard whose Caps Lock and Fn Lock states should stay synced with the PC. */
    protected open val keyboardView: CrossRemoteKeyboardActivity.PcKeyboardView? get() = null

    /** False for a screen that is used without the PC. */
    protected open val connects: Boolean get() = true

    /** The back arrow at the top. */
    protected open fun leave() = finish()

    /** True once the PC has said that it can paste a picture where its cursor is. */
    protected var pcPastes = false
        private set

    /** The PC has accepted the session. */
    protected open fun onConnected() {}

    private fun onPcCommand(text: String) {
        when {
            text == "paste 1" -> pcPastes = true
            text.startsWith("volume ") -> text.substring(7).toIntOrNull()?.let { volumeBoard?.setVolume(it) }
            text == "caps 1" -> keyboardView?.setCapsLock(true)
            text == "caps 0" -> keyboardView?.setCapsLock(false)
            text == "fn 1" -> keyboardView?.setFnLock(true)
            text == "fn 0" -> keyboardView?.setFnLock(false)
            text.startsWith("apps ") -> onApps(text.substring(5))
            text.startsWith("note ") -> Toast.makeText(this, text.substring(5), Toast.LENGTH_LONG).show()
        }
    }

    /** The PC's answer to "apps?". */
    protected open fun onApps(json: String) {}

    /** The controls below the status line. */
    abstract fun body(): View

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF0B1524.toInt(), BACKGROUND, 0xFF081120.toInt()))
        link = CrossRemoteLink(this, "input", { text, connected ->
            status.text = text
            if (!connected) pcPastes = false
            status.setTextColor(if (connected) 0xFF3CE08E.toInt() else 0xFFF6BD41.toInt())
            if (connected) {
                if (volumeBoard != null) link.command("vol?")
                if (keyboardView != null) link.command("keys?")
                onConnected()
            }
        }, ::onPcCommand, toolName)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(2), dp(8), dp(2))
        }
        header.addView(TextView(this).apply {
            text = "‹"
            textSize = 28f
            setTextColor(Color.WHITE)
            setPadding(dp(8), 0, dp(16), dp(4))
            setOnClickListener { leave() }
        })
        status = TextView(this).apply { textSize = 13f; setTextColor(Color.LTGRAY) }
        header.addView(status, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(body(), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (connects) link.start()
    }

    override fun onPause() {
        super.onPause()
        link.stop() // the PC releases everything that is still held
    }

    companion object {
        const val BACKGROUND = 0xFF02060C.toInt()
    }
}
