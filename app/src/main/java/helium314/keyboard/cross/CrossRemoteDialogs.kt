// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ImageSpan
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/** Dark cyan-bordered popups, menus, and controls matching the Remote Shortcuts visual style. */
object CrossRemoteDialogs {
    const val BG = 0xFF030912.toInt()
    const val BORDER = 0xFF249CE8.toInt()
    const val DIVIDER = 0xFF1C5E8A.toInt()
    const val CYAN = 0xFF24B4F2.toInt()
    const val CYAN_SOFT = 0xFF3CC6F4.toInt()
    const val DIM = 0xFF9EB3C7.toInt()

    // the popups: the same card as the saved device menu on the Devices tab
    const val POP_BG = 0xFF060B17.toInt()
    const val POP_BORDER = 0xFF2D5190.toInt()
    const val POP_LINE = 0x28FFFFFF
    const val ACTION = 0xFF5EB8FF.toInt()
    const val DANGER = 0xFFFF6B6B.toInt()
    const val TEXT = 0xFFF5F6FA.toInt()

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).roundToInt()

    fun glass(ctx: Context, radiusDp: Int = 22, kind: Int = CrossGlass.KEY, bordered: Boolean = true) =
        CrossGlass(ctx.resources.displayMetrics.density, radiusDp.toFloat(), kind, bordered)

    private fun popupBg(ctx: Context) = glass(ctx, 26, CrossGlass.PANEL)

    /** A line that fades out towards both ends. */
    private fun line() = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(0x0087B9F0, 0x6687B9F0, 0x0087B9F0))

    fun divider(ctx: Context) = View(ctx).apply {
        background = line()
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 1).apply {
            leftMargin = dp(ctx, 12)
            rightMargin = dp(ctx, 12)
        }
    }

    fun styleSwitch(toggle: Switch) = toggle.apply {
        setTextColor(TEXT)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states, intArrayOf(Color.WHITE, 0xFFD0D0D4.toInt()))
        trackTintList = ColorStateList(states, intArrayOf(0xFF2E86E6.toInt(), 0xFF4A4F63.toInt()))
        trackTintMode = android.graphics.PorterDuff.Mode.SRC_IN
    }

    /** A thin round border for the words that are pressed at the foot of a popup. */
    fun outline(ctx: Context) = RippleDrawable(
        ColorStateList.valueOf(0x3324B4F2),
        GradientDrawable().apply {
            cornerRadius = dp(ctx, 12).toFloat()
            setStroke(dp(ctx, 1), 0x1D7FB2EA)
        },
        GradientDrawable().apply { cornerRadius = dp(ctx, 12).toFloat(); setColor(Color.WHITE) }
    )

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
        progressTintList = ColorStateList.valueOf(ACTION)
        thumbTintList = ColorStateList.valueOf(ACTION)
        progressBackgroundTintList = ColorStateList.valueOf(0xFF4A4F63.toInt())
    }

    fun styleRadio(rb: RadioButton) = rb.apply {
        setTextColor(TEXT)
        buttonTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(ACTION, DIM)
        )
    }

    /** A text button: blue words on the card, like "Connect" in the device menu. */
    fun cyanButton(ctx: Context, text: String, padX: Int = 16, onClick: () -> Unit) = TextView(ctx).apply {
        this.text = text
        textSize = 13.5f
        maxLines = 1
        setTextColor(ACTION)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(ctx, padX), dp(ctx, 8), dp(ctx, padX), dp(ctx, 8))
        background = outline(ctx)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun row(ctx: Context, label: String, color: Int, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        textSize = 15f
        setTextColor(color)
        gravity = Gravity.CENTER
        setPadding(dp(ctx, 24), dp(ctx, 13), dp(ctx, 24), dp(ctx, 13))
        background = glass(ctx, 16, CrossGlass.FLAT)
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
        centered: Boolean = true,
        narrow: Boolean = false, // a short list: no wider than its words
        width: Int = 0, // a set width in pixels, 0 fits the content
        buttonPadDp: Int = 16, // horizontal padding of footer action buttons
        footerSideDp: Int = 28 // space between the card's edge and the outer footer buttons, the same on both sides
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
            background = popupBg(ctx)
        }
        if (!title.isNullOrEmpty()) {
            root.addView(TextView(ctx).apply {
                text = title
                textSize = 17f
                setTextColor(ACTION)
                setShadowLayer(dp(ctx, 6).toFloat(), 0f, 0f, 0x885EB8FF.toInt())
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(ctx, 20), dp(ctx, 16), dp(ctx, 20), dp(ctx, 10))
                gravity = Gravity.CENTER_HORIZONTAL
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        if (!title.isNullOrEmpty()) root.addView(divider(ctx))
        root.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))

        if (positiveText != null || negativeText != null || neutralText != null) {
            root.addView(divider(ctx))
            val btnRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(ctx, footerSideDp), dp(ctx, 10), dp(ctx, footerSideDp), dp(ctx, 18))
            }
            fun place(button: View) = btnRow.addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            if (negativeText != null) {
                place(cyanButton(ctx, negativeText, buttonPadDp) {
                    if (onNegative != null) onNegative(dlg) else dlg.dismiss()
                })
            }
            // going back sits in one corner, going on in the other; a button on its own stands in the middle
            if (listOfNotNull(negativeText, neutralText, positiveText).size > 1)
                btnRow.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            else btnRow.gravity = Gravity.CENTER
            if (neutralText != null) {
                btnRow.addView(cyanButton(ctx, neutralText, buttonPadDp) {
                    if (onNeutral != null) onNeutral(dlg) else dlg.dismiss()
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
            if (positiveText != null) {
                place(cyanButton(ctx, positiveText, buttonPadDp) {
                    if (onPositive != null) onPositive(dlg) else dlg.dismiss()
                })
            }
            root.addView(btnRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        dlg.setContentView(root)
        // the phone's back key does what the Back button does
        if (onNegative != null) dlg.setOnKeyListener { _, code, event ->
            if (code != KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP) onNegative(dlg)
            true
        }
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(if (width > 0) width else fittingWidth(ctx, root, body, narrow), WRAP_CONTENT)
            if (centered) setGravity(Gravity.CENTER) // some phones put dialogs at the bottom
        }
        dlg.show()
        return dlg
    }

    /**
     * As wide as what is in the popup needs, no wider. Popups with a text box or a slider get room to work
     * with; long texts wrap at the widest size.
     */
    private fun fittingWidth(ctx: Context, root: View, body: View, narrow: Boolean): Int {
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        root.measure(any, any)
        fun needsRoom(view: View): Boolean = view is EditText || view is SeekBar ||
            (view is ViewGroup && (0 until view.childCount).any { needsRoom(view.getChildAt(it)) })
        val most = minOf((ctx.resources.displayMetrics.widthPixels * 0.82f).toInt(), dp(ctx, 320))
        val least = minOf(dp(ctx, if (needsRoom(body)) 270 else if (narrow) 150 else 200), most)
        return root.measuredWidth.coerceIn(least, most)
    }

    /** A list of actions in the popup card. */
    fun showMenu(ctx: Context, title: String? = null, items: List<String>, onBack: (() -> Unit)? = null,
                 onPick: (Int) -> Unit): Dialog {
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(ctx, 4), 0, dp(ctx, 4))
        }
        var dlg: Dialog? = null
        items.forEachIndexed { idx, label ->
            if (idx > 0) list.addView(divider(ctx))
            list.addView(row(ctx, label, if (label == "Delete") DANGER else TEXT) {
                dlg?.dismiss()
                onPick(idx)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val scroll = ScrollView(ctx).apply { addView(list) }
        dlg = buildDialog(ctx, title = title, body = scroll, narrow = true,
            negativeText = onBack?.let { "Back" },
            onNegative = onBack?.let { back -> { d: Dialog -> d.dismiss(); back() } })
        return dlg
    }

    /**
     * Several things to choose at once, in two columns: a tap chooses one, another tap lets it go. [columns]
     * names what stands on the left and on the right; [ticked] keeps the choice, so it is still there after Back.
     */
    fun showMultiChoice(ctx: Context, title: String, labels: List<String>, icons: List<Int>, columns: List<List<Int>>,
                        ticked: BooleanArray = BooleanArray(labels.size), onBack: (() -> Unit)? = null,
                        headings: List<String> = emptyList(), // one over each column
                        fromLeft: Boolean = false, // icon and name start at the left of each cell
                        onDone: (BooleanArray) -> Unit): Dialog {
        val isDefault = title.startsWith("Default")
        val isMediaOrPower = title.startsWith("Media") || title.startsWith("Power")
        val alignLeft = fromLeft || isMediaOrPower
        val leftPadDp = if (isDefault) 54 else if (isMediaOrPower) 42 else 7
        val buttonPadDp = if (alignLeft) 28 else 16
        // the right column keeps twice the room between its names and the card's edge
        val cellRightDp = 10
        val extraRightDp = if (alignLeft) cellRightDp else 0
        val grid = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            val edge = if (alignLeft) 0 else 5
            setPadding(dp(ctx, edge), dp(ctx, 5), dp(ctx, edge), dp(ctx, 5))
        }
        columns.forEachIndexed { at, column ->
            val side = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            headings.getOrNull(at)?.let { heading ->
                side.addView(TextView(ctx).apply {
                    text = heading
                    textSize = 13f
                    setTextColor(DIM)
                    setTypeface(typeface, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(ctx, 3), 0, dp(ctx, 3))
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            column.forEachIndexed { row, idx ->
                if (row > 0) side.addView(divider(ctx))
                side.addView(choice(ctx, labels[idx], icons.getOrNull(idx), idx, ticked, alignLeft, leftPadDp),
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                        val gap = if (alignLeft) 1 else 3
                        setMargins(dp(ctx, gap), dp(ctx, 1), dp(ctx, gap), dp(ctx, 1))
                    })
            }
            grid.addView(side, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        val screen = ctx.resources.displayMetrics
        // the indented lists are only as wide as their longest name (and the title) need
        var width = minOf((screen.widthPixels * 0.94f).toInt(), dp(ctx, 400))
        if (alignLeft) {
            val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            fun wide(view: View) = view.apply { measure(any, any) }.measuredWidth
            val cell = labels.indices.maxOf { wide(choice(ctx, labels[it], icons.getOrNull(it), it, ticked, true, leftPadDp)) }
            val heading = wide(TextView(ctx).apply { text = title; textSize = 17f; setTypeface(typeface, Typeface.BOLD) })
            width = maxOf(2 * (cell + 2 * dp(ctx, 1)) + dp(ctx, extraRightDp), heading + dp(ctx, 40))
                .coerceAtMost((screen.widthPixels * 0.96f).toInt())
            // the left column stays as it was; the extra room all goes to the right one
            grid.getChildAt(0).layoutParams =
                LinearLayout.LayoutParams((width - dp(ctx, extraRightDp)) / 2, WRAP_CONTENT)
        }
        return buildDialog(
            ctx, title = title, body = ScrollView(ctx).apply { addView(grid) },
            positiveText = "Add",
            onPositive = { d ->
                if (ticked.none { it }) Toast.makeText(ctx, "Please add first", Toast.LENGTH_SHORT).show()
                else {
                    d.dismiss()
                    onDone(ticked)
                }
            },
            negativeText = "Back",
            onNegative = { d -> d.dismiss(); onBack?.invoke() },
            width = width,
            buttonPadDp = buttonPadDp,
            footerSideDp = if (alignLeft) 40 else 28
        )
    }

    /** A short list of actions that hangs under [anchor]. */
    fun showAnchorMenu(ctx: Context, anchor: View, labels: List<String>, onPick: (Int) -> Unit) {
        val small = labels.all { it.length <= 8 } // Cancel, Remove, Open, Share
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = if (small) glass(ctx, 14, CrossGlass.PANEL) else popupBg(ctx)
            setPadding(0, dp(ctx, if (small) 2 else 4), 0, dp(ctx, if (small) 2 else 4))
        }
        var popup: PopupWindow? = null
        labels.forEachIndexed { idx, label ->
            if (idx > 0) box.addView(divider(ctx))
            val choice = row(ctx, label, if (label == "Delete") DANGER else TEXT) {
                popup?.dismiss()
                onPick(idx)
            }
            if (small) {
                choice.textSize = 13f
                choice.setPadding(dp(ctx, 16), dp(ctx, 7), dp(ctx, 16), dp(ctx, 7))
            }
            box.addView(choice, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        box.measure(any, any)
        val width = box.measuredWidth.coerceIn(dp(ctx, if (small) 88 else 150), (ctx.resources.displayMetrics.widthPixels * 0.85f).toInt())
        popup = PopupWindow(box, width, WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(ctx, 8).toFloat()
        }
        popup.showAsDropDown(anchor)
    }

    /** [label] with [icon] right before it, so that both can be centred together. */
    fun withIcon(ctx: Context, label: String, icon: Drawable?, size: Int, tint: Boolean = true): CharSequence {
        val picture = icon?.mutate() ?: return label
        if (tint) picture.setTint(TEXT)
        picture.setBounds(0, 0, dp(ctx, size), dp(ctx, size))
        return SpannableString("\u00A0  $label").apply {
            setSpan(CenteredImage(picture), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** A picture in a line of text, level with the middle of the letters. */
    private class CenteredImage(drawable: Drawable) : ImageSpan(drawable) {
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?) =
            drawable.bounds.width()

        override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int,
                          bottom: Int, paint: Paint) {
            val metrics = paint.fontMetricsInt
            canvas.save()
            canvas.translate(x, y + (metrics.ascent + metrics.descent) / 2f - drawable.bounds.height() / 2f)
            drawable.draw(canvas)
            canvas.restore()
        }
    }

    /** One thing that can be chosen; its tag is its number in the list. */
    private fun choice(ctx: Context, label: String, icon: Int?, idx: Int, ticked: BooleanArray, fromLeft: Boolean, leftPadDp: Int = 7) =
        TextView(ctx).apply {
            tag = idx
            text = withIcon(ctx, label.replace("  (", "\n("), icon?.let { ctx.getDrawable(it) }, 18)
            textSize = 12.5f
            setTextColor(TEXT)
            gravity = if (fromLeft) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER
            minHeight = dp(ctx, 46)
            setPadding(dp(ctx, leftPadDp), dp(ctx, 6), dp(ctx, if (fromLeft) 10 else 7), dp(ctx, 6))
            background = glass(ctx, 16, CrossGlass.FLAT) // lights up while chosen
            isSelected = ticked[idx]
            isClickable = true
            setOnClickListener {
                ticked[idx] = !ticked[idx]
                isSelected = ticked[idx]
            }
        }

    /** The small icon menu right under a shortcut's three dots; [items] are name, icon and colour. */
    fun showPopupMenu(ctx: Context, anchor: View, items: List<Triple<String, Int, Int>>, onPick: (Int) -> Unit) {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = popupBg(ctx)
            setPadding(0, dp(ctx, 2), 0, dp(ctx, 2))
        }
        val width = dp(ctx, 40)
        val popup = PopupWindow(box, width, WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(ctx, 8).toFloat()
        }
        items.forEachIndexed { idx, (name, icon, color) ->
            if (idx > 0) box.addView(View(ctx).apply { setBackgroundColor(POP_LINE) },
                LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { leftMargin = dp(ctx, 7); rightMargin = dp(ctx, 7) })
            box.addView(ImageView(ctx).apply {
                setImageResource(icon)
                setColorFilter(color)
                contentDescription = name
                setPadding(dp(ctx, 11), dp(ctx, 10), dp(ctx, 11), dp(ctx, 10))
                background = rowBg(ctx)
                isClickable = true
                setOnClickListener {
                    popup.dismiss()
                    onPick(idx)
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(ctx, 38)))
        }
        // the dots sit in the middle of their padded touch area: hang the menu just below them
        val dotsMiddle = anchor.paddingLeft + (anchor.width - anchor.paddingLeft - anchor.paddingRight) / 2
        popup.showAsDropDown(anchor, dotsMiddle - width / 2, -anchor.paddingBottom)
    }
}
