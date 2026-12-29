// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.Intent
import android.graphics.Color
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.edit
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/** Tools Touchpad screen with a 5x2 quick-shortcut slot grid above the touchpad. */
class CrossTouchpadActivity : CrossRemoteScreen() {
    private var touchpad: CrossTouchpadView? = null
    private lateinit var slotGrid: LinearLayout
    private val slots = arrayOfNulls<CrossControl>(SLOT_COUNT)
    private val ticks = mutableMapOf<String, BooleanArray>()
    private val runner = Executors.newSingleThreadExecutor()
    private var pcPicker: CrossCustomApps.Picker? = null
    private var keyPicked: ((String) -> Unit)? = null
    private var keyBack: (() -> Unit)? = null

    override val toolName get() = "Touchpad"

    override fun body(): View {
        loadSlots()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        slotGrid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(6))
        }
        renderSlots()
        root.addView(slotGrid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val pad = CrossTouchpadView(this) { link.command(it) }.also { touchpad = it }
        root.addView(pad, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        return root
    }

    override fun onPause() {
        touchpad?.release()
        super.onPause()
    }

    override fun onDestroy() {
        runner.shutdownNow()
        super.onDestroy()
    }

    override fun onApps(json: String) {
        pcPicker?.show(CrossCustomApps.pcApps(json))
    }

    override fun onConnected() {
        if (pcPicker?.waiting == true) link.command("apps?")
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun loadSlots() {
        for (i in 0 until SLOT_COUNT) slots[i] = null
        try {
            val arr = JSONArray(prefs().getString(PREF_SLOTS, "[]") ?: "[]")
            for (i in 0 until minOf(SLOT_COUNT, arr.length())) {
                if (!arr.isNull(i)) slots[i] = CrossControl.from(arr.getJSONObject(i))
            }
        } catch (_: Exception) { }
    }

    private fun saveSlots() {
        val arr = JSONArray()
        for (i in 0 until SLOT_COUNT) {
            arr.put(slots[i]?.toJson() ?: JSONObject.NULL)
        }
        prefs().edit { putString(PREF_SLOTS, arr.toString()) }
    }

    private fun presetIcon(control: CrossControl): Int? {
        val key = control.keys.firstOrNull() ?: return null
        return CrossShortcutPresets.GROUPS.asSequence()
            .flatMap { it.second.asSequence() }
            .firstOrNull { it.keys == key }?.icon
    }

    private fun renderSlots() {
        slotGrid.removeAllViews()
        for (row in 0 until ROWS) {
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, if (row == 0) 0 else dp(4), 0, 0)
            }
            for (col in 0 until COLS) {
                val index = row * COLS + col
                val control = slots[index]
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = CrossRemoteDialogs.glass(context, 14, CrossGlass.KEY, bordered = false)
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        if (control == null) openAddControls(index)
                        else runOrConfirm(control)
                    }
                    setOnLongClickListener {
                        if (control == null) false
                        else {
                            showSlotMenu(index, control)
                            true
                        }
                    }
                }
                if (control == null) {
                    tile.addView(ImageView(this).apply {
                        setImageResource(R.drawable.ic_cross_add)
                        setColorFilter(0xCCFFFFFF.toInt())
                    }, LinearLayout.LayoutParams(dp(22), dp(22)))
                } else {
                    val bmp = control.bitmap()
                    val res = presetIcon(control)
                    if (bmp != null) {
                        tile.addView(ImageView(this).apply { setImageBitmap(bmp) }, LinearLayout.LayoutParams(dp(22), dp(22)))
                    } else if (res != null) {
                        tile.addView(ImageView(this).apply {
                            setImageResource(res)
                            setColorFilter(Color.WHITE)
                        }, LinearLayout.LayoutParams(dp(20), dp(20)))
                    }
                    val caption = control.name.ifEmpty { control.keys.firstOrNull().orEmpty().ifEmpty { "Key" } }
                    tile.addView(TextView(this).apply {
                        text = caption
                        textSize = 10f
                        setTextColor(Color.WHITE)
                        gravity = Gravity.CENTER
                        maxLines = if (bmp != null || res != null) 1 else 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, if (bmp != null || res != null) dp(2) else 0, 0, 0)
                    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
                line.addView(tile, LinearLayout.LayoutParams(0, dp(54), 1f).apply {
                    leftMargin = if (col == 0) 0 else dp(2)
                    rightMargin = if (col == COLS - 1) 0 else dp(2)
                })
            }
            slotGrid.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun showSlotMenu(index: Int, control: CrossControl) {
        CrossRemoteDialogs.showMenu(
            this,
            title = control.name.ifEmpty { "Shortcut" },
            items = listOf("Replace", "Remove")
        ) { pick ->
            if (pick == 0) openAddControls(index)
            else {
                slots[index] = null
                saveSlots()
                renderSlots()
            }
        }
    }

    private fun openAddControls(targetIndex: Int) {
        val groups = CrossShortcutPresets.GROUPS
        CrossRemoteDialogs.showMenu(
            this,
            title = "Add controls",
            items = listOf("Button", "Custom app") + groups.map { it.first }
        ) { i ->
            when {
                i == 0 -> editButton(targetIndex, CrossControl("button").apply {
                    name = "Key ${targetIndex + 1}"
                }) { openAddControls(targetIndex) }
                i == 1 -> pickApp(targetIndex, { openAddControls(targetIndex) }) { app ->
                    val control = CrossControl("button").apply {
                        name = app.name.take(30)
                        icon = app.icon
                        keys = mutableListOf(app.entry)
                    }
                    setSlot(targetIndex, control)
                }
                else -> addPresets(targetIndex, groups[i - 2])
            }
        }
    }

    private fun setSlot(index: Int, control: CrossControl) {
        slots[index] = control
        saveSlots()
        renderSlots()
    }

    private fun pickApp(targetIndex: Int, back: () -> Unit, done: (CrossCustomApps.App) -> Unit) {
        CrossRemoteDialogs.showMenu(
            this,
            title = "Open which app?",
            items = listOf("PC software (opens on the PC)", "Android app (opens on this phone)"),
            onBack = back
        ) { i ->
            val again = { pickApp(targetIndex, back, done) }
            if (i == 1) CrossCustomApps.pickPhoneApp(this, again, done)
            else {
                pcPicker = CrossCustomApps.pickPcApp(this, again, done)
                link.command("apps?")
            }
        }
    }

    private fun addPresets(startIndex: Int, group: Pair<String, List<CrossShortcutPresets.Preset>>) {
        val (title, presets) = group
        val columns = if (title.startsWith("Media")) {
            val (browser, media) = presets.indices.partition {
                presets[it].name.startsWith("Browser") || presets[it].name in listOf("Mail", "My computer")
            }
            listOf(media, browser)
        } else presets.indices.partition { it % 2 == 0 }.toList()
        CrossRemoteDialogs.showMultiChoice(
            this,
            title,
            presets.map { it.label },
            presets.map { it.icon },
            columns,
            ticks.getOrPut(title) { BooleanArray(presets.size) },
            { openAddControls(startIndex) },
            headings = if (title.startsWith("Media")) listOf("Media keys", "Browser keys") else emptyList(),
            fromLeft = title.startsWith("Default")
        ) { ticked ->
            ticks.remove(title)
            val chosen = presets.filterIndexed { i, _ -> ticked[i] }
            val order = (listOf(startIndex) + (0 until SLOT_COUNT).filter { it != startIndex && slots[it] == null })
            var missed = 0
            chosen.forEachIndexed { idx, preset ->
                if (idx >= order.size) {
                    missed++
                    return@forEachIndexed
                }
                slots[order[idx]] = CrossControl("button").apply {
                    name = preset.name
                    keys = mutableListOf(preset.keys)
                    confirm = preset.confirm
                }
            }
            saveSlots()
            renderSlots()
            if (missed > 0) toast("No empty slot ($missed not added)")
        }
    }

    private fun editButton(targetIndex: Int, control: CrossControl, back: () -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(10))
        }
        val name = CrossRemoteDialogs.styleInput(this, EditText(this).apply {
            setText(control.name)
            hint = "Name"
            setSingleLine()
        })
        box.addView(TextView(this).apply { text = "Name"; textSize = 13f; setTextColor(CrossRemoteDialogs.DIM) })
        box.addView(name)

        val strokes = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(4))
        }
        fun showStrokes() {
            strokes.removeAllViews()
            control.keys.forEachIndexed { i, key ->
                val row = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4), dp(4), dp(2), dp(4))
                }
                row.addView(TextView(this).apply {
                    text = CrossControl.waitOf(key)?.let { "Wait $it ms" } ?: key
                    textSize = 14f
                    setTextColor(Color.WHITE)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                row.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_cross_trash)
                    setPadding(dp(8), dp(4), dp(4), dp(4))
                    isClickable = true
                    setOnClickListener { control.keys.removeAt(i); showStrokes() }
                }, LinearLayout.LayoutParams(dp(34), dp(32)))
                strokes.addView(row)
            }
            strokes.addView(CrossRemoteDialogs.cyanButton(this, "+ Add keystroke") {
                addStroke(targetIndex, control.keys) { showStrokes() }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        showStrokes()
        box.addView(strokes)

        val confirm = CheckBox(this).apply {
            text = "Ask before sending"
            setTextColor(CrossRemoteDialogs.TEXT)
            isChecked = control.confirm
        }
        box.addView(confirm, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })

        CrossRemoteDialogs.buildDialog(
            this,
            title = "Button",
            body = ScrollView(this).apply { addView(box) },
            positiveText = "OK",
            onPositive = { d ->
                if (control.keys.none { CrossControl.waitOf(it) == null }) {
                    toast("Add a key first")
                    return@buildDialog
                }
                control.name = name.text.toString().trim().take(30)
                control.confirm = confirm.isChecked
                d.dismiss()
                setSlot(targetIndex, control)
            },
            negativeText = "Back",
            onNegative = { d -> d.dismiss(); back() }
        )
    }

    private fun addStroke(targetIndex: Int, keys: MutableList<String>, changed: () -> Unit) {
        CrossRemoteDialogs.showMenu(
            this,
            title = "Add keystroke",
            items = listOf("Keyboard", "Wait between", "Mouse click", "Open app"),
            onBack = {}
        ) { i ->
            val again = { addStroke(targetIndex, keys, changed) }
            when (i) {
                0 -> pickKey(again) { keys.add(it); changed() }
                1 -> askWait { keys.add("wait $it"); changed() }
                2 -> {
                    val clicks = CrossRemoteKeys.MOUSE.keys.toList()
                    CrossRemoteDialogs.showMenu(this, title = "Mouse click", items = clicks, onBack = again) { c ->
                        keys.add(clicks[c]); changed()
                    }
                }
                3 -> pickApp(targetIndex, again) { keys.add(it.entry); changed() }
            }
        }
    }

    private fun askWait(done: (Long) -> Unit) {
        val input = CrossRemoteDialogs.styleInput(this, EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "milliseconds (1000 = 1 second)"
            setText("500")
        })
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(14))
            addView(input)
        }
        CrossRemoteDialogs.buildDialog(
            this,
            title = "Wait time",
            body = wrap,
            positiveText = "OK",
            onPositive = { d ->
                val ms = input.text.toString().toLongOrNull()?.coerceIn(0, 30_000) ?: 500L
                d.dismiss()
                done(ms)
            },
            negativeText = "Back"
        )
    }

    private fun pickKey(back: () -> Unit, done: (String) -> Unit) {
        keyPicked = done
        keyBack = back
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(this, CrossRemoteKeyboardActivity::class.java).putExtra(CrossRemoteKeyboardActivity.EXTRA_PICK, true),
            PICK_KEY
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_KEY) {
            val key = data?.getStringExtra(CrossRemoteKeyboardActivity.EXTRA_KEY)
            if (resultCode == RESULT_OK && key != null) keyPicked?.invoke(key)
            else keyBack?.invoke()
        }
    }

    private fun runOrConfirm(control: CrossControl) {
        if (!control.confirm) return runControl(control)
        val msg = TextView(this).apply {
            text = "Run \"${control.name.ifEmpty { "shortcut" }}\"?"
            textSize = 15.5f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(22), dp(20), dp(22))
        }
        CrossRemoteDialogs.buildDialog(
            this,
            body = msg,
            positiveText = "OK",
            onPositive = { d -> d.dismiss(); runControl(control) },
            negativeText = "Back"
        )
    }

    private fun runControl(control: CrossControl) {
        val steps = control.keys.toList()
        if (steps.isEmpty()) return
        runner.execute {
            steps.forEach { step ->
                val wait = CrossControl.waitOf(step)
                if (wait != null) {
                    try { Thread.sleep(wait) } catch (_: InterruptedException) { return@execute }
                    return@forEach
                }
                when {
                    step.startsWith("phone ") -> runOnUiThread { CrossCustomApps.openOnPhone(this, step.substring(6)) }
                    CrossRemoteKeys.isPcCommand(step) -> link.command(step)
                    else -> {
                        val (down, up) = CrossRemoteKeys.commands(step)
                        down.forEach { link.command(it) }
                        up.forEach { link.command(it) }
                    }
                }
            }
        }
    }

    private companion object {
        const val PREF_SLOTS = "cross_touchpad_slots"
        const val COLS = 5
        const val ROWS = 2
        const val SLOT_COUNT = COLS * ROWS
        const val PICK_KEY = 2001
    }
}
