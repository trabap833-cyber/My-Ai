package com.example.automation

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.R

/**
 * Android 14+ compliant short-lived foreground service (`foregroundServiceType="shortService"`)
 * used during active autonomous multi-step tasks (such as Accessibility-assisted WhatsApp sending
 * when MY AI is minimized/backgrounded) so Android allows reliable execution and status notifications.
 */
class AutonomousTaskForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForegroundCompat()
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_UPDATE_STATUS -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "MY AI Task Running"
                val detail = intent.getStringExtra(EXTRA_DETAIL) ?: "Executing autonomous task in background…"
                startAsForeground(title, detail)
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: "MY AI Task Running"
                val detail = intent?.getStringExtra(EXTRA_DETAIL) ?: "Executing autonomous task…"
                startAsForeground(title, detail)
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        stopForegroundCompat()
        stopSelf(startId)
        super.onTimeout(startId)
    }

    private fun startAsForeground(title: String, detail: String) {
        ensureChannel()
        val notification = NotificationCompat.Builder(this, AutonomousTaskExecutor.CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(detail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
            )
        } else {
            startForeground(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                AutonomousTaskExecutor.CHANNEL_ID,
                getString(R.string.autonomous_task_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val ACTION_START = "com.example.automation.ACTION_FGS_START"
        private const val ACTION_UPDATE_STATUS = "com.example.automation.ACTION_FGS_UPDATE"
        private const val ACTION_STOP = "com.example.automation.ACTION_FGS_STOP"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_DETAIL = "extra_detail"
        private const val FOREGROUND_NOTIFICATION_ID = 42010

        fun start(context: Context, title: String, detail: String) {
            val intent = Intent(context, AutonomousTaskForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DETAIL, detail)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun update(context: Context, title: String, detail: String) {
            val intent = Intent(context, AutonomousTaskForegroundService::class.java).apply {
                action = ACTION_UPDATE_STATUS
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DETAIL, detail)
            }
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, AutonomousTaskForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
