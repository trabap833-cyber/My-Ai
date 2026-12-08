package com.example.automation

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.R
import com.example.actions.AppCatalogResolver
import com.example.actions.AppInstallState
import com.example.actions.DeviceAction
import com.example.actions.DeviceActionHandler
import com.example.data.local.MyAiDatabase
import com.example.data.local.ScheduledTaskDao
import com.example.data.local.ScheduledTaskEntity
import com.example.data.local.SocialPostTaskDao
import com.example.data.local.SocialPostTaskEntity
import com.example.data.local.TaskExecutionLogDao
import com.example.data.local.TaskExecutionLogEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class TaskRunOutcome {
    COMPLETED,
    NEEDS_USER_TAP,
    FAILED,
    SKIPPED
}

/**
 * Persistent task scheduler backed by Room (`ScheduledTaskEntity`), `AlarmManager`,
 * `WorkManager`, and `NotificationManager` for reminders, delayed/daily/weekly app launches,
 * autonomous scheduled actions, and social upload confirmations.
 */
class TaskSchedulerEngine(
    context: Context,
    private val scheduledTaskDao: ScheduledTaskDao,
    private val socialPostTaskDao: SocialPostTaskDao,
    private val logDao: TaskExecutionLogDao
) {
    constructor(context: Context, database: MyAiDatabase) : this(
        context = context,
        scheduledTaskDao = database.scheduledTaskDao(),
        socialPostTaskDao = database.socialPostTaskDao(),
        logDao = database.taskExecutionLogDao()
    )

    private val appContext = context.applicationContext
    private val inFlightTaskIds = ConcurrentHashMap.newKeySet<String>()
    private val alarmManager by lazy {
        appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
    }
    private val notificationManager by lazy {
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    }

    val scheduledTasks: Flow<List<ScheduledTaskEntity>> = scheduledTaskDao.observeAll()
    val socialTasks = socialPostTaskDao.observeAll()
    val executionLogs: Flow<List<TaskExecutionLogEntity>> = logDao.observeRecent()

    suspend fun scheduleParsedTask(parsed: ParsedScheduledTask): ScheduledTaskEntity {
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val pkg = when (parsed.actionType) {
            ScheduledActionType.OPEN_APP -> {
                val resolved = AppCatalogResolver.resolveApp(appContext, parsed.targetQuery)
                resolved.packageName ?: parsed.targetPackageHint
            }
            else -> parsed.targetPackageHint
        }

        val entity = ScheduledTaskEntity(
            id = id,
            title = parsed.title,
            actionType = parsed.actionType.name,
            targetPackage = pkg,
            targetLabel = parsed.targetQuery,
            payloadJson = parsed.payloadText,
            triggerAtMillis = parsed.triggerAtMillis.coerceAtLeast(now + 1_000L),
            repeatIntervalMillis = parsed.repeatIntervalMillis.coerceAtLeast(0L),
            status = "PENDING",
            lastRunAtMillis = null,
            errorMessage = null,
            createdAtMillis = now,
            updatedAtMillis = now
        )
        scheduledTaskDao.upsert(entity)
        logDao.insert(
            TaskExecutionLogEntity(
                taskId = id,
                taskType = entity.actionType,
                title = entity.title,
                status = "SCHEDULED",
                detail = "Scheduled for ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(entity.triggerAtMillis))}",
                timestampMillis = now
            )
        )
        armSystemTriggers(entity)
        return entity
    }

    suspend fun scheduleCustomAppTask(
        appQuery: String,
        triggerAtMillis: Long,
        repeatDaily: Boolean,
        repeatWeekly: Boolean = false
    ): ScheduledTaskEntity {
        val resolved = AppCatalogResolver.resolveApp(appContext, appQuery)
        val interval = when {
            repeatWeekly -> TaskScheduleParser.INTERVAL_WEEK
            repeatDaily -> AlarmManager.INTERVAL_DAY
            else -> 0L
        }
        val label = when {
            repeatWeekly -> "Weekly"
            repeatDaily -> "Daily"
            else -> "One-time"
        }
        val parsed = ParsedScheduledTask(
            title = "Open ${resolved.displayName}",
            actionType = ScheduledActionType.OPEN_APP,
            targetQuery = resolved.displayName,
            targetPackageHint = resolved.packageName,
            triggerAtMillis = triggerAtMillis,
            repeatIntervalMillis = interval,
            displayScheduleLabel = label
        )
        return scheduleParsedTask(parsed)
    }

    suspend fun scheduleReminder(
        message: String,
        triggerAtMillis: Long,
        repeatDaily: Boolean = false,
        repeatWeekly: Boolean = false
    ): ScheduledTaskEntity {
        val clean = message.trim().ifBlank { "Scheduled Reminder" }
        val interval = when {
            repeatWeekly -> TaskScheduleParser.INTERVAL_WEEK
            repeatDaily -> AlarmManager.INTERVAL_DAY
            else -> 0L
        }
        val label = when {
            repeatWeekly -> "Weekly"
            repeatDaily -> "Daily"
            else -> "One-time"
        }
        val parsed = ParsedScheduledTask(
            title = "Reminder: ${clean.take(48)}",
            actionType = ScheduledActionType.REMINDER,
            targetQuery = clean,
            payloadText = clean,
            triggerAtMillis = triggerAtMillis,
            repeatIntervalMillis = interval,
            displayScheduleLabel = label
        )
        return scheduleParsedTask(parsed)
    }

    suspend fun scheduleSocialHandoffTask(
        socialTaskId: String,
        platformLabel: String,
        videoTitle: String,
        triggerAtMillis: Long
    ): ScheduledTaskEntity {
        val now = System.currentTimeMillis()
        val id = "social_$socialTaskId"
        val entity = ScheduledTaskEntity(
            id = id,
            title = "$platformLabel Upload: ${videoTitle.ifBlank { "Video" }.take(36)}",
            actionType = ScheduledActionType.SOCIAL_POST.name,
            targetPackage = socialTaskId,
            targetLabel = platformLabel,
            payloadJson = socialTaskId,
            triggerAtMillis = triggerAtMillis.coerceAtLeast(now + 1_000L),
            repeatIntervalMillis = 0L,
            status = "PENDING",
            lastRunAtMillis = null,
            errorMessage = null,
            createdAtMillis = now,
            updatedAtMillis = now
        )
        scheduledTaskDao.upsert(entity)
        logDao.insert(
            TaskExecutionLogEntity(
                taskId = id,
                taskType = ScheduledActionType.SOCIAL_POST.name,
                title = entity.title,
                status = "SCHEDULED",
                detail = "Scheduled $platformLabel composer handoff",
                timestampMillis = now
            )
        )
        armSystemTriggers(entity)
        return entity
    }

    suspend fun pauseTask(taskId: String) {
        val existing = scheduledTaskDao.getById(taskId) ?: return
        disarmSystemTriggers(taskId)
        val now = System.currentTimeMillis()
        scheduledTaskDao.upsert(existing.copy(status = "PAUSED", updatedAtMillis = now))
        logDao.insert(
            TaskExecutionLogEntity(
                taskId = taskId,
                taskType = existing.actionType,
                title = existing.title,
                status = "PAUSED",
                detail = "Task paused by user",
                timestampMillis = now
            )
        )
    }

    suspend fun resumeTask(taskId: String) {
        val existing = scheduledTaskDao.getById(taskId) ?: return
        val now = System.currentTimeMillis()
        val nextTrigger = if (existing.triggerAtMillis <= now) now + 5_000L else existing.triggerAtMillis
        val updated = existing.copy(
            status = "PENDING",
            triggerAtMillis = nextTrigger,
            errorMessage = null,
            updatedAtMillis = now
        )
        scheduledTaskDao.upsert(updated)
        armSystemTriggers(updated)
        logDao.insert(
            TaskExecutionLogEntity(
                taskId = taskId,
                taskType = existing.actionType,
                title = existing.title,
                status = "RESUMED",
                detail = "Resumed task",
                timestampMillis = now
            )
        )
    }

    suspend fun updateTask(
        taskId: String,
        newTitle: String? = null,
        newTriggerAtMillis: Long? = null,
        newRepeatDaily: Boolean? = null
    ) {
        val existing = scheduledTaskDao.getById(taskId) ?: return
        val now = System.currentTimeMillis()
        val updated = existing.copy(
            title = newTitle?.trim()?.takeIf { it.isNotBlank() } ?: existing.title,
            triggerAtMillis = newTriggerAtMillis?.coerceAtLeast(now + 1_000L) ?: existing.triggerAtMillis,
            repeatIntervalMillis = when (newRepeatDaily) {
                true -> AlarmManager.INTERVAL_DAY
                false -> 0L
                null -> existing.repeatIntervalMillis
            },
            updatedAtMillis = now
        )
        scheduledTaskDao.upsert(updated)
        if (updated.status == "PENDING") {
            armSystemTriggers(updated)
        }
        logDao.insert(
            TaskExecutionLogEntity(
                taskId = taskId,
                taskType = updated.actionType,
                title = updated.title,
                status = "EDITED",
                detail = "Schedule updated",
                timestampMillis = now
            )
        )
    }

    suspend fun cancelTask(taskId: String) {
        val existing = scheduledTaskDao.getById(taskId) ?: return
        disarmSystemTriggers(taskId)
        val now = System.currentTimeMillis()
        scheduledTaskDao.upsert(existing.copy(status = "CANCELLED", updatedAtMillis = now))
        logDao.insert(
            TaskExecutionLogEntity(
                taskId = taskId,
                taskType = existing.actionType,
                title = existing.title,
                status = "CANCELLED",
                detail = "Cancelled by user",
                timestampMillis = now
            )
        )
    }

    suspend fun deleteTask(taskId: String) {
        disarmSystemTriggers(taskId)
        scheduledTaskDao.deleteById(taskId)
    }

    suspend fun clearHistory() {
        logDao.clearAll()
    }

    suspend fun rescheduleAllPending() {
        val pending = scheduledTaskDao.getPending()
        val now = System.currentTimeMillis()
        for (task in pending) {
            if (task.triggerAtMillis <= now - 5_000L) {
                runTaskById(task.id, fromUserTap = false)
            } else {
                armSystemTriggers(task)
            }
        }
    }

    suspend fun runTaskById(taskId: String, fromUserTap: Boolean = false): TaskRunOutcome {
        if (!inFlightTaskIds.add(taskId)) {
            return TaskRunOutcome.SKIPPED
        }
        try {
            return runTaskByIdInternal(taskId, fromUserTap)
        } finally {
            inFlightTaskIds.remove(taskId)
        }
    }

    private suspend fun runTaskByIdInternal(taskId: String, fromUserTap: Boolean): TaskRunOutcome {
        val task = scheduledTaskDao.getById(taskId) ?: return TaskRunOutcome.SKIPPED
        if (task.status == "PAUSED" || task.status == "CANCELLED") {
            return TaskRunOutcome.SKIPPED
        }

        val now = System.currentTimeMillis()
        scheduledTaskDao.upsert(task.copy(status = "RUNNING", updatedAtMillis = now))

        var preservedPendingInternetMarker: String? = null
        val outcome: TaskRunOutcome
        val detailMessage: String
        when (runCatching { ScheduledActionType.valueOf(task.actionType) }.getOrDefault(ScheduledActionType.REMINDER)) {
            ScheduledActionType.OPEN_APP -> {
                val resolved = if (!task.targetPackage.isNullOrBlank()) {
                    AppCatalogResolver.resolveApp(appContext, task.targetLabel)
                } else {
                    AppCatalogResolver.resolveApp(appContext, task.targetLabel)
                }
                if (resolved.installState != AppInstallState.INSTALLED) {
                    outcome = TaskRunOutcome.FAILED
                    detailMessage = if (resolved.installState == AppInstallState.DISABLED) {
                        "${resolved.displayName} is disabled in Android Settings."
                    } else {
                        "${resolved.displayName} is not installed on this device."
                    }
                } else {
                    val launched = DeviceActionHandler.executeDeviceAction(
                        appContext,
                        DeviceAction.OpenApp(
                            appQuery = resolved.displayName,
                            resolvedLabel = resolved.displayName,
                            packageName = resolved.packageName
                        )
                    )
                    if (launched.isSuccess) {
                        outcome = TaskRunOutcome.COMPLETED
                        detailMessage = launched.getOrNull() ?: "Opened ${resolved.displayName}"
                    } else {
                        // Android 10+ background activity launch restrictions may prevent silent launch;
                        // surface an interactive notification so tapping opens the app cleanly.
                        outcome = if (fromUserTap) TaskRunOutcome.FAILED else TaskRunOutcome.NEEDS_USER_TAP
                        detailMessage = if (fromUserTap) {
                            launched.exceptionOrNull()?.message ?: "Could not launch ${resolved.displayName}."
                        } else {
                            "Android blocked background launch; posted tap-to-open notification for ${resolved.displayName}."
                        }
                        postActionNotification(
                            task = task,
                            title = "Tap to open ${resolved.displayName}",
                            body = "Scheduled task is ready. Tap to launch ${resolved.displayName}.",
                            directAppPackage = resolved.packageName
                        )
                    }
                }
            }
            ScheduledActionType.REMINDER -> {
                val msg = task.payloadJson.ifBlank { task.targetLabel }
                postActionNotification(
                    task = task,
                    title = "MY AI Reminder",
                    body = msg,
                    directAppPackage = null
                )
                outcome = TaskRunOutcome.COMPLETED
                detailMessage = "Reminder delivered: $msg"
            }
            ScheduledActionType.SOCIAL_POST -> {
                if (task.payloadJson.trimStart().startsWith("{")) {
                    val autoExecutor = AutonomousTaskExecutor(
                        context = appContext,
                        scheduledTaskDao = scheduledTaskDao,
                        logDao = logDao,
                        socialPostTaskDao = socialPostTaskDao
                    )
                    val autoRes = autoExecutor.executeStoredTaskById(task.id, fromUserTap = fromUserTap)
                    if (autoRes.detail == AutonomousTaskExecutor.WAITING_FOR_INTERNET_MARKER) {
                        preservedPendingInternetMarker = AutonomousTaskExecutor.WAITING_FOR_INTERNET_MARKER
                    }
                    postActionNotification(
                        task = task,
                        title = "${task.title} Ready",
                        body = "Tap to pick your photo or video and open the composer.",
                        directAppPackage = null,
                        socialTaskId = "auto_${task.id}"
                    )
                    outcome = when (autoRes.status) {
                        AutonomousExecutionStatus.COMPLETED -> TaskRunOutcome.COMPLETED
                        AutonomousExecutionStatus.FAILED,
                        AutonomousExecutionStatus.RUNNING -> TaskRunOutcome.FAILED
                        else -> TaskRunOutcome.NEEDS_USER_TAP
                    }
                    detailMessage = autoRes.detail
                } else {
                    val socialId = task.payloadJson.ifBlank { task.id.removePrefix("social_") }
                    val socialTask = socialPostTaskDao.getById(socialId)
                    if (socialTask != null && socialTask.status != "CANCELLED") {
                        val nextSocialStatus = if (socialTask.videoUriString.isBlank()) "AWAITING_MEDIA" else "AWAITING_CONFIRMATION"
                        socialPostTaskDao.upsert(
                            socialTask.copy(
                                status = nextSocialStatus,
                                updatedAtMillis = now
                            )
                        )
                        postActionNotification(
                            task = task,
                            title = "${socialTask.platform} Upload Ready",
                            body = if (socialTask.videoUriString.isBlank()) {
                                "Tap to select your photo/video & open ${socialTask.platform} composer."
                            } else {
                                "Tap to review caption & open ${socialTask.platform} composer for \"${socialTask.title.ifBlank { socialTask.videoDisplayName }}\"."
                            },
                            directAppPackage = null,
                            socialTaskId = socialId
                        )
                        outcome = TaskRunOutcome.NEEDS_USER_TAP
                        detailMessage = "Posted notification prompting user confirmation for ${socialTask.platform} composer handoff."
                    } else {
                        outcome = TaskRunOutcome.SKIPPED
                        detailMessage = "Social post task no longer active."
                    }
                }
            }
            ScheduledActionType.WHATSAPP_MESSAGE,
            ScheduledActionType.SEND_SMS,
            ScheduledActionType.CALL_CONTACT,
            ScheduledActionType.MANAGE_FILES,
            ScheduledActionType.DOWNLOAD_FILE,
            ScheduledActionType.OPEN_SETTINGS,
            ScheduledActionType.DEVICE_ACTION -> {
                if (task.payloadJson.trimStart().startsWith("{")) {
                    val autoExecutor = AutonomousTaskExecutor(
                        context = appContext,
                        scheduledTaskDao = scheduledTaskDao,
                        logDao = logDao,
                        socialPostTaskDao = socialPostTaskDao
                    )
                    val autoRes = autoExecutor.executeStoredTaskById(task.id, fromUserTap = fromUserTap)
                    if (autoRes.detail == AutonomousTaskExecutor.WAITING_FOR_INTERNET_MARKER) {
                        preservedPendingInternetMarker = AutonomousTaskExecutor.WAITING_FOR_INTERNET_MARKER
                    }
                    outcome = when (autoRes.status) {
                        AutonomousExecutionStatus.COMPLETED -> TaskRunOutcome.COMPLETED
                        AutonomousExecutionStatus.NEEDS_USER_TAP,
                        AutonomousExecutionStatus.NEEDS_CONTACT_CHOICE,
                        AutonomousExecutionStatus.NEEDS_PERMISSION,
                        AutonomousExecutionStatus.PENDING -> TaskRunOutcome.NEEDS_USER_TAP
                        AutonomousExecutionStatus.FAILED,
                        AutonomousExecutionStatus.RUNNING -> TaskRunOutcome.FAILED
                    }
                    detailMessage = autoRes.detail
                } else {
                    postActionNotification(
                        task = task,
                        title = task.title,
                        body = "Scheduled task ready. Tap to run.",
                        directAppPackage = null
                    )
                    outcome = TaskRunOutcome.NEEDS_USER_TAP
                    detailMessage = "Notification posted for confirmation."
                }
            }
        }

        val isRecurring = task.repeatIntervalMillis > 0L
        val nextTrigger = if (isRecurring) {
            var candidate = task.triggerAtMillis + task.repeatIntervalMillis
            while (candidate <= now) candidate += task.repeatIntervalMillis
            candidate
        } else {
            task.triggerAtMillis
        }

        val finalStatus = when {
            preservedPendingInternetMarker != null -> "PENDING"
            isRecurring && outcome != TaskRunOutcome.FAILED -> "PENDING"
            outcome == TaskRunOutcome.COMPLETED -> "COMPLETED"
            outcome == TaskRunOutcome.NEEDS_USER_TAP -> "NEEDS_USER_TAP"
            outcome == TaskRunOutcome.FAILED -> "FAILED"
            else -> "COMPLETED"
        }

        val updated = task.copy(
            status = finalStatus,
            triggerAtMillis = nextTrigger,
            lastRunAtMillis = now,
            errorMessage = preservedPendingInternetMarker ?: if (outcome == TaskRunOutcome.FAILED) detailMessage else null,
            updatedAtMillis = now
        )
        scheduledTaskDao.upsert(updated)
        if (isRecurring && updated.status == "PENDING") {
            armSystemTriggers(updated)
        }

        logDao.insert(
            TaskExecutionLogEntity(
                taskId = task.id,
                taskType = task.actionType,
                title = task.title,
                status = if (preservedPendingInternetMarker != null) "PENDING" else outcome.name,
                detail = detailMessage,
                timestampMillis = now
            )
        )
        return outcome
    }

    fun canScheduleExactAlarms(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return runCatching { alarmManager?.canScheduleExactAlarms() == true }.getOrDefault(false)
    }

    fun openExactAlarmSettings(): Result<Unit> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.fromParts("package", appContext.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        } else {
            DeviceActionHandler.openAppPermissionsSettings(appContext).getOrThrow()
        }
    }

    fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return runCatching { pm.isIgnoringBatteryOptimizations(appContext.packageName) }.getOrDefault(false)
    }

    fun openBatteryOptimizationSettings(): Result<Unit> = runCatching {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    private fun armSystemTriggers(task: ScheduledTaskEntity) {
        val delayMs = (task.triggerAtMillis - System.currentTimeMillis()).coerceAtLeast(1_000L)

        val alarmIntent = Intent(appContext, ScheduledTaskAlarmReceiver::class.java).apply {
            action = ScheduledTaskAlarmReceiver.ACTION_EXECUTE_TASK
            putExtra(ScheduledTaskAlarmReceiver.EXTRA_TASK_ID, task.id)
        }
        val pi = PendingIntent.getBroadcast(
            appContext,
            task.id.hashCode(),
            alarmIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager?.let { am ->
            runCatching {
                if (canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, task.triggerAtMillis, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, task.triggerAtMillis, pi)
                }
            }
        }

        // Also enqueue WorkManager backup so Doze / reboot / OEM task killing still recovers
        runCatching {
            val data = Data.Builder()
                .putString(ScheduledTaskAlarmReceiver.EXTRA_TASK_ID, task.id)
                .build()
            val workRequest = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setInputData(data)
                .addTag("myai_scheduled_task_${task.id}")
                .build()
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                "myai_sched_${task.id}",
                ExistingWorkPolicy.REPLACE,
                workRequest
            )
        }
    }

    private fun disarmSystemTriggers(taskId: String) {
        val alarmIntent = Intent(appContext, ScheduledTaskAlarmReceiver::class.java).apply {
            action = ScheduledTaskAlarmReceiver.ACTION_EXECUTE_TASK
            putExtra(ScheduledTaskAlarmReceiver.EXTRA_TASK_ID, taskId)
        }
        val pi = PendingIntent.getBroadcast(
            appContext,
            taskId.hashCode(),
            alarmIntent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            runCatching { alarmManager?.cancel(pi) }
            pi.cancel()
        }
        runCatching {
            WorkManager.getInstance(appContext).cancelUniqueWork("myai_sched_$taskId")
        }
        runCatching {
            notificationManager?.cancel(taskId.hashCode())
        }
    }

    private fun postActionNotification(
        task: ScheduledTaskEntity,
        title: String,
        body: String,
        directAppPackage: String?,
        socialTaskId: String? = null
    ) {
        val nm = notificationManager ?: return
        ensureNotificationChannel()

        val contentIntent = if (!directAppPackage.isNullOrBlank()) {
            appContext.packageManager.getLaunchIntentForPackage(directAppPackage)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        } else null

        val tapPendingIntent = if (contentIntent != null) {
            PendingIntent.getActivity(
                appContext,
                (task.id + "_tap").hashCode(),
                contentIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            val fallbackIntent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("open_automation_dashboard", true)
                socialTaskId?.let { putExtra("social_task_id", it) }
            }
            fallbackIntent?.let {
                PendingIntent.getActivity(
                    appContext,
                    (task.id + "_app").hashCode(),
                    it,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }
        }

        val dismissIntent = Intent(appContext, ScheduledTaskAlarmReceiver::class.java).apply {
            action = ScheduledTaskAlarmReceiver.ACTION_DISMISS_NOTIFICATION
            putExtra(ScheduledTaskAlarmReceiver.EXTRA_TASK_ID, task.id)
        }
        val dismissPi = PendingIntent.getBroadcast(
            appContext,
            (task.id + "_dismiss").hashCode(),
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .addAction(0, "Dismiss", dismissPi)

        if (tapPendingIntent != null) {
            builder.setContentIntent(tapPendingIntent)
            val actionLabel = if (!directAppPackage.isNullOrBlank()) "Open App" else "Open MY AI"
            builder.addAction(0, actionLabel, tapPendingIntent)
        }

        runCatching { nm.notify(task.id.hashCode(), builder.build()) }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MY AI Scheduled Tasks & Reminders",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts and quick-launch actions for scheduled tasks and reminders"
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "myai_scheduled_tasks"
    }
}
