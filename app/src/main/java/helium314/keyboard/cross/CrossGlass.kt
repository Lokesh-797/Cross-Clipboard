// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.min

/**
 * The glass of the Remote tab: a dark blue body, a rim that catches the light and, on things to press, a gloss
 * over the upper half. It lights up blue while pressed or chosen, or when [lit] says so.
 */
class CrossGlass(private val density: Float, private val radius: Float, private val kind: Int = KEY) : Drawable() {
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f * density }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3.5f * density; color = 0x445EB8FF
    }
    private val box = RectF()
    private val top = RectF()
    private var pressed = false

    var lit = false
        set(value) {
            if (field == value) return
            field = value
            shade()
            invalidateSelf()
        }

    override fun isStateful() = true

    override fun onStateChange(state: IntArray): Boolean {
        val now = state.any { it == android.R.attr.state_pressed || it == android.R.attr.state_selected }
        if (now == pressed) return false
        pressed = now
        shade()
        invalidateSelf()
        return true
    }

    override fun onBoundsChange(bounds: Rect) = shade()

    private fun shade() {
        box.set(bounds)
        box.inset(0.7f * density, 0.7f * density)
        if (box.isEmpty) return
        val on = lit || pressed
        fun down(colors: IntArray) =
            LinearGradient(0f, box.top, 0f, box.bottom, colors, floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        body.shader = down(when {
            on -> intArrayOf(0xFF4A76A6.toInt(), 0xFF1D3F64.toInt(), 0xFF336092.toInt())
            kind == PANEL -> intArrayOf(0xFA192638.toInt(), 0xFA0C1420.toInt(), 0xFA101C2D.toInt())
            kind == WELL -> intArrayOf(0xFF090F19.toInt(), 0xFF0D1624.toInt(), 0xFF142236.toInt())
            else -> intArrayOf(0xFF35465D.toInt(), 0xFF172232.toInt(), 0xFF22354E.toInt())
        })
        rim.shader = down(if (on) intArrayOf(0xFFD6ECFF.toInt(), 0x995EB8FF.toInt(), 0xFF8CCBFF.toInt())
            else intArrayOf(0xB3AFCDF2.toInt(), 0x45688EC0, 0x8F7FB2EA.toInt()))
        // the gloss: on the upper half of a key, a faint sheen on the top of a panel
        val side = min(box.height() * 0.2f, 7f * density)
        top.set(box.left + side, box.top + 1.6f * density, box.right - side,
            if (kind == KEY) box.top + box.height() * 0.46f else box.top + min(box.height() * 0.3f, 56f * density))
        shine.shader = LinearGradient(0f, top.top, 0f, top.bottom,
            when (kind) { KEY -> if (on) 0x4DFFFFFF else 0x2EFFFFFF; PANEL -> 0x16FFFFFF; else -> 0x0AFFFFFF },
            if (kind == KEY) 0x02FFFFFF else 0x00FFFFFF, Shader.TileMode.CLAMP)
    }

    private fun corner(of: RectF) = min(radius * density, min(of.width(), of.height()) / 2)

    override fun draw(canvas: Canvas) {
        if (box.isEmpty) return
        val r = corner(box)
        // a circle, like the joystick, gets a round gloss that stays inside it
        val round = r >= box.width() / 2 - 1 && r >= box.height() / 2 - 1
        if (kind == FLAT && !lit && !pressed) return // a row of a list: the line under it is all it shows
        canvas.drawRoundRect(box, r, r, body)
        if (round) canvas.drawOval(box.left + box.width() * 0.17f, box.top + box.height() * 0.05f,
            box.right - box.width() * 0.17f, box.top + box.height() * 0.46f, shine)
        else if (kind == KEY) canvas.drawRoundRect(top, corner(top), corner(top), shine)
        else canvas.drawRoundRect(box, r, r, shine) // no edge of its own on a large surface: it just fades out
        if (lit || pressed) canvas.drawRoundRect(box, r, r, halo)
        canvas.drawRoundRect(box, r, r, rim)
    }

    /** Draws itself at [at], for the views that paint their own controls. */
    fun drawAt(canvas: Canvas, at: RectF, on: Boolean = false) {
        lit = on
        setBounds(at.left.toInt(), at.top.toInt(), at.right.toInt(), at.bottom.toInt())
        draw(canvas)
    }

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, min(radius * density, min(bounds.width(), bounds.height()) / 2f))
    }

    override fun setAlpha(alpha: Int) {
        body.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        body.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        const val KEY = 0 // something to press
        const val PANEL = 1 // a card or popup that holds things
        const val WELL = 2 // a large sunken surface, like the touchpad
        const val FLAT = 3 // a row or cell of a list
    }
}
