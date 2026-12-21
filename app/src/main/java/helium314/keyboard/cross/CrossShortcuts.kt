// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.UserDictionary
import java.util.Locale

/**
 * Personal dictionary shortcuts ("omw" -> "On my way"). The native dictionary does store them, but scores them
 * below ordinary words, so they never reached the suggestion strip. This keeps a small in-memory copy of the
 * shortcuts and lets the suggestion code put the expansion right next to the typed word.
 */
object CrossShortcuts {
    private class Entry(val word: String, val locale: String?)

    @Volatile private var shortcuts: Map<String, List<Entry>> = emptyMap()
    @Volatile private var started = false

    @JvmStatic
    @Synchronized
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        reload(app)
        try {
            app.contentResolver.registerContentObserver(UserDictionary.Words.CONTENT_URI, true,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) = reload(app)
                })
        } catch (e: Exception) {
            android.util.Log.w("CrossShortcuts", "cannot watch the personal dictionary", e)
        }
    }

    private fun reload(app: Context) {
        Thread {
            try {
                val map = HashMap<String, MutableList<Entry>>()
                app.contentResolver.query(UserDictionary.Words.CONTENT_URI,
                    arrayOf(UserDictionary.Words.WORD, UserDictionary.Words.SHORTCUT, UserDictionary.Words.LOCALE),
                    "${UserDictionary.Words.SHORTCUT} IS NOT NULL AND ${UserDictionary.Words.SHORTCUT} != ''", null, null)?.use {
                    while (it.moveToNext()) {
                        val word = it.getString(0) ?: continue
                        val shortcut = it.getString(1)?.trim()?.lowercase() ?: continue
                        if (shortcut.isEmpty() || word.isEmpty()) continue
                        map.getOrPut(shortcut) { ArrayList() }.add(Entry(word, it.getString(2)))
                    }
                }
                shortcuts = map
            } catch (e: Exception) {
                android.util.Log.w("CrossShortcuts", "cannot read the personal dictionary", e)
            }
        }.start()
    }

    /** Words the typed text is a shortcut for (entries without a language count for every language). */
    @JvmStatic
    fun expansionsFor(typed: String, locale: Locale?): List<String> {
        if (typed.isEmpty()) return emptyList()
        val found = shortcuts[typed.lowercase()] ?: return emptyList()
        return found.filter {
            val l = it.locale
            l.isNullOrEmpty() || locale == null || l.equals(locale.toString(), true) || l.substringBefore('_').equals(locale.language, true)
        }.map { it.word }.distinct()
    }
}
