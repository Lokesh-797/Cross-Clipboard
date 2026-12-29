// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.AlertDialog
import android.content.Intent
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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupMenu
import helium314.keyboard.latin.R

/** Remote tab (3rd): tools that control the PC (Keyboard, Touchpad, Camera share) and the saved shortcuts. */
class CrossRemoteActivity : CrossScreen() {
    override val heading = "Remote"
    override val tab get() = 2

    override fun tabHeader(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        setPadding(dp(4), dp(12), dp(4), dp(14))
        addView(label("Remote", 25f, Color.WHITE).apply {
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
    }

    private fun sectionTitle(title: String): View = label(title, 18.5f, REMOTE_BLUE).apply {
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(10), dp(6), dp(10), dp(8))
    }

    private fun tileRipple(): RippleDrawable {
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(18).toFloat()
        }
        return RippleDrawable(ColorStateList.valueOf(0x28FFFFFF), null, mask)
    }

    private fun toolTile(name: String, iconRes: Int, iconSize: Int = 40, onClick: () -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(6), dp(14), dp(6), dp(12))
        background = tileRipple()
        minimumHeight = dp(94)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        addView(icon(iconRes, Color.WHITE, iconSize))
        addView(label(name, 13f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(0, dp(10), 0, 0)
        })
    }

    override fun onResume() {
        super.onResume()
        refreshOnReturn() // a shortcut may have been added or changed
    }

    private fun openEditor(id: String?) =
        startActivity(Intent(this, CrossShortcutEditorActivity::class.java).putExtra("id", id))

    private fun shortcutTile(shortcut: CrossShortcut): View = FrameLayout(this).apply {
        val tile = toolTile(shortcut.name, R.drawable.ic_cross_remote, iconSize = 42) {
            startActivity(Intent(context, CrossShortcutActivity::class.java).putExtra("id", shortcut.id))
        } as LinearLayout
        shortcut.bitmap()?.let { picture ->
            val image = tile.getChildAt(0) as ImageView
            image.imageTintList = null
            image.setImageBitmap(picture)
        }
        addView(tile, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(label("⋮", 20f, Color.WHITE).apply {
            setPadding(dp(8), dp(2), dp(2), dp(8))
            setOnClickListener { anchor ->
                CrossRemoteDialogs.showPopupMenu(context, anchor, listOf(
                    Triple("Edit", R.drawable.ic_cross_edit, CrossRemoteDialogs.ACTION),
                    Triple("Delete", R.drawable.ic_cross_trash, CrossRemoteDialogs.DANGER))) { idx ->
                    if (idx == 0) openEditor(shortcut.id) else confirmDelete(shortcut)
                }
            }
        }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END))
    }

    private fun confirmDelete(shortcut: CrossShortcut) {
        val msg = label("Delete \"${shortcut.name}\"?", 16f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(22), dp(20), dp(22))
        }
        CrossRemoteDialogs.buildDialog(
            this,
            body = msg,
            positiveText = "Delete",
            onPositive = { d ->
                d.dismiss()
                CrossShortcutStore.delete(this, shortcut.id)
                rebuild()
            },
            negativeText = "Back"
        )
    }

    override fun content() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glass(28, CrossGlass.PANEL)
            setPadding(dp(16), dp(20), dp(16), dp(24))
        }

        // Tools section
        panel.addView(sectionTitle("Tools"), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val toolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, dp(6), 0, dp(22))
        }
        val tools = listOf(
            Triple("Keyboard", R.drawable.ic_cross_keyboard, CrossRemoteKeyboardActivity::class.java),
            Triple("Touchpad", R.drawable.ic_cross_touchpad, CrossTouchpadActivity::class.java),
            Triple("Camera share", R.drawable.ic_cross_camera, CrossCameraShareActivity::class.java)
        )
        tools.forEach { (title, iconRes, target) ->
            toolsRow.addView(
                toolTile(title, iconRes) { startActivity(Intent(this, target)) },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
            )
        }
        panel.addView(toolsRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Shortcuts section
        panel.addView(sectionTitle("Shortcuts"), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // saved shortcuts, then Add; three to a row
        val tiles = CrossShortcutStore.load(this).map { shortcutTile(it) } +
            toolTile("Add", R.drawable.ic_cross_add, iconSize = 46) { openEditor(null) }
        tiles.chunked(3).forEachIndexed { rowIdx, row ->
            val line = LinearLayout(this).apply { setPadding(0, dp(if (rowIdx == 0) 6 else 18), 0, 0) }
            row.forEach {
                line.addView(it, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
            }
            repeat(3 - row.size) {
                line.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
            }
            panel.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        list.addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f).apply {
            topMargin = dp(2)
            bottomMargin = dp(6)
        })
    }

    private companion object {
        const val REMOTE_BLUE = 0xFF3AA6F0.toInt()
    }
}
