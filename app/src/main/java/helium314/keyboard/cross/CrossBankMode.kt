// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.content.edit
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs

/**
 * Auto Banking mode: while one of the chosen apps is in front, this keyboard is really switched off (taken out of
 * the phone's enabled keyboards, another one made the default) and it is switched on again after leaving that app.
 * Needs "Usage access" to see which app is in front, and WRITE_SECURE_SETTINGS (given once with ADB).
 */
object CrossBankMode {
    const val PREF_ON = "cross_bank_mode"
    const val PREF_APPS = "cross_bank_apps"
    private const val PREF_PAUSED = "cross_bank_paused"
    private const val PREF_ENTRY = "cross_bank_entry" // our part of the enabled keyboards list
    private const val PREF_DEFAULT = "cross_bank_default" // set when we were the default keyboard
    private const val TAG = "CrossBankMode"

    fun isOn(context: Context) = context.prefs().getBoolean(PREF_ON, false)
    fun isPaused(context: Context) = context.prefs().getBoolean(PREF_PAUSED, false)
    fun apps(context: Context): Set<String> = context.prefs().getStringSet(PREF_APPS, null) ?: emptySet()

    fun canSwitch(context: Context) = context.checkCallingOrSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
        PackageManager.PERMISSION_GRANTED

    fun canSeeApps(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 21) return false
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT &&
            context.checkCallingOrSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
    }

    /** Starts or stops the watcher to fit the setting; never leaves the keyboard switched off behind it. */
    @JvmStatic
    fun sync(context: Context) {
        if (isOn(context) && canSwitch(context) && canSeeApps(context)) CrossBankService.start(context)
        else {
            CrossBankService.stop(context)
            if (isPaused(context)) resume(context)
        }
    }

    @JvmStatic
    fun keepsProcess(context: Context) = isOn(context) || isPaused(context)

    /** The enabled keyboards [list] ("id;subtype:id2") without those of [ids]. */
    fun without(list: String, ids: Collection<String>) =
        list.split(':').filter { it.isNotEmpty() && it.substringBefore(';') !in ids }.joinToString(":")

    /** [list] with [entries] added, each keyboard only once. */
    fun with(list: String, entries: String): String {
        val added = entries.split(':').filter { it.isNotEmpty() }
        val rest = without(list, added.map { it.substringBefore(';') })
        return (listOf(rest) + added).filter { it.isNotEmpty() }.joinToString(":")
    }

    private fun isSystem(info: InputMethodInfo) =
        info.serviceInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0

    private fun enabledList(context: Context, imm: InputMethodManager): String {
        val stored = try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_INPUT_METHODS)
        } catch (_: SecurityException) {
            null // newer Android versions do not let every app read it
        }
        return if (stored.isNullOrEmpty()) imm.enabledInputMethodList.joinToString(":") { it.id } else stored
    }

    /** Switches this keyboard off. False if that could not be done, e.g. there is no other keyboard to use. */
    fun pause(context: Context): Boolean {
        if (isPaused(context)) return true
        if (!canSwitch(context)) return false
        return try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            val enabled = imm.enabledInputMethodList
            val ours = enabled.filter { it.packageName == context.packageName }.map { it.id }
            if (ours.isEmpty()) return false // not in use, nothing to hide
            val others = enabled.filter { it.packageName != context.packageName }
            // never leave the phone without a keyboard
            val other = others.firstOrNull { isSystem(it) && !it.id.contains("voice", true) }
                ?: imm.inputMethodList.firstOrNull { it.packageName != context.packageName && isSystem(it) && !it.id.contains("voice", true) }
                ?: others.firstOrNull() ?: return false
            val resolver = context.contentResolver
            val list = enabledList(context, imm)
            val current = Settings.Secure.getString(resolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            val entry = list.split(':').filter { it.substringBefore(';') in ours }.joinToString(":")
            // remembered first: if anything goes wrong after this, resume() can still put it back
            context.prefs().edit(commit = true) {
                putBoolean(PREF_PAUSED, true)
                putString(PREF_ENTRY, entry.ifEmpty { ours.joinToString(":") })
                putString(PREF_DEFAULT, current?.takeIf { it in ours })
            }
            var remaining = without(list, ours)
            if (remaining.split(':').none { it.substringBefore(';') == other.id }) remaining = with(remaining, other.id)
            if (current == null || current in ours)
                Settings.Secure.putString(resolver, Settings.Secure.DEFAULT_INPUT_METHOD, other.id)
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_INPUT_METHODS, remaining)
            true
        } catch (e: Exception) {
            Log.w(TAG, "could not switch the keyboard off", e)
            resume(context)
            false
        }
    }

    /** Switches this keyboard on again, and makes it the default again if it was. */
    fun resume(context: Context): Boolean {
        if (!isPaused(context)) return true
        return try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            val resolver = context.contentResolver
            val entry = context.prefs().getString(PREF_ENTRY, null).orEmpty()
            val previous = context.prefs().getString(PREF_DEFAULT, null)
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_INPUT_METHODS, with(enabledList(context, imm), entry))
            context.prefs().edit { putBoolean(PREF_PAUSED, false) }
            // the system takes the new list in first, only then it accepts us as the default
            if (previous != null) Handler(Looper.getMainLooper()).postDelayed({
                try {
                    Settings.Secure.putString(resolver, Settings.Secure.DEFAULT_INPUT_METHOD, previous)
                } catch (e: Exception) {
                    Log.w(TAG, "could not make the keyboard the default again", e)
                }
            }, 400)
            true
        } catch (e: Exception) {
            Log.w(TAG, "could not switch the keyboard on", e)
            false
        }
    }

    fun adbCommand(context: Context) =
        "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS"

    /** Apps that can be opened, as package name and label. */
    fun launchable(context: Context): List<Pair<String, String>> {
        val manager = context.packageManager
        return manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(manager).toString() }
            .filter { it.first != context.packageName }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
    }
}
