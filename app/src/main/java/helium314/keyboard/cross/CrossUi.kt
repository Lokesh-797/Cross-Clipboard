// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Activity
import android.app.AlertDialog
import android.widget.Toast
import helium314.keyboard.keyboard.KeyboardSwitcher
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.roundToInt

/** Dark card based screens with fixed colours, so switches and buttons stay visible on every phone. */
abstract class CrossScreen : Activity() {
    protected lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView

    protected fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar)
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(BACKGROUND)
        CrossPrefs.load(this)
        CrossPrefs.loadLearned(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(32)) }
        scroll = ScrollView(this).apply { fitsSystemWindows = true; setBackgroundColor(BACKGROUND); addView(list) }
        setContentView(scroll)
        rebuild()
    }

    override fun onResume() { super.onResume(); CrossPrefs.editPaused = true } // so keys can be typed in these screens

    override fun onPause() {
        super.onPause()
        CrossPrefs.editPaused = false
        KeyboardSwitcher.getInstance().setThemeNeedsReload()
    }

    protected val palette = intArrayOf(
        0xFF666666.toInt(), 0xFF374550.toInt(), 0xFF005C25.toInt(), 0xFF3A7BD5.toInt(), 0xFF000000.toInt(),
        0xFF2B2B2B.toInt(), 0xFFB00020.toInt(), 0xFFE65100.toInt(), 0xFF6A1B9A.toInt(), 0xFF00796B.toInt(),
        0xFFFFFBD0.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFD600.toInt(), 0xFF00E676.toInt(), 0xFF40C4FF.toInt())

    protected fun swatch(color: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(8).toFloat(); setStroke(dp(1), Color.GRAY)
    }

    /** Palette plus #RRGGBB input. 0 means default. */
    protected fun pickColor(title: String, done: (Int) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        var dialog: AlertDialog? = null
        palette.toList().chunked(5).forEach { row ->
            val line = LinearLayout(this)
            row.forEach { color ->
                line.addView(View(this).apply {
                    background = swatch(color)
                    setOnClickListener { dialog?.dismiss(); done(color) }
                }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            box.addView(line)
        }
        val hex = EditText(this).apply { hint = "#RRGGBB" }
        box.addView(hex)
        dialog = AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("Use #") { _, _ ->
                try { done(Color.parseColor(hex.text.toString().trim()) or 0xFF000000.toInt()) }
                catch (e: IllegalArgumentException) { Toast.makeText(this, "Not a colour", Toast.LENGTH_SHORT).show() }
            }
            .setNeutralButton("Default") { _, _ -> done(0) }
            .show()
    }


    abstract val heading: String
    abstract fun content()

    protected fun rebuild() {
        val position = scroll.scrollY
        list.removeAllViews()
        list.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            addView(label("‹", 34f, TEXT).apply { setPadding(0, 0, dp(16), dp(4)); setOnClickListener { finish() } })
            addView(label(heading, 24f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
        })
        content()
        scroll.post { scroll.scrollTo(0, position) }
    }

    protected fun label(text: String, size: Float, color: Int) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
    }

    protected fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }

    private fun pressable(color: Int, radius: Int) =
        RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rounded(color, radius), rounded(Color.WHITE, radius))

    private fun LinearLayout.addSpaced(view: View, top: Int) =
        addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) })

    protected fun card(title: String? = null, build: LinearLayout.() -> Unit) {
        if (title != null) list.addSpaced(label(title, 14f, ACCENT).apply { setPadding(dp(8), 0, 0, 0) }, 16)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CARD, 20)
            setPadding(dp(14), dp(10), dp(14), dp(14))
            build()
        }
        list.addSpaced(card, if (title != null) 6 else 12)
    }

    protected fun LinearLayout.note(text: String) = label(text, 13f, SECONDARY).also { addSpaced(it, 6) }

    protected fun LinearLayout.text(text: String, size: Float = 16f) = label(text, size, TEXT).also { addSpaced(it, 6) }

    protected fun LinearLayout.button(text: String, primary: Boolean = false, action: () -> Unit) =
        label(text, 15f, TEXT).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = pressable(if (primary) ACCENT else BUTTON, 24)
            isClickable = true
            setOnClickListener { action() }
        }.also { addSpaced(it, 8) }

    /** A row that opens another screen. */
    protected fun LinearLayout.entry(title: String, summary: String, action: () -> Unit) = addSpaced(LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), dp(10), dp(6), dp(10))
        background = pressable(CARD, 12)
        isClickable = true
        setOnClickListener { action() }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, 17f, TEXT))
            addView(label(summary, 13f, SECONDARY))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(label("›", 26f, SECONDARY))
    }, 2)

    protected fun LinearLayout.toggle(text: String, checked: Boolean, changed: (Boolean) -> Unit) = Switch(context).apply {
        this.text = text
        textSize = 16f
        setTextColor(TEXT)
        isChecked = checked
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states, intArrayOf(Color.WHITE, 0xFFD0D0D4.toInt()))
        trackTintList = ColorStateList(states, intArrayOf(ACCENT, 0xFF6A6A72.toInt()))
        trackTintMode = android.graphics.PorterDuff.Mode.SRC_IN
        setOnCheckedChangeListener { _, on -> changed(on) }
    }.also { addSpaced(it, 6) }

    protected fun LinearLayout.field(hint: String, value: String) = EditText(context).apply {
        this.hint = hint
        setText(value)
        textSize = 16f
        setTextColor(TEXT)
        setHintTextColor(SECONDARY)
        background = rounded(BUTTON, 14)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }.also { addSpaced(it, 8) }

    protected fun LinearLayout.slider(name: String, min: Int, max: Int, value: Int, shown: (Int) -> String, save: (Int) -> Unit) {
        val view = text("$name: ${shown(value)}", 15f)
        addSpaced(SeekBar(context).apply {
            this.max = max - min
            progress = value.coerceIn(min, max) - min
            thumbTintList = ColorStateList.valueOf(ACCENT)
            progressTintList = ColorStateList.valueOf(ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    view.text = "$name: ${shown(p + min)}"
                    if (fromUser) save(p + min)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }, 4)
    }

    companion object {
        const val BACKGROUND = 0xFF0F0F11.toInt()
        const val CARD = 0xFF1D1D21.toInt()
        const val BUTTON = 0xFF33333A.toInt()
        const val ACCENT = 0xFF3A82F7.toInt()
        const val TEXT = 0xFFF5F5F7.toInt()
        const val SECONDARY = 0xFFA2A2AB.toInt()
    }
}
