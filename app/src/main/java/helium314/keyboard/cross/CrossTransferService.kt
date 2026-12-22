// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.Log

/**
 * Keeps the CPU and WiFi awake with a foreground notification while files are being transferred.
 * Stops itself immediately once the transfer queue becomes idle.
 */
class CrossTransferService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // startForegroundService() requires startForeground() quickly, even if we are stopped right after
        try {
            ensureChannel(this)
            val notif = buildNotification(this, "Transferring files", "Keep WiFi connected", -1)
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTIF_ID, notif)
        } catch (e: Exception) {
            Log.w(TAG, "could not start foreground in onCreate", e)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                CrossSync.cancelAll()
                releaseAndStop()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                releaseAndStop()
                return START_NOT_STICKY
            }
            else -> {
                ensureChannel(this)
                acquireLocks()
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Transferring files"
                val text = intent?.getStringExtra(EXTRA_TEXT) ?: "Keep WiFi connected"
                val progress = intent?.getIntExtra(EXTRA_PROGRESS, -1) ?: -1
                val notif = buildNotification(this, title, text, progress)
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                    } else {
                        startForeground(NOTIF_ID, notif)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "could not promote transfer service to foreground", e)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun acquireLocks() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CrossClipboard::TransferWakeLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld != true) wakeLock?.acquire(LOCK_TIMEOUT_MS)
        } catch (e: Exception) {
            Log.w(TAG, "wakeLock acquire failed", e)
        }
        try {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "CrossClipboard::TransferWifiLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld != true) wifiLock?.acquire()
        } catch (e: Exception) {
            Log.w(TAG, "wifiLock acquire failed", e)
        }
    }

    private fun releaseLocks() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) { }
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) { }
    }

    private fun releaseAndStop() {
        releaseLocks()
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
            else @Suppress("DEPRECATION") stopForeground(true)
        } catch (_: Exception) { }
        stopSelf()
    }

    override fun onDestroy() {
        releaseLocks()
        running = false
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CrossTransferService"
        private const val CHANNEL_ID = "cross_transfer"
        private const val NOTIF_ID = 47821
        private const val LOCK_TIMEOUT_MS = 30L * 60L * 1000L
        const val ACTION_START = "helium314.keyboard.cross.TRANSFER_START"
        const val ACTION_STOP = "helium314.keyboard.cross.TRANSFER_STOP"
        const val ACTION_CANCEL = "helium314.keyboard.cross.TRANSFER_CANCEL"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val EXTRA_PROGRESS = "progress"

        @Volatile private var running = false
        @Volatile private var lastUpdateMs = 0L

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val ch = NotificationChannel(CHANNEL_ID, "File transfers", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows progress while sending or receiving files"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(ch)
        }

        private fun buildNotification(context: Context, title: String, text: String, progress: Int): Notification {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            val openIntent = PendingIntent.getActivity(
                context, 0,
                Intent(context, CrossFilesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                flags
            )
            val cancelIntent = PendingIntent.getService(
                context, 1,
                Intent(context, CrossTransferService::class.java).setAction(ACTION_CANCEL),
                flags
            )
            val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, CHANNEL_ID)
            else @Suppress("DEPRECATION") Notification.Builder(context)
            builder
                .setSmallIcon(R.drawable.ic_cross_transfer)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openIntent)
            if (progress in 0..100) builder.setProgress(100, progress, false)
            else builder.setProgress(0, 0, true)
            if (Build.VERSION.SDK_INT >= 20) {
                @Suppress("DEPRECATION")
                builder.addAction(0, "Cancel", cancelIntent)
            }
            return builder.build()
        }

        fun update(context: Context, active: Boolean, title: String = "", text: String = "", progress: Int = -1) {
            val app = context.applicationContext
            if (!active) {
                if (!running) return
                running = false
                try {
                    app.stopService(Intent(app, CrossTransferService::class.java))
                } catch (_: Exception) { }
                return
            }
            val now = System.currentTimeMillis()
            if (running) {
                if (now - lastUpdateMs < 500L) return
                lastUpdateMs = now
                try {
                    ensureChannel(app)
                    val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIF_ID, buildNotification(app, title, text, progress))
                } catch (_: Exception) { }
                return
            }
            running = true
            lastUpdateMs = now
            val intent = Intent(app, CrossTransferService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_PROGRESS, progress)
            }
            try {
                if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent)
                else app.startService(intent)
            } catch (e: Exception) {
                running = false
                Log.w(TAG, "could not start transfer service", e)
            }
        }
    }
}
