// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The controls of one shortcut. While [editing] they can be dragged and long pressed; otherwise they send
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
    var onLongPress: (CrossControl) -> Unit = {}
    var onMoved: () -> Unit = {}
    private val controls = mutableListOf<CrossControl>()

    fun show(items: List<CrossControl>) {
        release()
        removeAllViews()
        controls.clear()
        controls.addAll(items)
        items.forEach { addView(Holder(context, it)) }
    }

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
        private var held = false
        private val longPress = Runnable {
            held = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onLongPress(control)
        }

        init {
            addView(inner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }

        fun release() {
            removeCallbacks(longPress)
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
                    held = false
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!held && (dragging || hypot(dx, dy) > slop)) {
                        dragging = true
                        removeCallbacks(longPress)
                        control.x = (startX + dx * 100 / board.width).toInt().coerceIn(0, 100 - control.w)
                        control.y = (startY + dy * 100 / board.height).toInt().coerceIn(0, 100 - control.h)
                        board.requestLayout()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    if (dragging) onMoved()
                }
            }
            return true
        }
    }

    /** Button, D-pad, joystick, slider and volume controls. */
    private inner class ControlView(context: Context, private val control: CrossControl) : View(context) {
        private val density = resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.4f * density; color = 0xFF27AAF0.toInt()
        }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
        }
        private val icon = control.bitmap()
        private val timer = Handler(Looper.getMainLooper())
        private var pressedNow = false
        private var latched = false
        private var downAt = 0L
        private val down = LinkedHashSet<String>() // "kd"/"bd" commands that still need their release
        private var knobX = 0f
        private var knobY = 0f
        private var last = 0f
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

        private fun tap(command: String) {
            press(command)
            lift(command)
        }

        fun release() {
            timer.removeCallbacksAndMessages(null)
            pressedNow = false
            latched = false
            knobX = 0f
            knobY = 0f
            liftAll()
            invalidate()
        }

        private fun vertical() = height >= width

        override fun onDraw(canvas: Canvas) {
            val box = RectF(2 * density, 2 * density, width - 2 * density, height - 2 * density)
            val radius = 14 * density
            fill.color = if (pressedNow || latched) 0xFF14507A.toInt() else 0xFF03131C.toInt()
            when (control.type) {
                "joystick", "dpad" -> {
                    val r = minOf(box.width(), box.height()) / 2
                    canvas.drawCircle(box.centerX(), box.centerY(), r, fill)
                    canvas.drawCircle(box.centerX(), box.centerY(), r, border)
                    if (control.type == "joystick") {
                        fill.color = 0xFF27AAF0.toInt()
                        canvas.drawCircle(box.centerX() + knobX * r * 0.55f, box.centerY() + knobY * r * 0.55f, r * 0.36f, fill)
                    } else {
                        text.textSize = r * 0.34f
                        val mid = box.centerY() + text.textSize * 0.36f
                        canvas.drawText("▲", box.centerX(), mid - r * 0.62f, text)
                        canvas.drawText("▼", box.centerX(), mid + r * 0.62f, text)
                        canvas.drawText("◀", box.centerX() - r * 0.62f, mid, text)
                        canvas.drawText("▶", box.centerX() + r * 0.62f, mid, text)
                    }
                }
                else -> {
                    canvas.drawRoundRect(box, radius, radius, fill)
                    canvas.drawRoundRect(box, radius, radius, border)
                    when (control.type) {
                        "slider" -> {
                            fill.color = 0xFF14B4F0.toInt()
                            val t = 3 * density
                            if (vertical()) canvas.drawRoundRect(box.centerX() - t, box.top + box.height() * 0.1f,
                                box.centerX() + t, box.bottom - box.height() * 0.1f, t, t, fill)
                            else canvas.drawRoundRect(box.left + box.width() * 0.1f, box.centerY() - t,
                                box.right - box.width() * 0.1f, box.centerY() + t, t, t, fill)
                        }
                        "volume" -> {
                            val labels = if (vertical()) listOf("Vol +", "Mute", "Vol −") else listOf("Vol −", "Mute", "Vol +")
                            text.textSize = minOf(14 * density, minOf(box.width(), box.height()) * 0.3f)
                            labels.forEachIndexed { i, label ->
                                val x = if (vertical()) box.centerX() else box.left + box.width() * (i + 0.5f) / 3
                                val y = if (vertical()) box.top + box.height() * (i + 0.5f) / 3 else box.centerY()
                                canvas.drawText(label, x, y + text.textSize * 0.36f, text)
                            }
                        }
                        else -> drawButton(canvas, box)
                    }
                }
            }
        }

        private fun drawButton(canvas: Canvas, box: RectF) {
            val picture = icon
            if (picture != null) {
                val room = minOf(box.width(), box.height()) * 0.62f
                val scale = room / maxOf(picture.width, picture.height)
                val w = picture.width * scale
                val h = picture.height * scale
                canvas.drawBitmap(picture, null, RectF(box.centerX() - w / 2, box.centerY() - h / 2,
                    box.centerX() + w / 2, box.centerY() + h / 2), Paint(Paint.FILTER_BITMAP_FLAG))
                return
            }
            var size = minOf(16 * density, box.height() * 0.4f)
            text.textSize = size
            val wide = text.measureText(control.name)
            if (wide > box.width() * 0.9f) size *= box.width() * 0.9f / wide
            text.textSize = size
            canvas.drawText(control.name, box.centerX(), box.centerY() + size * 0.36f, text)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (editing) return false
            parent.requestDisallowInterceptTouchEvent(true)
            val action = event.actionMasked
            val finished = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
            if (action == MotionEvent.ACTION_DOWN) {
                pressedNow = true
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
            when (control.type) {
                "dpad" -> direction(event, finished, keysOnly = true)
                "joystick" -> direction(event, finished, keysOnly = false)
                "slider" -> slide(event)
                "volume" -> if (action == MotionEvent.ACTION_DOWN) {
                    val part = if (vertical()) 2 - (event.y * 3 / height).toInt().coerceIn(0, 2)
                        else (event.x * 3 / width).toInt().coerceIn(0, 2)
                    tap("kd ${intArrayOf(174, 173, 175)[part]}")
                }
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
            val codes = if (control.mode == "wasd") intArrayOf(65, 68, 87, 83) else intArrayOf(37, 39, 38, 40)
            val wanted = booleanArrayOf(x < -0.35f, x > 0.35f, y < -0.35f, y > 0.35f)
            for (i in 0..3) if (wanted[i]) press("kd ${codes[i]}") else lift("kd ${codes[i]}")
        }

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
                MotionEvent.ACTION_DOWN -> {
                    downAt = System.currentTimeMillis()
                    if (latched) return
                    if (simpleHold()) CrossRemoteKeys.commands(control.keys[0]).first.forEach { press(it) }
                }
                MotionEvent.ACTION_UP -> {
                    when {
                        latched -> {
                            latched = false
                            liftAll()
                        }
                        control.confirm -> AlertDialog.Builder(context)
                            .setMessage("Send \"${control.name.ifEmpty { "this shortcut" }}\"?")
                            .setPositiveButton("Send") { _, _ -> run() }
                            .setNegativeButton("Cancel", null)
                            .show()
                        simpleHold() -> {
                            // long press keeps the keys down until the button is tapped again
                            if (control.hold && System.currentTimeMillis() - downAt > 500) latched = true else liftAll()
                        }
                        else -> run()
                    }
                }
                MotionEvent.ACTION_CANCEL -> if (!latched) liftAll()
            }
        }

        /** One keystroke without timing or confirmation follows the finger like a real key. */
        private fun simpleHold() = !control.useScript && control.keys.size == 1 && control.duration == 0 && !control.confirm

        /** Sends the script or the keystrokes one after the other. */
        private fun run() {
            var delay = 0L
            fun later(action: () -> Unit) {
                timer.postDelayed({ action() }, delay)
            }
            fun stroke(combo: String) {
                val presses = CrossRemoteKeys.commands(combo).first
                later { presses.forEach { press(it) } }
                delay += if (control.duration > 0) control.duration.toLong() else 30L
                later { presses.asReversed().forEach { lift(it) } }
                delay += 40
            }
            if (!control.useScript) {
                control.keys.forEach { stroke(it) }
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
