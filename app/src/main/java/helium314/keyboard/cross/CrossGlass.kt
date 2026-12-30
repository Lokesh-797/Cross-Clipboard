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
 * The glass of the app: cards are dark blue with a rim that catches the light; things to press are a solid,
 * lighter blue with squarer corners. Those turn bright blue while pressed or chosen, or when [lit] says so.
 */
class CrossGlass(private val density: Float, private val radius: Float, private val kind: Int = KEY, private val bordered: Boolean = true,
                 private val raised: Boolean = false,
                 private val solid: Boolean = false, // a thick 3D block, for the shortcut controls
                 private val tone: IntArray? = null) : Drawable() { // own top, middle and bottom colour
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG)
    private val under = RectF()
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f * density }
    private val bevel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.8f * density }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3.5f * density; color = 0x445EB8FF
    }
    private val box = RectF()
    private var pressed = false
    private val depthDp get() = if (solid) SOLID_DEPTH else DEPTH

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
        if (raised || solid) {
            // the face sits above its own side wall, and sinks into it while pressed
            box.bottom -= depthDp * density
            if (lit || pressed) box.offset(0f, (depthDp - 1) * density)
        }
        if (box.isEmpty) return
        val on = lit || pressed
        fun down(colors: IntArray) =
            LinearGradient(0f, box.top, 0f, box.bottom, colors, floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        body.shader = down(when {
            on -> intArrayOf(0xFF3A8AF0.toInt(), 0xFF2870D8.toInt(), 0xFF2262C0.toInt())
            tone != null -> tone
            solid -> intArrayOf(0xFF52719F.toInt(), 0xFF2F4872.toInt(), 0xFF223558.toInt())
            kind == PANEL -> intArrayOf(0xFA192638.toInt(), 0xFA0C1420.toInt(), 0xFA101C2D.toInt())
            kind == WELL -> intArrayOf(0xFF090F19.toInt(), 0xFF0D1624.toInt(), 0xFF142236.toInt())
            else -> intArrayOf(0xFF2C4266.toInt(), 0xFF243756.toInt(), 0xFF20314D.toInt())
        })
        rim.shader = down(if (on) intArrayOf(0xCCA8D4FF.toInt(), 0x665EB8FF, 0x884A90E2.toInt())
            else if (kind == KEY) intArrayOf(0x80AFCDF2.toInt(), 0x40688EC0, 0x406A90C0)
            else intArrayOf(0xB3AFCDF2.toInt(), 0x45688EC0, 0x8F7FB2EA.toInt()))
        // a faint sheen at the top, fading out without an edge of its own
        shine.shader = LinearGradient(0f, box.top, 0f, box.top + min(box.height() * 0.5f, 56f * density),
            when (kind) { KEY -> 0x14FFFFFF; PANEL -> 0x16FFFFFF; else -> 0x0AFFFFFF }, 0x00FFFFFF, Shader.TileMode.CLAMP)
        if (solid) {
            // the edge of the face: lit from above, shaded below
            bevel.shader = LinearGradient(0f, box.top, 0f, box.bottom,
                intArrayOf(0xD9DCEBFF.toInt(), 0x33AFCDF2, 0x00000000, 0x80000000.toInt()),
                floatArrayOf(0f, 0.3f, 0.6f, 1f), Shader.TileMode.CLAMP)
        }
    }

    /** The corner for [width] x [height]: round things stay round, other keys are not drawn as capsules. */
    private fun corner(width: Float, height: Float): Float {
        val asked = min(radius * density, min(width, height) / 2)
        val round = radius >= 100 // the joystick, its knob, round icons and the like
        return if (kind == KEY && !round) min(asked, 14 * density) else asked
    }

    override fun draw(canvas: Canvas) {
        if (box.isEmpty) return
        val r = corner(box.width(), box.height())
        if (kind == FLAT && !lit && !pressed) return // a row of a list: the line under it is all it shows
        if (solid) return drawSolid(canvas, r)
        if (raised) {
            val depth = (if (lit || pressed) 1f else DEPTH) * density
            under.set(box)
            under.offset(0f, depth + density)
            edge.color = 0x66000000
            canvas.drawRoundRect(under, r, r, edge) // shadow
            under.offset(0f, -density)
            edge.color = 0xFF14233C.toInt()
            canvas.drawRoundRect(under, r, r, edge) // side wall
        }
        canvas.drawRoundRect(box, r, r, body)
        canvas.drawRoundRect(box, r, r, shine)
        if (lit || pressed) canvas.drawRoundRect(box, r, r, halo)
        if (bordered) canvas.drawRoundRect(box, r, r, rim)
    }

    private fun drawSolid(canvas: Canvas, r: Float) {
        val depth = (if (lit || pressed) 1f else SOLID_DEPTH) * density
        // soft shadow on the ground, wider and fainter outwards
        edge.color = 0x30000000
        for (spread in 3 downTo 1) {
            under.set(box)
            under.inset(-spread * 0.6f * density, 0f)
            under.offset(0f, depth + spread * density)
            canvas.drawRoundRect(under, r, r, edge)
        }
        // the side wall, a stack of slices that gets lighter towards the face
        var at = depth
        while (at > 0f) {
            under.set(box)
            under.offset(0f, at)
            edge.color = if (at > depth - density) 0xFF4C6C9C.toInt() // the lower lip catches some light
                else if (at > depth * 0.45f) 0xFF152643.toInt() else 0xFF1D3256.toInt()
            canvas.drawRoundRect(under, r, r, edge)
            at -= density * 0.75f
        }
        canvas.drawRoundRect(box, r, r, body)
        canvas.drawRoundRect(box, r, r, shine)
        if (lit || pressed) canvas.drawRoundRect(box, r, r, halo)
        under.set(box)
        under.inset(0.6f * density, 0.6f * density)
        canvas.drawRoundRect(under, r, r, bevel)
    }

    /** Draws itself at [at], for the views that paint their own controls. */
    fun drawAt(canvas: Canvas, at: RectF, on: Boolean = false) {
        lit = on
        setBounds(at.left.toInt(), at.top.toInt(), at.right.toInt(), at.bottom.toInt())
        draw(canvas)
    }

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, corner(bounds.width().toFloat(), bounds.height().toFloat()))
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
        const val DEPTH = 3f // dp, how far a raised thing stands out
        const val SOLID_DEPTH = 7f // dp, the thickness of a solid 3D block
        const val KEY = 0 // something to press
        const val PANEL = 1 // a card or popup that holds things
        const val WELL = 2 // a large sunken surface, like the touchpad
        const val FLAT = 3 // a row or cell of a list
    }
}
