// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.edit
import helium314.keyboard.latin.utils.prefs

/** Settings tab > Auto Banking mode: the switch, the two permissions and the apps. */
class CrossBankActivity : CrossScreen() {
    override val heading = "Auto Banking mode"
    override val tab get() = 3
    private var apps: List<Pair<String, String>>? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun tabHeader(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(10), 0, dp(8))
        addView(label(heading, 24f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    override fun onResume() {
        super.onResume()
        CrossBankMode.sync(this)
        refreshOnReturn() // permissions may have changed in the phone's settings
        if (apps == null) Thread {
            val found = CrossBankMode.launchable(this)
            runOnUiThread { apps = found; if (!isFinishing) rebuild() }
        }.start()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun content() {
        val seeing = CrossBankMode.canSeeApps(this)
        val switching = CrossBankMode.canSwitch(this)
        val ready = seeing && switching
        // a permission taken back turns the mode off
        if (!ready && CrossBankMode.isOn(this)) {
            prefs().edit { putBoolean(CrossBankMode.PREF_ON, false) }
            CrossBankMode.sync(this)
        }
        card {
            var switch: Switch? = null
            switch = toggle("Auto Banking mode", CrossBankMode.isOn(this@CrossBankActivity)) {
                if (it && !ready) {
                    switch?.isChecked = false
                    toast("Give the permissions of step 1 and 2 first")
                } else {
                    prefs().edit { putBoolean(CrossBankMode.PREF_ON, it) }
                    CrossBankMode.sync(this@CrossBankActivity)
                }
            }
            if (!ready) note("Can be turned on after step 1 and 2 are done.")
            note("When a chosen app opens, Cross Keyboard is switched off and your other keyboard is used. " +
                "It comes back when you leave that app. Clipboard sync pauses meanwhile.")
        }
        card("1. Usage access " + if (seeing) "✓" else "(needed)") {
            note("Lets the app see which app is open.")
            if (!seeing) button("Allow usage access", primary = true) {
                try {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                } catch (_: Exception) {
                    toast("Open Settings and search for Usage access")
                }
            }
        }
        card("2. Keyboard switching " + if (switching) "✓" else "(needed)") {
            if (!switching) {
                note("Only once: turn on USB debugging, connect the phone to a PC with ADB and run this command. " +
                    "Afterwards turn USB debugging and Developer options off again.")
                text(CrossBankMode.adbCommand(this@CrossBankActivity), 13f).setTextIsSelectable(true)
                button("Copy command") {
                    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(
                        ClipData.newPlainText("ADB command", CrossBankMode.adbCommand(this@CrossBankActivity)))
                    toast("Command copied")
                }
                button("Check again") { CrossBankMode.sync(this@CrossBankActivity); rebuild() }
            } else {
                note("Permission is given.")
                button("Test: keyboard off for 5 seconds") {
                    val context = applicationContext
                    if (!CrossBankMode.pause(context)) toast("Could not switch. Is Cross Keyboard enabled, and is there another keyboard?")
                    else {
                        toast("Cross Keyboard is off for 5 seconds")
                        handler.postDelayed({
                            toast(if (CrossBankMode.resume(context)) "Cross Keyboard is on again"
                                else "Could not switch it on; enable it in Settings")
                        }, 5000)
                    }
                }
            }
        }
        val chosen = CrossBankMode.apps(this)
        card("3. Banking apps (${chosen.size} chosen)") {
            val names = apps?.filter { it.first in chosen }?.joinToString { it.second }
            note(if (chosen.isEmpty()) "No app chosen yet." else names ?: "Loading apps…")
            button("Choose apps", primary = true) { chooseApps() }
        }
    }

    /** A popup with every app of the phone, a search box and a tick on the chosen ones. */
    private fun chooseApps() {
        val all = apps ?: return toast("Apps are still loading")
        val chosen = CrossBankMode.apps(this).toMutableSet()
        // chosen apps first, then those that look like banking or payment apps
        val likely = Regex("bank|upi|pay|wallet|bhim|yono|paytm|phonepe|money", RegexOption.IGNORE_CASE)
        val sorted = all.sortedBy { (id, name) ->
            if (id in chosen) 0 else if (likely.containsMatchIn("$name $id")) 1 else 2
        }
        val icons = HashMap<String, Drawable?>()
        val search = CrossRemoteDialogs.styleInput(this, EditText(this).apply {
            hint = "Search apps"
            setSingleLine()
        })
        val adapter = object : ArrayAdapter<Pair<String, String>>(this, android.R.layout.simple_list_item_1, sorted.toMutableList()) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = super.getView(position, convertView, parent) as TextView
                val (id, name) = getItem(position)!!
                val picture = icons.getOrPut(id) {
                    try { packageManager.getApplicationIcon(id) } catch (_: Exception) { null }
                }
                row.text = CrossRemoteDialogs.withIcon(context, if (id in chosen) "$name   ✓" else name, picture, 30, tint = false)
                row.setTextColor(if (id in chosen) 0xFF6CB8FF.toInt() else Color.WHITE)
                row.gravity = Gravity.CENTER_VERTICAL or Gravity.START
                row.background = CrossRemoteDialogs.glass(context, 16, CrossGlass.FLAT)
                row.isSelected = id in chosen
                return row
            }
        }
        val list = ListView(this).apply {
            divider = ColorDrawable(0x3387B9F0)
            dividerHeight = dp(1)
            selector = ColorDrawable(Color.TRANSPARENT)
            this.adapter = adapter
            setOnItemClickListener { _, _, position, _ ->
                val id = adapter.getItem(position)!!.first
                if (!chosen.remove(id)) chosen.add(id)
                adapter.notifyDataSetChanged()
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val wanted = s?.toString()?.trim().orEmpty()
                adapter.clear()
                adapter.addAll(sorted.filter { it.second.contains(wanted, true) || it.first.contains(wanted, true) })
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(search)
            addView(list, LinearLayout.LayoutParams(-1, resources.displayMetrics.heightPixels * 45 / 100))
        }
        CrossRemoteDialogs.buildDialog(this, title = "Choose apps", body = body,
            positiveText = "Done",
            onPositive = { dialog ->
                prefs().edit { putStringSet(CrossBankMode.PREF_APPS, chosen) }
                dialog.dismiss()
                rebuild()
            },
            negativeText = "Back",
            onNegative = { it.dismiss() }
        )
    }
}
