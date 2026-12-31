// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Activity
import android.app.AlertDialog
import android.widget.Toast
import helium314.keyboard.keyboard.KeyboardSwitcher
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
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

/** Shows a system popup in the same card as our own popups. */
fun AlertDialog.Builder.showGlass(): AlertDialog = show().also { it.dressUp() }

/** The card, a centred glowing title, fine lines between rows and, if there is only one button, that in the middle. */
fun AlertDialog.dressUp() {
    val density = context.resources.displayMetrics.density
    window?.setBackgroundDrawable(InsetDrawable(CrossGlass(density, 26f, CrossGlass.PANEL), (14 * density).toInt()))
    findViewById<TextView>(context.resources.getIdentifier("alertTitle", "id", "android"))?.apply {
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        setTextColor(CrossRemoteDialogs.ACTION)
        setTypeface(typeface, Typeface.BOLD)
        setShadowLayer(6 * density, 0f, 0f, 0x885EB8FF.toInt())
    }
    val titleRow = findViewById<TextView>(context.resources.getIdentifier("alertTitle", "id", "android"))?.parent as? View
    (titleRow?.parent as? LinearLayout)?.let { top ->
        top.addView(CrossRemoteDialogs.divider(context), top.indexOfChild(titleRow) + 1,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, density.toInt().coerceAtLeast(1)).apply {
                setMargins((24 * density).toInt(), (10 * density).toInt(), (24 * density).toInt(), 0)
            })
    }
    findViewById<TextView>(android.R.id.message)?.setTextColor(CrossRemoteDialogs.TEXT)
    listView?.apply {
        divider = ColorDrawable(0x3387B9F0)
        dividerHeight = density.toInt().coerceAtLeast(1)
    }
    val buttons = listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)
        .mapNotNull { getButton(it) }.filter { it.visibility == View.VISIBLE }
    buttons.forEach {
        it.setTextColor(CrossRemoteDialogs.ACTION)
        it.isAllCaps = false
        it.background = CrossRemoteDialogs.outline(context)
        (it.layoutParams as? LinearLayout.LayoutParams)?.let { at ->
            at.setMargins((4 * density).toInt(), 0, (4 * density).toInt(), 0)
            it.layoutParams = at
        }
    }
    val only = buttons.singleOrNull() ?: return
    val bar = only.parent as? LinearLayout ?: return
    // the spacer and the unused buttons would keep it pushed to one side
    for (i in 0 until bar.childCount) bar.getChildAt(i).let { if (it !== only) it.visibility = View.GONE }
    bar.gravity = Gravity.CENTER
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
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF0B1524.toInt(), 0xFF02060C.toInt(), 0xFF081120.toInt()))
        }
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        if (tab >= 0) {
            val bar = bottomBar()
            root.addView(bar)
            hideWhileTyping(root, bar)
        }
        setContentView(root)
        rebuild()
        justBuilt = true
        // back leaves the app from any tab, also with other tabs kept open behind it
        if (isTabScreen && android.os.Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { finishAffinity() }
    }

    private var justBuilt = false

    /** While the keyboard is open the tab bar makes room: it is hidden and comes back with the keyboard closed. */
    private fun hideWhileTyping(root: View, bar: View) {
        val frame = Rect()
        root.viewTreeObserver.addOnGlobalLayoutListener {
            val typing = if (android.os.Build.VERSION.SDK_INT >= 30)
                root.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true
            else {
                root.getWindowVisibleDisplayFrame(frame)
                root.rootView.height - frame.bottom > dp(150)
            }
            val wanted = if (typing) View.GONE else View.VISIBLE
            if (bar.visibility != wanted) bar.visibility = wanted
        }
    }

    /** One of the four screens of the bottom bar. About, Backup and the like show the bar too, but are not. */
    private val isTabScreen get() = this is CrossFilesActivity || this is CrossDevicesActivity ||
        this is CrossRemoteActivity || this is CrossSyncActivity

    /** For onResume: brings a tab that was kept open up to date, but does not build a new one twice. */
    protected fun refreshOnReturn() {
        if (justBuilt) justBuilt = false else rebuild()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isTabScreen) finishAffinity() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    protected fun glass(radius: Int, kind: Int = CrossGlass.KEY, lit: Boolean = false, bordered: Boolean = true) =
        CrossGlass(resources.displayMetrics.density, radius.toFloat(), kind, bordered).also { it.lit = lit }

    /** 0 File transfer, 1 Devices, 2 Remote, 3 Settings; -1 for the plain sub screens. */
    protected open val tab: Int get() = -1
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
            .showGlass()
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
            val tint = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x28FFC6E0, 0x16E89CC0, 0x2CF4B4D2)).apply {
                cornerRadius = dp(24).toFloat()
            }
            background = LayerDrawable(arrayOf(glass(24, CrossGlass.PANEL), tint))
            setPadding(dp(4), dp(2), dp(4), dp(2))
        }
        tabs.forEachIndexed { index, (name, iconRes, target) ->
            val chosen = index == tab
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, dp(5), 0, dp(5))
                isClickable = true
                setOnClickListener {
                    if (!chosen) {
                        startActivity(Intent(this@CrossScreen, target)
                            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                        overridePendingTransition(0, 0)
                    }
                }
            }
            val holder = LinearLayout(this).apply {
                gravity = Gravity.CENTER
                addView(icon(iconRes, if (chosen) CHOSEN else SECONDARY, 22))
            }
            item.addView(holder, LinearLayout.LayoutParams(dp(56), dp(22)))
            item.addView(label(name, 10.5f, if (chosen) CHOSEN else SECONDARY).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                if (chosen) setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(1) })
            bar.addView(item, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
        }
        return bar
    }

    protected fun icon(res: Int, tint: Int = TEXT, size: Int = 24) = ImageView(this).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /** The glass for a card or control; [fill] and [stroke] say what it is used for. */
    protected fun glassDrawable(radius: Int, fill: Int = GLASS, stroke: Int = GLASS_STROKE, bordered: Boolean = true): Drawable = when {
        stroke == WARNING -> GradientDrawable().apply { setColor(fill); cornerRadius = dp(radius).toFloat(); setStroke(dp(1), stroke) }
        fill == INPUT -> glass(radius, CrossGlass.WELL, bordered = bordered)
        stroke == ACCENT || stroke == CHOSEN -> glass(radius, lit = true, bordered = bordered)
        else -> glass(radius, if (radius >= 16) CrossGlass.PANEL else CrossGlass.KEY, bordered = bordered)
    }

    protected fun pill(text: String, textColor: Int, background: Int, size: Float = 12f) = label(text, size, textColor).apply {
        setPadding(dp(10), dp(3), dp(10), dp(3))
        this.background = rounded(background, 12)
    }

    /** Round icon holder as used for devices and settings rows. */
    protected fun iconTile(res: Int, tint: Int = 0xFF6CB8FF.toInt(), size: Int = 44, round: Boolean = true, bordered: Boolean = true) = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        background = glass(if (round) 999 else 14, bordered = bordered)
        addView(icon(res, tint, size / 2))
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /** Gradient button as in the mock ups; [danger] gives the red outlined one. */
    protected fun fancyButton(text: String, iconRes: Int? = null, danger: Boolean = false, quiet: Boolean = false,
                              action: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(14), dp(14), dp(14))
        // quiet: a deep blue that sits well on the screen
        background = if (quiet) CrossGlass(resources.displayMetrics.density, 22f, tone = DEEP_TONE)
            else glass(22, lit = !danger)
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
            .showGlass()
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

    protected fun LinearLayout.addSpaced(view: View, top: Int) =
        addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) })

    protected fun card(title: String? = null, build: LinearLayout.() -> Unit) {
        if (title != null) list.addSpaced(label(title, 14f, ACCENT).apply { setPadding(dp(8), 0, 0, 0) }, 16)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glass(22, CrossGlass.PANEL)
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
            background = glass(24, lit = primary)
            isClickable = true
            setOnClickListener { action() }
        }.also { addSpaced(it, 8) }

    /** A row that opens another screen. */
    protected fun LinearLayout.entry(title: String, summary: String, action: () -> Unit) = addSpaced(LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(10), dp(12), dp(10))
        background = glass(18)
        isClickable = true
        setOnClickListener { action() }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, 17f, TEXT))
            addView(label(summary, 13f, SECONDARY))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(label("›", 26f, SECONDARY))
    }, 6)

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
        background = glass(16, CrossGlass.WELL)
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
        const val BACKGROUND = 0xFF02060C.toInt()
        const val CARD = 0xFF131E2F.toInt()
        const val BUTTON = 0xFF1B2940.toInt()
        const val ACCENT = 0xFF3A82F7.toInt()
        const val TEXT = 0xFFF5F5F7.toInt()
        const val SECONDARY = 0xFFA2A2AB.toInt()
        const val GLASS = 0x99111B33.toInt()
        const val GLASS_STROKE = 0x663A82F7
        private const val INPUT = 0x22000000 // fill of a box that is typed into
        private const val CHOSEN = 0xFF5EB8FF.toInt()
        private val DEEP_TONE = intArrayOf(0xFF1D4683.toInt(), 0xFF15376B.toInt(), 0xFF102C58.toInt())
        private const val WARNING = 0xFFB8860B.toInt()
        const val LAST_TAB = "cross_last_tab"
    }
}
