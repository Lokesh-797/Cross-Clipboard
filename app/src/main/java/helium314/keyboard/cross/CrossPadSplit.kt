// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup

/**
 * Controls above, touchpad below. The controls always live on a canvas of the same height, so resizing the
 * touchpad never resizes them. The touchpad starts just below the lowest control; long press the line and
 * drag down to make it smaller, though never below [MIN]; controls stay above [BOTTOM].
 */
@SuppressLint("ViewConstructor")
class CrossPadSplit(context: Context, private val board: CrossShortcutBoard, private val bottomView: View, percent: Int,
                    private val onResized: (Int) -> Unit) : ViewGroup(context) {
    private var limit = percent.coerceIn(MIN, AUTO) // largest touchpad height the user wants, percent
    private val handle = Handle(context)
    private val handleHeight = (22 * resources.displayMetrics.density).toInt()
    private var canvasHeight = 0
    private var padHeight = 0

    init {
        addView(board)
        addView(handle)
        addView(bottomView)
    }

    private fun usable(total: Int) = maxOf(0, total - handleHeight)

    /** The most the touchpad can take without covering a control. */
    private fun freeHeight(total: Int) = usable(total) - (canvasHeight * board.used() + 99) / 100

    private fun smallest(total: Int) = usable(total) * MIN / 100

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        canvasHeight = usable(h) * CANVAS / 100
        padHeight = minOf(freeHeight(h), usable(h) * limit / 100).coerceAtLeast(smallest(h))
        val width = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        board.measure(width, MeasureSpec.makeMeasureSpec(canvasHeight, MeasureSpec.EXACTLY))
        handle.measure(width, MeasureSpec.makeMeasureSpec(handleHeight, MeasureSpec.EXACTLY))
        bottomView.measure(width, MeasureSpec.makeMeasureSpec(padHeight, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        board.layout(0, 0, w, canvasHeight)
        handle.layout(0, h - padHeight - handleHeight, w, h - padHeight)
        bottomView.layout(0, h - padHeight, w, h)
    }

    private inner class Handle(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var dragging = false
        private var downY = 0f
        private var startHeight = 0
        private val longPress = Runnable {
            dragging = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val y = height / 2f
            paint.color = if (dragging) 0xFF14B4F0.toInt() else 0x8827AAF0.toInt()
            canvas.drawRect(3 * d, y - d / 2, width - 3 * d, y + d / 2, paint)
            canvas.drawRoundRect(width / 2f - 28 * d, y - 3 * d, width / 2f + 28 * d, y + 3 * d, 3 * d, 3 * d, paint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent.requestDisallowInterceptTouchEvent(true)
                    downY = event.rawY
                    startHeight = padHeight
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val moved = event.rawY - downY
                    if (!dragging) {
                        if (kotlin.math.abs(moved) > slop) removeCallbacks(longPress)
                    } else {
                        resize((startHeight - moved).toInt())
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    if (dragging) onResized(limit)
                    dragging = false
                    invalidate()
                }
            }
            return true
        }
    }

    private fun resize(height: Int) {
        val total = this.height
        if (usable(total) == 0) return
        val free = freeHeight(total)
        // dragged all the way up: follow the controls again
        limit = if (height >= free) AUTO else (height * 100 / usable(total)).coerceIn(MIN, AUTO)
        requestLayout()
    }

    companion object {
        const val MIN = 36 // the smallest touchpad, percent of the screen below the header
        const val AUTO = 100
        const val CANVAS = 90 // the height that the percentages of the controls are measured on
        const val BOTTOM = (100 - MIN) * 100 / CANVAS // the lowest a control may reach, percent of that canvas
    }
}
