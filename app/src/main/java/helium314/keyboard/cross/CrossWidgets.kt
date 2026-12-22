// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import kotlin.math.min
import kotlin.math.sin

/** Round progress with the percentage in the middle. */
class RingView(context: Context) : View(context) {
    var percent = 0f
        set(value) { field = value.coerceIn(0f, 100f); invalidate() }
    var centerText = "0%"
        set(value) { field = value; invalidate() }
    private val density = resources.displayMetrics.density
    private val stroke = 11f * density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; color = 0x33FFFFFF }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke * 1.8f; strokeCap = Paint.Cap.ROUND; alpha = 40 }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD; textSize = 36f * density
    }
    private val box = RectF()

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width, height) / 2f - stroke
        if (radius <= 0) return
        box.set(cx - radius, cy - radius, cx + radius, cy + radius)
        val shader = SweepGradient(cx, cy, intArrayOf(0xFF6A5CF5.toInt(), 0xFF35D6F5.toInt(), 0xFF6A5CF5.toInt()), null)
        arc.shader = shader
        glow.shader = shader
        canvas.drawArc(box, 0f, 360f, false, track)
        if (percent > 0f) {
            canvas.save()
            canvas.rotate(-90f, cx, cy)
            canvas.drawArc(box, 0f, 360f * percent / 100f, false, glow)
            canvas.drawArc(box, 0f, 360f * percent / 100f, false, arc)
            canvas.restore()
        }
        canvas.drawText(centerText, cx, cy - (text.descent() + text.ascent()) / 2f, text)
    }
}

/** Two waves moving from the phone to the other device while a transfer is running. */
class WaveView(context: Context) : View(context) {
    var active = false
        set(value) { field = value; invalidate() }
    private var phase = 0f
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        if (w <= 0f) return
        val mid = height / 2f
        paint.shader = LinearGradient(0f, 0f, w, 0f, intArrayOf(0x006A5CF5, 0xFF6A5CF5.toInt(), 0xFF35D6F5.toInt(), 0x0035D6F5), null, Shader.TileMode.CLAMP)
        for (wave in 0..1) {
            path.reset()
            val amplitude = if (active) (if (wave == 0) 14f else 8f) * density else 0f
            var x = 0f
            while (x <= w) {
                val edge = min(x, w - x) / (w / 2f) // calm at both ends
                val y = mid + amplitude * edge * sin((x / (22f * density)) - phase + wave * 1.7f)
                if (x == 0f) path.moveTo(x, y) else path.lineTo(x, y)
                x += 4f
            }
            paint.alpha = if (wave == 0) 255 else 140
            canvas.drawPath(path, paint)
        }
        if (active) {
            phase += 0.18f
            postInvalidateOnAnimation()
        }
    }
}

/** Six single digit boxes for the pairing code. */
class DigitBoxes(context: Context) : LinearLayout(context) {
    private inner class PinEditText(ctx: Context, private val boxIndex: Int) : EditText(ctx) {
        override fun onCreateInputConnection(outAttrs: android.view.inputmethod.EditorInfo): android.view.inputmethod.InputConnection? {
            val base = super.onCreateInputConnection(outAttrs) ?: return null
            return object : android.view.inputmethod.InputConnectionWrapper(base, true) {
                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                    if (beforeLength > 0 && afterLength == 0) {
                        handleBackspace(boxIndex)
                        return true
                    }
                    return super.deleteSurroundingText(beforeLength, afterLength)
                }

                override fun sendKeyEvent(event: KeyEvent): Boolean {
                    if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DEL) {
                        handleBackspace(boxIndex)
                        return true
                    }
                    return super.sendKeyEvent(event)
                }
            }
        }
    }

    private val boxes = List(6) { PinEditText(context, it) }
    private val density = resources.displayMetrics.density
    private var updating = false

    private fun handleBackspace(index: Int) {
        val current = boxes[index]
        updating = true
        try {
            if (current.text.isNotEmpty()) {
                current.setText("")
                if (index > 0) {
                    boxes[index - 1].requestFocus()
                    boxes[index - 1].setSelection(boxes[index - 1].text.length)
                }
            } else if (index > 0) {
                val prev = boxes[index - 1]
                prev.setText("")
                prev.requestFocus()
                prev.setSelection(0)
            }
        } finally {
            updating = false
        }
    }

    init {
        gravity = Gravity.CENTER
        boxes.forEachIndexed { index, box ->
            box.apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                filters = arrayOf(InputFilter.LengthFilter(1))
                gravity = Gravity.CENTER
                textSize = 18f
                setTextColor(Color.WHITE)
                setPadding(0, 0, 0, 0)
                background = GradientDrawable().apply { setColor(0x22406CFF); cornerRadius = 8f * density; setStroke((1.2f * density).toInt(), 0xFF3A82F7.toInt()) }
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        if (updating) return
                        if (s?.length == 1 && index < 5) {
                            boxes[index + 1].requestFocus()
                            boxes[index + 1].setSelection(boxes[index + 1].text.length)
                        }
                    }
                })
                setOnKeyListener { _, keyCode, event ->
                    if (keyCode == KeyEvent.KEYCODE_DEL && event.action == KeyEvent.ACTION_DOWN) {
                        handleBackspace(index)
                        true
                    } else false
                }
            }
            addView(box, LayoutParams(0, (44 * density).toInt(), 1f).apply { setMargins((2 * density).toInt(), 0, (2 * density).toInt(), 0) })
        }
    }

    fun code() = boxes.joinToString("") { it.text.toString() }
    fun clear() { boxes.forEach { it.setText("") }; boxes[0].requestFocus() }
}

/** Little picture of the keyboard for the settings tab. */
class MiniKeyboardView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val key = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density; color = 0x663A82F7 }
    private val box = RectF()

    override fun onDraw(canvas: Canvas) {
        val gap = 3f * density
        val rows = intArrayOf(6, 5, 4)
        val keyHeight = (height - gap * (rows.size - 1)) / rows.size
        rows.forEachIndexed { r, count ->
            val keyWidth = (width - gap * (count - 1)) / count
            for (k in 0 until count) {
                val left = k * (keyWidth + gap)
                val top = r * (keyHeight + gap)
                box.set(left, top, left + keyWidth, top + keyHeight)
                val bar = r == 2 && k == 2
                if (bar) key.shader = LinearGradient(box.left, 0f, box.right, 0f, 0xFF6A5CF5.toInt(), 0xFF35D6F5.toInt(), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(box, 4f * density, 4f * density, key)
                canvas.drawRoundRect(box, 4f * density, 4f * density, edge)
                if (bar) key.shader = null
            }
        }
    }
}
