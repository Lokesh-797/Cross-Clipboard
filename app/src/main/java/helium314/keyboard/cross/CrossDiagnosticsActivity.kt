// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.utils.prefs
import org.json.JSONArray
import org.json.JSONObject

/** Diagnostics, Settings Backup (non-secret JSON export/import), and Reset screen. */
class CrossDiagnosticsActivity : CrossScreen() {
    override val heading = "Diagnostics & Backup"
    override val tab get() = 2

    private fun buildReport(): String {
        val p = prefs()
        val ips = CrossSync.localAddresses()
        val saved = CrossSync.saved(this)
        val online = CrossSync.onlineIps()
        val enabled = p.getBoolean(CrossSync.PREF_ENABLED, false)
        return buildString {
            appendLine("Cross Clipboard Diagnostics")
            appendLine("---------------------------")
            appendLine("App version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Android API: ${Build.VERSION.SDK_INT} (${Build.MODEL})")
            appendLine("Sync enabled: $enabled")
            appendLine("Sync status: ${CrossSync.status}")
            appendLine("Local LAN IPs: ${if (ips.isEmpty()) "none" else ips.joinToString()}")
            appendLine("Ports: TCP/UDP ${SyncCore.PORT}, Pairing UDP ${SyncCore.PAIR_PORT}")
            appendLine("Saved devices: ${saved.size} (${online.size} online)")
            appendLine("Per-device keys: ${CrossSync.peerKeyCount(this@CrossDiagnosticsActivity)}")
            appendLine("Revoked IDs: ${CrossSync.revokedCount(this@CrossDiagnosticsActivity)}")
            appendLine("Manual IPs: ${p.getString(CrossSync.PREF_HOSTS, "")?.ifBlank { "none" }}")
            appendLine("Save location: ${CrossSync.saveFolderName(this@CrossDiagnosticsActivity)}")
            appendLine("Clipboard history items: ${CrossSync.clipHistory.size}")
            appendLine("Custom snippets: ${CrossSync.loadSnippets(this@CrossDiagnosticsActivity).size}")
        }
    }

    private fun exportBackupJson(): String {
        val p = prefs()
        val obj = JSONObject()
        obj.put("format", "crossclip-backup-v1")
        obj.put("sync_enabled", p.getBoolean(CrossSync.PREF_ENABLED, false))
        obj.put("sync_text", p.getBoolean(CrossSync.PREF_SYNC_TEXT, true))
        obj.put("hosts", p.getString(CrossSync.PREF_HOSTS, "") ?: "")
        val snippets = JSONArray()
        CrossSync.loadSnippets(this).forEach { snippets.put(it) }
        obj.put("snippets", snippets)
        val devices = JSONArray()
        CrossSync.saved(this).forEach { d ->
            devices.put(JSONObject().apply {
                put("id", d.id)
                put("name", d.name)
                put("ip", d.ip)
                put("auto_save", CrossSync.isAutoSave(this@CrossDiagnosticsActivity, d.id, d.ip))
            })
        }
        obj.put("devices", devices)
        return obj.toString(2)
    }

    private fun importBackupJson(raw: String): Boolean {
        return try {
            val obj = JSONObject(raw)
            if (obj.optString("format") != "crossclip-backup-v1") return false
            val ed = prefs().edit()
            if (obj.has("sync_text")) ed.putBoolean(CrossSync.PREF_SYNC_TEXT, obj.getBoolean("sync_text"))
            if (obj.has("hosts")) ed.putString(CrossSync.PREF_HOSTS, obj.getString("hosts"))
            ed.apply()
            obj.optJSONArray("snippets")?.let { arr ->
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { list.add(it) }
                CrossSync.saveSnippets(this, list)
            }
            obj.optJSONArray("devices")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val d = arr.optJSONObject(i) ?: continue
                    val id = d.optString("id")
                    val ip = d.optString("ip")
                    if (id.isNotEmpty() || ip.isNotEmpty()) {
                        CrossSync.setAutoSave(this, CrossSync.Saved(id, d.optString("name", "Device"), ip), d.optBoolean("auto_save", true))
                    }
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun tabHeader(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(10), 0, dp(8))
        addView(label("Diagnostics & Backup", 24f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    override fun content() {
        // Diagnostics card
        card {
            addView(label("Live Diagnostics", 17f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            addSpaced(label(buildReport().trim(), 12f, SECONDARY).apply {
                typeface = Typeface.MONOSPACE
            }, 8)
            addSpaced(fancyButton("Copy diagnostics") {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Cross Clipboard Diagnostics", buildReport()))
                Toast.makeText(this@CrossDiagnosticsActivity, "Diagnostics copied", Toast.LENGTH_SHORT).show()
            }, 12)
        }

        // Backup & Restore card
        card {
            addView(label("Settings Backup", 17f, TEXT).apply { setTypeface(typeface, Typeface.BOLD) })
            addSpaced(label("Exports non-secret sync settings, snippets, and auto-save preferences as JSON (encryption keys are never exported).", 12f, SECONDARY), 6)
            addSpaced(fancyButton("Copy backup JSON") {
                val json = exportBackupJson()
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Cross Clipboard Backup", json))
                Toast.makeText(this@CrossDiagnosticsActivity, "Backup JSON copied", Toast.LENGTH_SHORT).show()
            }, 10)
            addSpaced(fancyButton("Import backup JSON") {
                val input = EditText(this@CrossDiagnosticsActivity).apply {
                    hint = "Paste backup JSON here"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    minLines = 4
                    setTextColor(TEXT); setHintTextColor(SECONDARY)
                    background = glassDrawable(12, 0x22000000, 0x44FFFFFF)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                }
                AlertDialog.Builder(this@CrossDiagnosticsActivity)
                    .setTitle("Import settings backup")
                    .setView(input)
                    .setPositiveButton("Import") { _, _ ->
                        val ok = importBackupJson(input.text.toString().trim())
                        Toast.makeText(this@CrossDiagnosticsActivity, if (ok) "Backup imported" else "Invalid backup JSON", Toast.LENGTH_SHORT).show()
                        if (ok) rebuild()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }, 8)
        }

        // Reset card
        card {
            addView(label("Reset", 17f, 0xFFFF8D96.toInt()).apply { setTypeface(typeface, Typeface.BOLD) })
            addSpaced(label("Clears manual IPs, clipboard history, custom snippets, and resume cache. Paired devices stay saved.", 12f, SECONDARY), 6)
            addSpaced(fancyButton("Reset sync preferences", danger = true) {
                AlertDialog.Builder(this@CrossDiagnosticsActivity)
                    .setTitle("Reset sync preferences?")
                    .setMessage("Your paired devices stay connected, but manual IPs, clipboard history, and custom snippets will be cleared.")
                    .setPositiveButton("Reset") { _, _ ->
                        prefs().edit()
                            .remove(CrossSync.PREF_HOSTS)
                            .remove(CrossSync.PREF_SYNC_TEXT)
                            .remove("cross_clip_history")
                            .remove("cross_snippets")
                            .remove("cross_resume_map")
                            .apply()
                        CrossSync.clipHistory.clear()
                        Toast.makeText(this@CrossDiagnosticsActivity, "Sync preferences reset", Toast.LENGTH_SHORT).show()
                        rebuild()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }, 10)
        }
    }
}
