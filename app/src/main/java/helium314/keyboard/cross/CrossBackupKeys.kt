// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.SharedPreferences

/**
 * Preferences that belong to this phone alone: encryption keys, its own device id and everything that names a
 * paired device. They are never written to a backup, and a restore keeps the values the phone already has.
 */
object CrossBackupKeys {
    private val exact = setOf(
        "cross_sync_key", "cross_group_key", "cross_peer_keys", "cross_revoked_ids",
        "cross_sync_device", "cross_sync_saved", "cross_default_device", "cross_sync_last_ip", "cross_resume_map"
    )
    private val prefixes = listOf("cross_pin_", "cross_auto_save_", "cross_clip_sync_", "cross_key_")
    /** Keyboard customisations that only look like they start with a key prefix. */
    private val settings = setOf("cross_key_colors", "cross_key_map", "cross_key_sizes")

    fun isDeviceOnly(key: String?): Boolean =
        key == null || (key !in settings && (key in exact || prefixes.any { key.startsWith(it) }))

    /** Call after a backup was read into [prefs]: drops whatever device data it carried and puts back [before]. */
    fun keepDeviceData(prefs: SharedPreferences, before: Map<String, Any?>) {
        val edit = prefs.edit()
        prefs.all.keys.filter { isDeviceOnly(it) }.forEach { edit.remove(it) }
        before.filterKeys { isDeviceOnly(it) }.forEach { (k, v) ->
            when (v) {
                is String -> edit.putString(k, v)
                is Int -> edit.putInt(k, v)
                is Long -> edit.putLong(k, v)
                is Float -> edit.putFloat(k, v)
                is Boolean -> edit.putBoolean(k, v)
                is Set<*> -> edit.putStringSet(k, v.filterIsInstance<String>().toSet())
            }
        }
        edit.apply()
    }
}
