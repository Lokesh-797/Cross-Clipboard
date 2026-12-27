// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.latin.R

/** Builds a shortcut: add controls, drag them into place, try them, then save. */
class CrossShortcutEditorActivity : CrossRemoteScreen() {
    private lateinit var shortcut: CrossShortcut
    private lateinit var board: CrossShortcutBoard
    private lateinit var preview: TextView
    private var iconPicked: ((String) -> Unit)? = null
    private var pcPicker: CrossCustomApps.Picker? = null
    override val volumeBoard get() = if (::board.isInitialized) board else null

    override fun body(): View {
        val id = intent.getStringExtra("id")
        shortcut = CrossShortcutStore.load(this).firstOrNull { it.id == id } ?: CrossShortcut()
        board = CrossShortcutBoard(this) { link.command(it) }
        board.editing = true
        board.onLongPress = ::controlMenu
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

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun refresh() = board.show(shortcut.controls)

    private fun close() {
        AlertDialog.Builder(this)
            .setMessage("Close without saving? Changes are lost.")
            .setPositiveButton("Close") { _, _ -> finish() }
            .setNegativeButton("Keep editing", null)
            .show()
    }

    private fun save() {
        if (shortcut.controls.isEmpty()) return toast("Add a button first").let { }
        val name = EditText(this).apply {
            hint = "Shortcut name"
            setSingleLine()
            setText(shortcut.name)
        }
        var icon = shortcut.icon
        val picture = ImageView(this)
        fun showIcon() {
            val chosen = CrossControl.decodeIcon(icon)
            if (chosen != null) picture.setImageBitmap(chosen)
            else picture.setImageResource(R.drawable.ic_cross_remote)
        }
        showIcon()
        val iconRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply { text = "Icon" }, LinearLayout.LayoutParams(dp(56), WRAP_CONTENT))
            addView(picture, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(Button(context).apply {
                text = "Add icon"
                setOnClickListener { pickIcon { icon = it; showIcon() } }
            })
            addView(Button(context).apply {
                text = "Default"
                setOnClickListener { icon = ""; showIcon() }
            })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(name)
            addView(iconRow)
        }
        AlertDialog.Builder(this)
            .setTitle("Save this shortcut?")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                shortcut.name = name.text.toString().trim().ifEmpty { "Shortcut" }.take(30)
                shortcut.icon = icon
                CrossShortcutStore.save(this, shortcut)
                toast("Shortcut saved")
                finish()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addControl() {
        val types = listOf("Button" to "button", "Joystick" to "joystick", "D-pad" to "dpad", "Volume" to "volume")
        val groups = CrossShortcutPresets.GROUPS
        AlertDialog.Builder(this)
            .setTitle("Add controls")
            .setItems((types.map { it.first } + "Custom app" + groups.map { it.first }).toTypedArray()) { _, i ->
                if (i == types.size) return@setItems addApp()
                if (i > types.size) return@setItems addPresets(groups[i - types.size - 1])
                val control = CrossControl(types[i].second)
                control.name = if (control.type == "button") "${shortcut.controls.size + 1}" else types[i].first
                when (control.type) {
                    "joystick", "dpad" -> { control.w = 45; control.h = 22 }
                    "volume" -> { control.w = 75; control.h = 10 }
                }
                if (!freeSpot(control)) return@setItems toast(NO_SPACE)
                editNew(control)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun editNew(control: CrossControl) = edit(control) {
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
        pickApp { app ->
            control.name = app.name.take(30)
            control.icon = app.icon
            control.keys = mutableListOf(app.entry)
            editNew(control)
        }
    }

    private fun pickApp(done: (CrossCustomApps.App) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Open which app?")
            .setItems(arrayOf("PC software (opens on the PC)", "Android app (opens on this phone)")) { _, i ->
                if (i == 1) CrossCustomApps.pickPhoneApp(this, done)
                else {
                    pcPicker = CrossCustomApps.pickPcApp(this, done)
                    link.command("apps?")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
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
        val ticked = BooleanArray(presets.size)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMultiChoiceItems(presets.map { it.label }.toTypedArray(), ticked) { _, i, on -> ticked[i] = on }
            .setPositiveButton("Add") { _, _ ->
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
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun overlaps(c: CrossControl) =
        shortcut.controls.any { c.x < it.x + it.w && it.x < c.x + c.w && c.y < it.y + it.h && it.y < c.y + c.h }

    /** Moves a new control to a place where it covers no other; false when there is none. */
    private fun freeSpot(control: CrossControl): Boolean {
        val (oldX, oldY) = control.x to control.y
        for (y in 0..100 - control.h) for (x in 0..100 - control.w) {
            control.x = x
            control.y = y
            if (!overlaps(control)) return true
        }
        control.x = oldX
        control.y = oldY
        return false
    }

    private fun controlMenu(control: CrossControl) {
        AlertDialog.Builder(this)
            .setTitle(control.name.ifEmpty { control.type })
            .setItems((listOf("Delete", "Edit", "Copy size", "Paste size") +
                // joystick, D-pad and volume are drawn, they have no icon to change
                if (control.type == "button") listOf("Change icon") else emptyList()).toTypedArray()) { _, i ->
                when (i) {
                    0 -> shortcut.controls.remove(control)
                    1 -> edit(control.copy()) {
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
                        control.h = h
                        control.x = control.x.coerceAtMost(100 - w)
                        control.y = control.y.coerceAtMost(100 - h)
                    } ?: toast("Copy a size first")
                    4 -> changeIcon(control)
                }
                refresh()
            }
            .show()
    }

    private fun changeIcon(control: CrossControl) {
        fun fromGallery() = pickIcon { control.icon = it; refresh() }
        if (control.icon.isEmpty()) return fromGallery()
        AlertDialog.Builder(this)
            .setItems(arrayOf("Choose from gallery", "Remove my picture")) { _, i ->
                if (i == 0) fromGallery() else {
                    control.icon = ""
                    refresh()
                }
            }
            .show()
    }

    private fun pickIcon(done: (String) -> Unit) {
        iconPicked = done
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
            .addCategory(Intent.CATEGORY_OPENABLE), PICK_ICON)
    }

    /** The settings of one control; [done] gets it when OK is pressed. */
    private fun edit(control: CrossControl, done: (CrossControl) -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        fun caption(text: String) = TextView(this).apply { this.text = text; setTextColor(Color.LTGRAY) }
        fun field(value: String, hintText: String) = EditText(this).apply { setText(value); hint = hintText }

        box.addView(caption("Name"))
        val name = field(control.name, "Name").apply { setSingleLine() }
        box.addView(name)

        val iconRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val picture = ImageView(this)
        fun showIcon() = picture.setImageBitmap(control.bitmap())
        showIcon()
        iconRow.addView(caption("Icon"), LinearLayout.LayoutParams(dp(60), WRAP_CONTENT))
        iconRow.addView(picture, LinearLayout.LayoutParams(dp(44), dp(44)))
        iconRow.addView(Button(this).apply {
            text = "+"
            setOnClickListener { pickIcon { control.icon = it; showIcon() } }
        })
        iconRow.addView(Button(this).apply {
            text = "Remove"
            setOnClickListener { control.icon = ""; showIcon() }
        })
        if (control.type == "button") box.addView(iconRow)

        var script: EditText? = null
        var confirm: CheckBox? = null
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
                adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, modes.map { it.first })
                setSelection(modes.indexOfFirst { it.second == control.mode }.coerceAtLeast(0))
            }
            box.addView(mode)
        }
        if (control.type == "button") {
            val strokes = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            fun showStrokes() {
                strokes.removeAllViews()
                control.keys.forEachIndexed { i, key ->
                    val wait = CrossControl.waitOf(key)
                    strokes.addView(TextView(this).apply {
                        text = when {
                            wait != null -> "      ⏱ Wait $wait ms      🗑"
                            key.startsWith("power ") -> "Power: ${key.substring(6)}      🗑"
                            key.startsWith("fn ") -> "Fn: ${key.substring(3)}      🗑"
                            key.startsWith("app ") -> "Open on PC: ${key.substring(4)}      🗑"
                            key.startsWith("phone ") -> "Open on phone: ${key.substring(6)}      🗑"
                            else -> "$key      🗑"
                        }
                        textSize = 16f
                        setTextColor(if (wait != null) Color.LTGRAY else Color.WHITE)
                        setPadding(0, dp(8), 0, dp(8))
                        setOnClickListener { control.keys.removeAt(i); showStrokes() }
                    })
                }
                strokes.addView(Button(this).apply {
                    text = "+ Keystroke"
                    setOnClickListener { addStroke(control.keys) { showStrokes() } }
                })
            }
            showStrokes()
            val area = field(control.script, "Text to type, or lines like:\nopen vlc\nwait 500\nkey Ctrl+O").apply {
                minLines = 3
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            }
            script = area
            val keystroke = RadioButton(this).apply { text = "Keystroke"; id = View.generateViewId() }
            useScript = RadioButton(this).apply { text = "Script"; id = View.generateViewId() }
            val choice = RadioGroup(this).apply {
                orientation = RadioGroup.HORIZONTAL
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

        fun slider(label: String, min: Int, value: Int): () -> Int {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            val shown = TextView(this).apply { setTextColor(Color.WHITE); gravity = Gravity.END }
            val bar = SeekBar(this).apply {
                max = 100 - min
                progress = value - min
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { shown.text = "${p + min}" }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            shown.text = "$value"
            row.addView(caption(label), LinearLayout.LayoutParams(dp(56), WRAP_CONTENT))
            row.addView(bar, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(shown, LinearLayout.LayoutParams(dp(36), WRAP_CONTENT))
            box.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
            return { bar.progress + min }
        }
        val w = slider("Width", 5, control.w)
        val h = slider("Height", 4, control.h)

        if (control.type == "button") {
            confirm = CheckBox(this).apply { text = "Need confirmation before send keystroke"; isChecked = control.confirm }
            box.addView(confirm)
        }

        val dialog = AlertDialog.Builder(this)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (control.type == "button") {
                    val empty = if (useScript?.isChecked == true) script?.text.isNullOrBlank()
                        else control.keys.none { CrossControl.waitOf(it) == null }
                    if (empty) return@setOnClickListener toast("Add a key first")
                }
                control.name = name.text.toString().trim().take(30)
                control.useScript = useScript?.isChecked == true
                control.script = script?.text?.toString().orEmpty().take(2000)
                mode?.let { control.mode = modes[it.selectedItemPosition].second }
                control.w = w()
                control.h = h()
                control.x = control.x.coerceAtMost(100 - control.w)
                control.y = control.y.coerceAtMost(100 - control.h)
                control.confirm = confirm?.isChecked == true
                // a wait only makes sense between two keystrokes
                while (control.keys.firstOrNull()?.let { CrossControl.waitOf(it) } != null) control.keys.removeAt(0)
                while (control.keys.lastOrNull()?.let { CrossControl.waitOf(it) } != null) control.keys.removeAt(control.keys.lastIndex)
                dialog.dismiss()
                done(control)
        }
    }

    private fun addStroke(keys: MutableList<String>, changed: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Add keystroke")
            .setItems(arrayOf("Keyboard", "Wait between", "Mouse click", "Open app")) { _, i ->
                when (i) {
                    0 -> pickKey { keys.add(it); changed() }
                    1 -> addWait(keys, changed)
                    3 -> pickApp { keys.add(it.entry); changed() }
                    2 -> {
                        val clicks = CrossRemoteKeys.MOUSE.keys.toTypedArray()
                        AlertDialog.Builder(this).setItems(clicks) { _, c -> keys.add(clicks[c]); changed() }.show()
                    }
                }
            }
            .show()
    }

    /** A wait goes after a keystroke; asks which one when there are several places. */
    private fun addWait(keys: MutableList<String>, changed: () -> Unit) {
        val places = (1..keys.size).filter {
            CrossControl.waitOf(keys[it - 1]) == null && (it == keys.size || CrossControl.waitOf(keys[it]) == null)
        }
        fun at(index: Int) = askWait { keys.add(index, "wait $it"); changed() }
        when (places.size) {
            0 -> toast("Add a keystroke first")
            1 -> at(places[0])
            else -> AlertDialog.Builder(this)
                .setTitle("Wait after which key?")
                .setItems(places.map { "After ${keys[it - 1]} (step $it)" }.toTypedArray()) { _, i -> at(places[i]) }
                .show()
        }
    }

    private fun askWait(done: (Long) -> Unit) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "milliseconds (1000 = 1 second)"
            setText("500")
        }
        AlertDialog.Builder(this)
            .setTitle("Wait time")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                input.text.toString().toLongOrNull()?.let { done(it.coerceIn(1, 30_000)) }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** The remote keyboard as a picker: Ctrl/Shift/Alt/Win switch on, the next key completes the keystroke. */
    private fun pickKey(done: (String) -> Unit) {
        var dialog: AlertDialog? = null
        val keyboard = CrossRemoteKeyboardActivity.PcKeyboardView(this, {}) {
            dialog?.dismiss()
            done(it)
        }
        val box = LinearLayout(this).apply {
            setBackgroundColor(BACKGROUND)
            addView(keyboard, LinearLayout.LayoutParams(MATCH_PARENT, resources.displayMetrics.heightPixels * 55 / 100))
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("Tap a key (Ctrl/Shift/Alt/Win first)")
            .setView(box)
            .setPositiveButton("Only Ctrl/Shift/Alt/Win") { _, _ ->
                val combo = keyboard.modifierNames().joinToString("+")
                if (combo.isEmpty()) toast("No key chosen") else done(combo)
            }
            .setNegativeButton("Cancel", null)
            .show()
        dialog?.window?.setLayout(MATCH_PARENT, WRAP_CONTENT)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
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
        const val NO_SPACE = "No space left on this screen"
        var copiedSize: Pair<Int, Int>? = null
    }
}
