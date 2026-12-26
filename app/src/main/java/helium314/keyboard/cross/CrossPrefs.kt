// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.Context
import helium314.keyboard.latin.utils.prefs
import java.io.File

/** Settings added by Cross Keyboard, cached because they are read while drawing keys. */
object CrossPrefs {
    const val COLOR_LETTERS = "cross_color_letters"
    const val COLOR_FUNCTIONAL = "cross_color_functional"
    const val COLOR_NUMBERS = "cross_color_numbers"
    const val COLOR_TEXT = "cross_color_text"
    const val COLOR_ACTION = "cross_color_action"
    const val KEY_MAP = "cross_key_map"
    const val KEY_EXTRAS = "cross_extra_keys"
    const val EDIT_MODE = "cross_edit_mode"
    const val KEY_SIZES = "cross_key_sizes"
    const val GAP_H = "cross_gap_h"
    const val GAP_V = "cross_gap_v"
    const val GROUP_ABC = "abc"
    const val GROUP_NUMPAD = "np"
    const val KEY_COLORS = "cross_key_colors"
    const val RADIUS = "cross_corner_radius" // dp, -1: depends on the style
    const val NUMPAD_SCALE = "cross_numpad_scale"
    const val PAGE_COUNT = "cross_symbol_page_count"
    const val PAGE_PREFIX = "cross_symbol_page_"
    const val MAX_PAGES = 4

    class KeyColor(val background: Int, val text: Int) // 0 = unchanged

    @Volatile @JvmStatic var letters = 0xFF666666.toInt(); private set
    @Volatile @JvmStatic var functional = 0xFF374550.toInt(); private set
    @Volatile @JvmStatic var numbers = 0xFF005C25.toInt(); private set
    @Volatile @JvmStatic var text = 0; private set
    @Volatile private var action = 0
    /** Space between keys: sideways in dp, up and down in percent of the key height. */
    @Volatile @JvmStatic var gapH = 1; private set
    @Volatile @JvmStatic var gapV = 5; private set
    class KeySize(val width: Int, val height: Int, val gapH: Int = -1, val gapV: Int = -1) // percent; gaps -1 = same as all keys
    @Volatile private var sizes: Map<String, KeySize> = emptyMap()

    @JvmStatic fun widthScale(name: String?): Float = (if (name == null) null else sizes[name])?.width?.div(100f) ?: 1f
    @JvmStatic fun heightScale(name: String?): Float = (if (name == null) null else sizes[name])?.height?.div(100f) ?: 1f
    fun size(name: String): KeySize = sizes[name] ?: KeySize(100, 100)

    /** One name for a key, used for its colour, size and gaps (letters by character, others by role or code). */
    @JvmStatic fun keyNameFor(code: Int, label: String?): String? {
        if (code == helium314.keyboard.latin.common.Constants.CODE_SPACE) return "space"
        if (code == helium314.keyboard.latin.common.Constants.CODE_ENTER) return "enter"
        if (code == helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.SHIFT) return "shift"
        if (code == helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.DELETE) return "delete"
        if (code == helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.LANGUAGE_SWITCH) return "lang"
        if (code == helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.MULTIPLE_CODE_POINTS && label != null) return label.lowercase()
        if (code > helium314.keyboard.latin.common.Constants.CODE_SPACE) return String(Character.toChars(Character.toLowerCase(code)))
        return if (code == 0 || code == -1 && label.isNullOrEmpty()) null else "code$code"
    }

    /** A key the user added: it sits after the key called [after] and types [value]. */
    class Extra(val group: String, val after: String, val value: String)

    @Volatile @JvmStatic var extras: List<Extra> = emptyList(); private set

    private fun saveExtras(context: Context, list: List<Extra>) {
        context.prefs().edit().putString(KEY_EXTRAS, list.joinToString("\n") { "${it.group}\t${it.after}\t${it.value}" }).apply()
        load(context)
    }

    fun addExtra(context: Context, group: String, after: String, value: String) = saveExtras(context, extras + Extra(group, after, value))

    fun setExtraValue(context: Context, index: Int, value: String) =
        saveExtras(context, extras.mapIndexed { i, e -> if (i == index) Extra(e.group, e.after, value) else e })

    fun removeExtra(context: Context, index: Int) = saveExtras(context, extras.filterIndexed { i, _ -> i != index })

    @JvmStatic fun gapHFor(name: String?): Int = (if (name == null) null else sizes[name])?.gapH?.takeIf { it >= 0 } ?: gapH
    @JvmStatic fun gapVFor(name: String?): Int = (if (name == null) null else sizes[name])?.gapV?.takeIf { it >= 0 } ?: gapV

    fun setSize(context: Context, name: String, width: Int, height: Int) = store(context, name, width, height, size(name).gapH, size(name).gapV)

    /** Gap of one key only. */
    fun setKeyGap(context: Context, name: String, horizontal: Int, vertical: Int) =
        store(context, name, size(name).width, size(name).height,
            if (horizontal < 0) -1 else horizontal.coerceIn(0, 12), if (vertical < 0) -1 else vertical.coerceIn(0, 30))

    private fun store(context: Context, name: String, width: Int, height: Int, gh: Int, gv: Int) {
        val map = sizes.toMutableMap()
        if (width == 100 && height == 100 && gh < 0 && gv < 0) map.remove(name)
        else map[name] = KeySize(width.coerceIn(50, 300), height.coerceIn(40, 130), gh, gv)
        context.prefs().edit().putString(KEY_SIZES, map.entries.joinToString("\n") {
            "${it.key}\t${it.value.width}\t${it.value.height}\t${it.value.gapH}\t${it.value.gapV}" }).apply()
        load(context)
    }

    fun setGap(context: Context, horizontal: Int, vertical: Int) {
        context.prefs().edit().putInt(GAP_H, horizontal.coerceIn(0, 12)).putInt(GAP_V, vertical.coerceIn(0, 30)).apply()
        load(context)
    }
    /** Editor mode: taps on the keyboard edit the key instead of typing. */
    @Volatile @JvmStatic var editMode = false; private set
    /** True while one of our own screens is open, so text can be typed there. */
    @Volatile @JvmStatic var editPaused = false

    fun setEditMode(context: Context, on: Boolean) {
        context.prefs().edit().putBoolean(EDIT_MODE, on).apply()
        editMode = on
    }

    /** The key that was changed to type [output], or [output] itself. */
    fun originalOf(group: String, output: String): String =
        keyMap.entries.firstOrNull { it.key.startsWith("$group\t") && it.value.equals(output, true) }?.key?.substringAfter('\t') ?: output
    @Volatile private var keyMap: Map<String, String> = emptyMap()
    /** Enter key colour, follows the function keys unless chosen separately. */
    @JvmStatic fun action(): Int = if (action != 0) action else functional

    /** What a key types instead of [original], or null if unchanged. */
    fun mapped(group: String, original: String): String? = keyMap["$group\t$original"]

    fun setMapped(context: Context, group: String, original: String, replacement: String?) {
        val map = keyMap.toMutableMap()
        if (replacement.isNullOrEmpty() || replacement == original) map.remove("$group\t$original")
        else map["$group\t$original"] = replacement
        context.prefs().edit().putString(KEY_MAP, map.entries.joinToString("\n") { "${it.key}\t${it.value}" }).apply()
        load(context)
    }
    @Volatile @JvmStatic var radius = -1; private set
    @Volatile @JvmStatic var numpadScale = 1f; private set
    @Volatile @JvmStatic var pageCount = 2; private set
    @Volatile private var keys: Map<String, KeyColor> = emptyMap()
    @Volatile private var pages = arrayOfNulls<String>(MAX_PAGES)

    /** 0 for the first page of symbols.shifted, 1 and 2 for the additional pages. */
    @JvmStatic var shiftedPage = 0

    @JvmStatic fun keyColor(name: String?): KeyColor? = if (name == null) null else keys[name]

    fun keyColors(): Map<String, KeyColor> = keys

    /** Text of a user defined symbol page (0 based), rows on lines, keys separated by spaces. */
    fun page(index: Int): String? = pages.getOrNull(index)?.takeIf { it.isNotBlank() }

    @JvmStatic fun load(context: Context) {
        val p = context.prefs()
        letters = p.getInt(COLOR_LETTERS, 0xFF666666.toInt())
        functional = p.getInt(COLOR_FUNCTIONAL, 0xFF374550.toInt())
        numbers = p.getInt(COLOR_NUMBERS, 0xFF005C25.toInt())
        text = p.getInt(COLOR_TEXT, 0)
        action = p.getInt(COLOR_ACTION, 0)
        editMode = p.getBoolean(EDIT_MODE, false)
        gapH = p.getInt(GAP_H, 1)
        gapV = p.getInt(GAP_V, 5)
        sizes = (p.getString(KEY_SIZES, "") ?: "").lines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 3) null else f[0] to KeySize(f[1].toIntOrNull() ?: 100, f[2].toIntOrNull() ?: 100,
                f.getOrNull(3)?.toIntOrNull() ?: -1, f.getOrNull(4)?.toIntOrNull() ?: -1)
        }.toMap()
        extras = (p.getString(KEY_EXTRAS, "") ?: "").lines().mapNotNull { line ->
            val f = line.split("\t")
            if (f.size == 3 && f[2].isNotEmpty()) Extra(f[0], f[1], f[2]) else null
        }.take(30)
        keyMap = (p.getString(KEY_MAP, "") ?: "").lines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 3) null else "${f[0]}\t${f[1]}" to f[2]
        }.toMap()
        radius = p.getInt(RADIUS, -1)
        numpadScale = p.getFloat(NUMPAD_SCALE, 1f)
        pageCount = p.getInt(PAGE_COUNT, 2).coerceIn(2, MAX_PAGES)
        pages = Array(MAX_PAGES) { p.getString(PAGE_PREFIX + it, null) }
        keys = (p.getString(KEY_COLORS, "") ?: "").lines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 3) null else f[0] to KeyColor(f[1].toIntOrNull() ?: 0, f[2].toIntOrNull() ?: 0)
        }.toMap()
    }

    fun setKeyColor(context: Context, name: String, background: Int, textColor: Int) {
        val map = keys.toMutableMap()
        if (background == 0 && textColor == 0) map.remove(name) else map[name] = KeyColor(background, textColor)
        context.prefs().edit().putString(KEY_COLORS,
            map.entries.joinToString("\n") { "${it.key}\t${it.value.background}\t${it.value.text}" }).apply()
        load(context)
    }

    // learned words live next to the other private files of the app
    @JvmField val learned = LearnedWords()
    private var learnedFile: File? = null

    @JvmStatic fun loadLearned(context: Context) {
        if (learnedFile != null) return
        learnedFile = File(context.createDeviceProtectedStorageContextCompat().filesDir, "learned_words.tsv")
        learned.load(learnedFile)
    }

    @JvmStatic fun saveLearned(force: Boolean) {
        val file = learnedFile ?: return
        if (force) learned.save(file)
        else if (learned.needsSave() && savingLearned.compareAndSet(false, true)) {
            learnedWriter.execute { // writing thousands of words on the typing thread caused stutters
                try { learned.save(file) } finally { savingLearned.set(false) }
            }
        }
    }

    private val learnedWriter = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val savingLearned = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun Context.createDeviceProtectedStorageContextCompat(): Context =
        if (android.os.Build.VERSION.SDK_INT >= 24) createDeviceProtectedStorageContext() else this
}
