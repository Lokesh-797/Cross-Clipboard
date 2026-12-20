// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.utils.prefs
import kotlin.math.roundToInt

/** The key editor that floats above the keyboard, so changes can be seen on the keyboard while editing. */
class CrossKeyPopup(private val anchor: View) {
    private val context = anchor.context
    private val density = context.resources.displayMetrics.density
    private val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(10)) }
    private val window = PopupWindow(ScrollView(context).apply { addView(box); isFillViewport = false },
        MATCH_PARENT, WRAP_CONTENT, false)
    private var target: EditTarget? = null
    private var typed = StringBuilder()
    var capturing = false; private set
    val isShowing get() = window.isShowing

    private fun dp(v: Int) = (v * density).roundToInt()

    init {
        window.setBackgroundDrawable(GradientDrawable().apply { setColor(0xF2161619.toInt()); cornerRadius = dp(18).toFloat() })
        window.isClippingEnabled = false
        window.isOutsideTouchable = false
    }

    fun dismiss() { if (window.isShowing) window.dismiss() }

    private fun label(text: String, size: Float = 14f, color: Int = 0xFFF5F5F7.toInt()) = TextView(context).apply {
        this.text = text; textSize = size; setTextColor(color)
    }

    private fun button(text: String, accent: Boolean = false, action: () -> Unit) = label(text, 14f).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = GradientDrawable().apply { setColor(if (accent) 0xFF3A82F7.toInt() else 0xFF38383F.toInt()); cornerRadius = dp(16).toFloat() }
        setOnClickListener { action() }
    }

    private fun row(vararg views: View, weights: Boolean = false) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        views.forEach {
            addView(it, if (weights) LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
                else LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
    }

    private fun refresh() {
        CrossPrefs.load(context)
        KeyboardSwitcher.getInstance().reloadKeyboardKeepPage()
        build()
    }

    fun show(newTarget: EditTarget) {
        target = newTarget
        capturing = false
        typed = StringBuilder()
        build()
        if (!window.isShowing) {
            try {
                val location = IntArray(2)
                anchor.getLocationOnScreen(location)
                window.showAtLocation(anchor, Gravity.NO_GRAVITY, 0, 0)
                place(location[1])
            } catch (_: android.view.WindowManager.BadTokenException) {
                return
            }
        } else {
            val location = IntArray(2)
            anchor.getLocationOnScreen(location)
            place(location[1])
        }
    }

    /** Puts the editor right above the keyboard, as tall as the content or the free space allows. */
    private fun place(keyboardTop: Int) {
        val width = anchor.width
        box.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val lift = dp(70) // keep clear of the number row and the toolbar above the keyboard
        val height = minOf(box.measuredHeight + dp(4), (keyboardTop - lift - dp(30)).coerceAtLeast(dp(120)))
        window.update(0, (keyboardTop - lift - height).coerceAtLeast(0), width, height)
    }

    // ---- typing into the key by tapping the keyboard ----

    /** While capturing, taps on the keyboard fill in what the key should type. Always consumes the tap. */
    fun captureKey(key: Key): Boolean {
        val code = key.code
        val label = key.label ?: ""
        when {
            code == KeyCode.DELETE -> if (typed.isNotEmpty()) typed.setLength(typed.length - 1)
            code == 32 -> typed.append(' ')
            label.isNotEmpty() && !key.hasFunctionalBackground() -> typed.append(if (label.length == 1 || code <= 0) label else label)
        }
        build()
        return true
    }

    private fun save() {
        val t = target ?: return
        val value = typed.toString().trim().replace("\n", "").replace("\r", "").replace("\t", "")
        capturing = false
        if (value.isEmpty()) { build(); return }
        if (t.kind == "page") {
            val page = CrossPrefs.page(t.page) ?: SymbolPages.defaultText(t.page)
            val rows = page.lines().map { l -> l.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList() }.filter { it.isNotEmpty() }
            for (r in rows) {
                val i = r.indexOf(t.output)
                if (i >= 0) { r[i] = value.replace(" ", ""); break }
            }
            context.prefs().edit().putString(CrossPrefs.PAGE_PREFIX + t.page, rows.joinToString("\n") { it.joinToString(" ") }).apply()
        } else if (t.kind == "extra") {
            t.original.toIntOrNull()?.let { CrossPrefs.setExtraValue(context, it, value) }
        } else {
            CrossPrefs.setMapped(context, t.group, t.original, value)
        }
        target = EditTarget(t.name, t.kind, t.group, t.original, value.take(30), t.page)
        refresh()
        // names of keys follow what they type, so the editor now follows the renamed key
        val renamed = if (t.kind == "map" || t.kind == "extra") (if (t.group == CrossPrefs.GROUP_NUMPAD) "np:" else "") + value.lowercase() else value.lowercase()
        target = EditTarget(renamed, t.kind, t.group, t.original, value, t.page)
        build()
    }

    private fun resetKey() {
        val t = target ?: return
        CrossPrefs.setKeyColor(context, t.name, 0, 0)
        CrossPrefs.setSize(context, t.name, 100, 100)
        CrossPrefs.setKeyGap(context, t.name, -1, -1)
        if (t.kind == "map") CrossPrefs.setMapped(context, t.group, t.original, null)
        dismiss()
        refresh()
    }

    // ---- views ----

    private fun swatches(onPick: (Int) -> Unit): View {
        val colors = intArrayOf(0, 0xFF666666.toInt(), 0xFF2B2B2B.toInt(), 0xFF000000.toInt(), 0xFF374550.toInt(), 0xFF005C25.toInt(),
            0xFF3A7BD5.toInt(), 0xFFB00020.toInt(), 0xFFE65100.toInt(), 0xFF6A1B9A.toInt(), 0xFF00796B.toInt(),
            0xFFFFFBD0.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFD600.toInt(), 0xFF00E676.toInt(), 0xFF40C4FF.toInt())
        val line = LinearLayout(context)
        colors.forEach { color ->
            line.addView(TextView(context).apply {
                gravity = Gravity.CENTER
                if (color == 0) { text = "✕"; setTextColor(Color.WHITE) }
                background = GradientDrawable().apply { setColor(if (color == 0) 0xFF38383F.toInt() else color); cornerRadius = dp(10).toFloat(); setStroke(dp(1), Color.GRAY) }
                setOnClickListener { onPick(color) }
            }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
        return HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(line) }
    }

    private fun stepper(title: String, value: String, minus: () -> Unit, plus: () -> Unit) =
        row(label(title).apply { minWidth = dp(70) }, button("−") { minus() }, label(value, 15f).apply { gravity = Gravity.CENTER; minWidth = dp(64) },
            button("+") { plus() })

    private fun build() {
        val t = target ?: return
        box.removeAllViews()
        box.addView(row(label("Key  ${t.output.ifEmpty { t.name }}", 17f).apply { setTypeface(typeface, Typeface.BOLD) },
            label("  Tap another key to edit it", 12f, 0xFFA2A2AB.toInt()),
            weights = false))
        box.addView(row(button("Done, editor off", true) {
            CrossPrefs.setEditMode(context, false)
            CrossEdit.close()
        }, button("Close") { dismiss() }, button("Reset key") { resetKey() }))

        if (t.typable) {
            if (capturing) {
                box.addView(label("Tap keys on the keyboard to fill in. ⌫ deletes.", 12f, 0xFFA2A2AB.toInt()))
                box.addView(label(typed.toString().ifEmpty { "…" }, 26f).apply { setPadding(dp(4), dp(2), 0, dp(2)) })
                box.addView(row(button("Save", true) { save() }, button("Cancel") { capturing = false; build() }))
            } else {
                box.addView(row(label("Types  ${t.output}", 15f), button("Change what it types") {
                    capturing = true; typed = StringBuilder(); build()
                }))
            }
        }

        if (t.kind == "map") {
            box.addView(button("＋ Add a new key after this one") {
                CrossPrefs.addExtra(context, t.group, t.original, "+")
                refresh()
            })
        } else if (t.kind == "extra") {
            box.addView(button("Delete this key") {
                t.original.toIntOrNull()?.let { CrossPrefs.removeExtra(context, it) }
                dismiss()
                refresh()
            })
        }
        val size = CrossPrefs.size(t.name)
        box.addView(stepper("Width", "${size.width}%", { CrossPrefs.setSize(context, t.name, size.width - 10, size.height); refresh() },
            { CrossPrefs.setSize(context, t.name, size.width + 10, size.height); refresh() }))
        box.addView(stepper("Height", "${size.height}%", { CrossPrefs.setSize(context, t.name, size.width, size.height - 10); refresh() },
            { CrossPrefs.setSize(context, t.name, size.width, size.height + 10); refresh() }))
        val gh = CrossPrefs.gapHFor(t.name)
        val gv = CrossPrefs.gapVFor(t.name)
        box.addView(stepper("Gap side", "$gh", { CrossPrefs.setKeyGap(context, t.name, gh - 1, gv); refresh() },
            { CrossPrefs.setKeyGap(context, t.name, gh + 1, gv); refresh() }))
        box.addView(stepper("Gap up/down", "$gv", { CrossPrefs.setKeyGap(context, t.name, gh, gv - 2); refresh() },
            { CrossPrefs.setKeyGap(context, t.name, gh, gv + 2); refresh() }))
        box.addView(label("Width, height and gaps change this key only. Long press a key to use it (e.g. !#1) while editing.", 11f, 0xFFA2A2AB.toInt()))

        val custom = CrossPrefs.keyColor(t.name)
        box.addView(label("Key colour", 12f, 0xFFA2A2AB.toInt()))
        box.addView(swatches { CrossPrefs.setKeyColor(context, t.name, it, custom?.text ?: 0); refresh() })
        box.addView(label("Label colour", 12f, 0xFFA2A2AB.toInt()))
        box.addView(swatches { CrossPrefs.setKeyColor(context, t.name, CrossPrefs.keyColor(t.name)?.background ?: 0, it); refresh() })
        anchor.post { val l = IntArray(2); anchor.getLocationOnScreen(l); if (window.isShowing) place(l[1]) }
    }
}
