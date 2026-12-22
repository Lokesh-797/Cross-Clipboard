// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.content.edit
import helium314.keyboard.dictionarypack.DictionaryPackConstants
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.latin.checkVersionUpgrade
import helium314.keyboard.latin.common.FileUtils
import helium314.keyboard.latin.database.Database
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.transferOldPinnedClips
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import helium314.keyboard.latin.utils.ExecutorUtils
import helium314.keyboard.latin.utils.LayoutUtilsCustom
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.protectedPrefs
import helium314.keyboard.settings.preferences.PREFS_FILE_NAME
import helium314.keyboard.settings.preferences.PROTECTED_PREFS_FILE_NAME
import helium314.keyboard.settings.preferences.backupFilePatterns
import helium314.keyboard.settings.preferences.readJsonLinesToSettings
import helium314.keyboard.settings.preferences.restoreEntryToDir
import helium314.keyboard.settings.preferences.settingsToJsonStream
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Full ZIP backup & restore matching HeliBoard's format (clipboard, dicts, layouts, user history, db & preferences; never exports secret keys). */
class CrossBackupActivity : CrossScreen() {
    override val heading = "Backup & Restore"
    override val tab get() = 3

    private fun isSecretKey(key: String?): Boolean =
        key == null ||
            key == "cross_group_key" ||
            key == "cross_peer_keys" ||
            key == "cross_revoked_ids" ||
            key.startsWith("cross_key_") ||
            key.startsWith("cross_pin_")

    private fun exportZip(uri: Uri) {
        val ctx = this
        val filesDir = ctx.filesDir ?: return
        val filesPath = filesDir.path + File.separator
        val files = filesDir.walk().filter { f ->
            val path = f.path.replace(filesPath, "")
            f.isFile && backupFilePatterns.any { path.matches(it) }
        }.toList()
        val protectedFilesDir = DeviceProtectedUtils.getFilesDir(ctx)
        val protectedFilesPath = protectedFilesDir.path + File.separator
        val protectedFiles = protectedFilesDir.walk().filter { f ->
            val path = f.path.replace(protectedFilesPath, "")
            f.isFile && backupFilePatterns.any { path.matches(it) }
        }.toList()

        ExecutorUtils.getBackgroundExecutor(ExecutorUtils.KEYBOARD).execute {
            try {
                contentResolver.openOutputStream(uri)?.use { os ->
                    ZipOutputStream(os).use { zip ->
                        files.forEach { f ->
                            FileInputStream(f).buffered().use { ins ->
                                zip.putNextEntry(ZipEntry(f.path.replace(filesPath, "")))
                                ins.copyTo(zip, 4096)
                                zip.closeEntry()
                            }
                        }
                        protectedFiles.forEach { f ->
                            FileInputStream(f).buffered().use { ins ->
                                zip.putNextEntry(ZipEntry(f.path.replace(protectedFilesDir.path, "unprotected")))
                                ins.copyTo(zip, 4096)
                                zip.closeEntry()
                            }
                        }
                        val dbFile = ctx.getDatabasePath(Database.NAME)
                        if (dbFile.exists()) {
                            FileInputStream(dbFile).buffered().use { ins ->
                                zip.putNextEntry(ZipEntry(Database.NAME))
                                ins.copyTo(zip, 4096)
                                zip.closeEntry()
                            }
                        }
                        val filteredPrefs = ctx.prefs().all.filterKeys { !isSecretKey(it) }
                        zip.putNextEntry(ZipEntry(PREFS_FILE_NAME))
                        settingsToJsonStream(filteredPrefs, zip)
                        zip.closeEntry()
                        zip.putNextEntry(ZipEntry(PROTECTED_PREFS_FILE_NAME))
                        settingsToJsonStream(ctx.protectedPrefs().all, zip)
                        zip.closeEntry()
                    }
                }
                runOnUiThread {
                    if (!isFinishing) Toast.makeText(this, "Full ZIP backup saved", Toast.LENGTH_LONG).show()
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    if (!isFinishing) Toast.makeText(this, "Backup failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun restoreZip(uri: Uri) {
        val ctx = this
        ExecutorUtils.getBackgroundExecutor(ExecutorUtils.KEYBOARD).execute {
            val restoredDb = ctx.getDatabasePath(Database.NAME + "_restored")
            val oldPrefs = ctx.prefs().all.toMap()
            val secretSnapshot = oldPrefs.filterKeys { isSecretKey(it) }
            val filesDir = ctx.filesDir!!
            val protectedFilesDir = DeviceProtectedUtils.getFilesDir(ctx)
            val filesDirBackup = File(filesDir.absolutePath + "_bak")
            val protectedDirBackup = File(protectedFilesDir.absolutePath + "_bak")
            filesDirBackup.deleteRecursively()
            protectedDirBackup.deleteRecursively()
            filesDir.renameTo(filesDirBackup)
            protectedFilesDir.renameTo(protectedDirBackup)
            try {
                var anyMatch = false
                contentResolver.openInputStream(uri)?.use { ins ->
                    ZipInputStream(ins).use { zip ->
                        var entry: ZipEntry? = zip.nextEntry
                        LayoutUtilsCustom.onLayoutFileChanged()
                        Settings.getInstance().stopListener()
                        while (entry != null) {
                            when {
                                entry.name.startsWith("unprotected${File.separator}") -> {
                                    val adj = entry.name.substringAfter("unprotected${File.separator}")
                                    if (backupFilePatterns.any { adj.matches(it) }) {
                                        restoreEntryToDir(zip, protectedFilesDir, adj)
                                    }
                                    anyMatch = true
                                }
                                backupFilePatterns.any { entry.name.matches(it) } -> {
                                    restoreEntryToDir(zip, filesDir, entry.name)
                                    anyMatch = true
                                }
                                entry.name == Database.NAME -> {
                                    FileUtils.copyStreamToNewFile(zip, restoredDb)
                                    anyMatch = true
                                }
                                entry.name == PREFS_FILE_NAME -> {
                                    val lines = String(zip.readBytes()).split("\n")
                                    val prefs = ctx.prefs()
                                    prefs.edit { clear() }
                                    readJsonLinesToSettings(lines, prefs)
                                    // Preserve device pairing encryption keys across restores
                                    prefs.edit {
                                        secretSnapshot.forEach { (k, v) ->
                                            when (v) {
                                                is String -> putString(k, v)
                                                is Int -> putInt(k, v)
                                                is Long -> putLong(k, v)
                                                is Float -> putFloat(k, v)
                                                is Boolean -> putBoolean(k, v)
                                                is Set<*> -> putStringSet(k, v.filterIsInstance<String>().toSet())
                                            }
                                        }
                                    }
                                    anyMatch = true
                                }
                                entry.name == PROTECTED_PREFS_FILE_NAME -> {
                                    val lines = String(zip.readBytes()).split("\n")
                                    val p = ctx.protectedPrefs()
                                    p.edit { clear() }
                                    readJsonLinesToSettings(lines, p)
                                    anyMatch = true
                                }
                            }
                            zip.closeEntry()
                            entry = zip.nextEntry
                        }
                    }
                }
                if (!anyMatch) throw Exception("No valid backup entries found in ZIP")
                if (restoredDb.exists()) Database.copyFromDb(restoredDb, ctx)
                filesDirBackup.deleteRecursively()
                protectedDirBackup.deleteRecursively()
                checkVersionUpgrade(ctx)
                transferOldPinnedClips(ctx)
                Settings.getInstance().startListener()
                SubtypeSettings.reloadEnabledSubtypes(ctx)
                sendBroadcast(Intent(DictionaryPackConstants.NEW_DICTIONARY_INTENT_ACTION))
                LayoutUtilsCustom.onLayoutFileChanged()
                LayoutUtilsCustom.removeMissingLayouts(ctx)
                SupportedEmojis.load(ctx)
                CrossPrefs.load(ctx)
                CrossSync.syncAllowedClipIdsToCore(ctx)
                KeyboardSwitcher.getInstance().setThemeNeedsReload()
                runOnUiThread {
                    if (!isFinishing) {
                        Toast.makeText(this, "Full backup restored", Toast.LENGTH_LONG).show()
                        rebuild()
                    }
                }
            } catch (t: Throwable) {
                filesDir.deleteRecursively()
                filesDirBackup.renameTo(filesDir)
                protectedFilesDir.deleteRecursively()
                protectedDirBackup.renameTo(protectedFilesDir)
                ctx.prefs().edit {
                    clear()
                    oldPrefs.forEach { (k, v) ->
                        when (v) {
                            is String -> putString(k, v)
                            is Int -> putInt(k, v)
                            is Long -> putLong(k, v)
                            is Float -> putFloat(k, v)
                            is Boolean -> putBoolean(k, v)
                            is Set<*> -> putStringSet(k, v.filterIsInstance<String>().toSet())
                        }
                    }
                }
                Settings.getInstance().startListener()
                runOnUiThread {
                    if (!isFinishing) Toast.makeText(this, "Restore failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK) return
        val uri: Uri = data?.data ?: return
        if (requestCode == 41) exportZip(uri)
        else if (requestCode == 42) restoreZip(uri)
    }

    override fun tabHeader(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(10), 0, dp(8))
        addView(label("Backup & Restore", 24f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    override fun content() {
        card {
            addView(label("Full Backup (ZIP)", 18f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            addSpaced(label(
                "Saves everything into a single ZIP file using the file picker:\n" +
                    "• App & keyboard preferences (preferences.json, protected_preferences.json)\n" +
                    "• Pinned clipboard items & images (clipboard/)\n" +
                    "• Dictionaries & typing history (dicts/, UserHistoryDictionary.*)\n" +
                    "• Custom layouts, fonts, backgrounds & database (unprotected/, heliboard.db)\n\n" +
                    "Device encryption keys are never exported and stay preserved during restore.",
                12.5f, SECONDARY
            ), 8)
            addSpaced(fancyButton("Export Backup ZIP") {
                val date = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Calendar.getInstance().time)
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    putExtra(Intent.EXTRA_TITLE, "Cross_Keyboard_backup_$date.zip")
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, 41)
            }, 14)
        }

        card {
            addView(label("Restore Backup (ZIP)", 18f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            addSpaced(label(
                "Select a previously exported ZIP backup to restore all app and keyboard settings, layouts, dictionaries, and clipboard data.",
                12.5f, SECONDARY
            ), 8)
            addSpaced(fancyButton("Import Backup ZIP") {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/octet-stream"))
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, 42)
            }, 14)
        }
    }
}
