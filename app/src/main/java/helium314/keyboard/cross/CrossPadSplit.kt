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
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout

/** Controls above, touchpad below, and a line between them: long press it and drag to resize the two. */
@SuppressLint("ViewConstructor")
class CrossPadSplit(context: Context, private val top: View, private val bottom: View, percent: Int,
                    private val onResized: (Int) -> Unit) : LinearLayout(context) {
    private var pad = percent.coerceIn(MIN, MAX)
    private val handle = Handle(context)

    init {
        orientation = VERTICAL
        addView(top, LayoutParams(MATCH_PARENT, 0, (100 - pad).toFloat()))
        addView(handle, LayoutParams(MATCH_PARENT, (22 * resources.displayMetrics.density).toInt()))
        addView(bottom, LayoutParams(MATCH_PARENT, 0, pad.toFloat()))
    }

    private fun resize(value: Int) {
        if (value == pad) return
        pad = value
        (top.layoutParams as LayoutParams).weight = (100 - pad).toFloat()
        (bottom.layoutParams as LayoutParams).weight = pad.toFloat()
        requestLayout()
    }

    private inner class Handle(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var dragging = false
        private var downY = 0f
        private var startPad = 0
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
                    startPad = pad
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val moved = event.rawY - downY
                    if (!dragging) {
                        if (kotlin.math.abs(moved) > slop) removeCallbacks(longPress)
                    } else if (this@CrossPadSplit.height > 0) {
                        resize((startPad - moved * 100 / this@CrossPadSplit.height).toInt().coerceIn(MIN, MAX))
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    if (dragging) onResized(pad)
                    dragging = false
                    invalidate()
                }
            }
            return true
        }
    }

    companion object {
        const val MIN = 10
        const val MAX = 75
    }
}
