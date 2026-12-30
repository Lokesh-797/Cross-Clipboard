// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/** Touchpad with a scroll bar on the right and left / middle / right buttons below. */
@SuppressLint("ViewConstructor")
class CrossTouchpadView(context: Context, private val send: (String) -> Unit) : View(context) {
    private val density = resources.displayMetrics.density
    private val click = CrossVibration(context, 5) // mouse buttons
    private val notch = CrossVibration(context, 4, 0.7f) // one light bump per step of the scroll bar, like a wheel
    private var rolled = 0f // how far the dots of the scroll bar have moved
    private var sinceNotch = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val pad = RectF()
    private val strip = RectF()
    private val buttons = listOf("l" to RectF(), "m" to RectF(), "r" to RectF())
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val surface = CrossGlass(density, 20f, CrossGlass.WELL)
    private val scrollGlass = CrossGlass(density, 999f, CrossGlass.WELL)
    private val keys = CrossGlass(density, 22f, solid = true)

    private class Touch(var x: Float, var y: Float, val button: String?, val scroll: Boolean)

    private val touches = HashMap<Int, Touch>()
    private var restX = 0f
    private var restY = 0f
    private var wheel = 0f
    private var sideWheel = 0f
    private var travelled = 0f
    private var mostFingers = 0
    private var started = 0L

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val gap = 3f * density
        val buttonHeight = minOf(72f * density, h * 0.2f)
        val stripWidth = minOf(52f * density, w * 0.14f)
        val bottom = h - buttonHeight
        pad.set(gap, gap, w - stripWidth - gap, bottom - gap)
        strip.set(w - stripWidth, gap, w - gap, bottom - gap)
        val unit = w / 6.2f
        buttons[0].second.set(gap, bottom, unit * 2.55f, h - gap)
        buttons[1].second.set(unit * 2.55f + gap, bottom, unit * 3.65f, h - gap)
        buttons[2].second.set(unit * 3.65f + gap, bottom, w - gap, h - gap)
    }

    override fun onDraw(canvas: Canvas) {
        surface.drawAt(canvas, pad)
        scrollGlass.drawAt(canvas, strip)
        fill.color = 0xFF14B4F0.toInt()
        val inset = strip.height() * 0.08f
        // a dotted line that rolls along with the finger
        val step = 12 * density
        val dot = 3 * density
        var y = strip.top + inset + rolled.mod(step)
        while (y <= strip.bottom - inset) {
            canvas.drawCircle(strip.centerX(), y, dot, fill)
            y += step
        }
        buttons.forEach { (name, box) ->
            keys.drawAt(canvas, box, touches.values.any { it.button == name })
            val sink = if (touches.values.any { it.button == name }) CrossGlass.SOLID_DEPTH - 1 else 0f
            val face = RectF(box.left, box.top + sink * density, box.right,
                box.bottom - (CrossGlass.SOLID_DEPTH - sink) * density)
            drawMouse(canvas, RectF(face).apply { offset(0f, 2 * density) }, name, 0xFF0C1830.toInt())
            drawMouse(canvas, face, name, 0xFFCDE9FA.toInt())
        }
    }

    private val mouse = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB9DDF2.toInt() }
    private val shell = android.graphics.Path()

    /** A small mouse with the part filled that the button clicks: left, wheel or right. */
    private fun drawMouse(canvas: Canvas, box: RectF, button: String, colour: Int) {
        mouse.color = colour
        val h = minOf(box.height() * 0.56f, 34f * density)
        val w = h * 0.68f
        val body = RectF(box.centerX() - w / 2, box.centerY() - h / 2, box.centerX() + w / 2, box.centerY() + h / 2)
        val split = body.top + h * 0.44f
        shell.rewind()
        shell.addRoundRect(body, w / 2, w / 2, android.graphics.Path.Direction.CW)
        mouse.style = Paint.Style.FILL
        if (button != "m") {
            canvas.save()
            canvas.clipPath(shell)
            val from = if (button == "l") body.left else body.centerX()
            canvas.drawRect(from, body.top, from + w / 2, split, mouse)
            canvas.restore()
        }
        mouse.style = Paint.Style.STROKE
        mouse.strokeWidth = 1.5f * density
        canvas.drawPath(shell, mouse)
        canvas.drawLine(body.left, split, body.right, split, mouse)
        canvas.drawLine(body.centerX(), body.top, body.centerX(), split, mouse)
        val wheel = RectF(body.centerX() - w * 0.11f, body.top + h * 0.1f, body.centerX() + w * 0.11f, split - h * 0.08f)
        mouse.style = Paint.Style.FILL
        if (button != "m") mouse.color = 0xFF1B283A.toInt()
        canvas.drawRoundRect(wheel, wheel.width() / 2, wheel.width() / 2, mouse)
        mouse.color = colour
        mouse.style = Paint.Style.STROKE
        canvas.drawRoundRect(wheel, wheel.width() / 2, wheel.width() / 2, mouse)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> down(event, event.actionIndex)
            MotionEvent.ACTION_MOVE -> move(event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> up(event.getPointerId(event.actionIndex), event.eventTime)
            MotionEvent.ACTION_CANCEL -> release()
        }
        return true
    }

    private fun padFingers() = touches.values.count { it.button == null && !it.scroll }

    private fun down(event: MotionEvent, index: Int) {
        val x = event.getX(index)
        val y = event.getY(index)
        val button = buttons.firstOrNull { it.second.contains(x, y) }?.first
        val scroll = button == null && x >= strip.left
        if (button == null && !scroll && padFingers() == 0) {
            started = event.eventTime
            travelled = 0f
            mostFingers = 0
        }
        touches[event.getPointerId(index)] = Touch(x, y, button, scroll)
        mostFingers = maxOf(mostFingers, padFingers())
        if (button != null) {
            click.tick()
            send("bd $button")
            invalidate()
        }
    }

    private fun move(event: MotionEvent) {
        val fingers = padFingers()
        for (i in 0 until event.pointerCount) {
            val touch = touches[event.getPointerId(i)] ?: continue
            val dx = event.getX(i) - touch.x
            val dy = event.getY(i) - touch.y
            touch.x += dx
            touch.y += dy
            if (touch.button != null) continue
            if (touch.scroll) {
                wheel -= dy / density * 4
                roll(dy)
                continue
            }
            travelled += abs(dx) + abs(dy)
            if (fingers >= 2) {
                wheel -= dy / density * 3 / fingers
                sideWheel += dx / density * 3 / fingers
            } else if (mostFingers < 2) {
                // faster finger, faster pointer
                val speed = 1f + minOf(1.5f, (abs(dx) + abs(dy)) / density / 12f)
                restX += dx / density * speed * 1.4f
                restY += dy / density * speed * 1.4f
            }
        }
        val moveX = restX.toInt()
        val moveY = restY.toInt()
        if (moveX != 0 || moveY != 0) {
            restX -= moveX
            restY -= moveY
            send("mm $moveX $moveY")
        }
        if (abs(wheel) >= 30) {
            send("wh ${wheel.toInt()}")
            wheel = 0f
        }
        if (abs(sideWheel) >= 30) {
            send("hw ${sideWheel.toInt()}")
            sideWheel = 0f
        }
    }

    private fun roll(dy: Float) {
        if (dy == 0f) return
        rolled += dy
        sinceNotch += abs(dy)
        if (sinceNotch >= 12 * density) {
            sinceNotch %= 12 * density
            notch.tick()
        }
        invalidate()
    }

    private fun up(pointer: Int, time: Long) {
        val touch = touches.remove(pointer) ?: return
        if (touch.button != null) {
            send("bu ${touch.button}")
            invalidate()
        } else if (!touch.scroll && padFingers() == 0 && time - started < 250 && travelled < slop * 2) {
            val button = if (mostFingers >= 2) "r" else "l"
            send("bd $button")
            send("bu $button")
        }
    }

    /** Lets go of held buttons, e.g. when the screen closes. */
    fun release() {
        touches.values.mapNotNull { it.button }.forEach { send("bu $it") }
        touches.clear()
        invalidate()
    }
}
