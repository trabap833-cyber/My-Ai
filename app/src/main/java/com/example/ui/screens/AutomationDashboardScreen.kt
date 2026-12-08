package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.actions.AppCatalogResolver
import com.example.actions.AppInstallState
import com.example.actions.DeviceAction
import com.example.actions.DeviceActionHandler
import com.example.actions.ResolvedAppResult
import com.example.automation.SocialPlatform
import com.example.data.local.ScheduledTaskEntity
import com.example.data.local.SocialPostTaskEntity
import com.example.data.local.TaskExecutionLogEntity
import com.example.media.AttachmentProcessor
import com.example.share.ApkShareHelper
import com.example.share.ApkShareInfo
import com.example.ui.theme.ElectricBlue
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.NeonCyan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private enum class AutomationTab(val label: String) {
    APPS("Apps"),
    SCHEDULE("Schedule"),
    SOCIAL("Social"),
    RUNNING("Running"),
    HISTORY("History"),
    PERMISSIONS("Permissions"),
    SHARE("Share App")
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AutomationDashboardScreen(
    scheduledTasks: List<ScheduledTaskEntity>,
    socialTasks: List<SocialPostTaskEntity>,
    executionLogs: List<TaskExecutionLogEntity>,
    canScheduleExactAlarms: Boolean,
    isIgnoringBatteryOptimizations: Boolean,
    onBack: () -> Unit,
    onLaunchApp: (ResolvedAppResult) -> Unit,
    onScheduleAppTask: (appQuery: String, delayMinutes: Int, repeatDaily: Boolean, repeatWeekly: Boolean) -> Unit,
    onScheduleReminder: (message: String, delayMinutes: Int, repeatDaily: Boolean, repeatWeekly: Boolean) -> Unit,
    onRunTaskNow: (String) -> Unit,
    onPauseTask: (String) -> Unit,
    onResumeTask: (String) -> Unit,
    onEditTaskDelay: (taskId: String, newTitle: String, addMinutes: Int) -> Unit,
    onCancelTask: (String) -> Unit,
    onDeleteTask: (String) -> Unit,
    onClearHistory: () -> Unit,
    onCreateSocialTask: (
        platform: SocialPlatform,
        videoUri: Uri,
        videoName: String,
        title: String,
        caption: String,
        description: String,
        delayMinutes: Int,
        mediaMimeType: String
    ) -> Unit,
    onAttachMediaAndLaunchSocialTask: (taskId: String, uri: Uri, mediaName: String, mimeType: String) -> Unit = { _, _, _, _ -> },
    onLaunchSocialComposer: (String) -> Unit,
    onCancelSocialTask: (String) -> Unit,
    onDeleteSocialTask: (String) -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenBatteryOptimizationSettings: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableStateOf(AutomationTab.APPS) }
    var appCatalog by remember { mutableStateOf<List<ResolvedAppResult>>(emptyList()) }
    var appSearchQuery by remember { mutableStateOf("") }
    var permStatus by remember { mutableStateOf(DeviceActionHandler.getPermissionStatus(context)) }
    var notifGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        )
    }
    var apkShareInfo by remember {
        mutableStateOf(ApkShareInfo(apkFile = null, sizeBytes = 0L, isSplitApk = false, splitCount = 0))
    }

    LaunchedEffect(context) {
        appCatalog = withContext(Dispatchers.IO) { AppCatalogResolver.listInstalledPopularApps(context) }
        apkShareInfo = withContext(Dispatchers.IO) { ApkShareHelper.inspectAndPrepareShareApk(context) }
    }

    DisposableEffect(lifecycleOwner, context) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permStatus = DeviceActionHandler.getPermissionStatus(context)
                notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                scope.launch {
                    appCatalog = withContext(Dispatchers.IO) { AppCatalogResolver.listInstalledPopularApps(context) }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifGranted = granted
        if (!granted) {
            onShowMessage("Notification permission helps MY AI show scheduled task and download controls.")
        }
    }

    val micCamPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permStatus = DeviceActionHandler.getPermissionStatus(context)
    }

    // Schedule builder state
    var scheduleAppInput by remember { mutableStateOf("WhatsApp") }
    var scheduleDelayMins by remember { mutableStateOf("1") }
    var scheduleRepeatMode by remember { mutableStateOf("ONCE") } // ONCE, DAILY, WEEKLY
    var reminderTextInput by remember { mutableStateOf("") }

    // Social composer state
    var selectedPlatform by remember { mutableStateOf(SocialPlatform.TIKTOK) }
    var pickedVideoUri by remember { mutableStateOf<Uri?>(null) }
    var pickedVideoName by remember { mutableStateOf("") }
    var pickedMediaMimeType by remember { mutableStateOf("video/*") }
    var socialTitle by remember { mutableStateOf("") }
    var socialCaption by remember { mutableStateOf("") }
    var socialDescription by remember { mutableStateOf("") }
    var socialDelayMins by remember { mutableStateOf("0") }
    var pendingAttachTaskId by remember { mutableStateOf<String?>(null) }

    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            pickedVideoUri = uri
            pickedVideoName = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment ?: "selected_media"
            pickedMediaMimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "video/*"
        }
    }

    val attachMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val taskId = pendingAttachTaskId
        pendingAttachTaskId = null
        if (uri != null && !taskId.isNullOrBlank()) {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment ?: "selected_media"
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "video/*"
            onAttachMediaAndLaunchSocialTask(taskId, uri, name, mime)
        }
    }

    var editingTask by remember { mutableStateOf<ScheduledTaskEntity?>(null) }
    var editTitleInput by remember { mutableStateOf("") }
    var editMinutesInput by remember { mutableIntStateOf(5) }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Automation & Scheduler", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("automation_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            permStatus = DeviceActionHandler.getPermissionStatus(context)
                            scope.launch {
                                appCatalog = withContext(Dispatchers.IO) { AppCatalogResolver.listInstalledPopularApps(context) }
                            }
                        },
                        modifier = Modifier.testTag("automation_refresh_button")
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh apps and permissions")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Section Tabs
            Row(
                modifier = Modifier
                    .widthIn(max = 880.dp)
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AutomationTab.entries.forEach { tab ->
                    val countSuffix = when (tab) {
                        AutomationTab.RUNNING -> {
                            val activeCount = scheduledTasks.count {
                                it.status == "PENDING" || it.status == "RUNNING" || it.status == "PAUSED" || it.status == "NEEDS_USER_TAP"
                            } + socialTasks.count {
                                it.status == "SCHEDULED" || it.status == "AWAITING_CONFIRMATION" || it.status == "AWAITING_MEDIA"
                            }
                            if (activeCount > 0) " ($activeCount)" else ""
                        }
                        AutomationTab.HISTORY -> if (executionLogs.isNotEmpty()) " (${executionLogs.size})" else ""
                        else -> ""
                    }
                    FilterChip(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        label = { Text("${tab.label}$countSuffix") },
                        modifier = Modifier.testTag("automation_tab_${tab.name.lowercase()}")
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = 880.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (activeTab) {
                    AutomationTab.APPS -> {
                        OutlinedTextField(
                            value = appSearchQuery,
                            onValueChange = { appSearchQuery = it },
                            label = { Text("Check or open any installed app (e.g. WhatsApp, TikTok)") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("automation_app_search_input")
                        )

                        if (appSearchQuery.isNotBlank()) {
                            val customResult = remember(appSearchQuery) {
                                AppCatalogResolver.resolveApp(context, appSearchQuery)
                            }
                            AppCatalogRowCard(
                                item = customResult,
                                onOpen = { onLaunchApp(customResult) },
                                onSchedule = {
                                    scheduleAppInput = customResult.displayName
                                    activeTab = AutomationTab.SCHEDULE
                                }
                            )
                        }

                        appCatalog.filter {
                            appSearchQuery.isBlank() ||
                                it.displayName.contains(appSearchQuery, ignoreCase = true) ||
                                (it.packageName?.contains(appSearchQuery, ignoreCase = true) == true)
                        }.forEach { item ->
                            AppCatalogRowCard(
                                item = item,
                                onOpen = { onLaunchApp(item) },
                                onSchedule = {
                                    scheduleAppInput = item.displayName
                                    activeTab = AutomationTab.SCHEDULE
                                }
                            )
                        }
                    }

                    AutomationTab.SCHEDULE -> {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.Schedule, contentDescription = null, tint = NeonCyan)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Schedule App Launch", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                                }
                                OutlinedTextField(
                                    value = scheduleAppInput,
                                    onValueChange = { scheduleAppInput = it },
                                    label = { Text("App Name (WhatsApp, TikTok, YouTube…)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().testTag("schedule_app_name_input")
                                )
                                OutlinedTextField(
                                    value = scheduleDelayMins,
                                    onValueChange = { scheduleDelayMins = it.filter { ch -> ch.isDigit() } },
                                    label = { Text("Delay (minutes)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().testTag("schedule_delay_input")
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(
                                        "ONCE" to "One-time",
                                        "DAILY" to "Daily",
                                        "WEEKLY" to "Weekly"
                                    ).forEach { (key, label) ->
                                        FilterChip(
                                            selected = scheduleRepeatMode == key,
                                            onClick = { scheduleRepeatMode = key },
                                            label = { Text(label) }
                                        )
                                    }
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(1, 5, 10, 30, 60).forEach { mins ->
                                        FilterChip(
                                            selected = scheduleDelayMins == mins.toString(),
                                            onClick = { scheduleDelayMins = mins.toString() },
                                            label = { Text("${mins}m") }
                                        )
                                    }
                                }
                                Button(
                                    onClick = {
                                        val mins = (scheduleDelayMins.toIntOrNull() ?: 1).coerceAtLeast(1)
                                        onScheduleAppTask(
                                            scheduleAppInput.ifBlank { "WhatsApp" },
                                            mins,
                                            scheduleRepeatMode == "DAILY",
                                            scheduleRepeatMode == "WEEKLY"
                                        )
                                        activeTab = AutomationTab.RUNNING
                                    },
                                    modifier = Modifier.fillMaxWidth().testTag("create_app_schedule_button")
                                ) {
                                    Icon(Icons.Filled.Alarm, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Confirm & Schedule App Launch")
                                }
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.Notifications, contentDescription = null, tint = ElectricBlue)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Schedule Reminder (English / اردو)", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                                }
                                OutlinedTextField(
                                    value = reminderTextInput,
                                    onValueChange = { reminderTextInput = it },
                                    label = { Text("Reminder message") },
                                    modifier = Modifier.fillMaxWidth().testTag("schedule_reminder_input")
                                )
                                Button(
                                    onClick = {
                                        if (reminderTextInput.isBlank()) {
                                            onShowMessage("Enter a reminder message first.")
                                        } else {
                                            val mins = (scheduleDelayMins.toIntOrNull() ?: 1).coerceAtLeast(1)
                                            onScheduleReminder(
                                                reminderTextInput,
                                                mins,
                                                scheduleRepeatMode == "DAILY",
                                                scheduleRepeatMode == "WEEKLY"
                                            )
                                            reminderTextInput = ""
                                            activeTab = AutomationTab.RUNNING
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth().testTag("create_reminder_button")
                                ) {
                                    Text("Confirm & Schedule Reminder")
                                }
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Voice & Chat Commands supported:\n• \"Call Ali at 5 PM\" / \"Open YouTube every day at 8 PM\"\n• \"Every Monday at 9 AM clean app cache\"\n• \"TikTok par meri video shaam 7 baje upload karna\"\n• \"Raat 10 baje Wi-Fi band kar dena\"\n• \"Remind me tomorrow at 9 AM\"",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }

                    AutomationTab.SOCIAL -> {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Authorized Social Media Photo & Video Upload",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = selectedPlatform.limitationNote,
                                    style = MaterialTheme.typography.bodySmall.copy(color = NeonCyan)
                                )

                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SocialPlatform.entries.forEach { platform ->
                                        val installedState = remember(platform) {
                                            val pm = context.packageManager
                                            if (platform.primaryPackages.any { AppCatalogResolver.getPackageInstallState(pm, it) == AppInstallState.INSTALLED }) {
                                                "Installed"
                                            } else {
                                                "Not Installed"
                                            }
                                        }
                                        FilterChip(
                                            selected = selectedPlatform == platform,
                                            onClick = { selectedPlatform = platform },
                                            label = { Text("${platform.displayName} ($installedState)") },
                                            modifier = Modifier.testTag("social_platform_${platform.name.lowercase()}")
                                        )
                                    }
                                }

                                OutlinedButton(
                                    onClick = {
                                        videoPickerLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth().testTag("pick_social_video_button")
                                ) {
                                    Icon(Icons.Filled.VideoFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (pickedVideoName.isBlank()) "Pick Photo or Video (Zero-Permission Picker)" else "Selected: $pickedVideoName")
                                }

                                OutlinedTextField(
                                    value = socialTitle,
                                    onValueChange = { socialTitle = it },
                                    label = { Text("Post / Video Title") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = socialCaption,
                                    onValueChange = { socialCaption = it },
                                    label = { Text("Caption / Hashtags") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = socialDescription,
                                    onValueChange = { socialDescription = it },
                                    label = { Text("Description (YouTube / Facebook / Instagram)") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = socialDelayMins,
                                    onValueChange = { socialDelayMins = it.filter { c -> c.isDigit() } },
                                    label = { Text("Schedule delay in minutes (0 = Ready now)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )

                                Button(
                                    onClick = {
                                        val uri = pickedVideoUri
                                        if (uri == null) {
                                            onShowMessage("Please pick a photo or video first.")
                                        } else {
                                            val delay = socialDelayMins.toIntOrNull() ?: 0
                                            onCreateSocialTask(
                                                selectedPlatform,
                                                uri,
                                                pickedVideoName.ifBlank { "media" },
                                                socialTitle,
                                                socialCaption,
                                                socialDescription,
                                                delay,
                                                pickedMediaMimeType
                                            )
                                            activeTab = AutomationTab.RUNNING
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth().testTag("create_social_upload_task_button")
                                ) {
                                    Text(
                                        if ((socialDelayMins.toIntOrNull() ?: 0) > 0) {
                                            "Schedule ${selectedPlatform.displayName} Upload Reminder"
                                        } else {
                                            "Prepare ${selectedPlatform.displayName} Post / Video Task"
                                        }
                                    )
                                }
                            }
                        }
                    }

                    AutomationTab.RUNNING -> {
                        if (scheduledTasks.isEmpty() && socialTasks.isEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "No scheduled tasks or social upload workflows yet. Create one in the Schedule or Social tab, or ask MY AI in chat.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(20.dp)
                                )
                            }
                        }

                        socialTasks.forEach { task ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("${task.platform} • ${task.title.ifBlank { task.videoDisplayName }}", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                                        Text(task.status, style = MaterialTheme.typography.labelSmall.copy(color = NeonCyan))
                                    }
                                    Text(
                                        text = "Media: ${task.videoDisplayName} • Scheduled: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(task.scheduledAtMillis))}",
                                        style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    )
                                    task.externalDetail?.let {
                                        Text(it, style = MaterialTheme.typography.labelSmall.copy(color = EmeraldSuccess))
                                    }
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (task.status != "CANCELLED") {
                                            if (task.videoUriString.isBlank() || task.status == "AWAITING_MEDIA") {
                                                Button(onClick = {
                                                    pendingAttachTaskId = task.id
                                                    attachMediaLauncher.launch(
                                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                                    )
                                                }) {
                                                    Icon(Icons.Filled.VideoFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("Select Media & Open Composer")
                                                }
                                            } else {
                                                Button(onClick = { onLaunchSocialComposer(task.id) }) {
                                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("Confirm & Open Composer")
                                                }
                                            }
                                            OutlinedButton(onClick = { onCancelSocialTask(task.id) }) {
                                                Text("Cancel")
                                            }
                                        }
                                        OutlinedButton(
                                            onClick = { onDeleteSocialTask(task.id) },
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                        ) {
                                            Text("Delete")
                                        }
                                    }
                                }
                            }
                        }

                        scheduledTasks.forEach { task ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(task.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), modifier = Modifier.weight(1f))
                                        Text(
                                            text = task.status,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                color = when (task.status) {
                                                    "COMPLETED" -> EmeraldSuccess
                                                    "FAILED" -> MaterialTheme.colorScheme.error
                                                    "PAUSED" -> Color(0xFFF59E0B)
                                                    else -> NeonCyan
                                                },
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        )
                                    }
                                    val repeatLabel = when {
                                        task.repeatIntervalMillis >= com.example.automation.TaskScheduleParser.INTERVAL_WEEK -> " • Weekly recurring"
                                        task.repeatIntervalMillis > 0L -> " • Daily recurring"
                                        else -> ""
                                    }
                                    Text(
                                        text = "Trigger: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(task.triggerAtMillis))}$repeatLabel",
                                        style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    )
                                    task.errorMessage?.let {
                                        Text(it, style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.error))
                                    }
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (task.status == "PENDING" || task.status == "NEEDS_USER_TAP") {
                                            Button(onClick = { onRunTaskNow(task.id) }) {
                                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text("Run Now")
                                            }
                                            OutlinedButton(onClick = { onPauseTask(task.id) }) {
                                                Icon(Icons.Filled.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text("Pause")
                                            }
                                        } else if (task.status == "PAUSED" || task.status == "FAILED") {
                                            Button(onClick = { onResumeTask(task.id) }) {
                                                Text("Resume")
                                            }
                                        }
                                        OutlinedButton(onClick = {
                                            editingTask = task
                                            editTitleInput = task.title
                                            editMinutesInput = 5
                                        }) {
                                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Edit")
                                        }
                                        if (task.status == "PENDING" || task.status == "PAUSED") {
                                            OutlinedButton(onClick = { onCancelTask(task.id) }) {
                                                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text("Cancel")
                                            }
                                        }
                                        OutlinedButton(
                                            onClick = { onDeleteTask(task.id) },
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                        ) {
                                            Icon(Icons.Filled.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Delete")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    AutomationTab.HISTORY -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.History, contentDescription = null, tint = NeonCyan)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Execution History", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                            }
                            if (executionLogs.isNotEmpty()) {
                                OutlinedButton(onClick = onClearHistory) {
                                    Text("Clear History")
                                }
                            }
                        }
                        if (executionLogs.isEmpty()) {
                            Text(
                                text = "No task execution logs yet.",
                                style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                            )
                        } else {
                            executionLogs.forEach { log ->
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(log.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                            Text(log.status, style = MaterialTheme.typography.labelSmall.copy(color = ElectricBlue))
                                        }
                                        Text(
                                            text = log.detail,
                                            style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        )
                                        Text(
                                            text = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(log.timestampMillis)),
                                            style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    AutomationTab.PERMISSIONS -> {
                        PermissionCardRow(
                            title = "Accessibility Service",
                            granted = permStatus.accessibilityEnabled,
                            detail = "Optional. Needed only for reading active screen content, tapping buttons, scrolling, or Back/Home.",
                            actionLabel = "Accessibility Settings",
                            onAction = { DeviceActionHandler.openAccessibilitySettings(context) }
                        )
                        PermissionCardRow(
                            title = "Post Notifications",
                            granted = notifGranted,
                            detail = "Required on Android 13+ for download progress bars, pause/resume controls, reminders, and scheduled launch notifications.",
                            actionLabel = if (notifGranted) "Granted" else "Grant Notification Permission",
                            onAction = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }
                        )
                        PermissionCardRow(
                            title = "Exact Alarms (Schedule Exact Alarm)",
                            granted = canScheduleExactAlarms,
                            detail = "Allows MY AI to fire scheduled tasks at exact requested minute.",
                            actionLabel = "Exact Alarm Settings",
                            onAction = onOpenExactAlarmSettings
                        )
                        PermissionCardRow(
                            title = "Battery Optimization Exemption",
                            granted = isIgnoringBatteryOptimizations,
                            detail = "Recommended for reliable background model downloads and long-running scheduled alarms.",
                            actionLabel = "Battery Optimization Settings",
                            onAction = onOpenBatteryOptimizationSettings
                        )
                        PermissionCardRow(
                            title = "Microphone & Camera",
                            granted = permStatus.microphoneGranted && permStatus.cameraGranted,
                            detail = "Used for Voice Assistant, Live Voice Chat, Camera photo analysis, and Flashlight.",
                            actionLabel = "Grant Mic / Camera",
                            onAction = {
                                micCamPermLauncher.launch(
                                    arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                                )
                            }
                        )
                        PermissionCardRow(
                            title = "Contacts (Phone & WhatsApp Lookup)",
                            granted = permStatus.contactsGranted,
                            detail = "Allows MY AI to resolve contact names like \"Ali\" when sending WhatsApp messages, SMS, or placing calls.",
                            actionLabel = if (permStatus.contactsGranted) "Granted" else "Grant Contacts Permission",
                            onAction = {
                                micCamPermLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS))
                            }
                        )
                    }

                    AutomationTab.SHARE -> {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.Share, contentDescription = null, tint = NeonCyan)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Share MY AI Application (.apk)", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                                }
                                Text(
                                    text = "Export MY AI's verified Android package(s) via Android FileProvider so another device can install MY AI directly.",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                if (apkShareInfo.sizeBytes > 0L) {
                                    val splitText = if (apkShareInfo.isSplitApk) {
                                        " • ${apkShareInfo.exportedFiles.size} Split APKs"
                                    } else {
                                        " • Universal APK"
                                    }
                                    val verText = apkShareInfo.versionName?.let { "v$it" } ?: ""
                                    val verifiedText = if (apkShareInfo.zipVerified) " • Integrity Verified" else ""
                                    Text(
                                        text = "$verText (${AttachmentProcessor.formatFileSize(apkShareInfo.sizeBytes)})$splitText$verifiedText",
                                        style = MaterialTheme.typography.labelLarge.copy(color = ElectricBlue)
                                    )
                                }
                                apkShareInfo.errorMessage?.let { note ->
                                    Text(
                                        text = note,
                                        style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    )
                                }
                                Text(
                                    text = apkShareInfo.exclusionsNote,
                                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                                )
                                Button(
                                    onClick = {
                                        ApkShareHelper.launchShareApk(context)
                                            .onFailure { err ->
                                                onShowMessage(err.localizedMessage ?: "Unable to share MY AI APK.")
                                            }
                                    },
                                    enabled = apkShareInfo.apkFile != null && apkShareInfo.zipVerified,
                                    modifier = Modifier.fillMaxWidth().testTag("automation_share_apk_button")
                                ) {
                                    Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        if (apkShareInfo.isSplitApk) {
                                            "Share MY AI Split APKs (${apkShareInfo.exportedFiles.size})"
                                        } else {
                                            "Share MY AI App (.apk)"
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    editingTask?.let { target ->
        AlertDialog(
            onDismissRequest = { editingTask = null },
            title = { Text("Edit Scheduled Task") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editTitleInput,
                        onValueChange = { editTitleInput = it },
                        label = { Text("Task Title") },
                        singleLine = true
                    )
                    Text("Reschedule to run in $editMinutesInput minute(s) from now:")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1, 5, 10, 30, 60).forEach { m ->
                            FilterChip(
                                selected = editMinutesInput == m,
                                onClick = { editMinutesInput = m },
                                label = { Text("${m}m") }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onEditTaskDelay(target.id, editTitleInput, editMinutesInput)
                        editingTask = null
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editingTask = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun AppCatalogRowCard(
    item: ResolvedAppResult,
    onOpen: () -> Unit,
    onSchedule: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Apps, contentDescription = null, tint = ElectricBlue)
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(item.displayName, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                    Text(
                        text = buildString {
                            append(item.installState.label)
                            if (!item.packageName.isNullOrBlank()) append(" • ${item.packageName}")
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = when (item.installState) {
                                AppInstallState.INSTALLED -> EmeraldSuccess
                                AppInstallState.DISABLED -> Color(0xFFF59E0B)
                                AppInstallState.NOT_INSTALLED -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onSchedule,
                    enabled = item.installState == AppInstallState.INSTALLED
                ) {
                    Text("Schedule")
                }
                Button(
                    onClick = onOpen,
                    enabled = item.installState == AppInstallState.INSTALLED && item.canLaunch
                ) {
                    Text("Open")
                }
            }
        }
    }
}

@Composable
private fun PermissionCardRow(
    title: String,
    granted: Boolean,
    detail: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (granted) Icons.Filled.CheckCircle else Icons.Filled.Security,
                        contentDescription = null,
                        tint = if (granted) EmeraldSuccess else Color(0xFFF59E0B),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                }
                Text(
                    text = if (granted) "Granted" else "Action Needed",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = if (granted) EmeraldSuccess else Color(0xFFF59E0B),
                        fontWeight = FontWeight.SemiBold
                    )
                )
            }
            Text(detail, style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant))
            OutlinedButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}
