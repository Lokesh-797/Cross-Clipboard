// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.inputmethod.InputMethodManager
import helium314.keyboard.latin.utils.UncachedInputMethodManagerUtils
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SettingsActivity

/** The app icon opens this: the setup wizard until the keyboard is enabled, then the tab used last. */
class CrossHomeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val ready = UncachedInputMethodManagerUtils.isThisImeCurrent(this, imm) && UncachedInputMethodManagerUtils.isThisImeEnabled(this, imm)
        val target = if (!ready) SettingsActivity::class.java // shows the welcome wizard
        else when (prefs().getInt(CrossScreen.LAST_TAB, 0)) {
            1 -> CrossDevicesActivity::class.java
            2 -> CrossKeyboardSettingsActivity::class.java
            3 -> CrossSyncActivity::class.java
            else -> CrossFilesActivity::class.java
        }
        startActivity(Intent(this, target))
        finish()
    }
}
