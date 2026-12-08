package com.example.automation

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.R
import com.example.actions.AppCatalogResolver
import com.example.actions.AppInstallState
import com.example.actions.DeviceAction
import com.example.actions.DeviceActionHandler
import com.example.actions.MediaCommand
import com.example.actions.MyAiAccessibilityService
import com.example.actions.ScrollDirection
import com.example.actions.WhatsAppAutomationResult
import com.example.connectivity.ConnectivityObserver
import com.example.data.local.MyAiDatabase
import com.example.data.local.ScheduledTaskDao
import com.example.data.local.ScheduledTaskEntity
import com.example.data.local.SocialPostTaskDao
import com.example.data.local.SocialPostTaskEntity
import com.example.data.local.TaskExecutionLogDao
import com.example.data.local.TaskExecutionLogEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Executes autonomous device, messaging, contact, download, social, and file tasks in Room-tracked
 * lifecycle: PENDING -> RUNNING -> COMPLETED / NEEDS_USER_TAP / FAILED.
 * - Deduplicates concurrent execution for the same taskId.
 * - Never marks a task COMPLETED unless the actual operation succeeded.
 * - Posts Android notifications on Task Started, Task Completed, and Task Failed.
 * - Queues network-dependent actions while offline and auto-retries via ConnectivityObserver + WorkManager.
 */
class AutonomousTaskExecutor(
    context: Context,
    private val scheduledTaskDao: ScheduledTaskDao,
    private val logDao: TaskExecutionLogDao,
    private val connectivityObserver: ConnectivityObserver? = null,
    private val socialPostTaskDao: SocialPostTaskDao? = null,
    private val deviceExecutor: (Context, DeviceAction) -> Result<String> = { ctx, action ->
        DeviceActionHandler.executeDeviceAction(ctx, action)
    },
    private val contactLookup: (Context, String) -> ContactLookupResult = { ctx, query ->
        ContactResolver.resolveContact(ctx, query)
    },
    private val accessibilityReadyProvider: () -> Boolean = {
        MyAiAccessibilityService.isServiceReady()
    },
    private val whatsappAutomator: suspend (String, String, Set<String>) -> WhatsAppAutomationResult = { name, msg, pkgs ->
        MyAiAccessibilityService.automateWhatsAppSend(
            contactName = name,
            messageText = msg,
            targetPackages = pkgs,
            allowAutoSend = true
        )
    },
    private val foregroundServiceStarter: (Context, String, String) -> Unit = { ctx, title, detail ->
        AutonomousTaskForegroundService.start(ctx, title, detail)
    },
    private val foregroundServiceStopper: (Context) -> Unit = { ctx ->
        AutonomousTaskForegroundService.stop(ctx)
    },
    private val enqueueWorkRequest: (Context, String) -> Unit = { ctx, taskId ->
        enqueueNetworkRetryWorker(ctx, taskId)
    }
) {
    constructor(
        context: Context,
        database: MyAiDatabase,
        connectivityObserver: ConnectivityObserver? = null
    ) : this(
        context = context,
        scheduledTaskDao = database.scheduledTaskDao(),
        logDao = database.taskExecutionLogDao(),
        connectivityObserver = connectivityObserver,
        socialPostTaskDao = database.socialPostTaskDao()
    )

    private val appContext = context.applicationContext
    private val inFlightTaskIds = ConcurrentHashMap.newKeySet<String>()
    private val notificationManager by lazy {
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    }

    fun observeConnectivityAndAutoRetry(scope: CoroutineScope) {
        val observer = connectivityObserver ?: return
        scope.launch(Dispatchers.IO) {
            observer.status
                .map { it.isOnline }
                .distinctUntilChanged()
                .collect { online ->
                    if (online) {
                        retryWaitingInternetTasks()
                    }
                }
        }
    }

    suspend fun retryWaitingInternetTasks() {
        val pending = scheduledTaskDao.getPending()
        for (task in pending) {
            if (task.errorMessage == WAITING_FOR_INTERNET_MARKER && isNetworkConnected()) {
                executeStoredTaskById(task.id, fromUserTap = false)
            }
        }
    }

    suspend fun executeParsedTask(
        parsed: ParsedAutonomousTask,
        allowPermissionPrompt: Boolean = true,
        selectedContactOverride: ContactMatch? = null
    ): AutonomousExecutionResult {
        val now = System.currentTimeMillis()
        val taskId = UUID.randomUUID().toString()
        val entity = ScheduledTaskEntity(
            id = taskId,
            title = parsed.title,
            actionType = parsed.actionType.name,
            targetPackage = null,
            targetLabel = parsed.targetQuery,
            payloadJson = encodePayload(parsed, selectedContactOverride),
            triggerAtMillis = now,
            repeatIntervalMillis = 0L,
            status = "PENDING",
            lastRunAtMillis = null,
            errorMessage = null,
            createdAtMillis = now,
            updatedAtMillis = now
        )
        scheduledTaskDao.upsert(entity)
        logEvent(entity, "PENDING", "Task queued: ${parsed.title}")

        return runTaskEntity(
            task = entity,
            parsed = parsed,
            selectedContactOverride = selectedContactOverride,
            allowPermissionPrompt = allowPermissionPrompt,
            fromUserTap = true
        )
    }

    suspend fun executeStoredTaskById(
        taskId: String,
        fromUserTap: Boolean = false
    ): AutonomousExecutionResult {
        val task = scheduledTaskDao.getById(taskId)
            ?: return AutonomousExecutionResult(
                taskId = taskId,
                status = AutonomousExecutionStatus.FAILED,
                userMessage = "Task not found.",
                detail = "Task $taskId no longer exists."
            )
        if (task.status == "PAUSED" || task.status == "CANCELLED") {
            return AutonomousExecutionResult(
                taskId = taskId,
                status = AutonomousExecutionStatus.FAILED,
                userMessage = "Task is ${task.status.lowercase()}.",
                detail = "Skipped because status is ${task.status}."
            )
        }
        val (parsed, contactOverride) = decodePayload(task)
            ?: return AutonomousExecutionResult(
                taskId = taskId,
                status = AutonomousExecutionStatus.FAILED,
                userMessage = "Unable to decode task parameters.",
                detail = "Malformed task payload."
            )

        return runTaskEntity(
            task = task,
            parsed = parsed,
            selectedContactOverride = contactOverride,
            allowPermissionPrompt = fromUserTap,
            fromUserTap = fromUserTap
        )
    }

    private suspend fun runTaskEntity(
        task: ScheduledTaskEntity,
        parsed: ParsedAutonomousTask,
        selectedContactOverride: ContactMatch?,
        allowPermissionPrompt: Boolean,
        fromUserTap: Boolean
    ): AutonomousExecutionResult {
        if (!inFlightTaskIds.add(task.id)) {
            return AutonomousExecutionResult(
                taskId = task.id,
                status = AutonomousExecutionStatus.RUNNING,
                userMessage = "Task **${parsed.title}** is already running.",
                detail = "Skipped duplicate execution trigger for active task ${task.id}."
            )
        }
        try {
            return runTaskEntityInternal(
                task = task,
                parsed = parsed,
                selectedContactOverride = selectedContactOverride,
                allowPermissionPrompt = allowPermissionPrompt,
                fromUserTap = fromUserTap
            )
        } finally {
            inFlightTaskIds.remove(task.id)
        }
    }

    private suspend fun runTaskEntityInternal(
        task: ScheduledTaskEntity,
        parsed: ParsedAutonomousTask,
        selectedContactOverride: ContactMatch?,
        allowPermissionPrompt: Boolean,
        fromUserTap: Boolean
    ): AutonomousExecutionResult {
        val now = System.currentTimeMillis()

        // Network guard for internet-dependent autonomous actions
        if (parsed.actionType.requiresInternet && !isNetworkConnected()) {
            val queued = task.copy(
                status = "PENDING",
                errorMessage = WAITING_FOR_INTERNET_MARKER,
                updatedAtMillis = now
            )
            scheduledTaskDao.upsert(queued)
            logEvent(queued, "PENDING", WAITING_FOR_INTERNET_MARKER)
            postLifecycleNotification(
                task = queued,
                title = "Queued (Offline): ${parsed.title}",
                body = WAITING_FOR_INTERNET_MARKER + " — will auto-run when internet returns."
            )
            runCatching { enqueueWorkRequest(appContext, queued.id) }
            val userMsg = if (parsed.isUrdu) {
                "انٹرنیٹ بند ہے۔ ٹاسک **${parsed.title}** کو قطار میں رکھ دیا گیا ہے اور انٹرنیٹ آتے ہی خودکار طور پر مکمل کر دیا جائے گا۔"
            } else {
                "Internet is currently offline. Task **${parsed.title}** is marked **PENDING** and will execute automatically as soon as connectivity returns."
            }
            return AutonomousExecutionResult(
                taskId = task.id,
                status = AutonomousExecutionStatus.PENDING,
                userMessage = userMsg,
                detail = WAITING_FOR_INTERNET_MARKER
            )
        }

        // Transition strictly to RUNNING and post Started notification
        val runningTask = task.copy(
            status = "RUNNING",
            errorMessage = null,
            updatedAtMillis = now
        )
        scheduledTaskDao.upsert(runningTask)
        logEvent(runningTask, "RUNNING", "Started executing ${parsed.title}")
        postLifecycleNotification(
            task = runningTask,
            title = "Started: ${parsed.title}",
            body = "MY AI is executing your task…"
        )

        val isMultiStepAccessibility = parsed.actionType == AutonomousTaskActionType.WHATSAPP_MESSAGE &&
            accessibilityReadyProvider()
        if (isMultiStepAccessibility) {
            foregroundServiceStarter(appContext, "Running: ${parsed.title}", "Completing WhatsApp action…")
        }

        val result = try {
            performTaskAction(
                task = runningTask,
                parsed = parsed,
                selectedContactOverride = selectedContactOverride,
                allowPermissionPrompt = allowPermissionPrompt,
                fromUserTap = fromUserTap
            )
        } finally {
            if (isMultiStepAccessibility) {
                foregroundServiceStopper(appContext)
            }
        }

        val doneAt = System.currentTimeMillis()
        when (result.status) {
            AutonomousExecutionStatus.COMPLETED -> {
                val completed = runningTask.copy(
                    status = "COMPLETED",
                    lastRunAtMillis = doneAt,
                    errorMessage = null,
                    updatedAtMillis = doneAt
                )
                scheduledTaskDao.upsert(completed)
                logEvent(completed, "COMPLETED", result.detail)
                postLifecycleNotification(
                    task = completed,
                    title = "Completed: ${parsed.title}",
                    body = result.detail
                )
            }
            AutonomousExecutionStatus.NEEDS_USER_TAP,
            AutonomousExecutionStatus.NEEDS_CONTACT_CHOICE -> {
                val waiting = runningTask.copy(
                    status = "NEEDS_USER_TAP",
                    lastRunAtMillis = doneAt,
                    errorMessage = result.detail,
                    updatedAtMillis = doneAt
                )
                scheduledTaskDao.upsert(waiting)
                logEvent(waiting, "NEEDS_USER_TAP", result.detail)
                postLifecycleNotification(
                    task = waiting,
                    title = "Action Ready: ${parsed.title}",
                    body = result.detail
                )
            }
            AutonomousExecutionStatus.NEEDS_PERMISSION -> {
                // Keep PENDING while waiting for one-time permission grant
                val waitingPerm = runningTask.copy(
                    status = "PENDING",
                    errorMessage = result.detail,
                    updatedAtMillis = doneAt
                )
                scheduledTaskDao.upsert(waitingPerm)
                logEvent(waitingPerm, "PENDING", result.detail)
            }
            AutonomousExecutionStatus.PENDING -> {
                val queued = runningTask.copy(
                    status = "PENDING",
                    errorMessage = result.detail,
                    updatedAtMillis = doneAt
                )
                scheduledTaskDao.upsert(queued)
                logEvent(queued, "PENDING", result.detail)
            }
            AutonomousExecutionStatus.FAILED,
            AutonomousExecutionStatus.RUNNING -> {
                val failed = runningTask.copy(
                    status = "FAILED",
                    lastRunAtMillis = doneAt,
                    errorMessage = result.detail,
                    updatedAtMillis = doneAt
                )
                scheduledTaskDao.upsert(failed)
                logEvent(failed, "FAILED", result.detail)
                postLifecycleNotification(
                    task = failed,
                    title = "Failed: ${parsed.title}",
                    body = result.detail
                )
            }
        }

        return result
    }

    private suspend fun performTaskAction(
        task: ScheduledTaskEntity,
        parsed: ParsedAutonomousTask,
        selectedContactOverride: ContactMatch?,
        allowPermissionPrompt: Boolean,
        fromUserTap: Boolean
    ): AutonomousExecutionResult {
        return when (parsed.actionType) {
            AutonomousTaskActionType.WHATSAPP_MESSAGE ->
                executeWhatsAppMessage(task, parsed, selectedContactOverride, allowPermissionPrompt)

            AutonomousTaskActionType.SEND_SMS ->
                executeSms(task, parsed, selectedContactOverride, allowPermissionPrompt)

            AutonomousTaskActionType.CALL_CONTACT ->
                executeCallContact(task, parsed, selectedContactOverride, allowPermissionPrompt)

            AutonomousTaskActionType.MANAGE_FILES -> {
                val action = DeviceAction.ManageFiles(
                    cleanTempCache = parsed.cleanTempCache,
                    openDownloads = !parsed.cleanTempCache
                )
                executeDeviceActionMapped(task, parsed, action, fromUserTap)
            }

            AutonomousTaskActionType.DOWNLOAD_FILE -> {
                executeDownloadFile(task, parsed, fromUserTap)
            }

            AutonomousTaskActionType.SOCIAL_POST -> {
                executeSocialPostPreparation(task, parsed)
            }

            AutonomousTaskActionType.READ_SCREEN,
            AutonomousTaskActionType.CLICK_UI,
            AutonomousTaskActionType.SCROLL_SCREEN,
            AutonomousTaskActionType.GLOBAL_NAV -> {
                val deviceAction = parsed.deviceAction ?: return failedResult(task, parsed, "Unsupported screen action.")
                if (!accessibilityReadyProvider() && !DeviceActionHandler.isAccessibilityServiceEnabled(appContext)) {
                    val msg = if (parsed.isUrdu) {
                        "**${parsed.title}** کے لیے MY AI Accessibility Service فعال کرنا ضروری ہے۔ نیچے بٹن سے سیٹنگز کھولیں۔"
                    } else {
                        "**${parsed.title}** requires MY AI Accessibility Service to be enabled in Android Settings."
                    }
                    return AutonomousExecutionResult(
                        taskId = task.id,
                        status = AutonomousExecutionStatus.FAILED,
                        userMessage = msg,
                        detail = "Accessibility Service is disabled.",
                        requiresAccessibility = true,
                        fallbackDeviceAction = deviceAction
                    )
                }
                executeDeviceActionMapped(task, parsed, deviceAction, fromUserTap)
            }

            AutonomousTaskActionType.OPEN_APP,
            AutonomousTaskActionType.OPEN_SETTINGS,
            AutonomousTaskActionType.OPEN_URL,
            AutonomousTaskActionType.TOGGLE_FLASHLIGHT,
            AutonomousTaskActionType.OPEN_CAMERA,
            AutonomousTaskActionType.MEDIA_CONTROL -> {
                val deviceAction = parsed.deviceAction ?: reconstructDeviceAction(parsed)
                    ?: return failedResult(task, parsed, "No executable action resolved for ${parsed.title}.")
                executeDeviceActionMapped(task, parsed, deviceAction, fromUserTap)
            }
        }
    }

    private fun executeDownloadFile(
        task: ScheduledTaskEntity,
        parsed: ParsedAutonomousTask,
        fromUserTap: Boolean
    ): AutonomousExecutionResult {
        val url = parsed.url.trim()
        if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            return executeDeviceActionMapped(
                task = task,
                parsed = parsed,
                deviceAction = DeviceAction.DownloadUrl(url = url, fileName = parsed.targetQuery),
                fromUserTap = fromUserTap
            )
        }
        // No direct URL supplied in natural language: open Android Downloads & instruct cleanly
        runCatching {
            deviceExecutor(appContext, DeviceAction.ManageFiles(cleanTempCache = false, openDownloads = true))
        }
        val detail = "Opened Android Downloads. Provide an https:// file link to start DownloadManager automatically."
        val msg = if (parsed.isUrdu) {
            "براہ کرم فائل ڈاؤن لوڈ شروع کرنے کے لیے براہ راست لنک (`https://...`) فراہم کریں۔ آپ کا ڈاؤن لوڈ فولڈر کھول دیا گیا ہے۔"
        } else {
            "Opened your Android **Downloads** folder. Paste a direct `https://` file link whenever you'd like MY AI to download a file in the background."
        }
        return AutonomousExecutionResult(
            taskId = task.id,
            status = AutonomousExecutionStatus.NEEDS_USER_TAP,
            userMessage = msg,
            detail = detail
        )
    }

    private suspend fun executeSocialPostPreparation(
        task: ScheduledTaskEntity,
        parsed: ParsedAutonomousTask
    ): AutonomousExecutionResult {
        val platform = parsed.socialPlatform ?: SocialPlatform.TIKTOK
        val now = System.currentTimeMillis()
        val socialTaskId = "auto_${task.id}"
        val mime = parsed.mediaMimeType.ifBlank { "video/*" }

        if (socialPostTaskDao != null) {
            val existing = socialPostTaskDao.getById(socialTaskId)
            val entity = SocialPostTaskEntity(
                id = socialTaskId,
                platform = platform.name,
                videoUriString = existing?.videoUriString.orEmpty(),
                videoDisplayName = existing?.videoDisplayName?.takeIf { it.isNotBlank() } ?: "Select Photo or Video",
                title = parsed.title,
                caption = parsed.messageText,
                description = "",
                scheduledAtMillis = now,
                status = if (existing?.videoUriString.isNullOrBlank()) "AWAITING_MEDIA" else "AWAITING_CONFIRMATION",
                platformLimitationNote = platform.limitationNote,
                externalDetail = "MIME:$mime",
                createdAtMillis = existing?.createdAtMillis ?: now,
                updatedAtMillis = now
            )
            socialPostTaskDao.upsert(entity)
        }

        val detail = "${platform.displayName} post prepared — open Automation → Social tab to attach your photo/video and tap Confirm."
        val msg = if (parsed.isUrdu) {
            "**${platform.displayName}** پوسٹ تیار کر لی گئی ہے۔ Automation Dashboard میں جا کر تصویر یا ویڈیو منتخب کریں اور **Confirm & Open Composer** دبائیں۔"
        } else {
            "**${platform.displayName}** workflow is ready in **Automation → Social Uploads**. Select your photo or video there and tap **Confirm & Open Composer** to publish."
        }
        return AutonomousExecutionResult(
            taskId = task.id,
            status = AutonomousExecutionStatus.NEEDS_USER_TAP,
            userMessage = msg,
            detail = detail
        )
    }

    private suspend fun executeWhatsAppMessage(
        task: ScheduledTaskEntity,
        parsed: ParsedAutonomousTask,
        selectedContactOverride: ContactMatch?,
        allowPermissionPrompt: Boolean
    ): AutonomousExecutionResult {
        val waStandard = AppCatalogResolver.resolveApp(appContext, "WhatsApp")
        val waBusiness = AppCatalogResolver.resolveApp(appContext, "WhatsApp Business")
        val installedWhatsApp = when {
            waStandard.installState == AppInstallState.INSTALLED && waStandard.packageName != null -> waStandard
            waBusiness.installState == AppInstallState.INSTALLED && waBusiness.packageName != null -> waBusiness
            else -> null
        }

        if (installedWhatsApp == null) {
            val detail = "WhatsApp is not installed or is disabled on this device."
            val msg = if (parsed.isUrdu) {
                "یہ کام مکمل نہیں ہو سکا کیونکہ اس فون پر WhatsApp انسٹال یا فعال نہیں ہے۔"
            } else {
                detail
            }
            return AutonomousExecutionResult(
                taskId = task.id,
                status = AutonomousExecutionStatus.FAILED,
                userMessage = msg,
                detail = detail
            )
        }

        val waPackage = installedWhatsApp.packageName!!
        val targetContact = selectedContactOverride ?: when (val lookup = contactLookup(appContext, parsed.targetQuery)) {
            is ContactLookupResult.Found -> lookup.contact
            is ContactLookupResult.Ambiguous -> {
                val choicesText = lookup.matches.joinToString("\n") { "• ${it.displayName} (${it.phoneNumber})" }
                val msg = if (parsed.isUrdu) {
                    "**${parsed.targetQuery}** نام کے ایک سے زیادہ کانٹیکٹس ملے ہیں:\n$choicesText\nبراہ کرم پورا نام یا نمبر بتائیں۔"
                } else {
                    "Multiple contacts matched **${parsed.targetQuery}**:\n$choicesText\nPlease reply with the full name or number."
                }
                return AutonomousExecutionResult(
                    taskId = task.id,
                    status = AutonomousExecutionStatus.NEEDS_CONTACT_CHOICE,
                    userMessage = msg,
                    detail = "Multiple contacts match \"${parsed.targetQuery}\".",
                    contactChoices = lookup.matches
                )
            }
            ContactLookupResult.PermissionRequired -> {
                // Only prompt for READ_CONTACTS once when not yet granted and Accessibility cannot search on its own
                if (allowPermissionPrompt && !accessibilityReadyProvider()) {
                    val msg = if (parsed.isUrdu) {
                        "**${parsed.targetQuery}** کا نمبر تلاش کرنے کے لیے Contacts کی اجازت درکار ہے۔"
                    } else {
                        "I need **Contacts** permission once to look up **${parsed.targetQuery}** and open their WhatsApp chat."
                    }
                    return AutonomousExecutionResult(
                        taskId = task.id,
                        status = AutonomousExecutionStatus.NEEDS_PERMISSION,
                        userMessage = msg,
                        detail = "Contacts permission required for lookup.",
                        requiresContactsPermission = true
                    )
                }
                null
            }
            is ContactLookupResult.NotFound -> null
        }

        // Launch WhatsApp directly to contact chat if phone resolved, or launch WhatsApp main app for Accessibility search
        val launchResult = runCatching {
            val intent = if (targetContact != null && targetContact.whatsappDigits.isNotBlank()) {
                val url = "https://api.whatsapp.com/send?phone=${Uri.encode(targetContact.whatsappDigits)}&text=${Uri.encode(parsed.messageText)}"
                Intent(Intent.ACTION_VIEW, url.toUri()).apply {
                    setPackage(waPackage)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
            } else if (accessibilityReadyProvider()) {
                appContext.packageManager.getLaunchIntentForPackage(waPackage)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                } ?: throw IllegalStateException("WhatsApp launch intent unavailable.")
            } else {
                throw IllegalStateException("Contact \"${parsed.targetQuery}\" was not found in your Android Contacts.")
            }
            appContext.startActivity(intent)
        }

        if (launchResult.isFailure) {
            val err = launchResult.exceptionOrNull()?.localizedMessage ?: "Unable to open WhatsApp chat."
            return failedResult(task, parsed, err)
        }

        val targetName = targetContact?.displayName ?: parsed.targetQuery
        if (!accessibilityReadyProvider()) {
            val detail = "Opened WhatsApp chat for $targetName with your message ready — tap Send in WhatsApp (or enable MY AI Accessibility Service for automatic send)."
            val msg = if (parsed.isUrdu) {
                "**$targetName** کی WhatsApp چیٹ پیغام (`${parsed.messageText}`) کے ساتھ کھول دی گئی ہے۔ بھیجنے کے لیے WhatsApp میں **Send** دبائیں (خودکار ارسال کے لیے MY AI Accessibility Service فعال کریں)۔"
            } else {
                "Opened WhatsApp chat for **$targetName** with your message prefilled: \"${parsed.messageText}\".\n\nTap **Send** in WhatsApp to complete delivery, or enable **MY AI Accessibility Service** in Settings for hands-free sending."
            }
            return AutonomousExecutionResult(
                taskId = task.id,
                status = AutonomousExecutionStatus.NEEDS_USER_TAP,
                userMessage = msg,
                detail = detail,
                requiresAccessibility = true
            )
        }

        return when (val uiOutcome = whatsappAutomator(targetName, parsed.messageText, setOf("com.whatsapp", "com.whatsapp.w4b"))) {
            is WhatsAppAutomationResult.Sent -> {
                val msg = if (parsed.isUrdu) {
                    "WhatsApp پر **$targetName** کو پیغام بھیج دیا گیا: \"${parsed.messageText}\""
                } else {
                    "Sent WhatsApp message to **$targetName**: \"${parsed.messageText}\""
                }
                AutonomousExecutionResult(
                    taskId = task.id,
                    status = AutonomousExecutionStatus.COMPLETED,
                    userMessage = msg,
                    detail = uiOutcome.detail
                )
            }
            is WhatsAppAutomationResult.NeedsManualSend -> {
                val msg = if (parsed.isUrdu) {
                    "WhatsApp پر **$targetName** کی چیٹ کھول دی گئی ہے۔ براہ کرم Send بٹن دبائیں۔ (${uiOutcome.reason})"
                } else {
                    uiOutcome.reason
                }
                AutonomousExecutionResult(
                    taskId = task.id,
                    status = AutonomousExecutionStatus.NEEDS_USER_TAP,
                    userMessage = msg,
                    detail = uiOutcome.reason
                )
            }
            is WhatsAppAutomationResult.LockedOrBlocked -> {
                val msg = if (parsed.isUrdu) {
                    "WhatsApp لاک ہے۔ پیغام بھیجنے کے لیے فنگر پرنٹ یا PIN سے ان لاک کریں۔"
                } else {
                    uiOutcome.reason
                }
                AutonomousExecutionResult(
                    taskId = task.id,
                    status = AutonomousExecutionStatus.NEEDS_USER_TAP,
                    userMessage = msg,
                    detail = uiOutcome.reason
                )
            }
            is WhatsAppAutomationResult.Failed -> {
                failedResult(task, parsed, uiOutcome.reason)
            }
        }
    }

    private fun executeSms(
        task: ScheduledTaskEntity,
        parsed: ParsedAutonomousTask,
        selectedContactOverride: ContactMatch?,
        allowPermissionPrompt: Boolean
    ): AutonomousExecutionResult {
        val contact = selectedContactOverride ?: when (val lookup = contactLookup(appContext, parsed.targetQuery)) {
            is ContactLookupResult.Found -> lookup.contact
            is ContactLookupResult.Ambiguous -> {
                return AutonomousExecutionResult(
                    taskId = task.id,
                    status = AutonomousExecutionStatus.NEEDS_CONTACT_CHOICE,
                    userMessage = "Multiple contacts matched **${parsed.targetQuery}**: " +
                        lookup.matches.joinToString(", ") { "${it.displayName} (${it.phoneNumber})" },
                    detail = "Ambiguous contact match",
                    contactChoices = lookup.matches
                )
            }
            ContactLookupResult.PermissionRequired -> {
                return if (allowPermissionPrompt) {
                    AutonomousExecutionResult(
                        taskId = task.id,
                        status = AutonomousExecutionStatus.NEEDS_PERMISSION,
                        userMessage = "I need **Contacts** permission once to look up **${parsed.targetQuery}**'s phone number.",
                        detail = "Contacts permission required",
                        requiresContactsPermission = true
                    )
                } else {
                    failedResult(task, parsed, "Contacts permission was denied; please provide a phone number directly.")
                }
            }
            is ContactLookupResult.NotFound -> {
                return failedResult(task, parsed, "Contact \"${parsed.targetQuery}\" not found in Contacts.")
            }
        }

        val launched = runCatching {
            val smsIntent = Intent(Intent.ACTION_SENDTO, "smsto:${Uri.encode(contact.phoneNumber)}".toUri()).apply {
                putExtra("sms_body", parsed.messageText)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(smsIntent)
        }

        return if (launched.isSuccess) {
            val detail = "Opened SMS composer for ${contact.displayName} (${contact.phoneNumber}) with your message ready — tap Send to deliver."
            val msg = if (parsed.isUrdu) {
                "**${contact.displayName}** کے لیے SMS پیغام (`${parsed.messageText}`) تیار کر کے میسجز ایپ کھول دی گئی ہے۔ بھیجنے کے لیے Send دبائیں۔"
            } else {
                detail
            }
            AutonomousExecutionResult(
                taskId = task.id,
                status = AutonomousExecutionStatus.NEEDS_USER_TAP,
                userMessage = msg,
                detail = detail
            )
        } else {
            failedResult(task, parsed, launched.exceptionOrNull()?.localizedMessage ?: "No SMS app available.")
        }
    }

    private fun executeCallContact(
        task: ScheduledTaskEntity,
        parsed: ParsedAutonomousTask,
        selectedContactOverride: ContactMatch?,
        allowPermissionPrompt: Boolean
    ): AutonomousExecutionResult {
        val contact = selectedContactOverride ?: when (val lookup = contactLookup(appContext, parsed.targetQuery)) {
            is ContactLookupResult.Found -> lookup.contact
            is ContactLookupResult.Ambiguous -> {
                return AutonomousExecutionResult(
                    taskId = task.id,
                    status = AutonomousExecutionStatus.NEEDS_CONTACT_CHOICE,
                    userMessage = "Multiple contacts matched **${parsed.targetQuery}**: " +
                        lookup.matches.joinToString(", ") { "${it.displayName} (${it.phoneNumber})" },
                    detail = "Ambiguous contact match",
                    contactChoices = lookup.matches
                )
            }
            ContactLookupResult.PermissionRequired -> {
                return if (allowPermissionPrompt) {
                    AutonomousExecutionResult(
                        taskId = task.id,
                        status = AutonomousExecutionStatus.NEEDS_PERMISSION,
                        userMessage = "I need **Contacts** permission once to look up **${parsed.targetQuery}**'s phone number.",
                        detail = "Contacts permission required",
                        requiresContactsPermission = true
                    )
                } else {
                    failedResult(task, parsed, "Contacts permission denied; please provide the phone number directly.")
                }
            }
            is ContactLookupResult.NotFound -> {
                return failedResult(task, parsed, "Contact \"${parsed.targetQuery}\" not found in Contacts.")
            }
        }

        val launched = deviceExecutor(appContext, DeviceAction.DialNumber(contact.phoneNumber))
        return if (launched.isSuccess) {
            val detail = "Opened phone dialer for ${contact.displayName} (${contact.phoneNumber})."
            val msg = if (parsed.isUrdu) {
                "**${contact.displayName}** (${contact.phoneNumber}) کے لیے فون ڈائلر کھول دیا گیا ہے۔"
            } else {
                detail
            }
            AutonomousExecutionResult(
                taskId = task.id,
                status = AutonomousExecutionStatus.COMPLETED,
                userMessage = msg,
                detail = detail
            )
        } else {
            failedResult(task, parsed, launched.exceptionOrNull()?.localizedMessage ?: "Unable to open phone dialer.")
        }
    }

    private fun executeDeviceActionMapped(
        task: ScheduledTaskEntity,
        parsed: ParsedAutonomousTask,
        deviceAction: DeviceAction,
        fromUserTap: Boolean
    ): AutonomousExecutionResult {
        val exec = deviceExecutor(appContext, deviceAction)
        return if (exec.isSuccess) {
            val detail = exec.getOrNull() ?: "Completed ${parsed.title}"
            val msg = if (parsed.isUrdu && deviceAction !is DeviceAction.ReadScreenContent) {
                "مکمل: $detail"
            } else {
                detail
            }
            AutonomousExecutionResult(
                taskId = task.id,
                status = AutonomousExecutionStatus.COMPLETED,
                userMessage = msg,
                detail = detail
            )
        } else {
            val err = exec.exceptionOrNull()?.localizedMessage ?: "Action failed."
            if (!fromUserTap && deviceAction is DeviceAction.OpenApp) {
                AutonomousExecutionResult(
                    taskId = task.id,
                    status = AutonomousExecutionStatus.NEEDS_USER_TAP,
                    userMessage = "Tap notification to open ${parsed.targetQuery}.",
                    detail = err
                )
            } else {
                failedResult(task, parsed, err)
            }
        }
    }

    private fun failedResult(
        task: ScheduledTaskEntity,
        parsed: ParsedAutonomousTask,
        reason: String
    ): AutonomousExecutionResult {
        val msg = if (parsed.isUrdu) {
            "ٹاسک **${parsed.title}** مکمل نہیں ہو سکا: $reason"
        } else {
            "Task **${parsed.title}** failed: $reason"
        }
        return AutonomousExecutionResult(
            taskId = task.id,
            status = AutonomousExecutionStatus.FAILED,
            userMessage = msg,
            detail = reason
        )
    }

    private fun reconstructDeviceAction(parsed: ParsedAutonomousTask): DeviceAction? {
        return when (parsed.actionType) {
            AutonomousTaskActionType.OPEN_APP -> DeviceAction.OpenApp(parsed.targetQuery)
            AutonomousTaskActionType.OPEN_SETTINGS -> DeviceAction.OpenSettings(
                parsed.targetQuery,
                parsed.settingsAction.ifBlank { android.provider.Settings.ACTION_SETTINGS }
            )
            AutonomousTaskActionType.OPEN_URL -> DeviceAction.OpenUrl(parsed.url.ifBlank { parsed.targetQuery })
            AutonomousTaskActionType.OPEN_CAMERA -> DeviceAction.OpenCamera
            AutonomousTaskActionType.TOGGLE_FLASHLIGHT -> DeviceAction.ToggleFlashlight(null)
            AutonomousTaskActionType.MEDIA_CONTROL -> {
                val cmd = runCatching { MediaCommand.valueOf(parsed.targetQuery) }.getOrNull()
                    ?: MediaCommand.PLAY_PAUSE
                DeviceAction.MediaControl(cmd)
            }
            AutonomousTaskActionType.SCROLL_SCREEN -> {
                val dir = runCatching { ScrollDirection.valueOf(parsed.targetQuery) }.getOrNull()
                    ?: ScrollDirection.DOWN
                DeviceAction.ScrollScreen(dir)
            }
            AutonomousTaskActionType.READ_SCREEN -> DeviceAction.ReadScreenContent
            AutonomousTaskActionType.CLICK_UI -> DeviceAction.ClickUiElement(parsed.targetQuery)
            AutonomousTaskActionType.MANAGE_FILES -> DeviceAction.ManageFiles(cleanTempCache = parsed.cleanTempCache)
            AutonomousTaskActionType.DOWNLOAD_FILE -> DeviceAction.DownloadUrl(parsed.url, parsed.targetQuery)
            else -> null
        }
    }

    private fun isNetworkConnected(): Boolean {
        connectivityObserver?.let { return it.refresh().isOnline }
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        return runCatching {
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }.getOrDefault(false)
    }

    private fun encodePayload(parsed: ParsedAutonomousTask, contact: ContactMatch?): String {
        return JSONObject().apply {
            put("actionType", parsed.actionType.name)
            put("targetQuery", parsed.targetQuery)
            put("messageText", parsed.messageText)
            put("settingsAction", parsed.settingsAction)
            put("url", parsed.url)
            put("cleanTempCache", parsed.cleanTempCache)
            put("isUrdu", parsed.isUrdu)
            put("mediaMimeType", parsed.mediaMimeType)
            parsed.socialPlatform?.let { put("socialPlatform", it.name) }
            if (contact != null) {
                put("contactName", contact.displayName)
                put("contactPhone", contact.phoneNumber)
                put("contactWaDigits", contact.whatsappDigits)
            }
        }.toString()
    }

    private fun decodePayload(entity: ScheduledTaskEntity): Pair<ParsedAutonomousTask, ContactMatch?>? {
        return runCatching {
            val obj = JSONObject(entity.payloadJson)
            val actionType = AutonomousTaskActionType.valueOf(obj.getString("actionType"))
            val platform = obj.optString("socialPlatform", "").takeIf { it.isNotBlank() }?.let {
                runCatching { SocialPlatform.valueOf(it) }.getOrNull()
            }
            val parsed = ParsedAutonomousTask(
                title = entity.title,
                actionType = actionType,
                targetQuery = obj.optString("targetQuery", entity.targetLabel),
                messageText = obj.optString("messageText", ""),
                settingsAction = obj.optString("settingsAction", ""),
                url = obj.optString("url", ""),
                cleanTempCache = obj.optBoolean("cleanTempCache", false),
                isUrdu = obj.optBoolean("isUrdu", false),
                mediaMimeType = obj.optString("mediaMimeType", "video/*"),
                socialPlatform = platform
            )
            val contact = if (obj.has("contactPhone") && obj.has("contactWaDigits")) {
                ContactMatch(
                    displayName = obj.optString("contactName", parsed.targetQuery),
                    phoneNumber = obj.optString("contactPhone"),
                    normalizedDigits = ContactResolver.normalizePhoneDigits(obj.optString("contactPhone")),
                    whatsappDigits = obj.optString("contactWaDigits")
                )
            } else null
            parsed to contact
        }.getOrNull()
    }

    private suspend fun logEvent(task: ScheduledTaskEntity, status: String, detail: String) {
        logDao.insert(
            TaskExecutionLogEntity(
                taskId = task.id,
                taskType = task.actionType,
                title = task.title,
                status = status,
                detail = detail,
                timestampMillis = System.currentTimeMillis()
            )
        )
    }

    private fun postLifecycleNotification(
        task: ScheduledTaskEntity,
        title: String,
        body: String
    ) {
        val nm = notificationManager ?: return
        ensureNotificationChannel()

        val openAppIntent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("open_automation_dashboard", true)
        }
        val pi = openAppIntent?.let {
            PendingIntent.getActivity(
                appContext,
                (task.id + "_auto").hashCode(),
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .apply {
                if (pi != null) setContentIntent(pi)
            }
            .build()

        runCatching { nm.notify(task.id.hashCode(), notification) }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = runCatching { appContext.getString(R.string.autonomous_task_channel_name) }
                .getOrDefault("Autonomous Assistant Tasks")
            val channel = NotificationChannel(
                CHANNEL_ID,
                name,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Start, completion, and failure notifications for autonomous MY AI tasks"
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "myai_autonomous_tasks"
        const val WAITING_FOR_INTERNET_MARKER = "Waiting for internet connection"

        fun enqueueNetworkRetryWorker(context: Context, taskId: String) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val data = Data.Builder()
                .putString(AutonomousTaskWorker.EXTRA_TASK_ID, taskId)
                .build()
            val work = OneTimeWorkRequestBuilder<AutonomousTaskWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .setInputData(data)
                .addTag("myai_autonomous_$taskId")
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "myai_auto_retry_$taskId",
                ExistingWorkPolicy.REPLACE,
                work
            )
        }
    }
}
