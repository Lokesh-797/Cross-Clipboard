// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.Log

/** Watches which app is in front while Auto Banking mode is on. */
class CrossBankService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var front: String? = null
    private var readUntil = 0L
    private var away = 0 // looks in a row that found another app than a banking one
    private val watch = object : Runnable {
        override fun run() {
            val awake = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
            if (awake) try { look() } catch (e: Exception) { Log.w(TAG, "could not look", e) }
            handler.postDelayed(this, if (awake) 500 else 2000)
        }
    }

    private fun look() {
        val context = applicationContext
        if (!CrossBankMode.canSeeApps(context) || !CrossBankMode.canSwitch(context)) {
            CrossBankMode.resume(context)
            return
        }
        val usage = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        // events can arrive a little late, so the last seconds are read again
        val events = usage.queryEvents(if (readUntil == 0L) now - 60 * 60 * 1000 else readUntil - 2000, now)
        readUntil = now
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            @Suppress("DEPRECATION")
            if (event.eventType != UsageEvents.Event.MOVE_TO_FOREGROUND) continue
            val name = event.packageName
            // these only lie over the app that is in use
            if (name == "com.android.systemui" || name.contains("permissioncontroller")) continue
            front = name
        }
        val app = front ?: return
        if (app in CrossBankMode.apps(context)) {
            away = 0
            if (!CrossBankMode.isPaused(context) && CrossBankMode.pause(context)) notice()
        } else if (CrossBankMode.isPaused(context) && ++away >= 3) {
            away = 0
            if (CrossBankMode.resume(context)) notice()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            if (Build.VERSION.SDK_INT >= 26) (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(NotificationChannel(CHANNEL_ID, "Auto Banking mode", NotificationManager.IMPORTANCE_MIN))
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIF_ID, notification())
            handler.post(watch)
        } catch (e: Exception) {
            Log.w(TAG, "could not start", e)
            CrossBankMode.resume(applicationContext)
            stopSelf()
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, CrossBankActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        return builder.setSmallIcon(R.drawable.ic_cross_keyboard)
            .setContentTitle("Auto Banking mode")
            .setContentText(if (CrossBankMode.isPaused(this)) "Keyboard is off for this app" else "Watching for banking apps")
            .setOngoing(true).setContentIntent(open).build()
    }

    private fun notice() {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, notification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CrossBankService"
        private const val CHANNEL_ID = "cross_bank"
        private const val NOTIF_ID = 47824

        fun start(context: Context) {
            try {
                val intent = Intent(context, CrossBankService::class.java)
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "start refused", e)
            }
        }

        fun stop(context: Context) {
            try { context.stopService(Intent(context, CrossBankService::class.java)) } catch (_: Exception) { }
        }
    }
}
