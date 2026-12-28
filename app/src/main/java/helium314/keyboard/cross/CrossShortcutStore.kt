// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.core.content.edit
import helium314.keyboard.latin.utils.prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

/** One control on a shortcut screen; position and size are percent of the control area. */
class CrossControl(var type: String) {
    var name = ""
    var icon = "" // small PNG, base64
    var keys = mutableListOf<String>()
    var useScript = false
    var script = ""
    var mode = ""
    var x = 2
    var y = 2
    var w = 22
    var h = 11
    var confirm = false

    fun toJson(): JSONObject = JSONObject().put("type", type).put("name", name).put("icon", icon)
        .put("keys", JSONArray(keys)).put("useScript", useScript).put("script", script).put("mode", mode)
        .put("x", x).put("y", y).put("w", w).put("h", h)
        .put("confirm", confirm)

    fun copy() = from(toJson())

    fun bitmap() = decodeIcon(icon)

    companion object {
        fun from(o: JSONObject) = CrossControl(o.optString("type", "button")).apply {
            name = o.optString("name")
            icon = o.optString("icon")
            o.optJSONArray("keys")?.let { a -> keys = (0 until a.length()).map { a.optString(it) }.toMutableList() }
            useScript = o.optBoolean("useScript")
            script = o.optString("script")
            mode = o.optString("mode")
            w = o.optInt("w", 22).coerceIn(5, 100)
            h = o.optInt("h", 14).coerceIn(4, 100)
            x = o.optInt("x", 2).coerceIn(0, 100 - w)
            y = o.optInt("y", 2).coerceIn(0, 100 - h)
            confirm = o.optBoolean("confirm")
        }

        /** A pause between two keystrokes is kept in the key list as "wait <ms>". */
        fun waitOf(entry: String): Long? =
            if (entry.startsWith("wait ")) entry.substring(5).toLongOrNull()?.coerceIn(0, 30_000) else null

        fun decodeIcon(data: String): Bitmap? = if (data.isEmpty()) null else try {
            val bytes = Base64.decode(data, Base64.NO_WRAP)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: IllegalArgumentException) {
            null
        }

        fun encodeIcon(source: Bitmap): String {
            val scale = 128f / maxOf(source.width, source.height)
            val small = if (scale >= 1f) source else Bitmap.createScaledBitmap(source,
                maxOf(1, (source.width * scale).toInt()), maxOf(1, (source.height * scale).toInt()), true)
            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.PNG, 100, out)
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }
    }
}

class CrossShortcut(val id: String = UUID.randomUUID().toString()) {
    var name = ""
    var icon = "" // picture chosen when saving, small PNG, base64

    fun bitmap() = CrossControl.decodeIcon(icon)

    var pad = CrossPadSplit.AUTO // largest touchpad height, percent; AUTO fills below the controls
    val controls = mutableListOf<CrossControl>()
}

/** Saved shortcuts, kept in the preferences so the backup ZIP contains them. */
object CrossShortcutStore {
    private const val PREF = "cross_shortcuts"

    fun load(context: Context): MutableList<CrossShortcut> = try {
        val all = JSONArray(context.prefs().getString(PREF, "[]") ?: "[]")
        (0 until all.length()).map { i ->
            val o = all.getJSONObject(i)
            CrossShortcut(o.getString("id")).apply {
                name = o.optString("name")
                icon = o.optString("icon")
                pad = o.optInt("padLimit", CrossPadSplit.AUTO).coerceIn(CrossPadSplit.MIN, CrossPadSplit.AUTO)
                val list = o.optJSONArray("controls") ?: JSONArray()
                for (j in 0 until list.length()) controls.add(CrossControl.from(list.getJSONObject(j)))
                // older saves measured the controls against the area above the touchpad: keep their size
                if (!o.has("padLimit")) {
                    val above = 100 - o.optInt("pad", 30).coerceIn(10, 75)
                    controls.forEach {
                        it.y = it.y * above / CrossPadSplit.CANVAS
                        it.h = maxOf(4, it.h * above / CrossPadSplit.CANVAS)
                    }
                }
                // nothing may reach under the touchpad: a shortcut that does is squeezed as a whole
                val low = controls.maxOfOrNull { it.y + it.h } ?: 0
                if (low > CrossPadSplit.BOTTOM) controls.forEach {
                    it.h = maxOf(4, it.h * CrossPadSplit.BOTTOM / low)
                    it.y = minOf(it.y * CrossPadSplit.BOTTOM / low, CrossPadSplit.BOTTOM - it.h)
                }
            }
        }.toMutableList()
    } catch (_: Exception) {
        mutableListOf()
    }

    private fun write(context: Context, all: List<CrossShortcut>) {
        val array = JSONArray()
        all.forEach { s ->
            array.put(JSONObject().put("id", s.id).put("name", s.name).put("icon", s.icon).put("padLimit", s.pad)
                .put("controls", JSONArray(s.controls.map { it.toJson() })))
        }
        context.prefs().edit { putString(PREF, array.toString()) }
    }

    /** Replaces the shortcut with the same id, or adds it at the end. */
    fun save(context: Context, shortcut: CrossShortcut) {
        val all = load(context)
        val at = all.indexOfFirst { it.id == shortcut.id }
        if (at >= 0) all[at] = shortcut else all.add(shortcut)
        write(context, all)
    }

    fun delete(context: Context, id: String) = write(context, load(context).filter { it.id != id })
}
