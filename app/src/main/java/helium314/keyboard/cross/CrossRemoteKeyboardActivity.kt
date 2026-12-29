// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Toast

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.GridView
import java.util.concurrent.Executors
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import helium314.keyboard.latin.R
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import helium314.keyboard.latin.database.ClipboardDao
import java.io.File

// behind the keys: lighter than black, darker than the key faces
private const val BACKDROP = 0xFF13161D.toInt()
// the legends on the keys: white taken 30% of the way to the key, to be easier on the eyes
private const val KEY_TEXT = 0xFFC1C2C4.toInt()

/** A PC keyboard: 3D mechanical keycaps, learned-word suggestions, landscape clipboard panel, and FN LOCK icons. */
class CrossRemoteKeyboardActivity : CrossRemoteScreen() {
    private var keyboard: PcKeyboardView? = null
    private var suggestionBar: LinearLayout? = null
    private var engine: CrossRemoteSuggest? = null
    private var clipboardOverlay: LinearLayout? = null
    private var clipboardEmpty: View? = null
    private var allClips = emptyList<ClipCardItem>()
    private var shownClips = emptyList<ClipCardItem>()
    private val thumbnails = LruCache<String, Bitmap>(30)
    private val worker = Executors.newSingleThreadExecutor()
    private var clipboardIcon: ImageView? = null
    private var clipFilter = "all" // "all", "text", "image"
    private var prevWord = ""
    private var currentWord = ""
    /** Opened by the shortcut editor to choose a keystroke: nothing is sent, the choice is the result. */
    private val picking get() = intent.getBooleanExtra(EXTRA_PICK, false)

    override val toolName get() = if (picking) null else "Keyboard"
    override val keyboardView get() = keyboard
    override val connects get() = !picking

    private var spoken: String? = null // waits until the link is back after the speech window

    override fun onCreate(savedInstanceState: Bundle?) {
        CrossPrefs.loadLearned(this)
        super.onCreate(savedInstanceState)
        // a soft dark behind the keys: neither black nor the grey of the keys, so that the boxes stand apart
        window.decorView.setBackgroundColor(BACKDROP)
        window.statusBarColor = BACKDROP
        window.navigationBarColor = BACKDROP
        if (picking) return pickHeader()
        // suggestions sit in the header, between the connection state and the clipboard icon
        (header.getChildAt(1) as TextView).apply {
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            maxWidth = resources.displayMetrics.widthPixels * 35 / 100
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        engine = CrossRemoteSuggest(this)
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        suggestionBar = bar
        header.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            addView(bar)
        }, LinearLayout.LayoutParams(0, dp(30), 1f).apply { leftMargin = dp(12); rightMargin = dp(6) })
        clipboardIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_cross_clipboard)
            setColorFilter(Color.WHITE)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            isClickable = true
            setOnClickListener { toggleClipboard() }
        }
        header.addView(clipboardIcon, LinearLayout.LayoutParams(dp(40), dp(34)))
        refreshSuggestions()
        loadClips() // read ahead, so the panel opens with its content
    }

    // Full screen: with the status bar showing, some phones blink it on every touch of the keys at the sides.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars())
        }
    }

    private fun pickHeader() {
        (header.getChildAt(1) as TextView).apply {
            text = "Tap a key (Ctrl/Shift/Alt/Win first)"
            textSize = 14f
        }
        header.addView(CrossRemoteDialogs.cyanButton(this, "Only modifiers") {
            val combo = keyboard?.modifierNames().orEmpty().joinToString("+")
            if (combo.isEmpty()) Toast.makeText(this, "No key chosen", Toast.LENGTH_SHORT).show() else picked(combo)
        })
    }

    private fun picked(combo: String) {
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_KEY, combo))
        finish()
    }

    override fun body(): View {
        if (picking) return PcKeyboardView(this, {}, ::picked).also { keyboard = it }
        val root = FrameLayout(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val kb = PcKeyboardView(this, { link.command(it) }).also {
            it.onMic = ::listen
            it.onTypingKey = ::handleTypingKey
            keyboard = it
        }
        col.addView(kb, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // Custom landscape clipboard overlay panel (hidden until clipboard icon tapped)
        val overlay = buildClipboardOverlay()
        overlay.visibility = View.GONE
        clipboardOverlay = overlay
        root.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        return root
    }

    private fun handleTypingKey(vk: Int, shift: Boolean, caps: Boolean) {
        when {
            vk in 'A'.code..'Z'.code -> {
                val ch = if (caps xor shift) vk.toChar() else vk.toChar().lowercaseChar()
                currentWord += ch
            }
            vk == 222 && !shift -> currentWord += '\''
            vk == 8 -> if (currentWord.isNotEmpty()) currentWord = currentWord.dropLast(1)
            vk == 32 -> finishWord()
            // Enter, Tab, punctuation and digits end the word; what follows starts afresh
            vk == 13 || vk == 9 || vk in 48..57 || vk in 186..222 -> {
                finishWord()
                prevWord = ""
            }
            vk in 33..40 || vk == 27 || vk == 46 -> { // the cursor moved away from the word
                currentWord = ""
                prevWord = ""
            }
            else -> return
        }
        refreshSuggestions()
    }

    private fun finishWord() {
        if (currentWord.isEmpty()) return
        CrossPrefs.learned.learn(prevWord, currentWord)
        CrossPrefs.saveLearned(false)
        prevWord = currentWord
        currentWord = ""
    }

    private fun refreshSuggestions() {
        engine?.suggest(prevWord, currentWord, ::showSuggestions)
    }

    private fun showSuggestions(list: List<String>) {
        val bar = suggestionBar ?: return
        bar.removeAllViews()
        (bar.parent as? HorizontalScrollView)?.scrollTo(0, 0)
        if (list.isEmpty()) {
            bar.addView(TextView(this).apply {
                text = if (currentWord.isEmpty()) "Suggestions appear as you type" else "No suggestions"
                textSize = 12f
                setTextColor(0xFF5D7287.toInt())
                gravity = Gravity.CENTER
                setPadding(dp(12), 0, dp(12), 0)
            }, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            return
        }
        list.forEach { word ->
            bar.addView(TextView(this).apply {
                text = word
                textSize = 13.5f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = CrossRemoteDialogs.cardBg(context, 10, fill = 0xFF0A1B2E.toInt(), stroke = 0xFF2370A6.toInt(), strokeDp = 1f)
                setPadding(dp(14), dp(2), dp(14), dp(2))
                isClickable = true
                setOnClickListener { applySuggestion(word) }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT).apply { rightMargin = dp(6) })
        }
    }

    private fun applySuggestion(word: String) {
        val suffix = if (currentWord.isNotEmpty() && word.startsWith(currentWord)) {
            word.substring(currentWord.length)
        } else {
            repeat(currentWord.length) { link.command("kd 8"); link.command("ku 8") }
            word
        }
        link.command("t $suffix ")
        CrossPrefs.learned.learn(prevWord, word)
        CrossPrefs.saveLearned(false)
        prevWord = word
        currentWord = ""
        refreshSuggestions()
    }

    private fun buildClipboardOverlay(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = CrossRemoteDialogs.cardBg(context, 14, fill = 0xF5040A14.toInt(), stroke = CrossRemoteDialogs.BORDER)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isClickable = true // touches on the panel must not reach the keys under it
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        top.addView(TextView(this).apply {
            text = "Clipboard"
            textSize = 16f
            setTextColor(CrossRemoteDialogs.CYAN_SOFT)
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        listOf("All" to "all", "Text" to "text", "Screenshots" to "image").forEach { (label, key) ->
            top.addView(TextView(this).apply {
                text = label
                textSize = 12.5f
                setTextColor(if (clipFilter == key) Color.WHITE else CrossRemoteDialogs.DIM)
                background = CrossRemoteDialogs.cardBg(context, 12,
                    fill = if (clipFilter == key) 0xFF14507A.toInt() else 0xFF091321.toInt(),
                    stroke = if (clipFilter == key) CrossRemoteDialogs.CYAN_SOFT else CrossRemoteDialogs.DIVIDER)
                setPadding(dp(12), dp(4), dp(12), dp(4))
                isClickable = true
                setOnClickListener {
                    clipFilter = key
                    showClips()
                    // Refresh filter chip colors
                    for (idx in 1..3) {
                        val chip = top.getChildAt(idx) as? TextView ?: continue
                        val active = (idx == 1 && clipFilter == "all") ||
                            (idx == 2 && clipFilter == "text") ||
                            (idx == 3 && clipFilter == "image")
                        chip.setTextColor(if (active) Color.WHITE else CrossRemoteDialogs.DIM)
                        chip.background = CrossRemoteDialogs.cardBg(context, 12,
                            fill = if (active) 0xFF14507A.toInt() else 0xFF091321.toInt(),
                            stroke = if (active) CrossRemoteDialogs.CYAN_SOFT else CrossRemoteDialogs.DIVIDER)
                    }
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(6) })
        }
        top.addView(TextView(this).apply {
            text = "✕"
            textSize = 17f
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(2), dp(8), dp(2))
            isClickable = true
            setOnClickListener { toggleClipboard(false) }
        })
        panel.addView(top)

        // a GridView only builds the cards that are on screen
        val body = FrameLayout(this)
        val grid = GridView(this).apply {
            numColumns = 5
            horizontalSpacing = dp(6)
            verticalSpacing = dp(6)
            adapter = clipAdapter
            setOnItemClickListener { _, _, position, _ -> send(shownClips[position]) }
        }
        body.addView(grid, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val empty = TextView(this).apply {
            text = "Clipboard is empty"
            textSize = 14f
            setTextColor(CrossRemoteDialogs.DIM)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(36), dp(20), dp(36))
            visibility = View.GONE
        }
        clipboardEmpty = empty
        body.addView(empty, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        panel.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        return panel
    }

    private fun toggleClipboard(forceShow: Boolean? = null) {
        val overlay = clipboardOverlay ?: return
        val show = forceShow ?: (overlay.visibility != View.VISIBLE)
        overlay.visibility = if (show) View.VISIBLE else View.GONE
        clipboardIcon?.setColorFilter(if (show) CrossRemoteDialogs.CYAN_SOFT else Color.WHITE)
        if (show) {
            keyboard?.reset()
            loadClips()
        }
    }

    private data class ClipCardItem(val text: String?, val file: File?, val mime: String?)

    /**
     * What the Android keyboard's own clipboard holds right now, so clearing or deleting there empties it here
     * too. The list is in memory already; only the pictures are read on the worker.
     */
    private fun loadClips() {
        val items = mutableListOf<ClipCardItem>()
        try {
            val dao = ClipboardDao.getInstance(this)
            dao?.clearOldClips(true) // the keyboard does this before showing its list, too
            for (entry in dao?.getAll().orEmpty().toList()) {
                val name = entry.filename
                if (name != null) {
                    val f = File(ClipboardDao.clipFilesDir, name)
                    if (f.exists()) items.add(ClipCardItem(null, f, entry.mimeTypes?.firstOrNull() ?: "image/png"))
                } else if (!entry.text.isNullOrEmpty()) {
                    items.add(ClipCardItem(entry.text, null, null))
                }
            }
        } catch (_: Exception) { }
        allClips = items
        showClips()
    }

    private fun showClips() {
        shownClips = when (clipFilter) {
            "text" -> allClips.filter { it.text != null }
            "image" -> allClips.filter { it.file != null }
            else -> allClips
        }
        clipboardEmpty?.visibility = if (shownClips.isEmpty()) View.VISIBLE else View.GONE
        clipAdapter.notifyDataSetChanged()
    }

    private val clipAdapter = object : BaseAdapter() {
        override fun getCount() = shownClips.size
        override fun getItem(position: Int) = shownClips[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val context = this@CrossRemoteKeyboardActivity
            val card = (convertView as? FrameLayout) ?: FrameLayout(context).apply {
                background = CrossRemoteDialogs.cardBg(context, 12, fill = 0xFF071322.toInt(), stroke = 0xFF2370A6.toInt())
                setPadding(dp(7), dp(6), dp(7), dp(6))
                layoutParams = AbsListView.LayoutParams(MATCH_PARENT, dp(78))
                addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP },
                    FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(TextView(context).apply {
                    textSize = 11.5f
                    setTextColor(Color.WHITE)
                    maxLines = 4
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_VERTICAL
                }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            val item = shownClips[position]
            val picture = card.getChildAt(0) as ImageView
            val label = card.getChildAt(1) as TextView
            picture.visibility = if (item.file != null) View.VISIBLE else View.GONE
            label.visibility = if (item.file != null) View.GONE else View.VISIBLE
            label.text = item.text?.take(300).orEmpty()
            picture.tag = item.file?.path
            item.file?.let { thumbnail(it, picture) }
            return card
        }
    }

    private fun thumbnail(file: File, into: ImageView) {
        val ready = thumbnails.get(file.path)
        into.setImageBitmap(ready)
        if (ready != null) return
        worker.execute {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val bitmap = try {
                BitmapFactory.decodeFile(file.path, bounds)
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
                    inSampleSize = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 320)
                })
            } catch (_: Exception) {
                null
            } ?: return@execute
            thumbnails.put(file.path, bitmap)
            runOnUiThread { if (into.tag == file.path) into.setImageBitmap(bitmap) }
        }
    }

    private fun send(item: ClipCardItem) {
        if (item.text != null) {
            link.command("t ${item.text.replace('\n', ' ').take(2000)}")
            Toast.makeText(this, "Sent text to PC", Toast.LENGTH_SHORT).show()
            toggleClipboard(false)
            return
        }
        val file = item.file ?: return
        val bytes = try { file.readBytes() } catch (_: Exception) { return }
        // an older PC app cannot paste: it gets the picture on its clipboard, as before
        if (pcPastes && link.paste(bytes)) Toast.makeText(this, "Pasting on PC", Toast.LENGTH_SHORT).show()
        else {
            CrossSync.sendImageNow(item.mime ?: "image/png", bytes)
            Toast.makeText(this, "Sent screenshot to PC", Toast.LENGTH_SHORT).show()
        }
        toggleClipboard(false)
    }

    override fun onDestroy() {
        engine?.close()
        worker.shutdown()
        super.onDestroy()
    }

    /** The phone's own speech to text; what it hears is typed on the PC. */
    private fun listen() {
        keyboard?.reset()
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM), SPEECH)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "No voice typing app on this phone", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != SPEECH || resultCode != Activity.RESULT_OK) return
        spoken = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            ?.replace('\n', ' ')?.take(2000)
    }

    override fun onConnected() {
        spoken?.let { link.command("t $it") }
        spoken = null
    }

    override fun onPause() {
        CrossPrefs.saveLearned(false)
        keyboard?.reset()
        super.onPause()
    }

    companion object {
        const val EXTRA_PICK = "pick"
        const val EXTRA_KEY = "key"
        private const val SPEECH = 41
    }

    private class Key(val label: String, val vk: Int, val width: Float = 1f, val special: Boolean = false) {
        val rect = RectF()
        val modifier get() = vk in CrossRemoteKeys.MODIFIERS
    }

    private class Row(val height: Float, val keys: List<Key>)

    /** With [pick] set the keyboard sends nothing and reports the chosen combination instead. */
    @SuppressLint("ViewConstructor")
    class PcKeyboardView(context: Context, private val send: (String) -> Unit,
                         private val pick: ((String) -> Unit)? = null) : View(context) {
        private val vibration = CrossVibration(context)
        var onMic: (() -> Unit)? = null
        var onTypingKey: ((vk: Int, shift: Boolean, caps: Boolean) -> Unit)? = null
        // the picker has no speech to text, it offers Insert there
        private val micKey = if (pick == null) Key("MIC", MIC, special = true) else Key("INSERT", 45)
        private var fnLock = false
        private var capsLock = false
        private val sent = HashMap<Int, Int>() // pointer id -> key code that was pressed
        private var repeatingCode = 0
        private val tallRows: List<Row> = listOf(
            Row(0.7f, listOf(Key("PRT\nSC", 44), micKey, Key("HOME", 36), Key("END", 35),
                Key("PG\nUP", 33), Key("PG\nDN", 34))),
            Row(0.7f, (1..6).map { Key("F$it", 111 + it) }),
            Row(0.7f, (7..12).map { Key("F$it", 111 + it) }),
            Row(1f, listOf(s("ESC", 27), Key("~\n`", 192), Key("_\n-", 189), Key("+\n=", 187), Key("{\n[", 219),
                Key("}\n]", 221), Key("SEARCH", SEARCH, special = true), s("DEL", 46, 1.6f), s("BACK\n←", 8, 2f))),
            Row(1f, listOf("!\n1", "@\n2", "#\n3", "\$\n4", "%\n5", "^\n6", "&\n7", "*\n8", "(\n9", ")\n0")
                .map { Key(it, it.last().code) }),
            Row(1f, "QWERTYUIOP".map { Key(it.toString(), it.code) }),
            Row(1f, listOf(s("TAB", 9)) + "ASDFGHJKL".map { Key(it.toString(), it.code) }),
            Row(1f, listOf(s("CAPS\nLOCK", 20)) + "ZXCVBNM".map { Key(it.toString(), it.code) } + s("ENTER", 13, 2f)),
            Row(1f, listOf(s("SHIFT", 16, 2f), Key(":\n;", 186), Key("\"\n'", 222), Key("|\n\\", 220),
                Key("<\n,", 188), Key(">\n.", 190), Key("?\n/", 191), s("↑", 38))),
            Row(1f, listOf(s("CTRL", 17), s("FN\nLOCK", FN), s("WIN", 91), s("ALT", 18), s("SPACE", 32, 3.4f),
                s("←", 37), s("↓", 40), s("→", 39)))
        )
        /** Landscape: laid out like a laptop keyboard. */
        private val wideRows: List<Row> = listOf(
            Row(0.8f, listOf(s("ESC", 27)) + (1..12).map { Key("F$it", 111 + it) } +
                Key("SEARCH", SEARCH, special = true) + s("DEL", 46)),
            Row(1f, listOf(Key("~\n`", 192)) + listOf("!\n1", "@\n2", "#\n3", "\$\n4", "%\n5", "^\n6", "&\n7", "*\n8",
                "(\n9", ")\n0").map { Key(it, it.last().code) } +
                listOf(Key("_\n-", 189), Key("+\n=", 187), s("BACK ←", 8, 2f), s("HOME", 36))),
            Row(1f, listOf(s("TAB", 9, 1.5f)) + "QWERTYUIOP".map { Key(it.toString(), it.code) } +
                listOf(Key("{\n[", 219), Key("}\n]", 221), Key("|\n\\", 220, 1.5f), s("END", 35))),
            Row(1f, listOf(s("CAPS LOCK", 20, 2f)) + "ASDFGHJKL".map { Key(it.toString(), it.code) } +
                listOf(Key(":\n;", 186), Key("\"\n'", 222), s("ENTER", 13, 2f), s("PG UP", 33))),
            Row(1f, listOf(s("SHIFT", 16, 3f)) + "ZXCVBNM".map { Key(it.toString(), it.code) } +
                listOf(Key("<\n,", 188), Key(">\n.", 190), Key("?\n/", 191), s("↑", 38), s("PG DN", 34))),
            Row(1f, listOf(s("CTRL", 17, 1.4f), s("FN LOCK", FN, 1.3f), s("WIN", 91), s("ALT", 18, 1.3f),
                s("SPACE", 32, 6f), micKey, s("PRT SC", 44), s("←", 37), s("↓", 40), s("→", 39)))
        )
        private var rows = tallRows
        private var keys = rows.flatMap { it.keys }
        private val density = resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * density }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = KEY_TEXT
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private val held = HashMap<Int, Key>() // pointer id -> key
        private val latched = LinkedHashSet<Int>() // modifiers held down by a long press, until tapped again
        private val combined = HashSet<Int>() // held modifiers that were used together with another key
        private val unlatching = HashSet<Int>()
        private val holds = HashMap<Int, Runnable>() // modifier -> waiting long press
        private val repeats = Handler(Looper.getMainLooper())
        private var repeating: Key? = null
        private val repeat = object : Runnable {
            override fun run() {
                if (repeating == null) return
                // a whole press each time: not every program repeats on a second key-down alone
                send("ku $repeatingCode")
                send("kd $repeatingCode")
                if (repeatingCode == 8) onTypingKey?.invoke(8, false, capsLock)
                repeats.postDelayed(this, 55)
            }
        }

        fun setCapsLock(on: Boolean) {
            if (capsLock != on) {
                capsLock = on
                invalidate()
            }
        }

        fun setFnLock(on: Boolean) {
            if (fnLock != on) {
                fnLock = on
                invalidate()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            rows = if (w > h) wideRows else tallRows
            keys = rows.flatMap { it.keys }
            val unit = h / rows.sumOf { it.height.toDouble() }.toFloat()
            var top = 0f
            rows.forEach { row ->
                val wide = w / row.keys.sumOf { it.width.toDouble() }.toFloat()
                var left = 0f
                row.keys.forEach { key ->
                    key.rect.set(left, top, left + wide * key.width, top + unit * row.height)
                    left += wide * key.width
                }
                top += unit * row.height
            }
        }

        private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.3f * density
        }

        override fun onDraw(canvas: Canvas) {
            val gap = 2.5f * density // on each side of a box: 5dp between two boxes
            val outerRadius = 9f * density
            val capRadius = 6f * density
            val box = RectF()
            val cap = RectF()
            val side = RectF()
            val shiftHeld = CrossRemoteKeys.SHIFT in latched || held.values.any { it.vk == CrossRemoteKeys.SHIFT }
            val upperLetters = capsLock xor shiftHeld
            keys.forEach { key ->
                box.set(key.rect)
                box.inset(gap, gap)
                val down = held.containsValue(key) || (key.modifier && key.vk in latched) ||
                    (key.vk == FN && fnLock) || (key.vk == CAPS && capsLock)
                val on = down && (key.vk == FN || key.vk == CAPS || key.vk in latched)

                // 1. the well the key sits in, the colour of the screen (and its thin coloured rim, see KEY_RIMS)
                fill.shader = null
                fill.color = BACKDROP
                border.color = when {
                    down && key.special -> 0xFFFFF78A.toInt()
                    down -> 0xFF7CD2FF.toInt()
                    key.special -> 0xFFBDB96A.toInt()
                    else -> 0xFF417CAE.toInt()
                }
                canvas.drawRoundRect(box, outerRadius, outerRadius, fill)
                if (KEY_RIMS) canvas.drawRoundRect(box, outerRadius, outerRadius, border)

                // 2. the keycap, straight from the front: a soft shadow under it, a thin dark lip along its bottom
                // and the face above; a pressed key sinks onto the lip
                val inset = if (KEY_RIMS) 3f * density else 0f
                side.set(box.left + inset, box.top + inset, box.right - inset, box.bottom - inset)
                fill.color = 0xFF0A0C11.toInt()
                side.offset(0f, 2f * density)
                canvas.drawRoundRect(side, capRadius, capRadius, fill)
                side.offset(0f, -2f * density)
                val drop = if (down) 2f * density else 0f
                side.top += drop
                fill.color = 0xFF202126.toInt()
                canvas.drawRoundRect(side, capRadius, capRadius, fill)
                cap.set(side.left, side.top, side.right, side.bottom - 3f * density + drop)
                capPaint.shader = LinearGradient(cap.left, cap.top, cap.left, cap.bottom,
                    if (on) 0xFF1F6A9A.toInt() else if (down) 0xFF27292F.toInt() else 0xFF353841.toInt(),
                    if (on) 0xFF12486B.toInt() else if (down) 0xFF222328.toInt() else 0xFF29292F.toInt(),
                    Shader.TileMode.CLAMP)
                canvas.drawRoundRect(cap, capRadius, capRadius, capPaint)

                // 3. a thin rim of light on the top edge that fades out down both sides alike
                edgePaint.shader = LinearGradient(cap.left, cap.top, cap.left, cap.bottom,
                    intArrayOf(0x34FFFFFF, 0x0EFFFFFF, 0x05FFFFFF), floatArrayOf(0f, 0.25f, 1f), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(cap, capRadius, capRadius, edgePaint)

                if (key.vk == MIC || key.vk == SEARCH) {
                    raised(canvas, iconPaint) { drawToolIcon(canvas, cap, key.vk) }
                    return@forEach
                }
                if (key.vk == CrossRemoteKeys.WIN) {
                    // the Windows logo: four squares
                    val half = minOf(cap.width(), cap.height()) * 0.19f
                    val space = half * 0.12f
                    raised(canvas, text) {
                        for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1))
                            canvas.drawRect(cap.centerX() + sx * space - if (sx < 0) half else 0f,
                                cap.centerY() + sy * space - if (sy < 0) half else 0f,
                                cap.centerX() + sx * space + if (sx > 0) half else 0f,
                                cap.centerY() + sy * space + if (sy > 0) half else 0f, text)
                    }
                    return@forEach
                }
                if (fnLock && key.vk in 112..123) {
                    raised(canvas, iconPaint) { drawFnIcon(canvas, cap, key.vk) }
                    return@forEach
                }
                val baseLabel = (if (fnLock) FN_KEYS[key.vk]?.first else null) ?: key.label
                val shownLabel = if (!key.special && key.vk in 'A'.code..'Z'.code) {
                    if (upperLetters) baseLabel.uppercase() else baseLabel.lowercase()
                } else baseLabel
                val lines = shownLabel.split('\n')
                var size = minOf(14.5f * density, cap.height() / (lines.size + 1))
                text.textSize = size
                val widest = lines.maxOf { text.measureText(it) }
                if (widest > cap.width() - 6 * density) size *= (cap.width() - 6 * density) / widest
                text.textSize = size
                val first = cap.centerY() - (lines.size - 1) * size * 0.6f + size * 0.36f
                raised(canvas, text) {
                    var y = first
                    lines.forEach {
                        canvas.drawText(it, cap.centerX(), y, text)
                        y += size * 1.2f
                    }
                }
            }
        }

        /**
         * Draws a white legend or symbol standing above its key: the shadow it throws on the cap, its side in
         * grey steps, then the lit face on top.
         */
        private fun raised(canvas: Canvas, paint: Paint, draw: () -> Unit) {
            val height = 0.4f // a shallow step: anything taller blurs small legends
            val color = paint.color
            val step = density * height
            fun at(dx: Float, dy: Float, shade: Int) {
                paint.color = shade
                canvas.save()
                canvas.translate(dx * step, dy * step - 1.5f * density * height)
                draw()
                canvas.restore()
            }
            paint.setShadowLayer(3f * density, 0f, 2.6f * step, 0xF0000000.toInt())
            at(0f, 2.4f, 0xFF000000.toInt())
            paint.clearShadowLayer()
            for (layer in 4 downTo 1) at(0f, 0.6f * layer, if (layer > 2) 0xFF4A4D54.toInt() else 0xFF8B8F97.toInt())
            at(0f, 0f, color)
            paint.color = color
        }

        private fun drawToolIcon(canvas: Canvas, box: RectF, vk: Int) {
            val s = minOf(box.width(), box.height()) * 0.30f
            val cx = box.centerX()
            val cy = box.centerY()
            iconPaint.style = Paint.Style.STROKE
            iconPaint.strokeWidth = maxOf(1.6f * density, s * 0.14f)
            if (vk == SEARCH) {
                canvas.drawCircle(cx - s * 0.14f, cy - s * 0.14f, s * 0.46f, iconPaint)
                canvas.drawLine(cx + s * 0.2f, cy + s * 0.2f, cx + s * 0.66f, cy + s * 0.66f, iconPaint)
                return
            }
            canvas.drawRoundRect(cx - s * 0.24f, cy - s * 0.74f, cx + s * 0.24f, cy + s * 0.14f,
                s * 0.24f, s * 0.24f, iconPaint)
            canvas.drawArc(RectF(cx - s * 0.48f, cy - s * 0.48f, cx + s * 0.48f, cy + s * 0.44f), 0f, 180f, false,
                iconPaint)
            canvas.drawLine(cx, cy + s * 0.44f, cx, cy + s * 0.74f, iconPaint)
        }

        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = KEY_TEXT
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private fun drawFnIcon(canvas: Canvas, box: RectF, vk: Int) {
            val s = minOf(box.width(), box.height()) * 0.30f
            val cx = box.centerX()
            val cy = box.centerY()
            iconPaint.style = Paint.Style.STROKE
            iconPaint.strokeWidth = maxOf(1.6f * density, s * 0.14f)

            fun drawSpeaker(xOff: Float) {
                val sx = cx + xOff
                val p = android.graphics.Path().apply {
                    moveTo(sx - s * 0.62f, cy - s * 0.25f)
                    lineTo(sx - s * 0.32f, cy - s * 0.25f)
                    lineTo(sx + s * 0.04f, cy - s * 0.58f)
                    lineTo(sx + s * 0.04f, cy + s * 0.58f)
                    lineTo(sx - s * 0.32f, cy + s * 0.25f)
                    lineTo(sx - s * 0.62f, cy + s * 0.25f)
                    close()
                }
                canvas.drawPath(p, iconPaint)
            }

            when (vk) {
                112 -> { // Mute
                    drawSpeaker(-s * 0.14f)
                    val mx = cx + s * 0.38f
                    canvas.drawLine(mx - s * 0.24f, cy - s * 0.24f, mx + s * 0.24f, cy + s * 0.24f, iconPaint)
                    canvas.drawLine(mx + s * 0.24f, cy - s * 0.24f, mx - s * 0.24f, cy + s * 0.24f, iconPaint)
                }
                113 -> { // Vol -
                    drawSpeaker(-s * 0.14f)
                    canvas.drawLine(cx + s * 0.18f, cy, cx + s * 0.66f, cy, iconPaint)
                }
                114 -> { // Vol +
                    drawSpeaker(-s * 0.14f)
                    val px = cx + s * 0.42f
                    canvas.drawLine(px - s * 0.24f, cy, px + s * 0.24f, cy, iconPaint)
                    canvas.drawLine(px, cy - s * 0.24f, px, cy + s * 0.24f, iconPaint)
                }
                115, 116 -> { // Brightness - / +
                    val r = if (vk == 115) s * 0.26f else s * 0.34f
                    val r1 = if (vk == 115) s * 0.48f else s * 0.56f
                    val r2 = if (vk == 115) s * 0.66f else s * 0.88f
                    canvas.drawCircle(cx, cy, r, iconPaint)
                    for (i in 0 until 8) {
                        val a = i * Math.PI / 4.0
                        canvas.drawLine(
                            (cx + Math.cos(a) * r1).toFloat(), (cy + Math.sin(a) * r1).toFloat(),
                            (cx + Math.cos(a) * r2).toFloat(), (cy + Math.sin(a) * r2).toFloat(), iconPaint
                        )
                    }
                }
                117 -> { // Touchpad
                    val pad = RectF(cx - s * 0.78f, cy - s * 0.62f, cx + s * 0.78f, cy + s * 0.62f)
                    canvas.drawRoundRect(pad, s * 0.14f, s * 0.14f, iconPaint)
                    val divY = cy + s * 0.22f
                    canvas.drawLine(pad.left, divY, pad.right, divY, iconPaint)
                    canvas.drawLine(cx, divY, cx, pad.bottom, iconPaint)
                }
                118 -> { // Keyboard light
                    val kb = RectF(cx - s * 0.82f, cy - s * 0.10f, cx + s * 0.82f, cy + s * 0.68f)
                    canvas.drawRoundRect(kb, s * 0.12f, s * 0.12f, iconPaint)
                    val dome = RectF(cx - s * 0.30f, cy - s * 0.40f, cx + s * 0.30f, cy + s * 0.20f)
                    canvas.drawArc(dome, 180f, 180f, false, iconPaint)
                    for (deg in intArrayOf(-145, -90, -35)) {
                        val a = Math.toRadians(deg.toDouble())
                        canvas.drawLine(
                            (cx + Math.cos(a) * s * 0.44f).toFloat(), (cy - s * 0.10f + Math.sin(a) * s * 0.44f).toFloat(),
                            (cx + Math.cos(a) * s * 0.66f).toFloat(), (cy - s * 0.10f + Math.sin(a) * s * 0.66f).toFloat(), iconPaint
                        )
                    }
                    iconPaint.style = Paint.Style.FILL
                    for (kx in floatArrayOf(-0.46f, 0f, 0.46f)) {
                        canvas.drawCircle(cx + s * kx, cy + s * 0.20f, s * 0.08f, iconPaint)
                    }
                    canvas.drawLine(cx - s * 0.38f, cy + s * 0.46f, cx + s * 0.38f, cy + s * 0.46f, iconPaint)
                }
                119 -> { // Project (dual screen)
                    val back = RectF(cx - s * 0.36f, cy - s * 0.60f, cx + s * 0.82f, cy + s * 0.28f)
                    val front = RectF(cx - s * 0.82f, cy - s * 0.28f, cx + s * 0.36f, cy + s * 0.60f)
                    canvas.drawRoundRect(back, s * 0.10f, s * 0.10f, iconPaint)
                    iconPaint.style = Paint.Style.FILL
                    val symbol = iconPaint.color // white, or black while its shadow is drawn
                    iconPaint.color = 0xFF222327.toInt()
                    canvas.drawRoundRect(front, s * 0.10f, s * 0.10f, iconPaint)
                    iconPaint.style = Paint.Style.STROKE
                    iconPaint.color = symbol
                    canvas.drawRoundRect(front, s * 0.10f, s * 0.10f, iconPaint)
                }
                120 -> { // Lock
                    val body = RectF(cx - s * 0.56f, cy - s * 0.06f, cx + s * 0.56f, cy + s * 0.68f)
                    canvas.drawRoundRect(body, s * 0.14f, s * 0.14f, iconPaint)
                    val shackle = RectF(cx - s * 0.34f, cy - s * 0.66f, cx + s * 0.34f, cy + s * 0.10f)
                    canvas.drawArc(shackle, 180f, 180f, false, iconPaint)
                    canvas.drawLine(shackle.left, cy - s * 0.30f, shackle.left, body.top, iconPaint)
                    canvas.drawLine(shackle.right, cy - s * 0.30f, shackle.right, body.top, iconPaint)
                }
                121 -> { // Camera
                    val p = android.graphics.Path().apply {
                        moveTo(cx - s * 0.78f, cy - s * 0.34f)
                        lineTo(cx - s * 0.36f, cy - s * 0.34f)
                        lineTo(cx - s * 0.22f, cy - s * 0.62f)
                        lineTo(cx + s * 0.22f, cy - s * 0.62f)
                        lineTo(cx + s * 0.36f, cy - s * 0.34f)
                        lineTo(cx + s * 0.78f, cy - s * 0.34f)
                        lineTo(cx + s * 0.78f, cy + s * 0.62f)
                        lineTo(cx - s * 0.78f, cy + s * 0.62f)
                        close()
                    }
                    canvas.drawPath(p, iconPaint)
                    canvas.drawCircle(cx, cy + s * 0.12f, s * 0.26f, iconPaint)
                }
                122 -> { // Snip (screenshot corners + plus)
                    val d = s * 0.68f
                    val arm = s * 0.30f
                    canvas.drawLine(cx - d, cy - d, cx - d + arm, cy - d, iconPaint)
                    canvas.drawLine(cx - d, cy - d, cx - d, cy - d + arm, iconPaint)
                    canvas.drawLine(cx + d, cy - d, cx + d - arm, cy - d, iconPaint)
                    canvas.drawLine(cx + d, cy - d, cx + d, cy - d + arm, iconPaint)
                    canvas.drawLine(cx - d, cy + d, cx - d + arm, cy + d, iconPaint)
                    canvas.drawLine(cx - d, cy + d, cx - d, cy + d - arm, iconPaint)
                    canvas.drawLine(cx + d, cy + d, cx + d - arm, cy + d, iconPaint)
                    canvas.drawLine(cx + d, cy + d, cx + d, cy + d - arm, iconPaint)
                    canvas.drawLine(cx - s * 0.24f, cy, cx + s * 0.24f, cy, iconPaint)
                    canvas.drawLine(cx, cy - s * 0.24f, cx, cy + s * 0.24f, iconPaint)
                }
                123 -> { // MyASUS badge
                    canvas.drawCircle(cx, cy, s * 0.72f, iconPaint)
                    text.textSize = s * 0.96f
                    canvas.drawText("A", cx, cy + s * 0.34f, text)
                }
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val index = event.actionIndex
            val id = event.getPointerId(index)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    val x = event.getX(index)
                    val y = event.getY(index)
                    keys.firstOrNull { it.rect.contains(x, y) }?.let { press(id, it) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> release(id)
                MotionEvent.ACTION_CANCEL -> reset()
            }
            invalidate()
            return true
        }

        /** What the key does under FN LOCK: a combination or a PC command, null when it is unchanged. */
        private fun fnEntry(key: Key) = if (fnLock) FN_KEYS[key.vk]?.second else null

        /** The single key behind it, so that it can be held and repeated; null for combinations and commands. */
        private fun codeOf(key: Key) = fnEntry(key).let { if (it == null) key.vk else CrossRemoteKeys.NAMED[it] }

        /** The modifiers that are switched on, in the order shortcuts are written. */
        fun modifierNames() = listOf("Ctrl" to CrossRemoteKeys.CTRL, "Shift" to CrossRemoteKeys.SHIFT,
            "Alt" to CrossRemoteKeys.ALT, "Win" to CrossRemoteKeys.WIN).filter { it.second in latched }.map { it.first }

        private fun press(pointer: Int, key: Key) {
            vibration.tick()
            // these two do their work at once; they are still held, so that they sink like the other keys
            if (key.vk == MIC || key.vk == SEARCH) held[pointer] = key
            if (key.vk == MIC) {
                onMic?.invoke()
                return
            }
            if (key.vk == SEARCH) {
                if (pick != null) pick.invoke("fn search") else send("fn search")
                return
            }
            if (key.vk == FN) {
                fnLock = !fnLock
                if (pick == null) send("fnlock ${if (fnLock) 1 else 0}")
                return
            }
            if (pick != null) {
                if (key.modifier) {
                    if (!latched.remove(key.vk)) latched.add(key.vk)
                } else if (key.vk == CAPS) {
                    capsLock = !capsLock
                    pick.invoke((modifierNames() + "Caps Lock").joinToString("+"))
                } else {
                    val entry = fnEntry(key)
                    if (entry != null && CrossRemoteKeys.isPcCommand(entry)) return pick.invoke(entry)
                    val name = entry ?: CrossRemoteKeys.NAMED.entries.firstOrNull { it.value == key.vk }?.key ?: return
                    pick.invoke((modifierNames() + name).joinToString("+"))
                }
                return
            }
            held[pointer] = key
            if (key.modifier) {
                if (key.vk in latched) unlatching.add(key.vk)
                else {
                    combined.remove(key.vk)
                    send("kd ${key.vk}")
                    val hold = Runnable {
                        if (key.vk !in combined) {
                            latched.add(key.vk)
                            vibration.tick()
                            invalidate()
                        }
                    }
                    holds[key.vk] = hold
                    repeats.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
                return
            }
            if (key.vk == CAPS) {
                capsLock = !capsLock
                sent[pointer] = CAPS
                send("kd $CAPS")
                return
            }
            (held.values.filter { it.modifier }.map { it.vk } + latched).forEach { combined.add(it) }
            val code = codeOf(key)
            if (code == null) {
                // a combination or a PC command: done once, at once
                val entry = fnEntry(key) ?: return
                if (CrossRemoteKeys.isPcCommand(entry)) send(entry)
                else CrossRemoteKeys.commands(entry).let { (down, up) -> (down + up).forEach { send(it) } }
                sent[pointer] = 0
                return
            }
            sent[pointer] = code
            send("kd $code")
            val ctrlOrAlt = CrossRemoteKeys.CTRL in latched || CrossRemoteKeys.ALT in latched ||
                CrossRemoteKeys.WIN in latched || held.values.any { it.vk == CrossRemoteKeys.CTRL || it.vk == CrossRemoteKeys.ALT || it.vk == CrossRemoteKeys.WIN }
            if (!ctrlOrAlt) {
                val shift = CrossRemoteKeys.SHIFT in latched || held.values.any { it.vk == CrossRemoteKeys.SHIFT }
                onTypingKey?.invoke(code, shift, capsLock)
            }
            stopRepeat()
            if (CrossRemoteKeys.repeats(code)) {
                repeating = key
                repeatingCode = code
                repeats.postDelayed(repeat, 450)
            }
        }

        private fun release(pointer: Int) {
            val key = held.remove(pointer) ?: return
            if (key.vk == MIC || key.vk == SEARCH) return // nothing is held down on the PC
            if (key.modifier) {
                if (held.values.any { it.vk == key.vk }) return
                holds.remove(key.vk)?.let { repeats.removeCallbacks(it) }
                // long pressed keys stay down; a tap (also on an already held key) releases
                val wasUnlatching = unlatching.remove(key.vk)
                if (wasUnlatching || key.vk !in latched) {
                    val wasCombined = combined.remove(key.vk)
                    latched.remove(key.vk)
                    // Cancel-release held modifiers if unused so Win/Alt do not fire a stray single-click
                    val op = if (wasUnlatching && !wasCombined) "kuc" else "ku"
                    send("$op ${key.vk}")
                }
                return
            }
            if (repeating === key) stopRepeat()
            val code = sent.remove(pointer) ?: key.vk
            if (code != 0) send("ku $code")
        }

        private fun stopRepeat() {
            repeating = null
            repeats.removeCallbacks(repeat)
        }

        fun reset() {
            stopRepeat()
            holds.values.forEach { repeats.removeCallbacks(it) }
            holds.clear()
            (held.entries.map { sent[it.key] ?: it.value.vk } + latched).toSet().filter { it > 0 }.forEach {
                val op = if (it in CrossRemoteKeys.MODIFIERS && it !in combined) "kuc" else "ku"
                send("$op $it")
            }
            sent.clear()
            held.clear()
            latched.clear()
            combined.clear()
            unlatching.clear()
            invalidate()
        }

        private companion object {
            /** The blue and yellow line around each key. Off for now; true brings the old look back. */
            const val KEY_RIMS = false
            const val FN = -1 // synced with the PC app session; hardware Fn+Esc cannot be injected via SendInput
            const val CAPS = 20
            const val MIC = -2
            const val SEARCH = -3
            /** What F1-F12 do while FN LOCK is on: label to show, and what is sent. */
            val FN_KEYS = mapOf(112 to ("MUTE" to "Mute"), 113 to ("VOL −" to "Volume down"),
                114 to ("VOL +" to "Volume up"), 115 to ("BRIGHT\n−" to "fn brightness-"),
                116 to ("BRIGHT\n+" to "fn brightness+"), 117 to ("TOUCH\nPAD" to "Ctrl+Win+F24"),
                118 to ("KEY\nLIGHT" to "fn kblight"), 119 to ("PROJECT" to "fn project"), 120 to ("LOCK" to "power lock"),
                121 to ("CAMERA" to "fn camera"), 122 to ("SNIP" to "Win+Shift+S"), 123 to ("MY\nASUS" to "fn myasus"))
            fun s(label: String, vk: Int, width: Float = 1f) = Key(label, vk, width, true)
        }
    }
}
