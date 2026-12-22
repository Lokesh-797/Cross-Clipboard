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
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.utils.prefs
import org.json.JSONArray
import org.json.JSONObject

/** Full backup & restore screen for app + keyboard settings (saves via system file wizard; never exports secret keys). */
class CrossBackupActivity : CrossScreen() {
    override val heading = "Backup & Restore"
    override val tab get() = 3

    private fun isSecretKey(key: String): Boolean =
        key == "cross_group_key" ||
            key == "cross_peer_keys" ||
            key == "cross_revoked_ids" ||
            key.startsWith("cross_key_") ||
            key.startsWith("cross_pin_")

    private fun buildFullBackupJson(): String {
        val prefs = prefs()
        val root = JSONObject()
        root.put("format", "crossclip-full-backup-v1")
        root.put("app_version", BuildConfig.VERSION_NAME)
        root.put("exported_at", System.currentTimeMillis())

        // All non-secret preferences (covers Cross Clipboard + full HeliBoard/Keyboard customization!)
        val allPrefsObj = JSONObject()
        prefs.all.forEach { (k, v) ->
            if (isSecretKey(k) || v == null) return@forEach
            val entry = JSONObject()
            when (v) {
                is Boolean -> { entry.put("t", "bool"); entry.put("v", v) }
                is Int -> { entry.put("t", "int"); entry.put("v", v) }
                is Long -> { entry.put("t", "long"); entry.put("v", v) }
                is Float -> { entry.put("t", "float"); entry.put("v", v.toDouble()) }
                is String -> { entry.put("t", "str"); entry.put("v", v) }
                is Set<*> -> {
                    entry.put("t", "set")
                    val arr = JSONArray()
                    v.forEach { item -> if (item != null) arr.put(item.toString()) }
                    entry.put("v", arr)
                }
                else -> return@forEach
            }
            allPrefsObj.put(k, entry)
        }
        root.put("prefs", allPrefsObj)

        // Saved devices per-device flags (non-secret)
        val devices = JSONArray()
        CrossSync.saved(this).forEach { d ->
            devices.put(JSONObject().apply {
                put("id", d.id)
                put("name", d.name)
                put("ip", d.ip)
                put("auto_save", CrossSync.isAutoSave(this@CrossBackupActivity, d.id, d.ip))
                put("clip_sync", CrossSync.isClipSyncEnabled(this@CrossBackupActivity, d.id, d.ip))
            })
        }
        root.put("devices", devices)
        return root.toString(2)
    }

    private fun restoreFromJson(raw: String): Boolean {
        return try {
            val root = JSONObject(raw)
            val fmt = root.optString("format")
            if (fmt != "crossclip-full-backup-v1" && fmt != "crossclip-backup-v1" && fmt != "crossclip-backup-v2") return false
            val ed = prefs().edit()
            if (fmt == "crossclip-full-backup-v1") {
                val allPrefs = root.optJSONObject("prefs") ?: return false
                val keys = allPrefs.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (isSecretKey(k)) continue
                    val entry = allPrefs.optJSONObject(k) ?: continue
                    when (entry.optString("t")) {
                        "bool" -> ed.putBoolean(k, entry.optBoolean("v"))
                        "int" -> ed.putInt(k, entry.optInt("v"))
                        "long" -> ed.putLong(k, entry.optLong("v"))
                        "float" -> ed.putFloat(k, entry.optDouble("v").toFloat())
                        "str" -> ed.putString(k, entry.optString("v"))
                        "set" -> {
                            val arr = entry.optJSONArray("v") ?: JSONArray()
                            val set = LinkedHashSet<String>()
                            for (i in 0 until arr.length()) set.add(arr.optString(i))
                            ed.putStringSet(k, set)
                        }
                    }
                }
                ed.apply()
            } else {
                if (root.has("sync_text")) ed.putBoolean(CrossSync.PREF_SYNC_TEXT, root.getBoolean("sync_text"))
                if (root.has("hosts")) ed.putString(CrossSync.PREF_HOSTS, root.getString("hosts"))
                ed.apply()
                root.optJSONArray("snippets")?.let { arr ->
                    val list = mutableListOf<String>()
                    for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { list.add(it) }
                    CrossSync.saveSnippets(this, list)
                }
            }
            root.optJSONArray("devices")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val d = arr.optJSONObject(i) ?: continue
                    val id = d.optString("id")
                    val ip = d.optString("ip")
                    if (id.isNotEmpty() || ip.isNotEmpty()) {
                        val s = CrossSync.Saved(id, d.optString("name", "Device"), ip)
                        if (d.has("auto_save")) CrossSync.setAutoSave(this, s, d.optBoolean("auto_save", false))
                        if (d.has("clip_sync")) CrossSync.setClipSyncEnabled(this, s, d.optBoolean("clip_sync", false), notifyPeer = false)
                    }
                }
            }
            CrossSync.syncAllowedClipIdsToCore(this)
            try { KeyboardSwitcher.getInstance().setThemeNeedsReload() } catch (_: Exception) { }
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK) return
        val uri: Uri = data?.data ?: return
        if (requestCode == 41) {
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(buildFullBackupJson().toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "Full backup saved", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Could not save backup: ${e.message}", Toast.LENGTH_LONG).show()
            }
        } else if (requestCode == 42) {
            try {
                val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                val ok = restoreFromJson(raw)
                Toast.makeText(
                    this,
                    if (ok) "Backup restored — reopen keyboard to apply all changes" else "Invalid backup file",
                    Toast.LENGTH_LONG
                ).show()
                if (ok) rebuild()
            } catch (e: Exception) {
                Toast.makeText(this, "Could not read backup: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun tabHeader(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(10), 0, dp(8))
        addView(label("Backup & Restore", 24f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    override fun content() {
        card {
            addView(label("Full Backup", 18f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            addSpaced(label(
                "Saves all Cross Clipboard settings, snippets, history, per-device preferences, and full keyboard customization (themes, layouts, preferences, toolbar & typing settings) into a JSON file using the file picker.\n\nEncryption keys are never included.",
                13f, SECONDARY
            ), 8)
            addSpaced(fancyButton("Export Backup File") {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "cross-clipboard-full-backup.json")
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, 41)
            }, 14)
        }

        card {
            addView(label("Restore Backup", 18f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            addSpaced(label(
                "Pick a previously saved backup JSON file to restore all app and keyboard settings.",
                13f, SECONDARY
            ), 8)
            addSpaced(fancyButton("Import Backup File") {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain"))
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, 42)
            }, 14)
        }
    }
}
