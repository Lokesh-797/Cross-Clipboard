// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import helium314.keyboard.latin.utils.prefs

/** A PC keyboard: several keys can be held at once. Ctrl/Shift/Alt/Win: a tap sends the key, a long press holds it. FN LOCK: F1-F12 become media keys. */
class CrossRemoteKeyboardActivity : CrossRemoteScreen() {
    private var keyboard: PcKeyboardView? = null
    override val toolName get() = "Keyboard"

    override fun body(): View = PcKeyboardView(this, { link.command(it) }).also { keyboard = it }

    override fun onPause() {
        keyboard?.reset()
        super.onPause()
    }

    companion object {
        const val PREF_VIBRATION = "cross_remote_vibration" // ms, 0 = off
        const val DEFAULT_VIBRATION = 20
    }

    private class Key(val label: String, val vk: Int, val width: Float = 1f, val special: Boolean = false) {
        val rect = RectF()
        val modifier get() = vk in CrossRemoteKeys.MODIFIERS
    }

    private class Row(val height: Float, val keys: List<Key>)

    /** With [pick] set the keyboard sends nothing and reports the chosen combination instead. */
    @SuppressLint("ViewConstructor")
    class PcKeyboardView(context: Context, private val send: (String) -> Unit,
                         private val pick: ((String) -> Unit)? = null) : View(context) {
        private val vibration = context.prefs().getInt(PREF_VIBRATION, DEFAULT_VIBRATION)
        private val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        private var fnLock = false
        private val sent = HashMap<Int, Int>() // pointer id -> key code that was pressed
        private var repeatingCode = 0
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
            Row(1f, listOf(s("SHIFT", 16, 2f), Key(":\n;", 186), Key("\"\n'", 222), Key("|\n\\", 220),
                Key("<\n,", 188), Key(">\n.", 190), Key("?\n/", 191), s("↑", 38), s("FN\nLOCK", FN))),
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
                send("kd $repeatingCode")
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
                val down = held.containsValue(key) || (key.modifier && key.vk in latched) || (key.vk == FN && fnLock)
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
                val lines = ((if (fnLock) FN_KEYS[key.vk]?.first else null) ?: key.label).split('\n')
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

        @Suppress("DEPRECATION")
        private fun vibrate() {
            if (vibration <= 0) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                vibrator?.vibrate(VibrationEffect.createOneShot(vibration.toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
            else vibrator?.vibrate(vibration.toLong())
        }

        private fun codeOf(key: Key) = (if (fnLock) FN_KEYS[key.vk]?.second else null) ?: key.vk

        /** The modifiers that are switched on, in the order shortcuts are written. */
        fun modifierNames() = listOf("Ctrl" to CrossRemoteKeys.CTRL, "Shift" to CrossRemoteKeys.SHIFT,
            "Alt" to CrossRemoteKeys.ALT, "Win" to CrossRemoteKeys.WIN).filter { it.second in latched }.map { it.first }

        private fun press(pointer: Int, key: Key) {
            vibrate()
            if (key.vk == FN) {
                fnLock = !fnLock
                return
            }
            if (pick != null) {
                if (key.modifier) {
                    if (!latched.remove(key.vk)) latched.add(key.vk)
                } else {
                    val code = codeOf(key)
                    val name = CrossRemoteKeys.NAMED.entries.firstOrNull { it.value == code }?.key ?: return
                    pick.invoke((modifierNames() + name).joinToString("+"))
                }
                return
            }
            held[pointer] = key
            if (key.modifier) {
                if (key.vk in latched) unlatching.add(key.vk)
                else {
                    combined.remove(key.vk)
                    send("kd ${key.vk}")
                    val hold = Runnable {
                        if (key.vk !in combined) {
                            latched.add(key.vk)
                            vibrate()
                            invalidate()
                        }
                    }
                    holds[key.vk] = hold
                    repeats.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
                return
            }
            held.values.filter { it.modifier }.forEach { combined.add(it.vk) }
            val code = codeOf(key)
            sent[pointer] = code
            send("kd $code")
            stopRepeat()
            // only keys where repeating helps: not Esc, Caps, Print Screen, F keys or keys that open apps
            if (code != 27 && code != 20 && code != 44 && code !in 112..123 && code !in LAUNCH_KEYS) {
                repeating = key
                repeatingCode = code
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
            send("ku ${sent.remove(pointer) ?: key.vk}")
        }

        private fun stopRepeat() {
            repeating = null
            repeats.removeCallbacks(repeat)
        }

        fun reset() {
            stopRepeat()
            holds.values.forEach { repeats.removeCallbacks(it) }
            holds.clear()
            (held.entries.map { sent[it.key] ?: it.value.vk } + latched).toSet().forEach { send("ku $it") }
            sent.clear()
            held.clear()
            latched.clear()
            combined.clear()
            unlatching.clear()
            invalidate()
        }

        private companion object {
            const val FN = -1 // handled on the phone: a PC's own Fn key cannot be sent
            /** What F1-F12 do while FN LOCK is on. */
            val FN_KEYS = mapOf(112 to ("MUTE" to 173), 113 to ("VOL −" to 174), 114 to ("VOL +" to 175),
                115 to ("PREV" to 177), 116 to ("PLAY" to 179), 117 to ("NEXT" to 176), 118 to ("STOP" to 178),
                119 to ("WEB\nHOME" to 172), 120 to ("SEARCH" to 170), 121 to ("MAIL" to 180),
                122 to ("REFRESH" to 168), 123 to ("CALC" to 183))
            val LAUNCH_KEYS = setOf(168, 170, 172, 178, 179, 180, 183, 173)
            fun s(label: String, vk: Int, width: Float = 1f) = Key(label, vk, width, true)
        }
    }
}
