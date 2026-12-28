// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.inputmethod.EditorInfo
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.latin.DictionaryFacilitator
import helium314.keyboard.latin.DictionaryFacilitatorProvider
import helium314.keyboard.latin.InputAttributes
import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.NgramContext
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.WordComposer
import helium314.keyboard.latin.common.LocaleUtils.constructLocale
import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValuesForSuggestion
import helium314.keyboard.latin.suggestions.Suggest
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.ScriptUtils
import helium314.keyboard.latin.utils.ScriptUtils.script
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.SubtypeUtilsAdditional
import helium314.keyboard.latin.utils.locale
import helium314.keyboard.latin.utils.prefs
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Suggestions for the remote keyboard from the same dictionaries the Android keyboard types with, plus the
 * words learned from the user. Everything runs on its own thread; the answer comes back on the main thread.
 */
class CrossRemoteSuggest(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var facilitator: DictionaryFacilitator? = null
    private var keyboard: Keyboard? = null
    @Volatile private var newest = 0

    init {
        worker.execute { guarded { load() } }
    }

    /** A missing dictionary or library only costs the dictionary words, never the screen. */
    private fun guarded(action: () -> Unit) = try {
        action()
    } catch (e: Throwable) {
        Log.w("CrossRemoteSuggest", "suggestions unavailable", e)
    }

    private fun load() {
        // the keyboard of the PC types Latin letters: another script's dictionary would not help
        var locale: Locale = SubtypeSettings.getSelectedSubtype(app.prefs()).locale()
        if (locale.script() != ScriptUtils.SCRIPT_LATIN) locale = "en-US".constructLocale()
        val editor = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
        if (Settings.getValues() == null)
            Settings.getInstance().loadSettings(app, locale, InputAttributes(editor, false, app.packageName))
        val subtype = SubtypeUtilsAdditional.createDummyAdditionalSubtype(locale,
            SubtypeSettings.getMatchingMainLayoutNameForLocale(locale))
        keyboard = KeyboardLayoutSet.Builder(app, editor, null)
            .setKeyboardGeometry(480, 368)
            .setSubtype(RichInputMethodSubtype.get(subtype))
            .setIsSpellChecker(true)
            .disableTouchPositionCorrectionData()
            .build()
            .getKeyboard(KeyboardElement.ALPHABET)
        // no personalised dictionary: the running keyboard owns it, closing ours must not close that one
        facilitator = DictionaryFacilitatorProvider.getDictionaryFacilitator(false).apply {
            resetDictionaries(app, locale, false, false, false, false, "remote_", null)
            waitForLoadingMainDictionaries(3, TimeUnit.SECONDS)
        }
    }

    /** Words for what is being typed, or the likely next words when nothing is typed yet. */
    fun suggest(previous: String, typed: String, done: (List<String>) -> Unit) {
        val ticket = ++newest
        worker.execute {
            if (ticket != newest) return@execute // the next key is already waiting
            val words = LinkedHashMap<String, String>()
            fun add(word: String) {
                if (word.isNotBlank()) words.getOrPut(word.lowercase()) { word }
            }
            fun cased(word: String) = when {
                typed.length > 1 && typed.all { it.isUpperCase() || !it.isLetter() } -> word.uppercase()
                typed.firstOrNull()?.isUpperCase() == true -> word.replaceFirstChar { it.uppercaseChar() }
                else -> word
            }
            add(typed)
            guarded { CrossPrefs.learned.suggest(previous, typed, 3).forEach { add(cased(it)) } }
            guarded { fromDictionary(previous, typed).forEach { add(cased(it)) } }
            val result = words.values.take(12)
            main.post { if (ticket == newest) done(result) }
        }
    }

    private fun fromDictionary(previous: String, typed: String): List<String> {
        val dictionaries = facilitator ?: return emptyList()
        val layout = keyboard ?: return emptyList()
        val composer = WordComposer()
        if (typed.isNotEmpty()) {
            val codePoints = StringUtils.toCodePointArray(typed)
            composer.setComposingWord(codePoints, layout.getCoordinates(codePoints))
        }
        val context = if (previous.isEmpty()) NgramContext.BEGINNING_OF_SENTENCE
            else NgramContext(NgramContext.WordInfo(previous))
        return dictionaries.getSuggestionResults(composer.composedDataSnapshot, context, layout,
            SettingsValuesForSuggestion(true, false), Suggest.SESSION_ID_TYPING,
            if (typed.isEmpty()) InputStyle.PREDICTION else InputStyle.TYPING).map { it.word }
    }

    fun close() {
        newest++
        worker.execute { guarded { facilitator?.closeDictionaries() } }
        worker.shutdown()
    }
}
