// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.Layout
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.cross.CrossCustomApps
import helium314.keyboard.cross.CrossRemoteKeyboardActivity
import helium314.keyboard.cross.CrossRemoteKeys
import helium314.keyboard.cross.CrossShortcutEditorActivity
import helium314.keyboard.cross.CrossShortcutPresets
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CrossShortcutTest {
    private fun find(view: View, text: String): TextView? = when {
        view is TextView && view.text.toString() == text -> view
        view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it), text) }
        else -> null
    }

    private fun input(view: View): EditText? = when (view) {
        is EditText -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { input(view.getChildAt(it)) }
        else -> null
    }

    private fun findScroll(view: View): ScrollView? = when (view) {
        is ScrollView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findScroll(view.getChildAt(it)) }
        else -> null
    }

    private fun draw(view: View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2200, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1080, 2200)
        view.draw(Canvas(Bitmap.createBitmap(1080, 2200, Bitmap.Config.ARGB_8888)))
    }

    private fun tap(dialog: Dialog, position: Int) {
        val list = findScroll(dialog.window!!.decorView)!!.getChildAt(0) as LinearLayout
        val items = (0 until list.childCount).map { list.getChildAt(it) }.filterIsInstance<TextView>()
        items[position].performClick()
        ShadowLooper.idleMainLooper()
    }

    private fun check(dialog: Dialog, position: Int) {
        findScroll(dialog.window!!.decorView)!!.findViewWithTag<View>(position).performClick()
        ShadowLooper.idleMainLooper()
    }

    private fun clickButton(dialog: Dialog, label: String) {
        find(dialog.window!!.decorView, label)!!.performClick()
        ShadowLooper.idleMainLooper()
    }

    /** Draws a window the size of a phone screen and keeps the picture (build/screens, uploaded by CI). */
    private fun picture(view: View, name: String, width: Int, height: Int, mode: Int = View.MeasureSpec.EXACTLY) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, mode))
        view.layout(0, 0, width, view.measuredHeight)
        val bitmap = Bitmap.createBitmap(width, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File("build/screens").mkdirs()
        File("build/screens/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-xhdpi")
    fun keyboardAndClipboardPictures() {
        val activity = Robolectric.buildActivity(CrossRemoteKeyboardActivity::class.java).setup().get()
        ShadowLooper.idleMainLooper()
        picture(activity.window.decorView, "keyboard", 1600, 720)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-xhdpi")
    fun popupPictures() {
        val activity = Robolectric.buildActivity(CrossShortcutEditorActivity::class.java).setup().get()
        val root = activity.window.decorView
        draw(root)
        fun popup(name: String) {
            val window = ShadowDialog.getLatestDialog().window!!
            picture(window.decorView, name, window.attributes.width, 1560, View.MeasureSpec.AT_MOST)
        }
        find(root, "Add")!!.performClick()
        ShadowLooper.idleMainLooper()
        popup("add-controls")
        tap(ShadowDialog.getLatestDialog(), 0)
        popup("edit-button")
        ShadowDialog.getLatestDialog().dismiss()
        CrossShortcutPresets.GROUPS.indices.forEach {
            find(root, "Add")!!.performClick()
            ShadowLooper.idleMainLooper()
            tap(ShadowDialog.getLatestDialog(), 5 + it)
            check(ShadowDialog.getLatestDialog(), 0)
            popup("ready-made-$it")
            ShadowDialog.getLatestDialog().dismiss()
        }
    }

    @Test
    fun holdingBackspaceKeepsDeleting() {
        val activity = Robolectric.buildActivity(CrossRemoteKeyboardActivity::class.java).setup().get()
        val sent = mutableListOf<String>()
        val keyboard = CrossRemoteKeyboardActivity.PcKeyboardView(activity, { sent.add(it) })
        activity.setContentView(keyboard)
        keyboard.measure(View.MeasureSpec.makeMeasureSpec(2200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY))
        keyboard.layout(0, 0, 2200, 1000)
        fun touch(action: Int) = MotionEvent.obtain(0, 0, action, 2200 * 0.874f, 1000 * 0.22f, 0).let {
            keyboard.dispatchTouchEvent(it)
            it.recycle()
        }
        touch(MotionEvent.ACTION_DOWN)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        touch(MotionEvent.ACTION_UP)
        val presses = sent.count { it == "kd 8" }
        assertTrue(presses > 5, "held for a second: $sent")
        assertEquals(presses, sent.count { it == "ku 8" })
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals(presses, sent.count { it == "kd 8" }, "stops when lifted")
    }

    /** "+ Add keystroke" opens the remote keyboard sideways; a tapped key comes back as the result. */
    @Test
    @Config(qualifiers = "w800dp-h360dp-land-xhdpi")
    fun keyboardPicksAKeystroke() {
        val intent = Intent(ApplicationProvider.getApplicationContext(), CrossRemoteKeyboardActivity::class.java)
            .putExtra(CrossRemoteKeyboardActivity.EXTRA_PICK, true)
        val activity = Robolectric.buildActivity(CrossRemoteKeyboardActivity::class.java, intent).setup().get()
        picture(activity.window.decorView, "key-picker", 1600, 720)
        fun keyboard(view: View): CrossRemoteKeyboardActivity.PcKeyboardView? = when (view) {
            is CrossRemoteKeyboardActivity.PcKeyboardView -> view
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { keyboard(view.getChildAt(it)) }
            else -> null
        }
        val keys = keyboard(activity.window.decorView)!!
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(0, 0, action, keys.width * 0.155f, keys.height * 0.565f, 0)
            keys.dispatchTouchEvent(event)
            event.recycle()
        }
        assertEquals("A", shadowOf(activity).resultIntent.getStringExtra(CrossRemoteKeyboardActivity.EXTRA_KEY))
        assertTrue(activity.isFinishing)
    }

    @Test
    fun combinationsKeepEveryKey() {
        assertEquals(listOf("kd 91", "kd 16", "kd 83"), CrossRemoteKeys.commands("Win+Shift+S").first)
        CrossShortcutPresets.GROUPS.flatMap { it.second }.filterNot { CrossRemoteKeys.isPcCommand(it.keys) }.forEach {
            assertEquals(it.keys.split('+').size, CrossRemoteKeys.commands(it.keys).first.size, it.keys)
        }
    }

    @Test
    fun keyboardIsDrawnInLandscape() {
        val view = Robolectric.buildActivity(CrossRemoteKeyboardActivity::class.java).setup().get().window.decorView
        view.measure(View.MeasureSpec.makeMeasureSpec(2200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 2200, 1080)
        val canvas = Canvas(Bitmap.createBitmap(2200, 1080, Bitmap.Config.ARGB_8888))
        view.draw(canvas)
        // press keys all over the keyboard, so their raised previews are drawn too
        for (x in 50 until 2200 step 150) for (y in 150 until 1080 step 150) {
            for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(0, 0, action, x.toFloat(), y.toFloat(), 0)
                view.dispatchTouchEvent(event)
                view.draw(canvas)
                event.recycle()
            }
        }
    }

    /** "Add controls" → "Custom app" → PC software, typed by hand, through to the finished button. */
    @Test
    fun customPcAppBecomesAButton() {
        val activity = Robolectric.buildActivity(CrossShortcutEditorActivity::class.java).setup().get()
        val root = activity.window.decorView
        draw(root)
        find(root, "Add")!!.performClick()
        ShadowLooper.idleMainLooper()
        tap(ShadowDialog.getLatestDialog(), 4)
        tap(ShadowDialog.getLatestDialog(), 0)
        val picker = ShadowDialog.getLatestDialog()
        val typed = CrossCustomApps.pcApps("""[{"n":"Calculator","i":"Microsoft.WindowsCalculator_8wekyb3d8bbwe!App"}]""")
        assertEquals("app Microsoft.WindowsCalculator_8wekyb3d8bbwe!App", typed.single().entry)
        input(picker.window!!.decorView)!!.setText("C:\\Tools\\vlc.exe")
        clickButton(picker, "Use typed")
        clickButton(ShadowDialog.getLatestDialog(), "OK")
        draw(root)
    }

    /** Power, media and default buttons are listed well in from the left of their cells. */
    @Test
    @Config(qualifiers = "w400dp-h850dp-xhdpi")
    fun presetEntriesAreIndented() {
        CrossShortcutPresets.GROUPS.forEachIndexed { index, (title, presets) ->
            val activity = Robolectric.buildActivity(CrossShortcutEditorActivity::class.java).setup().get()
            val root = activity.window.decorView
            draw(root)
            find(root, "Add")!!.performClick()
            ShadowLooper.idleMainLooper()
            tap(ShadowDialog.getLatestDialog(), 5 + index)
            val window = ShadowDialog.getLatestDialog().window!!
            picture(window.decorView, "indent-$index", window.attributes.width, 1700, View.MeasureSpec.AT_MOST)
            val indent = (if (title.startsWith("Default")) 54 else 42) * activity.resources.displayMetrics.density
            presets.indices.forEach {
                val cell = window.decorView.findViewWithTag<TextView>(it)
                assertEquals(indent.toInt(), cell.paddingLeft, "$title: ${presets[it].label}")
                assertEquals(0f, cell.layout.getLineLeft(0), "$title starts at the left: ${presets[it].label}")
                val lines = 1 + presets[it].label.split("  (").size - 1
                assertEquals(lines, cell.lineCount, "$title: ${presets[it].label} is not wrapped")
            }
            // no wider than needed, with Back and Add the same distance from the card's two edges
            val widest = presets.indices.maxOf {
                val cell = window.decorView.findViewWithTag<TextView>(it)
                Layout.getDesiredWidth(cell.text, cell.paint).toInt() + cell.paddingLeft + cell.paddingRight
            }
            val width = window.attributes.width
            assertTrue(width <= 2 * widest + 24 * activity.resources.displayMetrics.density, "$title: $width for $widest")
            fun middle(label: String): Int {
                var view: View = find(window.decorView, label)!!
                var x = view.width / 2
                while (view !== window.decorView) {
                    x += view.left
                    view = view.parent as View
                }
                return x
            }
            assertTrue(middle("Back") < width / 2, "$title: Back at ${middle("Back")} of $width")
            assertTrue(middle("Add") > width / 2, "$title: Add at ${middle("Add")} of $width")
            val back = find(window.decorView, "Back")!!
            val add = find(window.decorView, "Add")!!
            val left = middle("Back") - back.width / 2
            val right = width - (middle("Add") - add.width / 2 + add.width)
            assertTrue(kotlin.math.abs(left - right) <= 2, "$title: $left left of Back, $right right of Add")
        }
    }

    /** Every group under "Add controls", with everything ticked, through the real editor screen. */
    @Test
    fun readyMadeButtonsAreAddedAndDrawn() {
        CrossShortcutPresets.GROUPS.forEachIndexed { index, (_, presets) ->
            val activity = Robolectric.buildActivity(CrossShortcutEditorActivity::class.java).setup().get()
            val root = activity.window.decorView
            draw(root)
            find(root, "Add")!!.performClick()
            ShadowLooper.idleMainLooper()
            tap(ShadowDialog.getLatestDialog(), 5 + index)
            val choose = ShadowDialog.getLatestDialog()
            clickButton(choose, "Add")
            assertTrue(choose.isShowing, "nothing chosen yet, so the popup stays")
            presets.indices.forEach { check(choose, it) }
            clickButton(choose, "Add")
            draw(root)
        }
    }

    @Test fun bankModeKeyboardList() {
        val mode = helium314.keyboard.cross.CrossBankMode
        val all = "com.a/.Ime;11;22:com.b/.Ime:com.a/.Other"
        assertEquals("com.b/.Ime", mode.without(all, listOf("com.a/.Ime", "com.a/.Other")))
        assertEquals("com.b/.Ime:com.a/.Ime;11;22", mode.with("com.b/.Ime", "com.a/.Ime;11;22"))
        assertEquals("com.b/.Ime:com.a/.Ime;11", mode.with("com.a/.Ime:com.b/.Ime", "com.a/.Ime;11"))
    }
}
