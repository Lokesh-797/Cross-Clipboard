// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.Log

/**
 * Keeps the keyboard process alive while sync is on, so clipboard changes are still sent when the
 * keyboard is hidden and the phone's battery manager would otherwise freeze the app. It also checks
 * the clipboard every second as a safety net in case the system skips a change callback.
 */
class CrossKeepAliveService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var lastStamp = 0L
    private val poll = object : Runnable {
        override fun run() {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val stamp = if (Build.VERSION.SDK_INT >= 26) cm.primaryClipDescription?.timestamp ?: 0L else 0L
                if (stamp != 0L && stamp != lastStamp) {
                    lastStamp = stamp
                    CrossSync.checkClipboardNow(applicationContext)
                }
            } catch (e: Exception) {
                Log.w(TAG, "clipboard poll failed", e)
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Clipboard sync running", NotificationManager.IMPORTANCE_MIN).apply {
                    setShowBadge(false); setSound(null, null); enableVibration(false)
                })
            }
            val open = PendingIntent.getActivity(this, 2, Intent(this, CrossDevicesActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
            else @Suppress("DEPRECATION") Notification.Builder(this)
            b.setSmallIcon(R.drawable.ic_cross_transfer).setContentTitle("Cross Clipboard sync is on")
                .setContentText("Keeps clipboard sharing working in the background").setOngoing(true).setContentIntent(open)
            val n = b.build()
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIF_ID, n)
            handler.post(poll)
        } catch (e: Exception) {
            Log.w(TAG, "could not start keep-alive service", e)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CrossKeepAlive"
        private const val CHANNEL_ID = "cross_keepalive"
        private const val NOTIF_ID = 47823

        fun start(context: Context) {
            try {
                val i = Intent(context, CrossKeepAliveService::class.java)
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
            } catch (e: Exception) {
                Log.w(TAG, "keep-alive start refused", e)
            }
        }

        fun stop(context: Context) {
            try { context.stopService(Intent(context, CrossKeepAliveService::class.java)) } catch (_: Exception) { }
        }
    }
}
