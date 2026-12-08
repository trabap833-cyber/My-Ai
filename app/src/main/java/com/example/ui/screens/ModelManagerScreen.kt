package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.example.ai.local.DeviceHardwareEvaluator
import com.example.ai.local.DeviceHardwareProfile
import com.example.ai.local.DownloadStatus
import com.example.ai.local.DownloadTaskState
import com.example.ai.local.InstalledLocalModelInfo
import com.example.ai.local.InstalledVoicePackInfo
import com.example.ai.local.LocalEngineLifecycle
import com.example.ai.local.LocalEngineState
import com.example.ai.local.LocalInferenceDebugInfo
import com.example.ai.local.LocalLlmModelSpec
import com.example.ai.local.LocalModelCatalog
import com.example.ai.local.ModelVerificationStatus
import com.example.ai.local.OfflineVoiceModelSpec
import com.example.media.AttachmentProcessor
import com.example.ui.components.OfflineDebugTelemetryCard
import com.example.ui.theme.ElectricBlue
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.NeonCyan

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ModelManagerScreen(
    hardwareProfile: DeviceHardwareProfile?,
    localEngineState: LocalEngineState,
    localDebugInfo: LocalInferenceDebugInfo = LocalInferenceDebugInfo(),
    selectedLocalModelId: String,
    preferGpuForLocalLlm: Boolean,
    wifiOnlyDownloads: Boolean = true,
    isOnline: Boolean,
    networkTransportLabel: String = if (isOnline) "Online" else "Offline",
    installedLlms: List<InstalledLocalModelInfo>,
    installedVoicePacks: List<InstalledVoicePackInfo>,
    customModels: List<LocalLlmModelSpec>,
    downloads: Map<String, DownloadTaskState>,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onDownloadLlm: (LocalLlmModelSpec) -> Unit,
    onDownloadVoice: (OfflineVoiceModelSpec) -> Unit,
    onPauseDownload: (String) -> Unit = {},
    onResumeDownload: (String) -> Unit = {},
    onRetryDownload: (String) -> Unit = {},
    onSetDownloadPriority: (String, Int) -> Unit = { _, _ -> },
    onCancelDownload: (String) -> Unit,
    onDeleteLlm: (String) -> Unit,
    onDeleteVoice: (String) -> Unit,
    onSelectLlmAsDefault: (String) -> Unit,
    onLoadLocalModel: (String) -> Unit,
    onTestModel: (String) -> Unit = {},
    onExportModel: (String) -> Unit = {},
    onUnloadLocalModel: () -> Unit,
    onTogglePreferGpu: (Boolean) -> Unit,
    onToggleWifiOnlyDownloads: (Boolean) -> Unit = {},
    onImportLocalLlmUri: (Uri) -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    LaunchedEffect(Unit) {
        onRefresh()
    }

    var pendingStartAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        pendingStartAction?.invoke()
        pendingStartAction = null
    }

    val startWithNotificationPermission: (() -> Unit) -> Unit = { action ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingStartAction = action
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            action()
        }
    }

    val importPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { onImportLocalLlmUri(it) }
    }

    val allLlmSpecs = remember(customModels) {
        LocalModelCatalog.curatedLlmModels + customModels
    }
    val totalStorageBytes = remember(installedLlms, installedVoicePacks) {
        installedLlms.sumOf { it.sizeBytes } + installedVoicePacks.sumOf { it.sizeBytes }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Offline Model Manager", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("model_manager_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.testTag("model_manager_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Refresh hardware and model list"
                        )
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
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 840.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Device Hardware & Storage Compatibility Card
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Storage,
                                contentDescription = null,
                                tint = NeonCyan,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Device Compatibility & Storage",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = hardwareProfile?.compatibilitySummary ?: "Evaluating device hardware…",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Free Storage: ${"%.2f".format(hardwareProfile?.availableStorageGb ?: 0.0)} GB",
                                style = MaterialTheme.typography.labelMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                            )
                            Text(
                                text = "Offline Models Used: ${AttachmentProcessor.formatFileSize(totalStorageBytes)}",
                                style = MaterialTheme.typography.labelMedium.copy(color = ElectricBlue)
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f).padding(end = 12.dp)
                            ) {
                                Icon(Icons.Filled.Wifi, contentDescription = null, tint = ElectricBlue, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text("Wi-Fi Only Background Downloads", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = "Network: $networkTransportLabel • HTTP 206 Range auto-resume preserves downloaded bytes",
                                        style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    )
                                }
                            }
                            Switch(
                                checked = wifiOnlyDownloads,
                                onCheckedChange = onToggleWifiOnlyDownloads,
                                modifier = Modifier.testTag("wifi_only_downloads_switch")
                            )
                        }
                        if (!isOnline) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "You are currently offline. Active/queued downloads automatically pause at their exact byte offset and resume when internet returns.",
                                style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFFF59E0B))
                            )
                        }
                    }
                }

                // Active Offline Runtime & RAM Control Card
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Filled.Memory,
                                    contentDescription = null,
                                    tint = ElectricBlue,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "LiteRT-LM On-Device Runtime",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = when (localEngineState.lifecycle) {
                                    LocalEngineLifecycle.READY -> EmeraldSuccess.copy(alpha = 0.18f)
                                    LocalEngineLifecycle.GENERATING, LocalEngineLifecycle.LOADING -> ElectricBlue.copy(alpha = 0.2f)
                                    LocalEngineLifecycle.ERROR -> MaterialTheme.colorScheme.error.copy(alpha = 0.18f)
                                    LocalEngineLifecycle.UNLOADED -> MaterialTheme.colorScheme.surfaceVariant
                                }
                            ) {
                                Text(
                                    text = localEngineState.lifecycle.name,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = when (localEngineState.lifecycle) {
                                            LocalEngineLifecycle.READY -> EmeraldSuccess
                                            LocalEngineLifecycle.ERROR -> MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.onSurface
                                        },
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = localEngineState.statusMessage,
                            style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                        )
                        if (!localEngineState.errorMessage.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = localEngineState.errorMessage,
                                style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.error)
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Prefer GPU Acceleration", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Uses GPU when supported and automatically falls back to CPU if unsupported",
                                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                                )
                            }
                            Switch(
                                checked = preferGpuForLocalLlm,
                                onCheckedChange = onTogglePreferGpu,
                                modifier = Modifier.testTag("prefer_gpu_local_llm_switch")
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val canLoad = installedLlms.any { it.spec.id == selectedLocalModelId && it.isVerifiedAndSelectable }
                            Button(
                                onClick = { onLoadLocalModel(selectedLocalModelId) },
                                enabled = canLoad && localEngineState.lifecycle != LocalEngineLifecycle.LOADING,
                                modifier = Modifier.testTag("load_local_model_button")
                            ) {
                                if (localEngineState.lifecycle == LocalEngineLifecycle.LOADING) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White
                                    )
                                } else {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Load into RAM")
                            }

                            OutlinedButton(
                                onClick = onUnloadLocalModel,
                                enabled = localEngineState.isLoaded,
                                modifier = Modifier.testTag("unload_local_model_button")
                            ) {
                                Icon(Icons.Filled.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Unload (Save RAM/Battery)")
                            }

                            OutlinedButton(
                                onClick = { importPickerLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier.testTag("import_litertlm_button")
                            ) {
                                Icon(Icons.Filled.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Import .litertlm")
                            }
                        }
                    }
                }

                // Real Offline Inference Telemetry & Diagnostics Card
                OfflineDebugTelemetryCard(
                    debugInfo = localDebugInfo,
                    engineState = localEngineState
                )

                // Quantized Local LLMs Section
                Text(
                    text = "Offline Local Language Models (.litertlm)",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )

                allLlmSpecs.forEach { spec ->
                    val installedInfo = installedLlms.firstOrNull { it.spec.id == spec.id }
                    val task = downloads[spec.id]
                    val isRecommended = hardwareProfile?.recommendedLlmModelId == spec.id
                    val isSelected = selectedLocalModelId == spec.id && (installedInfo?.isVerifiedAndSelectable ?: false)
                    val isLoaded = localEngineState.loadedModelId == spec.id && localEngineState.isLoaded
                    val compat = DeviceHardwareEvaluator.evaluateModelCompatibility(
                        spec,
                        hardwareProfile,
                        installedInfo?.sizeBytes ?: spec.expectedSizeBytes
                    )
                    val compatible = installedInfo?.isHardwareCompatible ?: compat.isCompatible
                    val compatWarning = installedInfo?.incompatibilityReason ?: compat.blockingReason

                    LocalLlmModelCard(
                        spec = spec,
                        installedInfo = installedInfo,
                        downloadTask = task,
                        isRecommended = isRecommended,
                        isSelected = isSelected,
                        isLoaded = isLoaded,
                        hardwareCompatible = compatible,
                        compatibilityWarning = compatWarning,
                        ramWarning = compat.ramWarning,
                        onDownload = { startWithNotificationPermission { onDownloadLlm(spec) } },
                        onPause = { onPauseDownload(spec.id) },
                        onResume = { startWithNotificationPermission { onResumeDownload(spec.id) } },
                        onRetry = { startWithNotificationPermission { onRetryDownload(spec.id) } },
                        onTogglePriority = {
                            val nextPrio = if ((task?.priority ?: 0) > 0) 0 else 10
                            onSetDownloadPriority(spec.id, nextPrio)
                        },
                        onCancel = { onCancelDownload(spec.id) },
                        onSelectDefault = { onSelectLlmAsDefault(spec.id) },
                        onLoad = { onLoadLocalModel(spec.id) },
                        onTest = { onTestModel(spec.id) },
                        onExport = { onExportModel(spec.id) },
                        onDelete = { onDeleteLlm(spec.id) }
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                // Offline Vosk Speech Packs Section
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = NeonCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Offline Speech Recognition Packs (Vosk)",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Download a Vosk voice pack to transcribe speech completely offline without Google internet services. Downloads support HTTP 206 Pause/Resume and background notifications.",
                        style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                        modifier = Modifier.padding(12.dp)
                    )
                }

                LocalModelCatalog.offlineVoiceModels.forEach { voiceSpec ->
                    val installedVoice = installedVoicePacks.firstOrNull { it.spec.id == voiceSpec.id }
                    val task = downloads[voiceSpec.id]
                    VoicePackCard(
                        spec = voiceSpec,
                        installedInfo = installedVoice,
                        downloadTask = task,
                        onDownload = { startWithNotificationPermission { onDownloadVoice(voiceSpec) } },
                        onPause = { onPauseDownload(voiceSpec.id) },
                        onResume = { startWithNotificationPermission { onResumeDownload(voiceSpec.id) } },
                        onRetry = { startWithNotificationPermission { onRetryDownload(voiceSpec.id) } },
                        onCancel = { onCancelDownload(voiceSpec.id) },
                        onDelete = { onDeleteVoice(voiceSpec.id) }
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalLlmModelCard(
    spec: LocalLlmModelSpec,
    installedInfo: InstalledLocalModelInfo?,
    downloadTask: DownloadTaskState?,
    isRecommended: Boolean,
    isSelected: Boolean,
    isLoaded: Boolean,
    hardwareCompatible: Boolean,
    compatibilityWarning: String?,
    ramWarning: String? = null,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onTogglePriority: () -> Unit,
    onCancel: () -> Unit,
    onSelectDefault: () -> Unit,
    onLoad: () -> Unit,
    onTest: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit
) {
    val status = downloadTask?.status
    val hasDownloadPanel = downloadTask != null && status != DownloadStatus.NOT_STARTED &&
        status != DownloadStatus.CANCELLED && installedInfo == null
    val verificationStatus = installedInfo?.verificationStatus
    val verificationBadgeTint = when (verificationStatus) {
        ModelVerificationStatus.VERIFIED_READY -> EmeraldSuccess
        ModelVerificationStatus.DOWNLOADED_UNTESTED -> Color(0xFFF59E0B)
        ModelVerificationStatus.CORRUPTED,
        ModelVerificationStatus.INCOMPATIBLE,
        ModelVerificationStatus.FAILED -> Color(0xFFEF4444)
        null -> Color(0xFF94A3B8)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = if (isSelected) 1.5.dp else 1.dp,
                color = if (isSelected) ElectricBlue else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                shape = RoundedCornerShape(16.dp)
            )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = spec.name,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "${spec.quantization} • ${AttachmentProcessor.formatFileSize(installedInfo?.sizeBytes ?: spec.expectedSizeBytes)} • Min ${spec.minRamGb} GB RAM",
                        style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                    )
                }
                if (installedInfo != null) {
                    Icon(
                        imageVector = when {
                            installedInfo.isVerifiedAndSelectable -> Icons.Filled.CheckCircle
                            installedInfo.verificationStatus == ModelVerificationStatus.DOWNLOADED_UNTESTED -> Icons.Filled.Warning
                            else -> Icons.Filled.ErrorOutline
                        },
                        contentDescription = installedInfo.verificationStatus.label,
                        tint = verificationBadgeTint,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isRecommended) StatusBadge("Recommended for Device", EmeraldSuccess)
                if (installedInfo != null) {
                    StatusBadge(installedInfo.verificationStatus.label, verificationBadgeTint)
                }
                if (isSelected) StatusBadge("Default Offline Model", ElectricBlue)
                if (isLoaded) StatusBadge("Loaded in RAM", NeonCyan)
                if (!hardwareCompatible) StatusBadge("Hardware Incompatible", Color(0xFFEF4444))
                if (status != null && status != DownloadStatus.NOT_STARTED && installedInfo == null) {
                    StatusBadge(status.label, statusColor(status))
                }
                if ((downloadTask?.priority ?: 0) >= 10) {
                    StatusBadge("High Priority", ElectricBlue)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = spec.description,
                style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Strong: ${spec.strongLanguages.joinToString(", ")}",
                style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.primary)
            )

            val issueNote = installedInfo?.verificationDetail?.takeIf {
                installedInfo.verificationStatus != ModelVerificationStatus.VERIFIED_READY
            } ?: compatibilityWarning?.takeIf { !hardwareCompatible }
                ?: ramWarning?.takeIf { hardwareCompatible }
            if (!issueNote.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = issueNote,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = if (installedInfo?.verificationStatus == ModelVerificationStatus.DOWNLOADED_UNTESTED ||
                            (hardwareCompatible && ramWarning != null)
                        ) {
                            Color(0xFFF59E0B)
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                )
            }

            if (hasDownloadPanel) {
                Spacer(modifier = Modifier.height(10.dp))
                DownloadProgressDetailsBlock(task = downloadTask)
            }

            Spacer(modifier = Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when {
                    status?.isActiveTransfer == true -> {
                        OutlinedButton(
                            onClick = onPause,
                            modifier = Modifier.testTag("pause_download_${spec.id}")
                        ) {
                            Icon(Icons.Filled.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Pause")
                        }
                        OutlinedButton(onClick = onTogglePriority) {
                            Text(if (downloadTask.priority >= 10) "Normal Priority" else "High Priority")
                        }
                        OutlinedButton(
                            onClick = onCancel,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Cancel")
                        }
                    }
                    status == DownloadStatus.PAUSED || status == DownloadStatus.WAITING_FOR_INTERNET -> {
                        Button(
                            onClick = onResume,
                            modifier = Modifier.testTag("resume_download_${spec.id}")
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Resume (${downloadTask.percentage}%)")
                        }
                        OutlinedButton(
                            onClick = onCancel,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Text("Cancel")
                        }
                    }
                    status == DownloadStatus.FAILED -> {
                        Button(
                            onClick = onRetry,
                            modifier = Modifier.testTag("retry_download_${spec.id}")
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Retry")
                        }
                        OutlinedButton(onClick = onCancel) { Text("Clear") }
                    }
                    installedInfo != null -> {
                        OutlinedButton(
                            onClick = onTest,
                            enabled = hardwareCompatible &&
                                installedInfo.verificationStatus != ModelVerificationStatus.CORRUPTED,
                            modifier = Modifier.testTag("test_model_${spec.id}")
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Test Model")
                        }
                        if (!isSelected) {
                            Button(
                                onClick = onSelectDefault,
                                enabled = installedInfo.isVerifiedAndSelectable,
                                modifier = Modifier.testTag("select_default_${spec.id}")
                            ) {
                                Text("Use as Default")
                            }
                        }
                        if (!isLoaded) {
                            OutlinedButton(
                                onClick = onLoad,
                                enabled = installedInfo.isVerifiedAndSelectable,
                                modifier = Modifier.testTag("load_now_${spec.id}")
                            ) {
                                Text("Load Now")
                            }
                        }
                        if (installedInfo.verificationStatus != ModelVerificationStatus.CORRUPTED) {
                            OutlinedButton(
                                onClick = onExport,
                                modifier = Modifier.testTag("export_model_${spec.id}")
                            ) {
                                Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Export .litertlm")
                            }
                        }
                        OutlinedButton(
                            onClick = onDelete,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Icon(Icons.Filled.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Delete")
                        }
                    }
                    else -> {
                        Button(
                            onClick = onDownload,
                            enabled = hardwareCompatible,
                            modifier = Modifier.testTag("download_llm_${spec.id}")
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (hardwareCompatible) {
                                    "Download (${AttachmentProcessor.formatFileSize(spec.expectedSizeBytes)})"
                                } else {
                                    "Unsupported on Device"
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoicePackCard(
    spec: OfflineVoiceModelSpec,
    installedInfo: InstalledVoicePackInfo?,
    downloadTask: DownloadTaskState?,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    val status = downloadTask?.status
    val hasDownloadPanel = downloadTask != null && status != DownloadStatus.NOT_STARTED &&
        status != DownloadStatus.CANCELLED && installedInfo == null

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(spec.languageName, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                    Text(
                        text = spec.note,
                        style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                    )
                }
                when {
                    installedInfo != null ->
                        StatusBadge("Installed (${AttachmentProcessor.formatFileSize(installedInfo.sizeBytes)})", EmeraldSuccess)
                    status != null && status != DownloadStatus.NOT_STARTED ->
                        StatusBadge(status.label, statusColor(status))
                }
            }

            if (hasDownloadPanel) {
                Spacer(modifier = Modifier.height(8.dp))
                DownloadProgressDetailsBlock(task = downloadTask)
            }

            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    status?.isActiveTransfer == true -> {
                        OutlinedButton(onClick = onPause) { Text("Pause") }
                        OutlinedButton(onClick = onCancel) { Text("Cancel") }
                    }
                    status == DownloadStatus.PAUSED || status == DownloadStatus.WAITING_FOR_INTERNET -> {
                        Button(onClick = onResume) { Text("Resume (${downloadTask.percentage}%)") }
                        OutlinedButton(onClick = onCancel) { Text("Cancel") }
                    }
                    status == DownloadStatus.FAILED -> {
                        Button(onClick = onRetry) { Text("Retry") }
                        OutlinedButton(onClick = onCancel) { Text("Clear") }
                    }
                    installedInfo != null -> {
                        OutlinedButton(
                            onClick = onDelete,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Icon(Icons.Filled.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Remove Pack")
                        }
                    }
                    else -> {
                        OutlinedButton(
                            onClick = onDownload,
                            modifier = Modifier.testTag("download_voice_${spec.id}")
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Download (${AttachmentProcessor.formatFileSize(spec.expectedSizeBytes)})")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadProgressDetailsBlock(task: DownloadTaskState) {
    LinearProgressIndicator(
        progress = { task.progressFraction },
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp))
    )
    Spacer(modifier = Modifier.height(5.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "${task.percentage}% • ${AttachmentProcessor.formatFileSize(task.bytesDownloaded)} / ${AttachmentProcessor.formatFileSize(task.totalBytes)}",
            style = MaterialTheme.typography.labelSmall.copy(color = NeonCyan, fontWeight = FontWeight.SemiBold)
        )
        if (task.remainingBytes > 0L) {
            Text(
                text = "${AttachmentProcessor.formatFileSize(task.remainingBytes)} left",
                style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
            )
        }
    }
    val metrics = buildList {
        if (task.speedBytesPerSec > 0L) add("${AttachmentProcessor.formatFileSize(task.speedBytesPerSec)}/s")
        if (task.etaSeconds > 0L) add("ETA ${formatEta(task.etaSeconds)}")
        if (task.supportsRange) add("HTTP 206 Resumable")
    }.joinToString(" • ")
    if (metrics.isNotBlank()) {
        Text(
            text = metrics,
            style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
        )
    }
    if (!task.message.isNullOrBlank()) {
        Text(
            text = task.message,
            style = MaterialTheme.typography.labelSmall.copy(
                color = if (task.status == DownloadStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        )
    }
}

private fun formatEta(seconds: Long): String {
    return when {
        seconds >= 3600L -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
        seconds >= 60L -> "${seconds / 60}m ${seconds % 60}s"
        else -> "${seconds}s"
    }
}

private fun statusColor(status: DownloadStatus): Color = when (status) {
    DownloadStatus.DOWNLOADING, DownloadStatus.RESUMING -> ElectricBlue
    DownloadStatus.VERIFYING, DownloadStatus.INSTALLING_LOADING -> NeonCyan
    DownloadStatus.PAUSED, DownloadStatus.WAITING_FOR_INTERNET -> Color(0xFFF59E0B)
    DownloadStatus.COMPLETED -> EmeraldSuccess
    DownloadStatus.FAILED -> Color(0xFFEF4444)
    else -> Color(0xFF94A3B8)
}

@Composable
private fun StatusBadge(label: String, tint: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(tint.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                color = tint,
                fontWeight = FontWeight.SemiBold
            )
        )
    }
}
