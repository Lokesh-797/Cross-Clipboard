// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import helium314.keyboard.latin.utils.prefs
import kotlin.math.roundToInt

/** The key press vibration of the remote keyboard and shortcut keys. */
class CrossVibration(context: Context, private val duration: Int = context.prefs().getInt(PREF, DEFAULT),
                     private val strength: Float = 1f) { // below 1: a softer bump
    private val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    @Suppress("DEPRECATION")
    fun tick() {
        if (duration <= 0) return
        // softer: a lower amplitude where the motor can do that, otherwise a shorter bump
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val byAmplitude = strength < 1f && vibrator?.hasAmplitudeControl() == true
            val time = if (byAmplitude) duration else (duration * strength).roundToInt().coerceAtLeast(1)
            val amplitude = if (byAmplitude) (255 * strength).roundToInt() else VibrationEffect.DEFAULT_AMPLITUDE
            vibrator?.vibrate(VibrationEffect.createOneShot(time.toLong(), amplitude))
        } else vibrator?.vibrate((duration * strength).roundToInt().coerceAtLeast(1).toLong())
    }

    companion object {
        const val PREF = "cross_remote_vibration" // ms, 0 = off
        const val DEFAULT = 20
    }
}
