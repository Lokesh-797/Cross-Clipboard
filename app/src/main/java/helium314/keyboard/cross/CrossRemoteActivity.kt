// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.Toast
import helium314.keyboard.latin.R

/** Remote tab (3rd): frontend layout with Tools (Keyboard, Touchpad, Camera share) and Shortcuts (Add). */
class CrossRemoteActivity : CrossScreen() {
    override val heading = "Remote"
    override val tab get() = 2

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    override fun tabHeader(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        setPadding(dp(4), dp(10), dp(4), dp(10))
        addView(label("Remote", 24f, Color.WHITE).apply {
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
    }

    private fun sectionBar(title: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            setColor(0x55081224)
            cornerRadius = dp(10).toFloat()
        }
        setPadding(dp(12), dp(8), dp(12), dp(8))
        addView(label(title, 18f, REMOTE_CYAN).apply {
            setTypeface(typeface, Typeface.BOLD)
        })
    }

    private fun toolTile(name: String, iconRes: Int, iconSize: Int = 38, onClick: () -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(6), dp(12), dp(6), dp(12))
        val mask = rounded(Color.WHITE, 14)
        background = RippleDrawable(ColorStateList.valueOf(0x3324B4F2), null, mask)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        addView(icon(iconRes, Color.WHITE, iconSize))
        addView(label(name, 12.5f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(0, dp(8), 0, 0)
        })
    }

    override fun content() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xCC060C19.toInt())
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0x8824A8F0.toInt())
            }
            setPadding(dp(14), dp(16), dp(14), dp(20))
        }

        // Tools section
        panel.addView(sectionBar("Tools"), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val toolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, dp(8), 0, dp(16))
        }
        val tools = listOf(
            Triple("Keyboard", R.drawable.ic_cross_keyboard, "Keyboard"),
            Triple("Touchpad", R.drawable.ic_cross_touchpad, "Touchpad"),
            Triple("Camera share", R.drawable.ic_cross_camera, "Camera share")
        )
        tools.forEach { (title, iconRes, toastName) ->
            toolsRow.addView(
                toolTile(title, iconRes) { toast("$toastName — coming soon") },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            )
        }
        panel.addView(toolsRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Shortcuts section
        panel.addView(sectionBar("Shortcuts"), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val shortcutsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, dp(8), 0, dp(8))
        }
        shortcutsRow.addView(
            toolTile("Add", R.drawable.ic_cross_add, iconSize = 42) { toast("Add shortcut — coming soon") },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        )
        // Spacers keep the Add button aligned to the first column, matching the reference layout.
        shortcutsRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        shortcutsRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        panel.addView(shortcutsRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        list.addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f).apply {
            topMargin = dp(4)
            bottomMargin = dp(4)
        })
    }

    private companion object {
        const val REMOTE_CYAN = 0xFF24B4F2.toInt()
    }
}
