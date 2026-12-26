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

/** Builds a shortcut: add controls, drag them into place, try them, then save. */
class CrossShortcutEditorActivity : CrossRemoteScreen() {
    private lateinit var shortcut: CrossShortcut
    private lateinit var board: CrossShortcutBoard
    private lateinit var preview: TextView
    private var iconPicked: ((String) -> Unit)? = null

    override fun body(): View {
        val id = intent.getStringExtra("id")
        shortcut = CrossShortcutStore.load(this).firstOrNull { it.id == id } ?: CrossShortcut()
        board = CrossShortcutBoard(this) { link.command(it) }
        board.editing = true
        board.onLongPress = ::controlMenu
        board.show(shortcut.controls)
        val placeholder = TextView(this).apply {
            text = "Touchpad appears here\nLong press the line above and drag to resize"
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
        AlertDialog.Builder(this)
            .setTitle("Save this shortcut?")
            .setView(name)
            .setPositiveButton("Save") { _, _ ->
                shortcut.name = name.text.toString().trim().ifEmpty { "Shortcut" }.take(30)
                CrossShortcutStore.save(this, shortcut)
                toast("Shortcut saved")
                finish()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addControl() {
        val types = listOf("Button" to "button", "Joystick" to "joystick", "D-pad" to "dpad", "Volume" to "volume")
        AlertDialog.Builder(this)
            .setTitle("Add controls")
            .setItems(types.map { it.first }.toTypedArray()) { _, i ->
                val control = CrossControl(types[i].second)
                control.name = if (control.type == "button") "${shortcut.controls.size + 1}" else types[i].first
                when (control.type) {
                    "joystick", "dpad" -> { control.w = 45; control.h = 26 }
                    "volume" -> { control.w = 75; control.h = 12 }
                }
                freeSpot(control)
                edit(control) {
                    shortcut.controls.add(it)
                    refresh()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Puts a new control where it does not cover the others, if there is room. */
    private fun freeSpot(control: CrossControl) {
        for (y in 1..100 - control.h step 3) for (x in 2..100 - control.w step 4) {
            if (shortcut.controls.none { x < it.x + it.w && it.x < x + control.w && y < it.y + it.h && it.y < y + control.h }) {
                control.x = x
                control.y = y
                return
            }
        }
    }

    private fun controlMenu(control: CrossControl) {
        AlertDialog.Builder(this)
            .setTitle(control.name.ifEmpty { control.type })
            .setItems(arrayOf("Delete", "Edit", "Copy size", "Paste size")) { _, i ->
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
                }
                refresh()
            }
            .show()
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
            setOnClickListener {
                iconPicked = { control.icon = it; showIcon() }
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                    .addCategory(Intent.CATEGORY_OPENABLE), PICK_ICON)
            }
        })
        iconRow.addView(Button(this).apply {
            text = "Remove"
            setOnClickListener { control.icon = ""; showIcon() }
        })
        if (control.type == "button") box.addView(iconRow)

        var script: EditText? = null
        var duration: EditText? = null
        var hold: CheckBox? = null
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
                // a wait only makes sense between two keystrokes
                while (control.keys.firstOrNull()?.let { CrossControl.waitOf(it) } != null) control.keys.removeAt(0)
                while (control.keys.lastOrNull()?.let { CrossControl.waitOf(it) } != null) control.keys.removeAt(control.keys.lastIndex)
                fun row(label: String, color: Int, tap: () -> Unit) = TextView(this).apply {
                    text = label
                    textSize = 16f
                    setTextColor(color)
                    setPadding(0, dp(8), 0, dp(8))
                    setOnClickListener { tap() }
                }.also { strokes.addView(it) }
                control.keys.forEachIndexed { i, key ->
                    val wait = CrossControl.waitOf(key)
                    if (wait != null) row("      ⏱ Wait $wait ms      🗑", Color.LTGRAY) { control.keys.removeAt(i); showStrokes() }
                    else {
                        if (i > 0 && CrossControl.waitOf(control.keys[i - 1]) == null) row("      + Wait here", 0xFF29B6F6.toInt()) {
                            askWait { control.keys.add(i, "wait $it"); showStrokes() }
                        }
                        row("$key      🗑", Color.WHITE) { control.keys.removeAt(i); showStrokes() }
                    }
                }
                strokes.addView(Button(this).apply {
                    text = "+ Keystroke"
                    setOnClickListener { pickKey { control.keys.add(it); showStrokes() } }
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
        val x = slider("X", 0, control.x)
        val y = slider("Y", 0, control.y)
        val w = slider("Width", 5, control.w)
        val h = slider("Height", 4, control.h)

        if (control.type == "button") {
            hold = CheckBox(this).apply { text = "Enable long press to keep down"; isChecked = control.hold }
            box.addView(hold)
            box.addView(caption("Duration (ms)"))
            duration = field(if (control.duration > 0) "${control.duration}" else "", "how long the key stays down").apply {
                inputType = InputType.TYPE_CLASS_NUMBER
            }
            box.addView(duration)
            confirm = CheckBox(this).apply { text = "Need confirmation before send keystroke"; isChecked = control.confirm }
            box.addView(confirm)
        }

        AlertDialog.Builder(this)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("OK") { _, _ ->
                control.name = name.text.toString().trim().take(30)
                control.useScript = useScript?.isChecked == true
                control.script = script?.text?.toString().orEmpty().take(2000)
                mode?.let { control.mode = modes[it.selectedItemPosition].second }
                control.w = w()
                control.h = h()
                control.x = x().coerceAtMost(100 - control.w)
                control.y = y().coerceAtMost(100 - control.h)
                control.hold = hold?.isChecked == true
                control.duration = duration?.text?.toString()?.toIntOrNull()?.coerceIn(0, 60_000) ?: 0
                control.confirm = confirm?.isChecked == true
                done(control)
            }
            .setNegativeButton("Cancel", null)
            .show()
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

    private fun pickKey(done: (String) -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), 0)
        }
        val row = LinearLayout(this)
        val modifiers = listOf("Ctrl", "Shift", "Alt", "Win").map { name ->
            CheckBox(this).apply { text = name }.also { row.addView(it, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) }
        }
        box.addView(row)
        val keys = listOf("(no other key)") + CrossRemoteKeys.NAMED.keys + CrossRemoteKeys.MOUSE.keys
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, keys)
            setSelection(1)
        }
        box.addView(spinner)
        AlertDialog.Builder(this)
            .setTitle("Keystroke")
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                val chosen = keys[spinner.selectedItemPosition]
                val parts = modifiers.filter { it.isChecked }.map { it.text.toString() }
                val combo = when {
                    chosen in CrossRemoteKeys.MOUSE -> chosen
                    spinner.selectedItemPosition == 0 -> parts.joinToString("+")
                    else -> (parts + chosen).joinToString("+")
                }
                if (combo.isNotEmpty()) done(combo)
            }
            .setNegativeButton("Cancel", null)
            .show()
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
        var copiedSize: Pair<Int, Int>? = null
    }
}
