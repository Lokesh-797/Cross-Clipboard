// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Activity
import android.app.AlertDialog
import android.widget.Toast
import helium314.keyboard.keyboard.KeyboardSwitcher
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.content.Intent
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import helium314.keyboard.latin.utils.prefs
import kotlin.math.roundToInt

/** A system popup with one button has it in the middle, like our own popups. Call after show(). */
fun AlertDialog.centreLoneButton() {
    val button = listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE)
        .mapNotNull { getButton(it) }.firstOrNull { it.visibility == View.VISIBLE } ?: return
    val bar = button.parent as? LinearLayout ?: return
    // the spacer and the unused buttons would keep it pushed to one side
    for (i in 0 until bar.childCount) bar.getChildAt(i).let { if (it !== button) it.visibility = View.GONE }
    bar.gravity = android.view.Gravity.CENTER
}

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
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(if (tab >= 0) 10 else 32)) }
        scroll = ScrollView(this).apply { isFillViewport = true; addView(list) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            background = when {
                tab == 2 -> GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0xFF04060D.toInt(), 0xFF070C1F.toInt(), 0xFF050812.toInt()))
                glass -> GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0xFF070B16.toInt(), 0xFF0B1330.toInt(), 0xFF0A0E1E.toInt()))
                else -> rounded(BACKGROUND, 0)
            }
        }
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        if (tab >= 0) root.addView(bottomBar())
        setContentView(root)
        rebuild()
    }

    /** 0 File transfer, 1 Devices, 2 Remote, 3 Settings; -1 for the plain sub screens. */
    protected open val tab: Int get() = -1
    protected val glass: Boolean get() = tab >= 0
    /** Header of a tab screen; the default is just the title. */
    protected open fun tabHeader(): View? = null

    protected fun promptKeyboardSetup(featureName: String, onSkip: (() -> Unit)? = null): Boolean {
        if (CrossSync.isKeyboardReady(this)) return true
        AlertDialog.Builder(this)
            .setTitle("Enable Cross Keyboard?")
            .setMessage("To use $featureName, Cross Keyboard needs to be enabled and set as your default keyboard.")
            .setPositiveButton("Set up") { _, _ ->
                startActivity(Intent(this, helium314.keyboard.settings.SettingsActivity::class.java))
            }
            .setNegativeButton("Not now") { _, _ -> onSkip?.invoke() }
            .show()
        return false
    }

    protected fun applyRecentsPreference() {
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            val keep = prefs().getBoolean(CrossSync.PREF_KEEP_IN_RECENTS, true)
            val am = getSystemService(android.app.ActivityManager::class.java) ?: return
            try {
                am.appTasks.forEach { it.setExcludeFromRecents(!keep) }
            } catch (_: Exception) { }
        }
    }

    private fun bottomBar(): View {
        val tabs = listOf(
            Triple("File transfer", helium314.keyboard.latin.R.drawable.ic_cross_transfer, CrossFilesActivity::class.java),
            Triple("Devices", helium314.keyboard.latin.R.drawable.ic_cross_phone, CrossDevicesActivity::class.java),
            Triple("Remote", helium314.keyboard.latin.R.drawable.ic_cross_remote, CrossRemoteActivity::class.java),
            Triple("Settings", helium314.keyboard.latin.R.drawable.ic_cross_settings, CrossSyncActivity::class.java))
        val bar = LinearLayout(this).apply {
            setBackgroundColor(if (tab == 2) 0xFF060912.toInt() else 0xFF0A101F.toInt())
            setPadding(dp(4), dp(6), dp(4), dp(8))
        }
        tabs.forEachIndexed { index, (name, iconRes, target) ->
            val chosen = index == tab
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(6))
                if (chosen) background = waterDrop()
                isClickable = true
                setOnClickListener {
                    if (!chosen) {
                        startActivity(Intent(this@CrossScreen, target).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
                        finish()
                        overridePendingTransition(0, 0)
                    }
                }
            }
            val holder = LinearLayout(this).apply {
                gravity = Gravity.CENTER
                addView(icon(iconRes, if (chosen) 0xFFBFE0FF.toInt() else SECONDARY, 22))
            }
            item.addView(holder, LinearLayout.LayoutParams(dp(56), dp(26)))
            item.addView(label(name, 10.5f, if (chosen) Color.WHITE else SECONDARY).apply { gravity = Gravity.CENTER; maxLines = 1 },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(1) })
            bar.addView(item, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
        }
        return bar
    }

    /** Selected tab: a light, see-through "water drop" with a soft shine on top. */
    private fun waterDrop(): Drawable {
        val body = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x4D9FD4FF, 0x2E6FA8FF, 0x596CC4FF)).apply {
            cornerRadius = dp(28).toFloat()
            setStroke(dp(1), 0x99BFE3FF.toInt())
        }
        val shine = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x66FFFFFF, 0x00FFFFFF)).apply { cornerRadius = dp(20).toFloat() }
        return LayerDrawable(arrayOf(body, shine)).apply { setLayerInset(1, dp(12), dp(3), dp(12), dp(30)) }
    }

    protected fun icon(res: Int, tint: Int = TEXT, size: Int = 24) = ImageView(this).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    protected fun glassDrawable(radius: Int, fill: Int = GLASS, stroke: Int = GLASS_STROKE) =
        GradientDrawable().apply { setColor(fill); cornerRadius = dp(radius).toFloat(); setStroke(dp(1), stroke) }

    protected fun pill(text: String, textColor: Int, background: Int, size: Float = 12f) = label(text, size, textColor).apply {
        setPadding(dp(10), dp(3), dp(10), dp(3))
        this.background = rounded(background, 12)
    }

    /** Round icon holder as used for devices and settings rows. */
    protected fun iconTile(res: Int, tint: Int = 0xFF6CB8FF.toInt(), size: Int = 44, round: Boolean = true) = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            setColor(0x33406CFF); setStroke(dp(1), 0x44406CFF)
            if (round) shape = GradientDrawable.OVAL else cornerRadius = dp(12).toFloat()
        }
        addView(icon(res, tint, size / 2))
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /** Gradient button as in the mock ups; [danger] gives the red outlined one. */
    protected fun fancyButton(text: String, iconRes: Int? = null, danger: Boolean = false, action: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = if (danger) GradientDrawable().apply { setColor(0x33B00020); cornerRadius = dp(14).toFloat(); setStroke(dp(1), 0xFF7A2630.toInt()) }
        else GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF6A5CF5.toInt(), 0xFF22B8EA.toInt())).apply { cornerRadius = dp(14).toFloat() }
        isClickable = true
        setOnClickListener { action() }
        val color = if (danger) 0xFFFF6B6B.toInt() else Color.WHITE
        if (iconRes != null) addView(icon(iconRes, color, 20).apply { (layoutParams as LinearLayout.LayoutParams).rightMargin = dp(8) })
        addView(label(text, 16f, color).apply { setTypeface(typeface, Typeface.BOLD) })
    }

    override fun onResume() {
        super.onResume()
        CrossPrefs.editPaused = true // so keys can be typed in these screens
        applyRecentsPreference() // a fresh task (after an update) must not wait for the Settings tab
        if (tab >= 0) prefs().edit().putInt(LAST_TAB, tab).apply()
    }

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
        if (tab >= 0) list.addView(tabHeader() ?: LinearLayout(this).apply {
            setPadding(dp(4), dp(10), 0, dp(8))
            addView(label(heading, 26f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
        })
        else list.addView(LinearLayout(this).apply {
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

    protected fun LinearLayout.addSpaced(view: View, top: Int) =
        addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) })

    protected fun card(title: String? = null, build: LinearLayout.() -> Unit) {
        if (title != null) list.addSpaced(label(title, 14f, ACCENT).apply { setPadding(dp(8), 0, 0, 0) }, 16)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = if (glass) glassDrawable(20) else rounded(CARD, 20)
            setPadding(dp(14), dp(10), dp(14), dp(14))
            build()
        }
        list.addSpaced(card, if (title != null) 6 else 12)
    }

    /** Lets [view] (a direct child of [list]) take the free height of the screen; it still grows with its content. */
    protected fun fillRemaining(view: View) {
        (view.layoutParams as LinearLayout.LayoutParams).weight = 1f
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
        const val GLASS = 0x99111B33.toInt()
        const val GLASS_STROKE = 0x663A82F7
        const val LAST_TAB = "cross_last_tab"
    }
}
