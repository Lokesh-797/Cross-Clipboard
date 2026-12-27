// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import helium314.keyboard.latin.utils.prefs

/** The key press vibration of the remote keyboard and shortcut keys. */
class CrossVibration(context: Context, private val duration: Int = context.prefs().getInt(PREF, DEFAULT)) {
    private val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    @Suppress("DEPRECATION")
    fun tick() {
        if (duration <= 0) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            vibrator?.vibrate(VibrationEffect.createOneShot(duration.toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
        else vibrator?.vibrate(duration.toLong())
    }

    companion object {
        const val PREF = "cross_remote_vibration" // ms, 0 = off
        const val DEFAULT = 20
    }
}
