// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Toast

/** A PC keyboard: several keys can be held at once. Ctrl/Shift/Alt/Win: a tap sends the key, a long press holds it. FN LOCK: F1-F12 work like on an ASUS laptop. */
class CrossRemoteKeyboardActivity : CrossRemoteScreen() {
    private var keyboard: PcKeyboardView? = null
    override val toolName get() = "Keyboard"
    override val keyboardView get() = keyboard

    private var spoken: String? = null // waits until the link is back after the speech window

    override fun body(): View = PcKeyboardView(this, { link.command(it) }).also {
        it.onMic = ::listen
        keyboard = it
    }

    /** The phone's own speech to text; what it hears is typed on the PC. */
    private fun listen() {
        keyboard?.reset()
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM), SPEECH)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "No voice typing app on this phone", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != SPEECH || resultCode != Activity.RESULT_OK) return
        spoken = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            ?.replace('\n', ' ')?.take(2000)
    }

    override fun onConnected() {
        spoken?.let { link.command("t $it") }
        spoken = null
    }

    override fun onPause() {
        keyboard?.reset()
        super.onPause()
    }

    private companion object {
        const val SPEECH = 41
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
        private val vibration = CrossVibration(context)
        var onMic: (() -> Unit)? = null
        private var preview: Key? = null // the character key shown enlarged above itself
        private val hidePreview = Runnable {
            preview = null
            invalidate()
        }
        // the picker has no speech to text, it offers Insert there
        private val micKey = if (pick == null) Key("MIC", MIC, special = true) else Key("INSERT", 45)
        private var fnLock = false
        private var capsLock = false
        private val sent = HashMap<Int, Int>() // pointer id -> key code that was pressed
        private var repeatingCode = 0
        private val tallRows: List<Row> = listOf(
            Row(0.7f, listOf(Key("PRT\nSC", 44), micKey, Key("HOME", 36), Key("END", 35),
                Key("PG\nUP", 33), Key("PG\nDN", 34))),
            Row(0.7f, (1..6).map { Key("F$it", 111 + it) }),
            Row(0.7f, (7..12).map { Key("F$it", 111 + it) }),
            Row(1f, listOf(s("ESC", 27), Key("~\n`", 192), Key("_\n-", 189), Key("+\n=", 187), Key("{\n[", 219),
                Key("}\n]", 221), Key("SEARCH", SEARCH, special = true), s("DEL", 46, 1.6f), s("BACK\n←", 8, 2f))),
            Row(1f, listOf("!\n1", "@\n2", "#\n3", "\$\n4", "%\n5", "^\n6", "&\n7", "*\n8", "(\n9", ")\n0")
                .map { Key(it, it.last().code) }),
            Row(1f, "QWERTYUIOP".map { Key(it.toString(), it.code) }),
            Row(1f, listOf(s("TAB", 9)) + "ASDFGHJKL".map { Key(it.toString(), it.code) }),
            Row(1f, listOf(s("CAPS\nLOCK", 20)) + "ZXCVBNM".map { Key(it.toString(), it.code) } + s("ENTER", 13, 2f)),
            Row(1f, listOf(s("SHIFT", 16, 2f), Key(":\n;", 186), Key("\"\n'", 222), Key("|\n\\", 220),
                Key("<\n,", 188), Key(">\n.", 190), Key("?\n/", 191), s("↑", 38))),
            Row(1f, listOf(s("CTRL", 17), s("FN\nLOCK", FN), s("WIN", 91), s("ALT", 18), s("SPACE", 32, 3.4f),
                s("←", 37), s("↓", 40), s("→", 39)))
        )
        /** Landscape: laid out like a laptop keyboard. */
        private val wideRows: List<Row> = listOf(
            Row(0.8f, listOf(s("ESC", 27)) + (1..12).map { Key("F$it", 111 + it) } +
                Key("SEARCH", SEARCH, special = true) + s("DEL", 46)),
            Row(1f, listOf(Key("~\n`", 192)) + listOf("!\n1", "@\n2", "#\n3", "\$\n4", "%\n5", "^\n6", "&\n7", "*\n8",
                "(\n9", ")\n0").map { Key(it, it.last().code) } +
                listOf(Key("_\n-", 189), Key("+\n=", 187), s("BACK ←", 8, 2f), s("HOME", 36))),
            Row(1f, listOf(s("TAB", 9, 1.5f)) + "QWERTYUIOP".map { Key(it.toString(), it.code) } +
                listOf(Key("{\n[", 219), Key("}\n]", 221), Key("|\n\\", 220, 1.5f), s("END", 35))),
            Row(1f, listOf(s("CAPS LOCK", 20, 2f)) + "ASDFGHJKL".map { Key(it.toString(), it.code) } +
                listOf(Key(":\n;", 186), Key("\"\n'", 222), s("ENTER", 13, 2f), s("PG UP", 33))),
            Row(1f, listOf(s("SHIFT", 16, 3f)) + "ZXCVBNM".map { Key(it.toString(), it.code) } +
                listOf(Key("<\n,", 188), Key(">\n.", 190), Key("?\n/", 191), s("↑", 38), s("PG DN", 34))),
            Row(1f, listOf(s("CTRL", 17, 1.4f), s("FN LOCK", FN, 1.3f), s("WIN", 91), s("ALT", 18, 1.3f),
                s("SPACE", 32, 6f), micKey, s("PRT SC", 44), s("←", 37), s("↓", 40), s("→", 39)))
        )
        private var rows = tallRows
        private var keys = rows.flatMap { it.keys }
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

        fun setCapsLock(on: Boolean) {
            if (capsLock != on) {
                capsLock = on
                invalidate()
            }
        }

        fun setFnLock(on: Boolean) {
            if (fnLock != on) {
                fnLock = on
                invalidate()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            rows = if (pick == null && w > h) wideRows else tallRows
            keys = rows.flatMap { it.keys }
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
            val shiftHeld = CrossRemoteKeys.SHIFT in latched || held.values.any { it.vk == CrossRemoteKeys.SHIFT }
            val upperLetters = capsLock xor shiftHeld
            keys.forEach { key ->
                box.set(key.rect)
                box.inset(gap, gap)
                val down = held.containsValue(key) || (key.modifier && key.vk in latched) ||
                    (key.vk == FN && fnLock) || (key.vk == CAPS && capsLock)
                fill.color = if (down) 0xFF14507A.toInt() else if (key.special) 0xFF020B14.toInt() else 0xFF03131C.toInt()
                border.color = if (key.special) 0xFFF4F01E.toInt() else 0xFF27AAF0.toInt()
                canvas.drawRoundRect(box, radius, radius, fill)
                canvas.drawRoundRect(box, radius, radius, border)
                if (key.vk == MIC || key.vk == SEARCH) {
                    drawToolIcon(canvas, box, key.vk)
                    return@forEach
                }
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
                if (fnLock && key.vk in 112..123) {
                    drawFnIcon(canvas, box, key.vk)
                    return@forEach
                }
                val baseLabel = (if (fnLock) FN_KEYS[key.vk]?.first else null) ?: key.label
                val shownLabel = if (!key.special && key.vk in 'A'.code..'Z'.code) {
                    if (upperLetters) baseLabel.uppercase() else baseLabel.lowercase()
                } else baseLabel
                val lines = shownLabel.split('\n')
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
            drawPreview(canvas)
        }

        private fun drawToolIcon(canvas: Canvas, box: RectF, vk: Int) {
            val s = minOf(box.width(), box.height()) * 0.30f
            val cx = box.centerX()
            val cy = box.centerY()
            iconPaint.color = Color.WHITE
            iconPaint.style = Paint.Style.STROKE
            iconPaint.strokeWidth = maxOf(1.6f * density, s * 0.14f)
            if (vk == SEARCH) {
                canvas.drawCircle(cx - s * 0.14f, cy - s * 0.14f, s * 0.46f, iconPaint)
                canvas.drawLine(cx + s * 0.2f, cy + s * 0.2f, cx + s * 0.66f, cy + s * 0.66f, iconPaint)
                return
            }
            canvas.drawRoundRect(cx - s * 0.24f, cy - s * 0.74f, cx + s * 0.24f, cy + s * 0.14f,
                s * 0.24f, s * 0.24f, iconPaint)
            canvas.drawArc(RectF(cx - s * 0.48f, cy - s * 0.48f, cx + s * 0.48f, cy + s * 0.44f), 0f, 180f, false,
                iconPaint)
            canvas.drawLine(cx, cy + s * 0.44f, cx, cy + s * 0.74f, iconPaint)
        }

        /** The pressed character, raised above its key so the finger does not hide it. */
        private fun drawPreview(canvas: Canvas) {
            val key = preview ?: return
            val shift = CrossRemoteKeys.SHIFT in latched || held.values.any { it.vk == CrossRemoteKeys.SHIFT }
            val label = if (key.vk in 'A'.code..'Z'.code) {
                if (capsLock xor shift) key.label.uppercase() else key.label.lowercase()
            } else key.label.split('\n').let { if (shift) it.first() else it.last() }
            val w = maxOf(key.rect.width() * 1.25f, 44 * density)
            val h = maxOf(key.rect.height() * 1.2f, 48 * density)
            val left = (key.rect.centerX() - w / 2).coerceIn(0f, width - w)
            val top = (key.rect.top - h - 2 * density).coerceAtLeast(0f)
            val bubble = RectF(left, top, left + w, top + h)
            fill.color = 0xFF1D6FA8.toInt()
            border.color = 0xFF9BDcFF.toInt()
            canvas.drawRoundRect(bubble, 12 * density, 12 * density, fill)
            canvas.drawRoundRect(bubble, 12 * density, 12 * density, border)
            text.textSize = h * 0.52f
            canvas.drawText(label, bubble.centerX(), bubble.centerY() + text.textSize * 0.36f, text)
        }

        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private fun drawFnIcon(canvas: Canvas, box: RectF, vk: Int) {
            val s = minOf(box.width(), box.height()) * 0.30f
            val cx = box.centerX()
            val cy = box.centerY()
            iconPaint.color = Color.WHITE
            iconPaint.style = Paint.Style.STROKE
            iconPaint.strokeWidth = maxOf(1.6f * density, s * 0.14f)

            fun drawSpeaker(xOff: Float) {
                val sx = cx + xOff
                val p = android.graphics.Path().apply {
                    moveTo(sx - s * 0.62f, cy - s * 0.25f)
                    lineTo(sx - s * 0.32f, cy - s * 0.25f)
                    lineTo(sx + s * 0.04f, cy - s * 0.58f)
                    lineTo(sx + s * 0.04f, cy + s * 0.58f)
                    lineTo(sx - s * 0.32f, cy + s * 0.25f)
                    lineTo(sx - s * 0.62f, cy + s * 0.25f)
                    close()
                }
                canvas.drawPath(p, iconPaint)
            }

            when (vk) {
                112 -> { // Mute
                    drawSpeaker(-s * 0.14f)
                    val mx = cx + s * 0.38f
                    canvas.drawLine(mx - s * 0.24f, cy - s * 0.24f, mx + s * 0.24f, cy + s * 0.24f, iconPaint)
                    canvas.drawLine(mx + s * 0.24f, cy - s * 0.24f, mx - s * 0.24f, cy + s * 0.24f, iconPaint)
                }
                113 -> { // Vol -
                    drawSpeaker(-s * 0.14f)
                    canvas.drawLine(cx + s * 0.18f, cy, cx + s * 0.66f, cy, iconPaint)
                }
                114 -> { // Vol +
                    drawSpeaker(-s * 0.14f)
                    val px = cx + s * 0.42f
                    canvas.drawLine(px - s * 0.24f, cy, px + s * 0.24f, cy, iconPaint)
                    canvas.drawLine(px, cy - s * 0.24f, px, cy + s * 0.24f, iconPaint)
                }
                115, 116 -> { // Brightness - / +
                    val r = if (vk == 115) s * 0.26f else s * 0.34f
                    val r1 = if (vk == 115) s * 0.48f else s * 0.56f
                    val r2 = if (vk == 115) s * 0.66f else s * 0.88f
                    canvas.drawCircle(cx, cy, r, iconPaint)
                    for (i in 0 until 8) {
                        val a = i * Math.PI / 4.0
                        canvas.drawLine(
                            (cx + Math.cos(a) * r1).toFloat(), (cy + Math.sin(a) * r1).toFloat(),
                            (cx + Math.cos(a) * r2).toFloat(), (cy + Math.sin(a) * r2).toFloat(), iconPaint
                        )
                    }
                }
                117 -> { // Touchpad
                    val pad = RectF(cx - s * 0.78f, cy - s * 0.62f, cx + s * 0.78f, cy + s * 0.62f)
                    canvas.drawRoundRect(pad, s * 0.14f, s * 0.14f, iconPaint)
                    val divY = cy + s * 0.22f
                    canvas.drawLine(pad.left, divY, pad.right, divY, iconPaint)
                    canvas.drawLine(cx, divY, cx, pad.bottom, iconPaint)
                }
                118 -> { // Keyboard light
                    val kb = RectF(cx - s * 0.82f, cy - s * 0.10f, cx + s * 0.82f, cy + s * 0.68f)
                    canvas.drawRoundRect(kb, s * 0.12f, s * 0.12f, iconPaint)
                    val dome = RectF(cx - s * 0.30f, cy - s * 0.40f, cx + s * 0.30f, cy + s * 0.20f)
                    canvas.drawArc(dome, 180f, 180f, false, iconPaint)
                    for (deg in intArrayOf(-145, -90, -35)) {
                        val a = Math.toRadians(deg.toDouble())
                        canvas.drawLine(
                            (cx + Math.cos(a) * s * 0.44f).toFloat(), (cy - s * 0.10f + Math.sin(a) * s * 0.44f).toFloat(),
                            (cx + Math.cos(a) * s * 0.66f).toFloat(), (cy - s * 0.10f + Math.sin(a) * s * 0.66f).toFloat(), iconPaint
                        )
                    }
                    iconPaint.style = Paint.Style.FILL
                    for (kx in floatArrayOf(-0.46f, 0f, 0.46f)) {
                        canvas.drawCircle(cx + s * kx, cy + s * 0.20f, s * 0.08f, iconPaint)
                    }
                    canvas.drawLine(cx - s * 0.38f, cy + s * 0.46f, cx + s * 0.38f, cy + s * 0.46f, iconPaint)
                }
                119 -> { // Project (dual screen)
                    val back = RectF(cx - s * 0.36f, cy - s * 0.60f, cx + s * 0.82f, cy + s * 0.28f)
                    val front = RectF(cx - s * 0.82f, cy - s * 0.28f, cx + s * 0.36f, cy + s * 0.60f)
                    canvas.drawRoundRect(back, s * 0.10f, s * 0.10f, iconPaint)
                    iconPaint.style = Paint.Style.FILL
                    iconPaint.color = 0xFF020B14.toInt()
                    canvas.drawRoundRect(front, s * 0.10f, s * 0.10f, iconPaint)
                    iconPaint.style = Paint.Style.STROKE
                    iconPaint.color = Color.WHITE
                    canvas.drawRoundRect(front, s * 0.10f, s * 0.10f, iconPaint)
                }
                120 -> { // Lock
                    val body = RectF(cx - s * 0.56f, cy - s * 0.06f, cx + s * 0.56f, cy + s * 0.68f)
                    canvas.drawRoundRect(body, s * 0.14f, s * 0.14f, iconPaint)
                    val shackle = RectF(cx - s * 0.34f, cy - s * 0.66f, cx + s * 0.34f, cy + s * 0.10f)
                    canvas.drawArc(shackle, 180f, 180f, false, iconPaint)
                    canvas.drawLine(shackle.left, cy - s * 0.30f, shackle.left, body.top, iconPaint)
                    canvas.drawLine(shackle.right, cy - s * 0.30f, shackle.right, body.top, iconPaint)
                }
                121 -> { // Camera
                    val p = android.graphics.Path().apply {
                        moveTo(cx - s * 0.78f, cy - s * 0.34f)
                        lineTo(cx - s * 0.36f, cy - s * 0.34f)
                        lineTo(cx - s * 0.22f, cy - s * 0.62f)
                        lineTo(cx + s * 0.22f, cy - s * 0.62f)
                        lineTo(cx + s * 0.36f, cy - s * 0.34f)
                        lineTo(cx + s * 0.78f, cy - s * 0.34f)
                        lineTo(cx + s * 0.78f, cy + s * 0.62f)
                        lineTo(cx - s * 0.78f, cy + s * 0.62f)
                        close()
                    }
                    canvas.drawPath(p, iconPaint)
                    canvas.drawCircle(cx, cy + s * 0.12f, s * 0.26f, iconPaint)
                }
                122 -> { // Snip (screenshot corners + plus)
                    val d = s * 0.68f
                    val arm = s * 0.30f
                    canvas.drawLine(cx - d, cy - d, cx - d + arm, cy - d, iconPaint)
                    canvas.drawLine(cx - d, cy - d, cx - d, cy - d + arm, iconPaint)
                    canvas.drawLine(cx + d, cy - d, cx + d - arm, cy - d, iconPaint)
                    canvas.drawLine(cx + d, cy - d, cx + d, cy - d + arm, iconPaint)
                    canvas.drawLine(cx - d, cy + d, cx - d + arm, cy + d, iconPaint)
                    canvas.drawLine(cx - d, cy + d, cx - d, cy + d - arm, iconPaint)
                    canvas.drawLine(cx + d, cy + d, cx + d - arm, cy + d, iconPaint)
                    canvas.drawLine(cx + d, cy + d, cx + d, cy + d - arm, iconPaint)
                    canvas.drawLine(cx - s * 0.24f, cy, cx + s * 0.24f, cy, iconPaint)
                    canvas.drawLine(cx, cy - s * 0.24f, cx, cy + s * 0.24f, iconPaint)
                }
                123 -> { // MyASUS badge
                    canvas.drawCircle(cx, cy, s * 0.72f, iconPaint)
                    text.textSize = s * 0.96f
                    canvas.drawText("A", cx, cy + s * 0.34f, text)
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

        /** What the key does under FN LOCK: a combination or a PC command, null when it is unchanged. */
        private fun fnEntry(key: Key) = if (fnLock) FN_KEYS[key.vk]?.second else null

        /** The single key behind it, so that it can be held and repeated; null for combinations and commands. */
        private fun codeOf(key: Key) = fnEntry(key).let { if (it == null) key.vk else CrossRemoteKeys.NAMED[it] }

        /** The modifiers that are switched on, in the order shortcuts are written. */
        fun modifierNames() = listOf("Ctrl" to CrossRemoteKeys.CTRL, "Shift" to CrossRemoteKeys.SHIFT,
            "Alt" to CrossRemoteKeys.ALT, "Win" to CrossRemoteKeys.WIN).filter { it.second in latched }.map { it.first }

        private fun press(pointer: Int, key: Key) {
            vibration.tick()
            if (key.vk == MIC) {
                onMic?.invoke()
                return
            }
            if (key.vk == SEARCH) {
                if (pick != null) pick.invoke("fn search") else send("fn search")
                return
            }
            if (!key.special && key.vk > 0 && !(fnLock && key.vk in 112..123) && key.vk !in 112..123 && key.vk != 45
                && key.vk != 44 && key.vk !in 33..36) {
                removeCallbacks(hidePreview)
                preview = key
            }
            if (key.vk == FN) {
                fnLock = !fnLock
                if (pick == null) send("fnlock ${if (fnLock) 1 else 0}")
                return
            }
            if (pick != null) {
                if (key.modifier) {
                    if (!latched.remove(key.vk)) latched.add(key.vk)
                } else if (key.vk == CAPS) {
                    capsLock = !capsLock
                    pick.invoke((modifierNames() + "Caps Lock").joinToString("+"))
                } else {
                    val entry = fnEntry(key)
                    if (entry != null && CrossRemoteKeys.isPcCommand(entry)) return pick.invoke(entry)
                    val name = entry ?: CrossRemoteKeys.NAMED.entries.firstOrNull { it.value == key.vk }?.key ?: return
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
                            vibration.tick()
                            invalidate()
                        }
                    }
                    holds[key.vk] = hold
                    repeats.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
                return
            }
            if (key.vk == CAPS) {
                capsLock = !capsLock
                sent[pointer] = CAPS
                send("kd $CAPS")
                return
            }
            (held.values.filter { it.modifier }.map { it.vk } + latched).forEach { combined.add(it) }
            val code = codeOf(key)
            if (code == null) {
                // a combination or a PC command: done once, at once
                val entry = fnEntry(key) ?: return
                if (CrossRemoteKeys.isPcCommand(entry)) send(entry)
                else CrossRemoteKeys.commands(entry).let { (down, up) -> (down + up).forEach { send(it) } }
                sent[pointer] = 0
                return
            }
            sent[pointer] = code
            send("kd $code")
            stopRepeat()
            if (CrossRemoteKeys.repeats(code)) {
                repeating = key
                repeatingCode = code
                repeats.postDelayed(repeat, 450)
            }
        }

        private fun release(pointer: Int) {
            val key = held.remove(pointer) ?: return
            if (key === preview) postDelayed(hidePreview, 120) // long enough to be seen after a quick tap
            if (key.modifier) {
                if (held.values.any { it.vk == key.vk }) return
                holds.remove(key.vk)?.let { repeats.removeCallbacks(it) }
                // long pressed keys stay down; a tap (also on an already held key) releases
                val wasUnlatching = unlatching.remove(key.vk)
                if (wasUnlatching || key.vk !in latched) {
                    val wasCombined = combined.remove(key.vk)
                    latched.remove(key.vk)
                    // Cancel-release held modifiers if unused so Win/Alt do not fire a stray single-click
                    val op = if (wasUnlatching && !wasCombined) "kuc" else "ku"
                    send("$op ${key.vk}")
                }
                return
            }
            if (repeating === key) stopRepeat()
            val code = sent.remove(pointer) ?: key.vk
            if (code != 0) send("ku $code")
        }

        private fun stopRepeat() {
            repeating = null
            repeats.removeCallbacks(repeat)
        }

        fun reset() {
            stopRepeat()
            removeCallbacks(hidePreview)
            preview = null
            holds.values.forEach { repeats.removeCallbacks(it) }
            holds.clear()
            (held.entries.map { sent[it.key] ?: it.value.vk } + latched).toSet().filter { it != 0 }.forEach {
                val op = if (it in CrossRemoteKeys.MODIFIERS && it !in combined) "kuc" else "ku"
                send("$op $it")
            }
            sent.clear()
            held.clear()
            latched.clear()
            combined.clear()
            unlatching.clear()
            invalidate()
        }

        private companion object {
            const val FN = -1 // synced with the PC app session; hardware Fn+Esc cannot be injected via SendInput
            const val CAPS = 20
            const val MIC = -2
            const val SEARCH = -3
            /** What F1-F12 do while FN LOCK is on: label to show, and what is sent. */
            val FN_KEYS = mapOf(112 to ("MUTE" to "Mute"), 113 to ("VOL −" to "Volume down"),
                114 to ("VOL +" to "Volume up"), 115 to ("BRIGHT\n−" to "fn brightness-"),
                116 to ("BRIGHT\n+" to "fn brightness+"), 117 to ("TOUCH\nPAD" to "Ctrl+Win+F24"),
                118 to ("KEY\nLIGHT" to "fn kblight"), 119 to ("PROJECT" to "fn project"), 120 to ("LOCK" to "power lock"),
                121 to ("CAMERA" to "fn camera"), 122 to ("SNIP" to "Win+Shift+S"), 123 to ("MY\nASUS" to "fn myasus"))
            fun s(label: String, vk: Int, width: Float = 1f) = Key(label, vk, width, true)
        }
    }
}
