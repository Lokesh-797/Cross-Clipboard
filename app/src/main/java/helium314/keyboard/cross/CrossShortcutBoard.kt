// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.TextView
import android.widget.FrameLayout
import helium314.keyboard.latin.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

// how far down (dp) and in which colour the copies under an icon are drawn, to give it thickness
private val SOLID_LAYERS = listOf(5f to 0x66000000, 3f to 0xFF0C1830.toInt(), 2f to 0xFF0C1830.toInt(), 1f to 0xFF7F9CC8.toInt())

/**
 * The controls of one shortcut. While [editing] they can be dragged and tapped; otherwise they send
 * their keys through [send].
 */
@SuppressLint("ViewConstructor")
class CrossShortcutBoard(context: Context, private val send: (String) -> Unit) : ViewGroup(context) {
    var editing = false
        set(value) {
            release()
            field = value
            for (i in 0 until childCount) getChildAt(i).invalidate()
        }
    var onTap: (CrossControl) -> Unit = {}
    var onMoved: () -> Unit = {}
    private val controls = mutableListOf<CrossControl>()

    fun show(items: List<CrossControl>) {
        release()
        removeAllViews()
        controls.clear()
        controls.addAll(items)
        items.forEach { addView(Holder(context, it)) }
    }

    private var pcVolume = 50 // the PC's volume, as far as it is known
    private var lastVolumeDragAt = 0L

    fun setVolume(percent: Int) {
        if (System.currentTimeMillis() - lastVolumeDragAt < 900L) return
        pcVolume = percent.coerceIn(0, 100)
        for (i in 0 until childCount) (getChildAt(i) as Holder).refresh()
    }

    /** How far down the controls reach, percent of the canvas. */
    fun used() = controls.maxOfOrNull { it.y + it.h } ?: 0

    /** Lets go of everything that is held. */
    fun release() {
        for (i in 0 until childCount) (getChildAt(i) as Holder).release()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        for (i in 0 until childCount) {
            val control = controls[i]
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(w * control.w / 100, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h * control.h / 100, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val control = controls[i]
            val child = getChildAt(i)
            val left = (r - l) * control.x / 100
            val top = (b - t) * control.y / 100
            child.layout(left, top, left + child.measuredWidth, top + child.measuredHeight)
        }
    }

    /** Holds one control; in edit mode it takes the touches to move it. */
    private inner class Holder(context: Context, val control: CrossControl) : FrameLayout(context) {
        private val inner: View = if (control.type == "touchpad") CrossTouchpadView(context, send)
            else ControlView(context, control)
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.GRAY
            strokeWidth = resources.displayMetrics.density
            pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
        }
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false

        init {
            addView(inner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }

        fun refresh() = inner.invalidate()

        fun release() {
            (inner as? ControlView)?.release()
            (inner as? CrossTouchpadView)?.release()
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (editing) canvas.drawRect(1f, 1f, width - 1f, height - 1f, outline)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent) = editing

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!editing) return false
            val board = this@CrossShortcutBoard
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent.requestDisallowInterceptTouchEvent(true)
                    downX = event.rawX
                    downY = event.rawY
                    startX = control.x
                    startY = control.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (dragging || hypot(dx, dy) > slop) {
                        dragging = true
                        control.x = (startX + dx * 100 / board.width).toInt().coerceIn(0, 100 - control.w)
                        control.y = (startY + dy * 100 / board.height).toInt().coerceIn(0, maxOf(0, CrossPadSplit.BOTTOM - control.h))
                        board.requestLayout()
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) onMoved() else onTap(control)
                MotionEvent.ACTION_CANCEL -> if (dragging) onMoved()
            }
            return true
        }
    }

    /** Button, D-pad, joystick, slider and volume controls. */
    private inner class ControlView(context: Context, private val control: CrossControl) : View(context) {
        private val density = resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val key = CrossGlass(density, 22f, solid = true) // the whole control
        private val round = CrossGlass(density, 999f, solid = true) // the joystick or D-pad itself
        private val knobGlass = CrossGlass(density, 999f, solid = true)
        private val muteGlass = CrossGlass(density, 14f, solid = true) // the mute key on the volume control
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
        }
        private val icon = control.bitmap()
        private val symbol = CrossShortcutPresets.iconFor(control)?.let { context.getDrawable(it) }
        private val muteSymbol = if (control.type == "volume") context.getDrawable(R.drawable.ic_cross_sc_volume_off) else null
        private val vibration = CrossVibration(context)
        private var repeating: String? = null // "kd" command sent again while the finger stays down
        private val repeat = object : Runnable {
            override fun run() {
                send(repeating ?: return)
                timer.postDelayed(this, 45)
            }
        }
        private val timer = Handler(Looper.getMainLooper())
        private var pressedNow = false
        private val down = LinkedHashSet<String>() // "kd"/"bd" commands that still need their release
        private var knobX = 0f
        private var knobY = 0f
        private var last = 0f
        private var sentVolume = -1
        private var muting = false
        private val joystickMouse = object : Runnable {
            override fun run() {
                if (!pressedNow) return
                val x = (knobX * 22).toInt()
                val y = (knobY * 22).toInt()
                if (x != 0 || y != 0) send("mm $x $y")
                timer.postDelayed(this, 16)
            }
        }

        private fun press(command: String) {
            if (down.add(command)) send(command)
        }

        private fun lift(command: String) {
            if (down.remove(command)) send(if (command.startsWith("kd")) "ku" + command.substring(2) else "bu" + command.substring(2))
        }

        private fun liftAll() = down.toList().asReversed().forEach { lift(it) }

        /** Holding a key sends it again and again, like on a real keyboard. */
        private fun startRepeat(command: String) {
            stopRepeat()
            val code = if (command.startsWith("kd ")) command.substring(3).toInt() else return
            if (!CrossRemoteKeys.repeats(code)) return
            repeating = command
            timer.postDelayed(repeat, 450)
        }

        private fun stopRepeat() {
            repeating = null
            timer.removeCallbacks(repeat)
        }

        private fun tap(command: String) {
            press(command)
            lift(command)
        }

        fun release() {
            timer.removeCallbacksAndMessages(null)
            repeating = null
            pressedNow = false
            muting = false
            knobX = 0f
            knobY = 0f
            liftAll()
            invalidate()
        }

        private fun vertical() = height >= width

        override fun onDraw(canvas: Canvas) {
            val box = RectF(2 * density, 2 * density, width - 2 * density, height - 2 * density)
            // controls with several keys light up only the pressed part, not the whole box
            val whole = control.type == "button" && pressedNow
            val depth = CrossGlass.SOLID_DEPTH * density
            // where the top of a raised control is: what is written on it goes there
            val face = RectF(box.left, box.top, box.right, box.bottom - depth)
            if (whole) face.offset(0f, depth - density)
            when (control.type) {
                "joystick", "dpad" -> {
                    val r = minOf(face.width(), face.height()) / 2
                    fun circle(x: Float, y: Float, size: Float) = RectF(x - size, y - size, x + size, y + size)
                    // a raised thing is drawn that much taller, so that its top is a true circle
                    fun raisedCircle(x: Float, y: Float, size: Float) = circle(x, y, size).apply { bottom += depth }
                    round.drawAt(canvas, raisedCircle(face.centerX(), face.centerY(), r))
                    if (control.type == "joystick") {
                        knobGlass.drawAt(canvas, raisedCircle(face.centerX() + knobX * r * 0.55f,
                            face.centerY() + knobY * r * 0.55f, r * 0.36f), pressedNow)
                    } else {
                        val codes = directionCodes()
                        listOf(-1f to 0f, 1f to 0f, 0f to -1f, 0f to 1f).forEachIndexed { i, (dx, dy) ->
                            if ("kd ${codes[i]}" !in down) return@forEachIndexed
                            knobGlass.drawAt(canvas, raisedCircle(face.centerX() + dx * r * 0.62f,
                                face.centerY() + dy * r * 0.62f, r * 0.3f), true)
                        }
                        text.textSize = r * 0.34f
                        val mid = face.centerY() + text.textSize * 0.36f
                        solidText(canvas, "▲", face.centerX(), mid - r * 0.62f)
                        solidText(canvas, "▼", face.centerX(), mid + r * 0.62f)
                        solidText(canvas, "◀", face.centerX() - r * 0.62f, mid)
                        solidText(canvas, "▶", face.centerX() + r * 0.62f, mid)
                    }
                }
                else -> {
                    if (control.type != "volume") key.drawAt(canvas, box, whole)
                    when (control.type) {
                        "slider" -> {
                            fill.color = 0xFF14B4F0.toInt()
                            val t = 3 * density
                            if (vertical()) canvas.drawRoundRect(face.centerX() - t, face.top + face.height() * 0.1f,
                                face.centerX() + t, face.bottom - face.height() * 0.1f, t, t, fill)
                            else canvas.drawRoundRect(face.left + face.width() * 0.1f, face.centerY() - t,
                                face.right - face.width() * 0.1f, face.centerY() + t, t, t, fill)
                        }
                        "volume" -> drawVolume(canvas, box, face)
                        else -> drawButton(canvas, face)
                    }
                }
            }
        }

        /** The mute key sits at the bottom (tall control) or the right end (wide control). */
        private fun muteBox(box: RectF) = if (vertical()) RectF(box.left, box.bottom - box.height() * 0.25f, box.right, box.bottom)
            else RectF(box.right - box.width() * 0.25f, box.top, box.right, box.bottom)

        /** Start and end of the volume track, quietest first. */
        private fun track(box: RectF): Pair<Float, Float> {
            val mute = muteBox(box)
            val pad = 14 * density
            return if (vertical()) mute.top - pad to box.top + pad else box.left + pad to mute.left - pad
        }

        private fun drawVolume(canvas: Canvas, whole: RectF, box: RectF) {
            val mute = muteBox(box)
            key.drawAt(canvas, whole) // the mute key stands on top of the whole control
            val cap = RectF(mute).apply {
                inset(7 * density, 7 * density)
                if (!vertical()) bottom = box.bottom - 4 * density
            }
            muteGlass.drawAt(canvas, cap, muting)
            val sink = if (muting) CrossGlass.SOLID_DEPTH - 1 else 0f
            drawSymbol(canvas, muteSymbol, RectF(cap.left, cap.top + sink * density, cap.right,
                cap.bottom - (CrossGlass.SOLID_DEPTH - sink) * density), 0.68f)
            val (from, to) = track(box)
            val at = from + (to - from) * pcVolume / 100f
            val t = 3 * density
            val knob = minOf(12 * density, minOf(box.width(), box.height()) * 0.3f)
            // a groove cut into the face: dark inside, light along its lower edge
            val groove = if (vertical()) RectF(box.centerX() - t, to, box.centerX() + t, from)
                else RectF(from, box.centerY() - t, to, box.centerY() + t)
            fill.color = 0x66CFE3FF
            canvas.drawRoundRect(RectF(groove).apply { offset(0f, 1.5f * density) }, t, t, fill)
            fill.color = 0xFF0B1426.toInt()
            canvas.drawRoundRect(groove, t, t, fill)
            fill.color = 0xFF14B4F0.toInt()
            if (vertical()) {
                canvas.drawRoundRect(box.centerX() - t, at, box.centerX() + t, from, t, t, fill)
                drawBall(canvas, box.centerX(), at, knob)
            } else {
                canvas.drawRoundRect(from, box.centerY() - t, at, box.centerY() + t, t, t, fill)
                drawBall(canvas, at, box.centerY(), knob)
            }
        }

        /** The volume knob, a shiny ball above the groove. */
        private fun drawBall(canvas: Canvas, x: Float, y: Float, r: Float) {
            fill.color = 0x66000000
            canvas.drawCircle(x, y + 4 * density, r, fill)
            fill.shader = RadialGradient(x - r * 0.35f, y - r * 0.4f, r * 1.6f,
                intArrayOf(0xFFCDE6FF.toInt(), 0xFF3A8AF0.toInt(), 0xFF17427F.toInt()),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            canvas.drawCircle(x, y, r, fill)
            fill.shader = null
        }

        /** Lettering with thickness: darker copies below it, then the white face. */
        private fun solidText(canvas: Canvas, value: String, x: Float, y: Float) {
            text.color = 0x66000000
            canvas.drawText(value, x, y + 5 * density, text)
            text.color = 0xFF0C1830.toInt()
            for (i in 3 downTo 2) canvas.drawText(value, x, y + i * density, text)
            text.color = 0xFF7F9CC8.toInt()
            canvas.drawText(value, x, y + density, text)
            text.color = Color.WHITE
            canvas.drawText(value, x, y, text)
        }

        /** A tap or drag sets the PC's volume to exactly where the knob is. */
        private fun volume(event: MotionEvent) {
            val box = RectF(2 * density, 2 * density, width - 2 * density, height - 2 * density)
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN) {
                muting = muteBox(box).contains(event.x, event.y)
                sentVolume = -1
                if (muting) tap("kd 173")
            }
            if (!muting && action != MotionEvent.ACTION_CANCEL) {
                val (from, to) = track(box)
                val at = ((if (vertical()) event.y else event.x) - from) / (to - from)
                val percent = (at * 100).roundToInt().coerceIn(0, 100)
                if (percent != sentVolume) {
                    sentVolume = percent
                    this@CrossShortcutBoard.lastVolumeDragAt = System.currentTimeMillis()
                    this@CrossShortcutBoard.pcVolume = percent
                    send("vol $percent")
                }
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) muting = false
        }

        private fun drawSymbol(canvas: Canvas, drawable: Drawable?, box: RectF, part: Float) {
            drawable ?: return
            val half = (minOf(box.width(), box.height(), 80 * density) * part / 2).toInt()
            val x = box.centerX().toInt()
            val y = box.centerY().toInt()
            // the same thickness as the lettering
            for ((down, colour) in SOLID_LAYERS) {
                val drop = (down * density).roundToInt()
                drawable.setBounds(x - half, y - half + drop, x + half, y + half + drop)
                drawable.colorFilter = PorterDuffColorFilter(colour, PorterDuff.Mode.SRC_IN)
                drawable.draw(canvas)
            }
            drawable.clearColorFilter()
            drawable.setBounds(x - half, y - half, x + half, y + half)
            drawable.draw(canvas)
        }

        private fun drawButton(canvas: Canvas, box: RectF) {
            val picture = icon
            if (picture != null) {
                val room = minOf(box.width(), box.height()) * 0.62f
                val scale = room / maxOf(picture.width, picture.height)
                val w = picture.width * scale
                val h = picture.height * scale
                val at = RectF(box.centerX() - w / 2, box.centerY() - h / 2, box.centerX() + w / 2, box.centerY() + h / 2)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                for ((down, colour) in SOLID_LAYERS) {
                    paint.colorFilter = PorterDuffColorFilter(colour, PorterDuff.Mode.SRC_IN)
                    canvas.drawBitmap(picture, null, RectF(at).apply { offset(0f, down * density) }, paint)
                }
                paint.colorFilter = null
                canvas.drawBitmap(picture, null, at, paint)
                return
            }
            if (symbol != null) return drawSymbol(canvas, symbol, box, 0.62f)
            var size = minOf(16 * density, box.height() * 0.4f)
            text.textSize = size
            val wide = text.measureText(control.name)
            if (wide > box.width() * 0.9f) size *= box.width() * 0.9f / wide
            text.textSize = size
            solidText(canvas, control.name, box.centerX(), box.centerY() + size * 0.36f)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (editing) return false
            parent.requestDisallowInterceptTouchEvent(true)
            val action = event.actionMasked
            val finished = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
            if (action == MotionEvent.ACTION_DOWN) {
                pressedNow = true
                vibration.tick()
            }
            when (control.type) {
                "dpad" -> direction(event, finished, keysOnly = true)
                "joystick" -> direction(event, finished, keysOnly = false)
                "slider" -> slide(event)
                "volume" -> volume(event)
                else -> button(action)
            }
            if (finished) pressedNow = false
            invalidate()
            return true
        }

        private fun direction(event: MotionEvent, finished: Boolean, keysOnly: Boolean) {
            val r = minOf(width, height) / 2f
            var x = if (finished) 0f else (event.x - width / 2f) / r
            var y = if (finished) 0f else (event.y - height / 2f) / r
            val length = hypot(x, y)
            if (length > 1f) {
                x /= length
                y /= length
            }
            if (!keysOnly && (control.mode.isEmpty() || control.mode == "mouse")) {
                knobX = x
                knobY = y
                timer.removeCallbacks(joystickMouse)
                if (!finished) timer.post(joystickMouse)
                return
            }
            if (!keysOnly) {
                knobX = x
                knobY = y
            }
            val codes = directionCodes()
            val wanted = booleanArrayOf(x < -0.35f, x > 0.35f, y < -0.35f, y > 0.35f)
            for (i in 0..3) {
                val command = "kd ${codes[i]}"
                if (!wanted[i]) {
                    lift(command)
                    if (repeating == command) stopRepeat()
                } else if (command !in down) {
                    press(command)
                    startRepeat(command)
                }
            }
        }

        /** Left, right, up, down. */
        private fun directionCodes() = if (control.mode == "wasd") intArrayOf(65, 68, 87, 83) else intArrayOf(37, 39, 38, 40)

        private fun slide(event: MotionEvent) {
            val at = if (vertical()) -event.y else event.x
            if (event.actionMasked == MotionEvent.ACTION_DOWN) last = at
            if (event.actionMasked != MotionEvent.ACTION_MOVE) return
            val step = 14 * density
            while (abs(at - last) >= step) {
                val up = at > last
                last += if (up) step else -step
                if (control.mode == "volume") tap("kd ${if (up) 175 else 174}")
                else send("wh ${if (up) 90 else -90}")
            }
        }

        private fun button(action: Int) {
            when (action) {
                MotionEvent.ACTION_DOWN -> if (simpleHold()) {
                    val presses = CrossRemoteKeys.commands(control.keys[0]).first
                    presses.forEach { press(it) }
                    presses.lastOrNull()?.let { startRepeat(it) }
                }
                MotionEvent.ACTION_UP -> {
                    stopRepeat()
                    when {
                        control.confirm -> CrossRemoteDialogs.buildDialog(
                            context,
                            body = TextView(context).apply {
                                text = "Send \"${control.name.ifEmpty { "this shortcut" }}\"?"
                                textSize = 15f
                                setTextColor(Color.WHITE)
                                gravity = android.view.Gravity.CENTER
                                val pad = (16 * resources.displayMetrics.density).toInt()
                                setPadding(pad, pad, pad, pad)
                            },
                            positiveText = "Send",
                            onPositive = { d -> d.dismiss(); run() },
                            negativeText = "Back"
                        )
                        simpleHold() -> liftAll()
                        else -> run()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    stopRepeat()
                    liftAll()
                }
            }
        }

        /** One keystroke without confirmation follows the finger like a real key. */
        private fun simpleHold() = !control.useScript && control.keys.size == 1 && !control.confirm &&
            !CrossRemoteKeys.isPcCommand(control.keys[0])

        /** Sends the script or the keystrokes one after the other. */
        private fun run() {
            var delay = 0L
            fun later(action: () -> Unit) {
                timer.postDelayed({ action() }, delay)
            }
            fun stroke(combo: String) {
                val presses = CrossRemoteKeys.commands(combo).first
                later { presses.forEach { press(it) } }
                delay += 30L
                later { presses.asReversed().forEach { lift(it) } }
                delay += 40
            }
            if (!control.useScript) {
                control.keys.forEach {
                    val wait = CrossControl.waitOf(it)
                    when {
                        wait != null -> delay += wait
                        CrossRemoteKeys.isPcCommand(it) -> {
                            later {
                                if (it.startsWith("phone ")) CrossCustomApps.openOnPhone(context, it.substring(6))
                                else send(it)
                            }
                            delay += 300
                        }
                        else -> stroke(it)
                    }
                }
                return
            }
            var typedBefore = false
            control.script.lines().take(200).forEach { line ->
                val word = line.substringBefore(' ').lowercase()
                val rest = line.substringAfter(' ', "")
                when {
                    word == "open" && rest.isNotBlank() -> {
                        later { send("open ${rest.trim()}") }
                        delay += 300
                        typedBefore = false
                    }
                    word == "wait" && rest.trim().toLongOrNull() != null -> {
                        delay += rest.trim().toLong().coerceIn(0, 30_000)
                        typedBefore = false
                    }
                    word == "key" && rest.isNotBlank() -> {
                        stroke(rest.trim())
                        typedBefore = false
                    }
                    line.isNotEmpty() -> {
                        if (typedBefore) later { send("nl") }
                        later { send("t $line") }
                        delay += 60
                        typedBefore = true
                    }
                }
            }
        }
    }
}
