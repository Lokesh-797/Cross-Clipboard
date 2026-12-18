// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import android.content.Intent
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import helium314.keyboard.cross.CrossEditorActivity
import helium314.keyboard.cross.CrossPrefs
import helium314.keyboard.cross.CrossSyncActivity
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.KeyboardState
import helium314.keyboard.keyboard.internal.UniqueKeysCache
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.SubtypeUtilsAdditional
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.lang.reflect.Proxy
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class CrossKeyboardTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    private fun keyboard(element: KeyboardElement, useSettings: Boolean = false): Keyboard {
        val subtype = SubtypeUtilsAdditional.createEmojiCapableAdditionalSubtype(Locale.ENGLISH, "qwerty", true)
        val layoutParams = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any) = KeyboardLayoutSet.Params::class.java.getDeclaredField(name)
            .apply { isAccessible = true }.set(layoutParams, value)
        set("editorInfo", EditorInfo())
        set("subtype", RichInputMethodSubtype.get(subtype))
        set("keyboardWidth", 1000)
        set("keyboardHeight", 600)
        if (useSettings) set("settingsValues", Settings.getValues())
        val builder = KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(element, layoutParams))
        return builder.build()
    }

    private fun labels(element: KeyboardElement) = keyboard(element).sortedKeys.mapNotNull { it.label }
    private fun codes(element: KeyboardElement) = keyboard(element).sortedKeys.map { it.code }

    @Test fun symbolPagesAndBottomRow() {
        latinIME.prefs().edit { putInt(CrossPrefs.PAGE_COUNT, 4) }
        CrossPrefs.load(latinIME)
        CrossPrefs.shiftedPage = 0
        assertTrue("1/4" in labels(KeyboardElement.SYMBOLS))
        for ((sub, expected) in listOf("±", "→", "₹").withIndex()) {
            CrossPrefs.shiftedPage = sub
            val shown = labels(KeyboardElement.SYMBOLS_SHIFTED)
            assertTrue(expected in shown, "page ${sub + 2}: $shown")
            assertTrue("${sub + 2}/4" in shown, "page label ${sub + 2}: $shown")
        }
        for (element in listOf(KeyboardElement.SYMBOLS, KeyboardElement.SYMBOLS_SHIFTED)) {
            val codes = codes(element)
            assertTrue(KeyCode.ALPHA in codes, "ABC")
            assertTrue(KeyCode.NUMPAD in codes, "numpad key")
            assertTrue(KeyCode.LANGUAGE_SWITCH !in codes, "no globe")
        }
        assertTrue(KeyCode.NUMPAD in codes(KeyboardElement.ALPHABET), "!#1 opens numpad")
    }

    @Test fun customPage() {
        latinIME.prefs().edit { putString(CrossPrefs.PAGE_PREFIX + 0, "α β γ\nδ ε\nζ") }
        CrossPrefs.load(latinIME)
        val shown = labels(KeyboardElement.SYMBOLS)
        assertTrue(listOf("α", "γ", "ε", "ζ").all { it in shown }, "$shown")
    }

    @Test fun switching() {
        latinIME.prefs().edit { putInt(CrossPrefs.PAGE_COUNT, 3) }
        CrossPrefs.load(latinIME)
        var shown = ""
        val actions = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(KeyboardState.SwitchActions::class.java)) { _, method, _ ->
            if (method.name.startsWith("set") && method.name.endsWith("Keyboard"))
                shown = method.name.removePrefix("set").removeSuffix("Keyboard") +
                    if (method.name == "setSymbolsShiftedKeyboard") CrossPrefs.shiftedPage.toString() else ""
            if (method.returnType == Boolean::class.javaPrimitiveType) false else null
        } as KeyboardState.SwitchActions
        val state = KeyboardState(actions)
        state.onLoadKeyboard(Constants.TextUtils.CAP_MODE_OFF, null, false)
        fun tap(code: Int) {
            state.onPressKey(code, 1, Constants.TextUtils.CAP_MODE_OFF, null)
            state.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, code, 0, 0, 0, false),
                Constants.TextUtils.CAP_MODE_OFF, null)
            state.onReleaseKey(code, false, Constants.TextUtils.CAP_MODE_OFF, null)
        }
        assertEquals("Alphabet", shown)
        tap(KeyCode.NUMPAD); assertEquals("Numpad", shown)
        tap(KeyCode.SYMBOL); assertEquals("Symbols", shown)
        tap(KeyCode.SHIFT); assertEquals("SymbolsShifted0", shown)
        tap(KeyCode.SHIFT); assertEquals("SymbolsShifted1", shown)
        tap(KeyCode.SHIFT); assertEquals("Symbols", shown)
        tap(KeyCode.ALPHA); assertEquals("Alphabet", shown)
        tap(KeyCode.NUMPAD); assertEquals("Numpad", shown)
        tap(KeyCode.ALPHA); assertEquals("Alphabet", shown)
    }

    @Test fun languageAndDpadSwitches() {
        for (on in listOf(true, false)) {
            latinIME.prefs().edit {
                putBoolean(Settings.PREF_SHOW_LANGUAGE_SWITCH_KEY, on)
                putBoolean(Settings.PREF_SHOW_DPAD_KEY, on)
            }
            ShadowLooper.idleMainLooper()
            for (element in listOf(KeyboardElement.ALPHABET, KeyboardElement.SYMBOLS)) {
                val codes = keyboard(element, true).sortedKeys.map { it.code }
                assertEquals(on, KeyCode.DPAD in codes, "D-pad in $element")
                if (element == KeyboardElement.ALPHABET) assertEquals(on, KeyCode.LANGUAGE_SWITCH in codes, "language")
            }
        }
    }

    @Test fun keyMapping() {
        CrossPrefs.load(latinIME)
        CrossPrefs.setMapped(latinIME, CrossPrefs.GROUP_ABC, "q", "@")
        CrossPrefs.setMapped(latinIME, CrossPrefs.GROUP_NUMPAD, "1", "#")
        assertTrue("@" in labels(KeyboardElement.ALPHABET))
        assertTrue("#" in labels(KeyboardElement.NUMPAD))
        assertTrue("1" !in labels(KeyboardElement.NUMPAD))
        CrossPrefs.setMapped(latinIME, CrossPrefs.GROUP_ABC, "q", null)
        CrossPrefs.setMapped(latinIME, CrossPrefs.GROUP_NUMPAD, "1", null)
        assertTrue("q" in labels(KeyboardElement.ALPHABET))
    }

    @Test fun keyEditScreen() {
        for ((kind, extra) in listOf("map" to "abc", "page" to "", "fixed" to ""))
            Robolectric.buildActivity(helium314.keyboard.cross.CrossKeyEditActivity::class.java, Intent()
                .putExtra("name", "q").putExtra("kind", kind).putExtra("group", extra).putExtra("original", "q")
                .putExtra("output", "q").putExtra("page", 0)).setup()
    }

    @Test fun screensOpen() {
        Robolectric.buildActivity(CrossSyncActivity::class.java).setup()
        for (screen in listOf("menu", "abc", "function", "action", "numpad", "symbols", "size", "memory"))
            Robolectric.buildActivity(CrossEditorActivity::class.java, Intent().putExtra("screen", screen)).setup()
    }
}
