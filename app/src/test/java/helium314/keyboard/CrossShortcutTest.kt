// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import helium314.keyboard.cross.CrossCustomApps
import helium314.keyboard.cross.CrossRemoteKeyboardActivity
import helium314.keyboard.cross.CrossRemoteKeys
import helium314.keyboard.cross.CrossShortcutEditorActivity
import helium314.keyboard.cross.CrossShortcutPresets
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import kotlin.test.Test
import kotlin.test.assertEquals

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

    private fun draw(view: View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2200, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1080, 2200)
        view.draw(Canvas(Bitmap.createBitmap(1080, 2200, Bitmap.Config.ARGB_8888)))
    }

    private fun tap(dialog: AlertDialog, position: Int) {
        val list = dialog.listView
        list.performItemClick(list.adapter.getView(position, null, list), position, position.toLong())
        ShadowLooper.idleMainLooper()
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
        tap(ShadowDialog.getLatestDialog() as AlertDialog, 4)
        tap(ShadowDialog.getLatestDialog() as AlertDialog, 0)
        val picker = ShadowDialog.getLatestDialog() as AlertDialog
        val typed = CrossCustomApps.pcApps("""[{"n":"Calculator","i":"Microsoft.WindowsCalculator_8wekyb3d8bbwe!App"}]""")
        assertEquals("app Microsoft.WindowsCalculator_8wekyb3d8bbwe!App", typed.single().entry)
        input(picker.window!!.decorView)!!.setText("C:\\Tools\\vlc.exe")
        picker.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        ShadowLooper.idleMainLooper()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
        draw(root)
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
            tap(ShadowDialog.getLatestDialog() as AlertDialog, 5 + index)
            val choose = ShadowDialog.getLatestDialog() as AlertDialog
            presets.indices.forEach { tap(choose, it) }
            choose.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            ShadowLooper.idleMainLooper()
            draw(root)
        }
    }
}
