// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.latin.R
import kotlin.math.roundToInt

/** Builds a shortcut: add controls, drag them into place, try them, then save. */
class CrossShortcutEditorActivity : CrossRemoteScreen() {
    private lateinit var shortcut: CrossShortcut
    private lateinit var board: CrossShortcutBoard
    private lateinit var preview: TextView
    private var iconPicked: ((String) -> Unit)? = null
    private var keyPicked: ((String) -> Unit)? = null
    private var keyBack: (() -> Unit)? = null
    private var pcPicker: CrossCustomApps.Picker? = null
    private val ticks = HashMap<String, BooleanArray>() // the ready-made buttons ticked but not yet added
    override val volumeBoard get() = if (::board.isInitialized) board else null

    override fun body(): View {
        val id = intent.getStringExtra("id")
        shortcut = CrossShortcutStore.load(this).firstOrNull { it.id == id } ?: CrossShortcut()
        board = CrossShortcutBoard(this) { link.command(it) }
        board.editing = true
        board.onTap = ::controlMenu
        board.show(shortcut.controls)
        val placeholder = TextView(this).apply {
            text = "Touchpad"
            gravity = Gravity.CENTER
            setTextColor(Color.GRAY)
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0x5527AAF0)
            }
        }
        return CrossPadSplit(this, board, placeholder, shortcut.pad) { shortcut.pad = it }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fun action(label: String, run: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(0xFF29B6F6.toInt())
            setPadding(dp(7), dp(10), dp(7), dp(10))
            setOnClickListener { run() }
        }.also { header.addView(it) }
        action("Add") { addControl() }
        preview = action("Preview") {
            board.editing = !board.editing
            preview.text = if (board.editing) "Preview" else "Edit"
            if (!board.editing) toast("Preview: the controls now send to the PC")
        }
        action("Save") { save() }
        action("Close") { close() }
    }

    override fun onPause() {
        board.release()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = close()

    override fun leave() = close()

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun refresh() = board.show(shortcut.controls)

    private fun close() {
        val msg = TextView(this).apply {
            text = "Close without saving?"
            textSize = 15.5f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        CrossRemoteDialogs.buildDialog(
            this,
            body = msg,
            positiveText = "Close",
            onPositive = { d -> d.dismiss(); finish() },
            negativeText = "Back"
        )
    }

    private fun save() {
        if (shortcut.controls.isEmpty()) return toast("Add a button first").let { }
        val name = CrossRemoteDialogs.styleInput(this, EditText(this).apply {
            hint = "Shortcut name"
            setSingleLine()
            setText(shortcut.name)
        })
        var icon = shortcut.icon
        val picture = ImageView(this)
        val defaultBtn = CrossRemoteDialogs.cyanButton(this, "Default") {
            icon = ""
            val chosen = CrossControl.decodeIcon(icon)
            if (chosen != null) picture.setImageBitmap(chosen)
            else picture.setImageResource(R.drawable.ic_cross_remote)
        }
        fun showIcon() {
            val chosen = CrossControl.decodeIcon(icon)
            if (chosen != null) picture.setImageBitmap(chosen)
            else picture.setImageResource(R.drawable.ic_cross_remote)
            val hasIcon = icon.isNotEmpty()
            defaultBtn.isEnabled = hasIcon
            defaultBtn.alpha = if (hasIcon) 1f else 0.38f
        }
        showIcon()
        val addIconBtn = CrossRemoteDialogs.cyanButton(this, "Add icon") { pickIcon { icon = it; showIcon() } }
        val iconRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(4))
            addView(TextView(context).apply { text = "Icon"; setTextColor(CrossRemoteDialogs.DIM) }, LinearLayout.LayoutParams(dp(50), WRAP_CONTENT))
            addView(picture, LinearLayout.LayoutParams(dp(42), dp(42)).apply { rightMargin = dp(8) })
            addView(addIconBtn)
            addView(defaultBtn)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(6))
            addView(name)
            addView(iconRow)
        }
        CrossRemoteDialogs.buildDialog(
            this,
            title = "Save this shortcut?",
            body = box,
            positiveText = "Save",
            onPositive = { d ->
                shortcut.name = name.text.toString().trim().ifEmpty { "Shortcut" }.take(30)
                shortcut.icon = icon
                CrossShortcutStore.save(this, shortcut)
                d.dismiss()
                toast("Shortcut saved")
                finish()
            },
            negativeText = "Back",
            onNegative = { d ->
                // what was typed is still there the next time
                shortcut.name = name.text.toString().trim().take(30)
                shortcut.icon = icon
                d.dismiss()
            }
        )
    }

    private fun addControl() {
        val types = listOf("Button" to "button", "Joystick" to "joystick", "D-pad" to "dpad", "Volume" to "volume")
        val groups = CrossShortcutPresets.GROUPS
        CrossRemoteDialogs.showMenu(
            this,
            title = "Add controls",
            items = types.map { it.first } + "Custom app" + groups.map { it.first }
        ) { i ->
            if (i == types.size) return@showMenu addApp()
            if (i > types.size) return@showMenu addPresets(groups[i - types.size - 1])
            val control = CrossControl(types[i].second)
            control.name = if (control.type == "button") "${shortcut.controls.size + 1}" else types[i].first
            when (control.type) {
                "joystick", "dpad" -> { control.w = 45; control.h = 22 }
                "volume" -> { control.w = 75; control.h = 10 }
            }
            if (!freeSpot(control)) return@showMenu toast(NO_SPACE)
            editNew(control) { addControl() }
        }
    }

    private fun editNew(control: CrossControl, back: () -> Unit) = edit(control, back) {
        if (overlaps(it) && !freeSpot(it)) toast(NO_SPACE)
        else {
            shortcut.controls.add(it)
            refresh()
        }
    }

    /** A button that opens PC software or an Android app; name and icon are filled in from the app. */
    private fun addApp() {
        val control = CrossControl("button")
        if (!freeSpot(control)) return toast(NO_SPACE)
        pickApp({ addControl() }) { app ->
            control.name = app.name.take(30)
            control.icon = app.icon
            control.keys = mutableListOf(app.entry)
            editNew(control) { addApp() }
        }
    }

    private fun pickApp(back: () -> Unit, done: (CrossCustomApps.App) -> Unit) {
        CrossRemoteDialogs.showMenu(
            this,
            title = "Open which app?",
            items = listOf("PC software (opens on the PC)", "Android app (opens on this phone)"),
            onBack = back
        ) { i ->
            val again = { pickApp(back, done) }
            if (i == 1) CrossCustomApps.pickPhoneApp(this, again, done)
            else {
                pcPicker = CrossCustomApps.pickPcApp(this, again, done)
                link.command("apps?")
            }
        }
    }

    override fun onApps(json: String) {
        pcPicker?.show(CrossCustomApps.pcApps(json))
    }

    override fun onConnected() {
        if (pcPicker?.waiting == true) link.command("apps?") // asked before the PC had allowed this phone
    }

    /** Adds ready made buttons; several can be ticked at once. */
    private fun addPresets(group: Pair<String, List<CrossShortcutPresets.Preset>>) {
        val (title, presets) = group
        // media keys stand on the left and browser keys on the right; the other lists run row by row
        val columns = if (title.startsWith("Media")) {
            val (browser, media) = presets.indices.partition {
                presets[it].name.startsWith("Browser") || presets[it].name in listOf("Mail", "My computer")
            }
            listOf(media, browser)
        } else presets.indices.partition { it % 2 == 0 }.toList()
        CrossRemoteDialogs.showMultiChoice(this, title, presets.map { it.label }, presets.map { it.icon }, columns,
            ticks.getOrPut(title) { BooleanArray(presets.size) }, { addControl() },
            headings = if (title.startsWith("Media")) listOf("Media keys", "Browser keys") else emptyList(),
            fromLeft = title.startsWith("Default")) { ticked ->
            ticks.remove(title)
            var missed = 0
            presets.filterIndexed { i, _ -> ticked[i] }.forEach { preset ->
                val control = CrossControl("button")
                control.name = preset.name
                control.keys = mutableListOf(preset.keys)
                control.confirm = preset.confirm
                control.h = 9
                if (freeSpot(control)) shortcut.controls.add(control) else missed++
            }
            refresh()
            if (missed > 0) toast("$NO_SPACE ($missed not added)")
        }
    }

    private fun overlaps(c: CrossControl) =
        shortcut.controls.any { c.x < it.x + it.w && it.x < c.x + c.w && c.y < it.y + it.h && it.y < c.y + c.h }

    /** Moves a new control to a place where it covers no other; false when there is none. */
    private fun freeSpot(control: CrossControl): Boolean {
        val (oldX, oldY) = control.x to control.y
        for (y in 0..CrossPadSplit.BOTTOM - control.h) for (x in 0..100 - control.w) {
            control.x = x
            control.y = y
            if (!overlaps(control)) return true
        }
        control.x = oldX
        control.y = oldY
        return false
    }

    private fun controlMenu(control: CrossControl) {
        val items = listOf("Delete", "Edit", "Copy size", "Paste size") +
            // joystick, D-pad and volume are drawn, they have no icon to change
            if (control.type == "button") listOf("Change icon") else emptyList()
        CrossRemoteDialogs.showMenu(this, title = control.name.ifEmpty { control.type }, items = items) { i ->
            when (i) {
                0 -> shortcut.controls.remove(control)
                1 -> edit(control.copy(), { controlMenu(control) }) {
                    val at = shortcut.controls.indexOf(control)
                    if (at >= 0) shortcut.controls[at] = it
                    refresh()
                }
                2 -> {
                    copiedSize = control.w to control.h
                    toast("Size copied")
                }
                3 -> copiedSize?.let { (w, h) ->
                    control.w = w
                    control.h = h.coerceAtMost(CrossPadSplit.BOTTOM)
                    control.x = control.x.coerceAtMost(100 - w)
                    control.y = control.y.coerceAtMost(CrossPadSplit.BOTTOM - control.h)
                } ?: toast("Copy a size first")
                4 -> changeIcon(control)
            }
            refresh()
        }
    }

    private fun changeIcon(control: CrossControl) {
        fun fromGallery() = pickIcon { control.icon = it; refresh() }
        if (control.icon.isEmpty()) return fromGallery()
        CrossRemoteDialogs.showMenu(this, items = listOf("Choose from gallery", "Remove my picture"),
            onBack = { controlMenu(control) }) { i ->
            if (i == 0) fromGallery() else {
                control.icon = ""
                refresh()
            }
        }
    }

    private fun pickIcon(done: (String) -> Unit) {
        iconPicked = done
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
            .addCategory(Intent.CATEGORY_OPENABLE), PICK_ICON)
    }

    /** The settings of one control; [done] gets it when OK is pressed. */
    private fun edit(control: CrossControl, back: () -> Unit, done: (CrossControl) -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(6))
        }
        fun caption(text: String) = TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(CrossRemoteDialogs.DIM)
        }
        fun field(value: String, hintText: String) = CrossRemoteDialogs.styleInput(this, EditText(this).apply {
            setText(value)
            hint = hintText
        })

        box.addView(caption("Name"))
        val name = field(control.name, "Name").apply { setSingleLine() }
        box.addView(name)

        val iconRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(6))
        }
        val picture = ImageView(this)
        lateinit var removeBtn: TextView
        fun showIcon() {
            val bmp = control.bitmap()
            picture.setImageBitmap(bmp)
            val hasIcon = control.icon.isNotEmpty()
            removeBtn.isEnabled = hasIcon
            removeBtn.alpha = if (hasIcon) 1f else 0.38f
        }
        removeBtn = CrossRemoteDialogs.cyanButton(this, "Remove") {
            if (control.icon.isNotEmpty()) {
                control.icon = ""
                showIcon()
            }
        }
        val addIconBtn = CrossRemoteDialogs.cyanButton(this, "+") {
            pickIcon { control.icon = it; showIcon() }
        }
        showIcon()
        iconRow.addView(caption("Icon"), LinearLayout.LayoutParams(dp(56), WRAP_CONTENT))
        iconRow.addView(picture, LinearLayout.LayoutParams(dp(42), dp(42)).apply { rightMargin = dp(8) })
        iconRow.addView(addIconBtn)
        iconRow.addView(removeBtn)
        if (control.type == "button") box.addView(iconRow)

        var script: EditText? = null
        var confirm: Switch? = null
        var mode: Spinner? = null
        var useScript: RadioButton? = null
        val modes = when (control.type) {
            "joystick" -> listOf("Move mouse" to "mouse", "Arrow keys" to "arrows", "W A S D" to "wasd")
            "dpad" -> listOf("Arrow keys" to "arrows", "W A S D" to "wasd")
            "slider" -> listOf("Scroll" to "scroll", "Volume" to "volume")
            else -> emptyList()
        }
        if (modes.isNotEmpty()) {
            box.addView(caption("Does"))
            mode = Spinner(this).apply {
                setPopupBackgroundDrawable(CrossRemoteDialogs.cardBg(context, 14, CrossRemoteDialogs.POP_BG,
                    CrossRemoteDialogs.POP_BORDER, 1f))
                val names = modes.map { it.first }
                // our own colours: the phone's theme paints the chosen entry dark, which cannot be read here
                val list = object : ArrayAdapter<String>(context, android.R.layout.simple_spinner_dropdown_item, names) {
                    private fun painted(view: View, color: Int) = view.also { (it as TextView).setTextColor(color) }
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup) =
                        painted(super.getView(position, convertView, parent), CrossRemoteDialogs.TEXT)
                    override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup) =
                        painted(super.getDropDownView(position, convertView, parent),
                            if (position == selectedItemPosition) CrossRemoteDialogs.ACTION else CrossRemoteDialogs.TEXT)
                }
                adapter = list
                setSelection(modes.indexOfFirst { it.second == control.mode }.coerceAtLeast(0))
            }
            box.addView(mode)
        }
        if (control.type == "button") {
            val strokes = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = CrossRemoteDialogs.cardBg(context, 12, fill = 0xFF0C142A.toInt(), stroke = CrossRemoteDialogs.POP_BORDER, strokeDp = 1f)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            fun showStrokes() {
                strokes.removeAllViews()
                val rows = mutableListOf<View>()
                control.keys.forEachIndexed { i, key ->
                    val wait = CrossControl.waitOf(key)
                    val row = LinearLayout(this).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(4), dp(6), dp(2), dp(6))
                    }
                    val labelText = when {
                        wait != null -> "Wait $wait ms"
                        key.startsWith("power ") -> "Power: ${key.substring(6)}"
                        key.startsWith("fn ") -> "Fn: ${key.substring(3)}"
                        key.startsWith("app ") -> "Open on PC: ${key.substring(4)}"
                        key.startsWith("phone ") -> "Open on phone: ${key.substring(6)}"
                        else -> key
                    }
                    rows.add(row)
                    row.addView(TextView(this).apply {
                        text = "≡"
                        textSize = 20f
                        setTextColor(CrossRemoteDialogs.DIM)
                        setPadding(0, 0, dp(10), 0)
                        contentDescription = "Drag to move"
                        dragToReorder(this, i, rows) { to ->
                            control.keys.add(to, control.keys.removeAt(i))
                            showStrokes()
                        }
                    })
                    row.addView(TextView(this).apply {
                        text = labelText
                        textSize = 15.5f
                        setTextColor(if (wait != null) CrossRemoteDialogs.DIM else Color.WHITE)
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    // Only tapping the red delete icon removes the keystroke
                    row.addView(ImageView(this).apply {
                        setImageResource(R.drawable.ic_cross_trash)
                        setPadding(dp(10), dp(6), dp(6), dp(6))
                        isClickable = true
                        setOnClickListener { control.keys.removeAt(i); showStrokes() }
                    }, LinearLayout.LayoutParams(dp(38), dp(36)))
                    strokes.addView(row)
                    strokes.addView(View(this).apply { setBackgroundColor(CrossRemoteDialogs.POP_LINE) },
                        LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
                }
                strokes.addView(CrossRemoteDialogs.cyanButton(this, "+ Add keystroke") {
                    addStroke(control.keys) { showStrokes() }
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            showStrokes()
            val area = field(control.script, "Text to type, or lines like:\nopen vlc\nwait 500\nkey Ctrl+O").apply {
                minLines = 3
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            }
            script = area
            val keystroke = CrossRemoteDialogs.styleRadio(RadioButton(this).apply {
                text = "Keystroke"
                id = View.generateViewId()
                setPadding(dp(4), 0, dp(18), 0)
            })
            useScript = CrossRemoteDialogs.styleRadio(RadioButton(this).apply {
                text = "Script"
                id = View.generateViewId()
            })
            val choice = RadioGroup(this).apply {
                orientation = RadioGroup.HORIZONTAL
                setPadding(0, dp(6), 0, dp(6))
                addView(keystroke)
                addView(useScript)
                setOnCheckedChangeListener { _, checked ->
                    strokes.visibility = if (checked == keystroke.id) View.VISIBLE else View.GONE
                    area.visibility = if (checked == keystroke.id) View.GONE else View.VISIBLE
                }
            }
            box.addView(choice)
            choice.check(if (control.useScript) useScript!!.id else keystroke.id)
            box.addView(strokes)
            box.addView(area)
        }

        fun slider(label: String, min: Int, value: Int, most: Int = 100): () -> Int {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            val shown = TextView(this).apply { setTextColor(Color.WHITE); gravity = Gravity.END; textSize = 14f }
            val bar = CrossRemoteDialogs.styleSlider(SeekBar(this).apply {
                max = most - min
                progress = value - min
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { shown.text = "${p + min}" }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })
            shown.text = "$value"
            row.addView(caption(label), LinearLayout.LayoutParams(dp(56), WRAP_CONTENT))
            row.addView(bar, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(shown, LinearLayout.LayoutParams(dp(36), WRAP_CONTENT))
            box.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
            return { bar.progress + min }
        }
        val w = slider("Width", 5, control.w)
        val h = slider("Height", 4, control.h, CrossPadSplit.BOTTOM)

        if (control.type == "button") {
            confirm = CrossRemoteDialogs.styleSwitch(Switch(this).apply {
                text = "Need confirmation before send keystroke"
                isChecked = control.confirm
            })
            box.addView(confirm, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        }

        CrossRemoteDialogs.buildDialog(
            this,
            body = ScrollView(this).apply { addView(box) },
            positiveText = "OK",
            onPositive = { dialog ->
                if (control.type == "button") {
                    val empty = if (useScript?.isChecked == true) script?.text.isNullOrBlank()
                        else control.keys.none { CrossControl.waitOf(it) == null }
                    if (empty) {
                        toast("Add a key first")
                        return@buildDialog
                    }
                }
                control.name = name.text.toString().trim().take(30)
                control.useScript = useScript?.isChecked == true
                control.script = script?.text?.toString().orEmpty().take(2000)
                mode?.let { control.mode = modes[it.selectedItemPosition].second }
                control.w = w()
                control.h = h()
                control.x = control.x.coerceAtMost(100 - control.w)
                control.y = control.y.coerceAtMost(CrossPadSplit.BOTTOM - control.h)
                control.confirm = confirm?.isChecked == true
                // a wait only makes sense between two keystrokes
                while (control.keys.firstOrNull()?.let { CrossControl.waitOf(it) } != null) control.keys.removeAt(0)
                while (control.keys.lastOrNull()?.let { CrossControl.waitOf(it) } != null) control.keys.removeAt(control.keys.lastIndex)
                dialog.dismiss()
                done(control)
            },
            negativeText = "Back",
            onNegative = { d -> d.dismiss(); back() }
        )
    }

    /**
     * Makes [handle] drag row [from] of [rows] up or down. The others make room while it moves; [moved] gets
     * the new place when it is let go somewhere else.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun dragToReorder(handle: View, from: Int, rows: List<View>, moved: (Int) -> Unit) {
        var downY = 0f
        var to = from
        handle.setOnTouchListener { _, event ->
            val row = rows[from]
            val pitch = row.height + dp(1) // the line under each row
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    handle.parent.requestDisallowInterceptTouchEvent(true) // the popup must not scroll meanwhile
                    downY = event.rawY
                    to = from
                    row.alpha = 0.7f
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - downY
                    row.translationY = dy
                    to = (from + (dy / maxOf(1, pitch)).roundToInt()).coerceIn(0, rows.lastIndex)
                    rows.forEachIndexed { i, other ->
                        if (i != from) other.translationY = when (i) {
                            in (from + 1)..to -> -pitch.toFloat()
                            in to until from -> pitch.toFloat()
                            else -> 0f
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    rows.forEach { it.translationY = 0f }
                    row.alpha = 1f
                    if (event.actionMasked == MotionEvent.ACTION_UP && to != from) moved(to)
                }
            }
            true
        }
    }

    private fun addStroke(keys: MutableList<String>, changed: () -> Unit) {
        CrossRemoteDialogs.showMenu(
            this,
            title = "Add keystroke",
            items = listOf("Keyboard", "Wait between", "Mouse click", "Open app"),
            onBack = {} // the button's settings are still open underneath
        ) { i ->
            val again = { addStroke(keys, changed) }
            when (i) {
                0 -> pickKey(again) { keys.add(it); changed() }
                1 -> addWait(keys, changed)
                3 -> pickApp(again) { keys.add(it.entry); changed() }
                2 -> {
                    val clicks = CrossRemoteKeys.MOUSE.keys.toList()
                    CrossRemoteDialogs.showMenu(this, title = "Mouse click", items = clicks, onBack = again) { c ->
                        keys.add(clicks[c])
                        changed()
                    }
                }
            }
        }
    }

    /** A wait goes after a keystroke; asks which one when there are several places. */
    private fun addWait(keys: MutableList<String>, changed: () -> Unit) {
        val places = (1..keys.size).filter {
            CrossControl.waitOf(keys[it - 1]) == null && (it == keys.size || CrossControl.waitOf(keys[it]) == null)
        }
        fun at(index: Int) {
            val back = { if (places.size > 1) addWait(keys, changed) else addStroke(keys, changed) }
            askWait(back) { keys.add(index, "wait $it"); changed() }
        }
        when (places.size) {
            0 -> toast("Add a keystroke first")
            1 -> at(places[0])
            else -> CrossRemoteDialogs.showMenu(
                this,
                title = "Wait after which key?",
                items = places.map { "After ${keys[it - 1]} (step $it)" },
                onBack = { addStroke(keys, changed) }
            ) { i -> at(places[i]) }
        }
    }

    private fun askWait(back: () -> Unit, done: (Long) -> Unit) {
        val input = CrossRemoteDialogs.styleInput(this, EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
            setText("500")
        })
        val wrap = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6))
            addView(input, LinearLayout.LayoutParams(dp(90), WRAP_CONTENT))
            addView(TextView(context).apply { text = "ms"; setTextColor(CrossRemoteDialogs.DIM) })
        }
        CrossRemoteDialogs.buildDialog(
            this,
            title = "Wait time",
            body = wrap,
            positiveText = "OK",
            onPositive = { d ->
                input.text.toString().toLongOrNull()?.let { done(it.coerceIn(1, 30_000)) }
                d.dismiss()
            },
            negativeText = "Back",
            onNegative = { d -> d.dismiss(); back() },
            width = dp(200)
        )
    }

    /** The remote keyboard itself, sideways, as a picker: Ctrl/Shift/Alt/Win switch on, the next key completes it. */
    private fun pickKey(back: () -> Unit, done: (String) -> Unit) {
        keyPicked = done
        keyBack = back
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, CrossRemoteKeyboardActivity::class.java)
            .putExtra(CrossRemoteKeyboardActivity.EXTRA_PICK, true), PICK_KEY)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_KEY) {
            val key = data?.getStringExtra(CrossRemoteKeyboardActivity.EXTRA_KEY)
            if (resultCode == RESULT_OK && key != null) keyPicked?.invoke(key)
            else keyBack?.invoke() // left the keyboard without a key: back to "Add keystroke"
            return
        }
        val uri = data?.data
        if (requestCode != PICK_ICON || resultCode != RESULT_OK || uri == null) return
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val options = BitmapFactory.Options().apply {
                inSampleSize = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 256)
            }
            val bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            if (bitmap == null) toast("That is not a picture") else iconPicked?.invoke(CrossControl.encodeIcon(bitmap))
        } catch (e: Exception) {
            toast("Could not read the picture")
        }
    }

    private companion object {
        const val PICK_ICON = 31
        const val PICK_KEY = 32
        const val NO_SPACE = "No space left on this screen"
        var copiedSize: Pair<Int, Int>? = null
    }
}
