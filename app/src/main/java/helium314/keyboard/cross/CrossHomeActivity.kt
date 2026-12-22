// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.inputmethod.InputMethodManager
import helium314.keyboard.latin.utils.UncachedInputMethodManagerUtils
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SettingsActivity

/** The app icon opens the last used tab (defaults to Devices on fresh install; keyboard setup is asked only when needed). */
class CrossHomeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = when (prefs().getInt(CrossScreen.LAST_TAB, 1)) {
            0 -> CrossFilesActivity::class.java
            2 -> CrossKeyboardSettingsActivity::class.java
            3 -> CrossSyncActivity::class.java
            else -> CrossDevicesActivity::class.java
        }
        startActivity(Intent(this, target))
        finish()
    }
}
