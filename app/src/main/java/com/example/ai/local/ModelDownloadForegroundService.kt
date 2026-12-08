package com.example.ai.local

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.media.AttachmentProcessor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Android Foreground Service (`foregroundServiceType="dataSync"`) keeping offline model
 * downloads alive across app minimization, screen navigation, and lock-screen sleep while
 * displaying live notifications with Pause, Resume, and Cancel controls.
 */
class ModelDownloadForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "myai_model_downloads"
        const val NOTIFICATION_ID = 4102

        const val ACTION_START_MONITOR = "com.example.ai.local.ACTION_START_MONITOR"
        const val ACTION_PAUSE = "com.example.ai.local.ACTION_PAUSE"
        const val ACTION_RESUME = "com.example.ai.local.ACTION_RESUME"
        const val ACTION_CANCEL = "com.example.ai.local.ACTION_CANCEL"
        const val EXTRA_TASK_ID = "extra_task_id"

        fun createChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.download_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Shows progress for MY AI offline model downloads"
                        setShowBadge(false)
                    }
                    nm.createNotificationChannel(channel)
                }
            }
        }

        fun startMonitoring(context: Context) {
            createChannel(context)
            val intent = Intent(context, ModelDownloadForegroundService::class.java).apply {
                action = ACTION_START_MONITOR
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stopMonitoring(context: Context) {
            runCatching {
                context.stopService(Intent(context, ModelDownloadForegroundService::class.java))
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null
    private var lastNotifyMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel(this)
        startForegroundCompat(
            buildNotification(
                title = "MY AI Offline Model Manager",
                text = "Preparing background download…",
                task = null
            )
        )
        observeDownloads()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = ModelDownloadManagerRegistry.getOrCreate(applicationContext)
        val taskId = intent?.getStringExtra(EXTRA_TASK_ID)
        when (intent?.action) {
            ACTION_PAUSE -> {
                if (!taskId.isNullOrBlank()) {
                    manager.pauseDownload(taskId)
                }
            }
            ACTION_RESUME -> {
                if (!taskId.isNullOrBlank()) {
                    manager.resumeDownload(taskId)
                } else {
                    manager.recoverPendingDownloads(autoResumeWaiting = true)
                }
            }
            ACTION_CANCEL -> {
                if (!taskId.isNullOrBlank()) {
                    manager.cancelDownload(taskId)
                }
            }
            ACTION_START_MONITOR, null -> {
                // Observation already running
            }
        }
        return START_STICKY
    }

    private fun observeDownloads() {
        monitorJob?.cancel()
        val manager = ModelDownloadManagerRegistry.getOrCreate(applicationContext)
        monitorJob = serviceScope.launch {
            manager.downloads.collectLatest { taskMap ->
                val activeTasks = taskMap.values.filter {
                    it.status.isActiveTransfer ||
                        it.status == DownloadStatus.WAITING_FOR_INTERNET ||
                        it.status == DownloadStatus.PAUSED
                }
                val transferring = activeTasks.firstOrNull { it.status.isActiveTransfer }
                val waitingOrPaused = activeTasks.firstOrNull {
                    it.status == DownloadStatus.WAITING_FOR_INTERNET || it.status == DownloadStatus.PAUSED
                }

                val primary = transferring ?: waitingOrPaused
                if (primary == null) {
                    val lastTerminal = taskMap.values.firstOrNull {
                        it.status == DownloadStatus.COMPLETED || it.status == DownloadStatus.FAILED
                    }
                    if (lastTerminal != null) {
                        postSummaryNotification(lastTerminal)
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collectLatest
                }

                val now = System.currentTimeMillis()
                if (now - lastNotifyMs >= 450L || transferring == null) {
                    lastNotifyMs = now
                    val notification = buildNotification(
                        title = "${primary.title} (${primary.status.label})",
                        text = formatTaskDetail(primary),
                        task = primary
                    )
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    runCatching { nm?.notify(NOTIFICATION_ID, notification) }
                }
            }
        }
    }

    private fun formatTaskDetail(task: DownloadTaskState): String {
        val pct = "${task.percentage}%"
        val downloadedStr = AttachmentProcessor.formatFileSize(task.bytesDownloaded)
        val totalStr = if (task.totalBytes > 0L) AttachmentProcessor.formatFileSize(task.totalBytes) else "Unknown"
        return when (task.status) {
            DownloadStatus.DOWNLOADING, DownloadStatus.RESUMING -> {
                val speed = ResumableDownloadEngine.formatSpeed(task.speedBytesPerSec)
                val eta = ResumableDownloadEngine.formatEta(task.etaSeconds)
                "$pct • $downloadedStr / $totalStr • $speed • ETA $eta"
            }
            DownloadStatus.WAITING_FOR_INTERNET ->
                "$pct saved ($downloadedStr) — waiting for permitted network"
            DownloadStatus.PAUSED ->
                "$pct saved ($downloadedStr) — paused"
            else ->
                task.message ?: "${task.status.label} ($pct)"
        }
    }

    private fun buildNotification(
        title: String,
        text: String,
        task: DownloadTaskState?
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(task?.status?.isActiveTransfer == true || task?.status == DownloadStatus.WAITING_FOR_INTERNET)

        if (task != null && task.totalBytes > 0L) {
            builder.setProgress(100, task.percentage, task.status == DownloadStatus.VERIFYING || task.status == DownloadStatus.INSTALLING_LOADING)
        } else if (task != null && task.status.isActiveTransfer) {
            builder.setProgress(0, 0, true)
        }

        if (task != null) {
            if (task.status.isActiveTransfer) {
                val pauseIntent = PendingIntent.getService(
                    this,
                    (task.id + "_pause").hashCode(),
                    Intent(this, ModelDownloadForegroundService::class.java).apply {
                        action = ACTION_PAUSE
                        putExtra(EXTRA_TASK_ID, task.id)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(android.R.drawable.ic_media_pause, "Pause", pauseIntent)
            } else if (task.status == DownloadStatus.PAUSED || task.status == DownloadStatus.WAITING_FOR_INTERNET || task.status == DownloadStatus.FAILED) {
                val resumeIntent = PendingIntent.getService(
                    this,
                    (task.id + "_resume").hashCode(),
                    Intent(this, ModelDownloadForegroundService::class.java).apply {
                        action = ACTION_RESUME
                        putExtra(EXTRA_TASK_ID, task.id)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(android.R.drawable.ic_media_play, "Resume", resumeIntent)
            }

            val cancelIntent = PendingIntent.getService(
                this,
                (task.id + "_cancel").hashCode(),
                Intent(this, ModelDownloadForegroundService::class.java).apply {
                    action = ACTION_CANCEL
                    putExtra(EXTRA_TASK_ID, task.id)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
        }

        return builder.build()
    }

    private fun postSummaryNotification(task: DownloadTaskState) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val icon = if (task.status == DownloadStatus.COMPLETED) {
            android.R.drawable.stat_sys_download_done
        } else {
            android.R.drawable.stat_notify_error
        }
        val summary = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle("${task.title}: ${task.status.label}")
            .setContentText(task.message ?: task.status.label)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID + 1, summary) }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        runCatching {
            ModelDownloadManagerRegistry.getOrCreate(applicationContext)
                .pauseAllActiveForSystemSuspend()
        }
        runCatching { stopForeground(STOP_FOREGROUND_DETACH) }
        stopSelf(startId)
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }
}
