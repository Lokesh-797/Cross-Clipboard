// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

/** A PC keyboard: several keys can be held at once. Ctrl/Shift/Alt/Win: a tap sends the key, a long press holds it. */
class CrossRemoteKeyboardActivity : CrossRemoteScreen() {
    private var keyboard: PcKeyboardView? = null
    override val toolName get() = "Keyboard"

    override fun body(): View = PcKeyboardView(this) { link.command(it) }.also { keyboard = it }

    override fun onPause() {
        keyboard?.reset()
        super.onPause()
    }

    private class Key(val label: String, val vk: Int, val width: Float = 1f, val special: Boolean = false) {
        val rect = RectF()
        val modifier get() = vk in CrossRemoteKeys.MODIFIERS
    }

    private class Row(val height: Float, val keys: List<Key>)

    @SuppressLint("ViewConstructor")
    private class PcKeyboardView(context: Context, private val send: (String) -> Unit) : View(context) {
        private val rows: List<Row> = listOf(
            Row(0.7f, listOf(Key("PRT\nSC", 44), Key("INSERT", 45), Key("HOME", 36), Key("END", 35),
                Key("PG\nUP", 33), Key("PG\nDN", 34))),
            Row(0.7f, (1..6).map { Key("F$it", 111 + it) }),
            Row(0.7f, (7..12).map { Key("F$it", 111 + it) }),
            Row(1f, listOf(s("ESC", 27), Key("~\n`", 192), Key("_\n-", 189), Key("+\n=", 187), Key("{\n[", 219),
                Key("}\n]", 221), s("DEL", 46, 1.6f), s("BACK\n←", 8, 2.4f))),
            Row(1f, listOf("!\n1", "@\n2", "#\n3", "\$\n4", "%\n5", "^\n6", "&\n7", "*\n8", "(\n9", ")\n0")
                .map { Key(it, it.last().code) }),
            Row(1f, "QWERTYUIOP".map { Key(it.toString(), it.code) }),
            Row(1f, listOf(s("TAB", 9)) + "ASDFGHJKL".map { Key(it.toString(), it.code) }),
            Row(1f, listOf(s("CAPS\nLOCK", 20)) + "ZXCVBNM".map { Key(it.toString(), it.code) } + s("ENTER", 13, 2f)),
            // one Shift, wide enough to keep ↑ right above ↓
            Row(1f, listOf(s("SHIFT", 16, 3f), Key(":\n;", 186), Key("\"\n'", 222), Key("|\n\\", 220),
                Key("<\n,", 188), Key(">\n.", 190), s("↑", 38), Key("?\n/", 191))),
            Row(1f, listOf(s("CTRL", 17), s("WIN", 91), s("ALT", 18), s("SPACE", 32, 4f), s("←", 37), s("↓", 40), s("→", 39)))
        )
        private val keys = rows.flatMap { it.keys }
        private val density = resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * density }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private val held = HashMap<Int, Key>() // pointer id -> key
        private val latched = LinkedHashSet<Int>() // modifiers held down by a long press, until tapped again
        private val combined = HashSet<Int>() // held modifiers that were used together with another key
        private val unlatching = HashSet<Int>()
        private val holds = HashMap<Int, Runnable>() // modifier -> waiting long press
        private val repeats = Handler(Looper.getMainLooper())
        private var repeating: Key? = null
        private val repeat = object : Runnable {
            override fun run() {
                val key = repeating ?: return
                send("kd ${key.vk}")
                repeats.postDelayed(this, 45)
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            val unit = h / rows.sumOf { it.height.toDouble() }.toFloat()
            var top = 0f
            rows.forEach { row ->
                val wide = w / row.keys.sumOf { it.width.toDouble() }.toFloat()
                var left = 0f
                row.keys.forEach { key ->
                    key.rect.set(left, top, left + wide * key.width, top + unit * row.height)
                    left += wide * key.width
                }
                top += unit * row.height
            }
        }

        override fun onDraw(canvas: Canvas) {
            val gap = 1.5f * density
            val radius = 9f * density
            val box = RectF()
            keys.forEach { key ->
                box.set(key.rect)
                box.inset(gap, gap)
                val down = held.containsValue(key) || (key.modifier && key.vk in latched)
                fill.color = if (down) 0xFF14507A.toInt() else if (key.special) 0xFF020B14.toInt() else 0xFF03131C.toInt()
                border.color = if (key.special) 0xFFF4F01E.toInt() else 0xFF27AAF0.toInt()
                canvas.drawRoundRect(box, radius, radius, fill)
                canvas.drawRoundRect(box, radius, radius, border)
                if (key.vk == CrossRemoteKeys.WIN) {
                    // the Windows logo: four squares
                    val half = minOf(box.width(), box.height()) * 0.17f
                    val space = half * 0.12f
                    for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1))
                        canvas.drawRect(box.centerX() + sx * space - if (sx < 0) half else 0f,
                            box.centerY() + sy * space - if (sy < 0) half else 0f,
                            box.centerX() + sx * space + if (sx > 0) half else 0f,
                            box.centerY() + sy * space + if (sy > 0) half else 0f, text)
                    return@forEach
                }
                val lines = key.label.split('\n')
                var size = minOf(15f * density, box.height() / (lines.size + 1))
                text.textSize = size
                val widest = lines.maxOf { text.measureText(it) }
                if (widest > box.width() - 6 * density) size *= (box.width() - 6 * density) / widest
                text.textSize = size
                var y = box.centerY() - (lines.size - 1) * size * 0.6f + size * 0.36f
                lines.forEach {
                    canvas.drawText(it, box.centerX(), y, text)
                    y += size * 1.2f
                }
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val index = event.actionIndex
            val id = event.getPointerId(index)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    val x = event.getX(index)
                    val y = event.getY(index)
                    keys.firstOrNull { it.rect.contains(x, y) }?.let { press(id, it) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> release(id)
                MotionEvent.ACTION_CANCEL -> reset()
            }
            invalidate()
            return true
        }

        private fun press(pointer: Int, key: Key) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            held[pointer] = key
            if (key.modifier) {
                if (key.vk in latched) unlatching.add(key.vk)
                else {
                    combined.remove(key.vk)
                    send("kd ${key.vk}")
                    val hold = Runnable {
                        if (key.vk !in combined) {
                            latched.add(key.vk)
                            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            invalidate()
                        }
                    }
                    holds[key.vk] = hold
                    repeats.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
                return
            }
            held.values.filter { it.modifier }.forEach { combined.add(it.vk) }
            send("kd ${key.vk}")
            stopRepeat()
            if (key.vk != 27 && key.vk != 20 && key.vk != 44 && key.vk !in 112..123) {
                repeating = key
                repeats.postDelayed(repeat, 450)
            }
        }

        private fun release(pointer: Int) {
            val key = held.remove(pointer) ?: return
            if (key.modifier) {
                if (held.values.any { it.vk == key.vk }) return
                holds.remove(key.vk)?.let { repeats.removeCallbacks(it) }
                // long pressed keys stay down; a tap (also on an already held key) releases
                if (unlatching.remove(key.vk) || key.vk !in latched) {
                    latched.remove(key.vk)
                    send("ku ${key.vk}")
                }
                return
            }
            if (repeating === key) stopRepeat()
            send("ku ${key.vk}")
        }

        private fun stopRepeat() {
            repeating = null
            repeats.removeCallbacks(repeat)
        }

        fun reset() {
            stopRepeat()
            holds.values.forEach { repeats.removeCallbacks(it) }
            holds.clear()
            (held.values.map { it.vk } + latched).toSet().forEach { send("ku $it") }
            held.clear()
            latched.clear()
            combined.clear()
            unlatching.clear()
            invalidate()
        }

        private companion object {
            fun s(label: String, vk: Int, width: Float = 1f) = Key(label, vk, width, true)
        }
    }
}
