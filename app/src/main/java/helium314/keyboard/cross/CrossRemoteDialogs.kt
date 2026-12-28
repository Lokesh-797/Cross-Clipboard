// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/** Dark cyan-bordered popups, menus, and controls matching the Remote Shortcuts visual style. */
object CrossRemoteDialogs {
    const val BG = 0xFF030912.toInt()
    const val BORDER = 0xFF249CE8.toInt()
    const val DIVIDER = 0xFF1C5E8A.toInt()
    const val CYAN = 0xFF24B4F2.toInt()
    const val CYAN_SOFT = 0xFF3CC6F4.toInt()
    const val DIM = 0xFF9EB3C7.toInt()

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).roundToInt()

    fun cardBg(ctx: Context, radiusDp: Int = 16, fill: Int = BG, stroke: Int = BORDER, strokeDp: Float = 1.2f) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setStroke((strokeDp * ctx.resources.displayMetrics.density).roundToInt().coerceAtLeast(1), stroke)
        }

    private fun divider(ctx: Context) = View(ctx).apply {
        setBackgroundColor(DIVIDER)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(ctx, 1))
    }

    private fun rowBg(ctx: Context) = RippleDrawable(
        ColorStateList.valueOf(0x3324B4F2),
        ColorDrawable(Color.TRANSPARENT),
        ColorDrawable(Color.WHITE)
    )

    fun styleInput(ctx: Context, edit: EditText) = edit.apply {
        setTextColor(Color.WHITE)
        setHintTextColor(0xFF6B7F94.toInt())
        backgroundTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(CYAN_SOFT, 0xFF7D93A8.toInt())
        )
        setPadding(dp(ctx, 4), dp(ctx, 8), dp(ctx, 4), dp(ctx, 8))
    }

    fun styleSlider(bar: SeekBar) = bar.apply {
        progressTintList = ColorStateList.valueOf(CYAN_SOFT)
        thumbTintList = ColorStateList.valueOf(CYAN_SOFT)
        progressBackgroundTintList = ColorStateList.valueOf(0xFF3A4A5A.toInt())
    }

    fun styleCheck(cb: CheckBox) = cb.apply {
        setTextColor(Color.WHITE)
        buttonTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(CYAN_SOFT, 0xFF9EB3C7.toInt())
        )
    }

    fun styleRadio(rb: RadioButton) = rb.apply {
        setTextColor(Color.WHITE)
        buttonTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(CYAN_SOFT, 0xFF9EB3C7.toInt())
        )
    }

    fun cyanButton(ctx: Context, text: String, onClick: () -> Unit) = TextView(ctx).apply {
        this.text = text.uppercase()
        textSize = 13.5f
        setTextColor(CYAN)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(ctx, 10), dp(ctx, 9), dp(ctx, 10), dp(ctx, 9))
        background = rowBg(ctx)
        isClickable = true
        setOnClickListener { onClick() }
    }

    fun buildDialog(
        ctx: Context,
        title: String? = null,
        body: View,
        positiveText: String? = null,
        onPositive: ((Dialog) -> Unit)? = null,
        negativeText: String? = null,
        onNegative: ((Dialog) -> Unit)? = null,
        neutralText: String? = null,
        onNeutral: ((Dialog) -> Unit)? = null,
        fullWidth: Boolean = false
    ): Dialog {
        val dlg = Dialog(ctx)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val screen = ctx.resources.displayMetrics
        // never taller than the screen: the middle scrolls and the buttons stay in sight
        val root = object : LinearLayout(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = (screen.heightPixels * 0.82f).toInt()
                val size = View.MeasureSpec.getSize(heightMeasureSpec)
                val max = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) limit
                    else minOf(limit, size)
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(max, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(ctx, 14)
        }
        if (!title.isNullOrEmpty()) {
            root.addView(TextView(ctx).apply {
                text = title
                textSize = 16f
                setTextColor(CYAN_SOFT)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 9))
            })
            root.addView(divider(ctx))
        }
        root.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))

        if (positiveText != null || negativeText != null || neutralText != null) {
            root.addView(divider(ctx))
            val btnRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(ctx, 6), dp(ctx, 2), dp(ctx, 6), dp(ctx, 2))
            }
            if (negativeText != null) {
                btnRow.addView(cyanButton(ctx, negativeText) {
                    if (onNegative != null) onNegative(dlg) else dlg.dismiss()
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            if (neutralText != null) {
                btnRow.addView(cyanButton(ctx, neutralText) {
                    if (onNeutral != null) onNeutral(dlg) else dlg.dismiss()
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            if (positiveText != null) {
                btnRow.addView(cyanButton(ctx, positiveText) {
                    if (onPositive != null) onPositive(dlg) else dlg.dismiss()
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            root.addView(btnRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val w = if (fullWidth) (screen.widthPixels * 0.96f).toInt()
            else (screen.widthPixels * 0.82f).toInt().coerceAtMost(dp(ctx, 320))
            setLayout(w, WRAP_CONTENT)
        }
        dlg.show()
        return dlg
    }

    /** Full dark cyan-bordered list popup matching the reference category menu. */
    fun showMenu(ctx: Context, title: String? = null, items: List<String>, onPick: (Int) -> Unit): Dialog {
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        var dlg: Dialog? = null
        items.forEachIndexed { idx, label ->
            if (idx > 0) list.addView(divider(ctx))
            list.addView(TextView(ctx).apply {
                text = label
                textSize = 15f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
                background = rowBg(ctx)
                isClickable = true
                setOnClickListener {
                    dlg?.dismiss()
                    onPick(idx)
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val scroll = ScrollView(ctx).apply { addView(list) }
        dlg = buildDialog(ctx, title = title, body = scroll)
        return dlg
    }

    /** Multi-choice dark cyan-bordered checklist dialog with cyan checkboxes. */
    fun showMultiChoice(ctx: Context, title: String, labels: List<String>, onDone: (BooleanArray) -> Unit): Dialog {
        val ticked = BooleanArray(labels.size)
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        labels.forEachIndexed { idx, label ->
            if (idx > 0) list.addView(divider(ctx))
            list.addView(styleCheck(CheckBox(ctx)).apply {
                text = label
                textSize = 14f
                setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8))
                setOnCheckedChangeListener { _, checked -> ticked[idx] = checked }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val scroll = ScrollView(ctx).apply { addView(list) }
        return buildDialog(
            ctx, title = title, body = scroll,
            positiveText = "Add",
            onPositive = { d -> d.dismiss(); onDone(ticked) },
            negativeText = "Cancel"
        )
    }

    /** Sleek dark cyan-bordered dropdown popup for the shortcut 3-dot (⋮) menu. */
    fun showPopupMenu(ctx: Context, anchor: View, items: List<String>, onPick: (Int) -> Unit) {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(ctx, 12)
        }
        val width = dp(ctx, 128)
        // a fixed width: rows that fill their parent would stretch a wrapping popup across the screen
        val popup = PopupWindow(box, width, WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(ctx, 8).toFloat()
        }
        items.forEachIndexed { idx, label ->
            if (idx > 0) box.addView(divider(ctx))
            box.addView(TextView(ctx).apply {
                text = label
                textSize = 14f
                setTextColor(if (label.equals("Delete", true)) 0xFFFF6B6B.toInt() else Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(ctx, 12), dp(ctx, 9), dp(ctx, 12), dp(ctx, 9))
                background = rowBg(ctx)
                isClickable = true
                setOnClickListener {
                    popup.dismiss()
                    onPick(idx)
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        popup.showAsDropDown(anchor, anchor.width - width, 0) // right edges in line
    }
}
