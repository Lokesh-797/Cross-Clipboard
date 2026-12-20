// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import helium314.keyboard.latin.utils.prefs

/**
 * Samsung and Android do not put a screenshot on the clipboard by themselves. While the keyboard runs, this
 * watches for a new screenshot in the gallery and copies it, so it lands in the clipboard history and in the sync.
 */
object CrossScreenshots {
    private const val TAG = "CrossScreenshots"
    const val PREF = "cross_auto_screenshots"
    private var observer: ContentObserver? = null
    private var lastId = -1L
    private val main = Handler(Looper.getMainLooper())

    fun permission() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    fun allowed(context: Context) = context.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED

    fun restart(context: Context) {
        stop(context)
        if (!context.prefs().getBoolean(PREF, false) || !allowed(context)) return
        val app = context.applicationContext
        lastId = newest(app)?.first ?: -1L
        val watcher = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                main.postDelayed({ Thread { check(app) }.start() }, 700)
            }
        }
        app.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, watcher)
        observer = watcher
    }

    fun stop(context: Context) {
        observer?.let { context.applicationContext.contentResolver.unregisterContentObserver(it) }
        observer = null
    }

    /** id and "is a screenshot taken just now" of the newest picture. */
    private fun newest(context: Context): Pair<Long, Boolean>? = try {
        val hasRelPath = Build.VERSION.SDK_INT >= 29
        val columns = if (hasRelPath) arrayOf(
            MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.RELATIVE_PATH
        ) else arrayOf(
            MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.DATA
        )
        // Android 11+ refuses "LIMIT" inside the sort order, so the limit goes in a Bundle on API 30+
        val cursor = if (Build.VERSION.SDK_INT >= 30) {
            val args = android.os.Bundle().apply {
                putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Images.Media.DATE_ADDED))
                putInt(android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION, android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
                putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 1)
            }
            context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns, args, null)
        } else {
            context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns, null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC")
        }
        cursor?.use {
            if (!it.moveToFirst()) return@use null
            val name = (it.getString(1) ?: "").lowercase()
            val path = (it.getString(3) ?: "").lowercase()
            val addedRaw = it.getLong(2)
            val addedSec = if (addedRaw > 10_000_000_000L) addedRaw / 1000L else addedRaw
            val fresh = System.currentTimeMillis() / 1000 - addedSec < 20
            Pair(it.getLong(0), fresh && (name.contains("screenshot") || path.contains("screenshot")))
        }
    } catch (e: Exception) {
        Log.w(TAG, "cannot read gallery", e)
        CrossSync.note("Could not look for screenshots: ${e.message}")
        null
    }

    private fun check(context: Context) {
        val (id, shot) = newest(context) ?: return
        if (id == lastId) return
        lastId = id
        if (!shot) return
        try {
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            main.post {
                try {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, "Screenshot", uri))
                    CrossSync.note("Screenshot copied")
                } catch (e: Exception) {
                    CrossSync.note("Could not copy the screenshot: ${e.message}")
                    Log.w(TAG, "cannot copy screenshot", e)
                }
            }
        } catch (e: Exception) {
            CrossSync.note("Could not copy the screenshot: ${e.message}")
            Log.w(TAG, "cannot copy screenshot", e)
        }
    }
}
