// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONException

/** The "Custom app" button of a shortcut: picking the app, and opening the Android ones. */
object CrossCustomApps {
    /** [entry] is what the button keeps: "app <id, package name or path>" or "phone <package>". */
    class App(val name: String, val entry: String, var icon: String = "", val picture: (() -> Drawable?)? = null)

    /** The list the PC sent: [{"n": name, "i": app id}]. */
    fun pcApps(json: String): List<App> = try {
        val all = JSONArray(json)
        (0 until all.length()).map { all.getJSONObject(it) }.map { App(it.optString("n"), "app ${it.optString("i")}") }
    } catch (_: JSONException) {
        emptyList()
    }

    fun openOnPhone(context: Context, packageName: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (intent == null) {
            Toast.makeText(context, "$packageName is not installed on this phone", Toast.LENGTH_LONG).show()
            return
        }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun pickPcApp(activity: Activity, back: () -> Unit, done: (App) -> Unit): Picker =
        Picker(activity, "PC software", "Search, or type a name, package name or path", { typed ->
                val file = typed.substringAfterLast('\\').substringAfterLast('/')
                App(file.removeSuffix(".exe").removeSuffix(".lnk").ifEmpty { typed }, "app $typed")
            }, back, done)

    fun pickPhoneApp(activity: Activity, back: () -> Unit, done: (App) -> Unit) {
        var apps = emptyList<App>()
        // the popup opens at once, the phone's apps are read behind it
        val picker = Picker(activity, "Android app", "Search, or type a package name", { typed ->
            apps.firstOrNull { it.entry == "phone $typed" } ?: App(typed.substringAfterLast('.'), "phone $typed")
        }, back, done)
        val manager = activity.packageManager
        Thread {
            val found = manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { info ->
                    val name = info.loadLabel(manager).toString()
                    App(name, "phone ${info.activityInfo.packageName}") { info.loadIcon(manager) }
                }
                .distinctBy { it.entry }
                .sortedBy { it.name.lowercase() }
            activity.runOnUiThread {
                apps = found
                picker.show(found)
            }
        }.start()
    }

    private fun picture(drawable: Drawable): Bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).also {
        drawable.setBounds(0, 0, 128, 128)
        drawable.draw(Canvas(it))
    }

    /** A searchable list of apps; what is typed can also be used as it is. */
    class Picker(
        activity: Activity, title: String, hintText: String,
        typed: (String) -> App, back: () -> Unit, done: (App) -> Unit
    ) {
        private val density = activity.resources.displayMetrics.density
        private var apps = emptyList<App>()
        var waiting = true
            private set
        private val search = CrossRemoteDialogs.styleInput(activity, EditText(activity).apply {
            hint = hintText
            setSingleLine()
        })
        private val message = TextView(activity).apply {
            text = "Loading apps…"
            textSize = 14f
            gravity = android.view.Gravity.CENTER
            setTextColor(CrossRemoteDialogs.DIM)
        }
        private val adapter = object : ArrayAdapter<App>(activity, android.R.layout.simple_list_item_1, mutableListOf()) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = super.getView(position, convertView, parent) as TextView
                val app = getItem(position)!!
                row.text = CrossRemoteDialogs.withIcon(activity, app.name, app.picture?.invoke(), 30, tint = false)
                row.setTextColor(android.graphics.Color.WHITE)
                row.gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
                row.background = CrossRemoteDialogs.glass(activity, 16, CrossGlass.FLAT)
                return row
            }
        }

        init {
            val list = ListView(activity).apply {
                divider = android.graphics.drawable.ColorDrawable(0x3387B9F0)
                dividerHeight = density.toInt().coerceAtLeast(1)
                selector = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            }
            list.adapter = adapter
            val box = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                val side = (16 * density).toInt()
                setPadding(side, side / 2, side, side / 2)
                addView(search)
                val middle = android.widget.FrameLayout(activity)
                middle.addView(list, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                middle.addView(message, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(middle, LinearLayout.LayoutParams(MATCH_PARENT, activity.resources.displayMetrics.heightPixels * 45 / 100))
            }
            val dialog = CrossRemoteDialogs.buildDialog(
                activity,
                title = title,
                body = box,
                neutralText = "Use typed",
                onNeutral = { dlg ->
                    val text = search.text.toString().trim()
                    if (text.isEmpty()) Toast.makeText(activity, "Type it in the box first", Toast.LENGTH_SHORT).show()
                    else {
                        val app = typed(text)
                        app.picture?.invoke()?.let { app.icon = CrossControl.encodeIcon(picture(it)) }
                        dlg.dismiss()
                        done(app)
                    }
                },
                negativeText = "Back",
                onNegative = { dlg -> dlg.dismiss(); back() }
            )
            fun choose(app: App) {
                app.picture?.invoke()?.let { app.icon = CrossControl.encodeIcon(picture(it)) }
                dialog.dismiss()
                done(app)
            }
            list.setOnItemClickListener { _, _, position, _ -> adapter.getItem(position)?.let { choose(it) } }
            search.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = filter()
                override fun afterTextChanged(s: Editable?) {}
            })
        }

        fun show(all: List<App>) {
            apps = all
            waiting = false
            message.text = "No apps in the list; type the name instead"
            filter()
        }

        private fun filter() {
            val wanted = search.text.toString().trim()
            adapter.clear()
            adapter.addAll(apps.filter { it.name.contains(wanted, true) || it.entry.contains(wanted, true) })
            message.visibility = if (apps.isEmpty()) View.VISIBLE else View.GONE
        }
    }
}
