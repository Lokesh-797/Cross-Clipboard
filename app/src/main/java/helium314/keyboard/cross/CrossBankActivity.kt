// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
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
        card {
            toggle("Auto Banking mode", CrossBankMode.isOn(this@CrossBankActivity)) {
                prefs().edit { putBoolean(CrossBankMode.PREF_ON, it) }
                CrossBankMode.sync(this@CrossBankActivity)
                if (it && !(CrossBankMode.canSeeApps(this@CrossBankActivity) && CrossBankMode.canSwitch(this@CrossBankActivity)))
                    toast("Complete step 1 and 2 below")
            }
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
        card("3. Banking apps (${CrossBankMode.apps(this).size} chosen)") {
            val all = apps
            if (all == null) note("Loading apps…")
            else {
                val chosen = CrossBankMode.apps(this@CrossBankActivity)
                // chosen apps first, then those that look like banking or payment apps
                val likely = Regex("bank|upi|pay|wallet|bhim|yono|paytm|phonepe|money", RegexOption.IGNORE_CASE)
                all.sortedBy { (id, name) -> if (id in chosen) 0 else if (likely.containsMatchIn("$name $id")) 1 else 2 }
                    .forEach { (id, name) ->
                        toggle(name, id in chosen) { on ->
                            val now = CrossBankMode.apps(this@CrossBankActivity)
                            prefs().edit { putStringSet(CrossBankMode.PREF_APPS, if (on) now + id else now - id) }
                        }
                    }
            }
        }
    }
}
