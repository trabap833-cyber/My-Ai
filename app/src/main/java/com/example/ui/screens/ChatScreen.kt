package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuOpen
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OfflineBolt
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.actions.AppInstallState
import com.example.actions.DeviceAction
import com.example.actions.DeviceActionHandler
import com.example.actions.DeviceActionProposal
import com.example.data.AiEngineMode
import com.example.data.AiModelOption
import com.example.data.AttachmentKind
import com.example.data.LanguageDetector
import com.example.data.LanguageOption
import com.example.data.PendingAttachment
import com.example.media.AttachmentProcessor
import com.example.share.ApkShareHelper
import com.example.ui.ChatViewModel
import com.example.ui.ScheduledTaskProposal
import com.example.ui.UiState
import com.example.ui.components.ChatMessageBubble
import com.example.ui.components.MobileDeviceControlSheet
import com.example.ui.components.OfflineTelemetryStrip
import com.example.ui.components.SidebarContent
import com.example.ui.components.StreamingAiBubble
import com.example.ui.components.VoiceConversationOverlay
import com.example.ui.components.WelcomeHeroView
import com.example.ui.components.isRtlDominant
import com.example.ui.theme.ElectricBlue
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.LuminousViolet
import com.example.ui.theme.NeonCyan
import com.example.voice.StreamingSpeechBuffer
import com.example.voice.VoiceController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class PendingMicPurpose {
    DICTATION,
    LIVE_START,
    LIVE_RESUME
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    userDisplayName: String,
    userEmail: String?,
    openAutomationOnLaunch: Boolean = false,
    onSignOut: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val voiceController = remember(context, viewModel) {
        VoiceController(context, viewModel.modelDownloadManager)
    }
    LaunchedEffect(voiceController) {
        withFrameNanos { }
        delay(450L)
        voiceController.prepareAsync()
    }
    DisposableEffect(voiceController) {
        onDispose { voiceController.release() }
    }

    val voiceState by voiceController.state.collectAsStateWithLifecycle()
    val prefs by viewModel.localPrefs.collectAsStateWithLifecycle()
    val connectivityStatus by viewModel.connectivityStatus.collectAsStateWithLifecycle()
    val localEngineState by viewModel.localEngineState.collectAsStateWithLifecycle()
    val localDebugInfo by viewModel.localDebugInfo.collectAsStateWithLifecycle()
    val installedLocalLlms by viewModel.installedLocalLlms.collectAsStateWithLifecycle()
    val installedVoicePacks by viewModel.installedVoicePacks.collectAsStateWithLifecycle()
    val downloadsState by viewModel.downloadsState.collectAsStateWithLifecycle()
    val customLocalModels by viewModel.customLocalModels.collectAsStateWithLifecycle()
    val hardwareProfile by viewModel.hardwareProfile.collectAsStateWithLifecycle()
    val memoryNotes by viewModel.memoryNotes.collectAsStateWithLifecycle()
    val pendingSyncCount by viewModel.pendingSyncCount.collectAsStateWithLifecycle()
    val activeEngineStatus by viewModel.activeEngineStatus.collectAsStateWithLifecycle()
    val activeGeneratingEngineLabel by viewModel.activeGeneratingEngineLabel.collectAsStateWithLifecycle()

    val conversationsState by viewModel.conversationsState.collectAsStateWithLifecycle()
    val filteredConversations by viewModel.filteredConversations.collectAsStateWithLifecycle()
    val selectedConversationId by viewModel.selectedConversationId.collectAsStateWithLifecycle()
    val messagesState by viewModel.messagesState.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val folderFilter by viewModel.selectedFolderFilter.collectAsStateWithLifecycle()
    val pendingAttachments by viewModel.pendingAttachments.collectAsStateWithLifecycle()
    val isProcessingAttachment by viewModel.isProcessingAttachment.collectAsStateWithLifecycle()
    val streamingText by viewModel.streamingText.collectAsStateWithLifecycle()
    val isGenerating by viewModel.isGenerating.collectAsStateWithLifecycle()
    val pendingDeviceAction by viewModel.pendingDeviceAction.collectAsStateWithLifecycle()
    val pendingScheduledTask by viewModel.pendingScheduledTask.collectAsStateWithLifecycle()
    val scheduledTasks by viewModel.scheduledTasks.collectAsStateWithLifecycle()
    val socialPostTasks by viewModel.socialPostTasks.collectAsStateWithLifecycle()
    val taskExecutionLogs by viewModel.taskExecutionLogs.collectAsStateWithLifecycle()
    val editingMessage by viewModel.editingMessage.collectAsStateWithLifecycle()
    val aiError by viewModel.aiError.collectAsStateWithLifecycle()
    val activeConversationLanguage by viewModel.activeConversationLanguage.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val connectionTestStatus by viewModel.connectionTestStatus.collectAsStateWithLifecycle()
    val isTestingConnection by viewModel.isTestingConnection.collectAsStateWithLifecycle()
    val pendingRuntimePermission by viewModel.pendingRuntimePermission.collectAsStateWithLifecycle()

    LaunchedEffect(
        connectivityStatus.isOnline,
        prefs.engineMode,
        prefs.useOfflineVoiceEngine,
        prefs.wakeWordEnabled,
        prefs.selectedTtsVoiceName,
        installedVoicePacks.size
    ) {
        voiceController.configureHybridSpeech(
            isOnline = connectivityStatus.isOnline,
            engineMode = AiEngineMode.fromName(prefs.engineMode),
            preferOfflineVoice = prefs.useOfflineVoiceEngine,
            wakeWordEnabled = prefs.wakeWordEnabled,
            selectedTtsVoiceName = prefs.selectedTtsVoiceName
        )
    }

    var inputText by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showModelManager by remember { mutableStateOf(false) }
    var showMemoryManager by remember { mutableStateOf(false) }
    var showAutomationDashboard by remember(openAutomationOnLaunch) { mutableStateOf(openAutomationOnLaunch) }
    var showVoiceOverlay by remember { mutableStateOf(false) }
    var showDeviceControlSheet by remember { mutableStateOf(false) }
    var showAttachmentSheet by remember { mutableStateOf(false) }
    var showModelMenu by remember { mutableStateOf(false) }
    var showOfflineTelemetry by remember { mutableStateOf(false) }
    var isDesktopSidebarOpen by remember { mutableStateOf(true) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    val speechBuffer = remember { StreamingSpeechBuffer() }

    val shareConversationExport: (String) -> Unit = { convId ->
        viewModel.exportConversation(convId, asMarkdown = true) { markdown ->
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "MY AI Conversation Export")
                putExtra(Intent.EXTRA_TEXT, markdown)
            }
            runCatching {
                context.startActivity(Intent.createChooser(shareIntent, "Export MY AI Chat"))
            }.onFailure {
                viewModel.showMessage("No share target found on this device.")
            }
        }
    }

    // Pre-fill input when editing a user message
    LaunchedEffect(editingMessage) {
        editingMessage?.let { msg ->
            inputText = msg.content
        }
    }

    // Snackbar messages
    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    LaunchedEffect(voiceState.errorMessage) {
        if (!showVoiceOverlay) {
            voiceState.errorMessage?.let { err ->
                snackbarHostState.showSnackbar(err)
                voiceController.clearError()
            }
        }
    }

    LaunchedEffect(aiError, showVoiceOverlay, voiceState.liveSessionActive) {
        val err = aiError
        if (!err.isNullOrBlank() && showVoiceOverlay && voiceState.liveSessionActive) {
            voiceController.reportLiveAiError(err)
        }
    }

    // Launchers: Gallery (Zero-permission Photo Picker), Camera, Document Picker, Permissions
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let { viewModel.addImageAttachment(context, it, "gallery_image.jpg") }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        if (success) {
            pendingCameraUri?.let { uri ->
                viewModel.addImageAttachment(context, uri, "camera_photo.jpg")
            }
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val file = AttachmentProcessor.createTempCameraFile(context)
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            pendingCameraUri = uri
            cameraLauncher.launch(uri)
        } else {
            viewModel.showMessage("Camera permission is needed to take a photo.")
        }
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.addDocumentAttachment(context, it) }
    }

    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.resumePendingRuntimePermission(granted)
    }

    LaunchedEffect(pendingRuntimePermission) {
        val req = pendingRuntimePermission ?: return@LaunchedEffect
        val alreadyGranted = ContextCompat.checkSelfPermission(
            context,
            req.permission
        ) == PackageManager.PERMISSION_GRANTED
        if (alreadyGranted) {
            viewModel.resumePendingRuntimePermission(true)
        } else {
            runtimePermissionLauncher.launch(req.permission)
        }
    }

    var pendingMicPurpose by remember { mutableStateOf(PendingMicPurpose.DICTATION) }

    val launchLiveUtterance: (String) -> Unit = { transcript ->
        val currentMsgs = (messagesState as? UiState.Success)?.data.orEmpty()
        val preDetected = LanguageDetector.resolveConversationLanguage(
            userPrompt = transcript,
            preferredLanguageCode = prefs.preferredLanguage,
            historyMessages = currentMsgs,
            previousActiveLanguage = activeConversationLanguage
        )
        voiceController.notifyLiveThinking(preDetected)
        speechBuffer.clear()
        var pendingSentence: String? = null
        var spokenAnySegment = false

        viewModel.sendMessage(
            rawPrompt = transcript,
            context = context,
            isVoiceMode = true,
            onStreamingDelta = { delta, detectedLang ->
                val newlyReady = speechBuffer.appendDelta(delta)
                for (sentence in newlyReady) {
                    val toSpeak = pendingSentence
                    pendingSentence = sentence
                    if (toSpeak != null) {
                        voiceController.speakLiveSegment(
                            messageId = "live-${System.nanoTime()}",
                            segmentText = toSpeak,
                            detectedLanguage = detectedLang,
                            speechRate = prefs.speechRate.toFloat(),
                            flushFirst = !spokenAnySegment,
                            isFinalSegment = false
                        )
                        spokenAnySegment = true
                    }
                }
            },
            onCompletedWithLanguage = { msgId, fullText, detectedLang ->
                val tail = listOfNotNull(pendingSentence, speechBuffer.flushRemaining())
                    .joinToString(" ")
                    .trim()
                    .ifBlank { if (!spokenAnySegment) fullText else "" }
                pendingSentence = null
                val finalChunk = tail.ifBlank { fullText }
                if (finalChunk.isNotBlank()) {
                    voiceController.speakLiveSegment(
                        messageId = msgId,
                        segmentText = finalChunk,
                        detectedLanguage = detectedLang,
                        speechRate = prefs.speechRate.toFloat(),
                        flushFirst = !spokenAnySegment,
                        isFinalSegment = true
                    )
                    spokenAnySegment = true
                }
            }
        )
    }

    val executeMicPurpose: (PendingMicPurpose) -> Unit = { purpose ->
        when (purpose) {
            PendingMicPurpose.DICTATION -> {
                voiceController.startListening(
                    languageCode = prefs.preferredLanguage,
                    activeConversationLanguage = activeConversationLanguage
                ) { transcript ->
                    inputText = if (inputText.isBlank()) transcript else "$inputText $transcript"
                }
            }
            PendingMicPurpose.LIVE_START -> {
                voiceController.startLiveSession(
                    preferredLanguageCode = prefs.preferredLanguage,
                    activeConversationLanguage = activeConversationLanguage,
                    speechRate = prefs.speechRate.toFloat(),
                    onUserUtterance = launchLiveUtterance
                )
            }
            PendingMicPurpose.LIVE_RESUME -> {
                voiceController.resumeLiveSession()
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            executeMicPurpose(pendingMicPurpose)
        } else {
            viewModel.showMessage("Microphone permission is required for voice assistant & live voice chat.")
        }
    }

    val requestMicWithPermission: (PendingMicPurpose) -> Unit = { purpose ->
        pendingMicPurpose = purpose
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            executeMicPurpose(purpose)
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val launchCamera: () -> Unit = {
        val hasCam = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (hasCam) {
            val file = AttachmentProcessor.createTempCameraFile(context)
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            pendingCameraUri = uri
            cameraLauncher.launch(uri)
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    if (showAutomationDashboard) {
        AutomationDashboardScreen(
            scheduledTasks = scheduledTasks,
            socialTasks = socialPostTasks,
            executionLogs = taskExecutionLogs,
            canScheduleExactAlarms = viewModel.canScheduleExactAlarms(),
            isIgnoringBatteryOptimizations = viewModel.isIgnoringBatteryOptimizations(),
            onBack = { showAutomationDashboard = false },
            onLaunchApp = { resolved ->
                if (resolved.installState == AppInstallState.INSTALLED) {
                    DeviceActionHandler.executeDeviceAction(
                        context,
                        DeviceAction.OpenApp(
                            appQuery = resolved.displayName,
                            resolvedLabel = resolved.displayName,
                            packageName = resolved.packageName
                        )
                    ).onFailure { err ->
                        viewModel.showMessage(err.localizedMessage ?: "Unable to open ${resolved.displayName}.")
                    }
                } else {
                    viewModel.showMessage("${resolved.displayName}: ${resolved.installState.label}")
                }
            },
            onScheduleAppTask = viewModel::scheduleCustomAppTask,
            onScheduleReminder = viewModel::scheduleReminder,
            onRunTaskNow = viewModel::runScheduledTaskNow,
            onPauseTask = viewModel::pauseScheduledTask,
            onResumeTask = viewModel::resumeScheduledTask,
            onEditTaskDelay = viewModel::editScheduledTaskDelay,
            onCancelTask = viewModel::cancelScheduledTask,
            onDeleteTask = viewModel::deleteScheduledTask,
            onClearHistory = viewModel::clearTaskHistory,
            onCreateSocialTask = viewModel::createSocialPostTask,
            onAttachMediaAndLaunchSocialTask = viewModel::attachMediaAndLaunchSocialTask,
            onLaunchSocialComposer = viewModel::launchConfirmedSocialComposer,
            onCancelSocialTask = viewModel::cancelSocialPostTask,
            onDeleteSocialTask = viewModel::deleteSocialPostTask,
            onOpenExactAlarmSettings = viewModel::openExactAlarmSettings,
            onOpenBatteryOptimizationSettings = viewModel::openBatteryOptimizationSettings,
            onShowMessage = viewModel::showMessage
        )
        return
    }

    if (showModelManager) {
        ModelManagerScreen(
            hardwareProfile = hardwareProfile,
            localEngineState = localEngineState,
            localDebugInfo = localDebugInfo,
            selectedLocalModelId = prefs.selectedLocalModelId,
            preferGpuForLocalLlm = prefs.preferGpuForLocalLlm,
            wifiOnlyDownloads = prefs.wifiOnlyDownloads,
            isOnline = connectivityStatus.isOnline,
            networkTransportLabel = connectivityStatus.label,
            installedLlms = installedLocalLlms,
            installedVoicePacks = installedVoicePacks,
            customModels = customLocalModels,
            downloads = downloadsState,
            onBack = { showModelManager = false },
            onRefresh = viewModel::refreshHardwareAndModels,
            onDownloadLlm = viewModel::downloadLlmModel,
            onDownloadVoice = viewModel::downloadVoiceModel,
            onPauseDownload = viewModel::pauseDownload,
            onResumeDownload = viewModel::resumeDownload,
            onRetryDownload = viewModel::retryDownload,
            onSetDownloadPriority = viewModel::setDownloadPriority,
            onCancelDownload = viewModel::cancelDownload,
            onDeleteLlm = viewModel::deleteLlmModel,
            onDeleteVoice = viewModel::deleteVoiceModel,
            onSelectLlmAsDefault = viewModel::updateSelectedLocalModel,
            onLoadLocalModel = { modelId -> viewModel.loadLocalModel(modelId) },
            onTestModel = { modelId -> viewModel.testLocalModel(modelId) },
            onExportModel = { modelId -> viewModel.exportLocalModel(context, modelId) },
            onUnloadLocalModel = viewModel::unloadLocalModel,
            onTogglePreferGpu = viewModel::updatePreferGpuLocalLlm,
            onToggleWifiOnlyDownloads = viewModel::updateWifiOnlyDownloads,
            onImportLocalLlmUri = viewModel::importLocalLlmUri
        )
        return
    }

    if (showMemoryManager) {
        MemoryManagerScreen(
            customInstructions = prefs.customInstructions,
            memoryNotes = memoryNotes,
            encryptLocalStorage = prefs.encryptLocalStorage,
            cloudSyncEnabled = prefs.cloudSyncEnabled,
            pendingSyncCount = pendingSyncCount,
            onBack = { showMemoryManager = false },
            onSaveCustomInstructions = viewModel::updateCustomInstructions,
            onAddMemoryNote = viewModel::addMemoryNote,
            onDeleteMemoryNote = viewModel::deleteMemoryNote,
            onClearMemoryNotes = viewModel::clearMemoryNotes,
            onToggleEncryptLocalStorage = viewModel::updateEncryptLocalStorage,
            onToggleCloudSync = viewModel::updateCloudSyncEnabled,
            onFlushSyncNow = viewModel::flushCloudSyncNow,
            onClearLocalOnlyChats = viewModel::clearLocalOnlyConversations
        )
        return
    }

    if (showAbout) {
        AboutScreen(
            localEngineState = localEngineState,
            installedLocalLlms = installedLocalLlms,
            installedVoicePacks = installedVoicePacks,
            customLocalModels = customLocalModels,
            onBack = { showAbout = false },
            onOpenModelManager = {
                showAbout = false
                showSettings = false
                showModelManager = true
            }
        )
        return
    }

    if (showSettings) {
        SettingsScreen(
            prefs = prefs,
            userDisplayName = userDisplayName,
            userEmail = userEmail,
            connectionTestStatus = connectionTestStatus,
            isTestingConnection = isTestingConnection,
            onBack = { showSettings = false },
            onToggleDarkMode = viewModel::updateDarkMode,
            onSelectLanguage = viewModel::updateLanguage,
            onSelectModel = viewModel::updateModel,
            onToggleAutoSpeak = viewModel::updateAutoSpeak,
            onToggleStreamResponses = viewModel::updateStreamResponses,
            onToggleRememberDevice = viewModel::updateRememberDevice,
            onChangeSpeechRate = viewModel::updateSpeechRate,
            onTestConnection = viewModel::testAiConnection,
            onClearAllHistory = viewModel::clearAllHistory,
            onSignOut = {
                voiceController.endLiveSession { viewModel.stopGeneration(savePartial = false) }
                voiceController.stopListening()
                showSettings = false
                onSignOut()
            },
            activeEngineStatus = activeEngineStatus,
            localEngineState = localEngineState,
            installedLocalLlms = installedLocalLlms,
            customLocalModels = customLocalModels,
            availableTtsVoices = voiceState.availableTtsVoices,
            onSelectEngineMode = viewModel::updateEngineMode,
            onToggleGoogleSearchGrounding = viewModel::updateGoogleSearchGrounding,
            onToggleUseOfflineVoice = viewModel::updateUseOfflineVoiceEngine,
            onToggleWakeWord = viewModel::updateWakeWordEnabled,
            onSelectTtsVoice = viewModel::updateSelectedTtsVoiceName,
            onOpenModelManager = {
                showSettings = false
                showModelManager = true
            },
            onOpenMemoryManager = {
                showSettings = false
                showMemoryManager = true
            },
            onOpenAutomationDashboard = {
                showSettings = false
                showAutomationDashboard = true
            },
            onOpenAbout = { showAbout = true },
            onToggleWifiOnlyDownloads = viewModel::updateWifiOnlyDownloads,
            onLoadLocalModel = { viewModel.loadLocalModel() },
            onUnloadLocalModel = viewModel::unloadLocalModel
        )
        return
    }

    if (showVoiceOverlay) {
        val msgs = (messagesState as? UiState.Success)?.data ?: emptyList()
        val lastModelMsg = msgs.lastOrNull { it.role == "model" }?.content
        VoiceConversationOverlay(
            voiceState = voiceState,
            isGenerating = isGenerating,
            streamingText = streamingText,
            lastResponseText = lastModelMsg,
            selectedLanguageCode = prefs.preferredLanguage,
            onStartLiveSession = { requestMicWithPermission(PendingMicPurpose.LIVE_START) },
            onPauseSession = {
                speechBuffer.clear()
                voiceController.pauseLiveSession { viewModel.stopGeneration(savePartial = true) }
            },
            onResumeSession = { requestMicWithPermission(PendingMicPurpose.LIVE_RESUME) },
            onInterruptAndListen = {
                speechBuffer.clear()
                voiceController.interruptLiveAndListen { viewModel.stopGeneration(savePartial = false) }
            },
            onEndSession = {
                speechBuffer.clear()
                voiceController.endLiveSession { viewModel.stopGeneration(savePartial = false) }
                showVoiceOverlay = false
            }
        )
        return
    }

    val activeConversation = remember(conversationsState, selectedConversationId) {
        (conversationsState as? UiState.Success)?.data
            ?.firstOrNull { it.id == selectedConversationId }
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isExpandedScreen = maxWidth >= 840.dp
        val isWideDesktop = maxWidth >= 1200.dp
        val isCompactNarrow = maxWidth < 380.dp
        val chatContentMaxWidth = if (isWideDesktop) 920.dp else 840.dp
        val desktopSidebarWidth = if (isWideDesktop) 328.dp else 308.dp

        val sidebarComposable: @Composable () -> Unit = {
            SidebarContent(
                conversationsState = conversationsState,
                filteredConversations = filteredConversations,
                selectedConversationId = selectedConversationId,
                searchQuery = searchQuery,
                selectedFolderFilter = folderFilter,
                userDisplayName = userDisplayName,
                userEmail = userEmail,
                darkMode = prefs.darkMode,
                onSearchQueryChange = viewModel::setSearchQuery,
                onFolderFilterChange = viewModel::setFolderFilter,
                onNewChatClick = {
                    viewModel.startNewChat()
                    if (!isExpandedScreen) scope.launch { drawerState.close() }
                },
                onSelectConversation = { id ->
                    viewModel.selectConversation(id)
                    if (!isExpandedScreen) scope.launch { drawerState.close() }
                },
                onRenameConversation = viewModel::renameConversation,
                onTogglePinConversation = viewModel::togglePinConversation,
                onMoveConversationFolder = viewModel::moveConversationToFolder,
                onDeleteConversation = viewModel::deleteConversation,
                onToggleTheme = { viewModel.updateDarkMode(!prefs.darkMode) },
                onOpenSettings = {
                    if (!isExpandedScreen) scope.launch { drawerState.close() }
                    showSettings = true
                },
                onOpenModelManager = {
                    if (!isExpandedScreen) scope.launch { drawerState.close() }
                    showModelManager = true
                },
                onOpenMemoryManager = {
                    if (!isExpandedScreen) scope.launch { drawerState.close() }
                    showMemoryManager = true
                },
                onOpenAutomationDashboard = {
                    if (!isExpandedScreen) scope.launch { drawerState.close() }
                    showAutomationDashboard = true
                },
                onShareApp = {
                    if (!isExpandedScreen) scope.launch { drawerState.close() }
                    ApkShareHelper.launchShareApk(context)
                        .onFailure { err ->
                            viewModel.showMessage(err.localizedMessage ?: "Unable to share MY AI APK.")
                        }
                },
                onSyncConversationToCloud = viewModel::uploadLocalConversationToCloud,
                onExportConversation = shareConversationExport,
                sidebarWidth = desktopSidebarWidth
            )
        }

        val mainChatPane: @Composable () -> Unit = {
            Scaffold(
                snackbarHost = { SnackbarHost(snackbarHostState) },
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    Surface(
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.94f),
                        tonalElevation = 1.dp
                    ) {
                        Column(modifier = Modifier.statusBarsPadding()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = when {
                                            isExpandedScreen -> 16.dp
                                            isCompactNarrow -> 4.dp
                                            else -> 8.dp
                                        },
                                        vertical = 8.dp
                                    ),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = {
                                        if (isExpandedScreen) {
                                            isDesktopSidebarOpen = !isDesktopSidebarOpen
                                        } else {
                                            scope.launch { drawerState.open() }
                                        }
                                    },
                                    modifier = Modifier.testTag("menu_drawer_button")
                                ) {
                                    Icon(
                                        imageVector = if (isExpandedScreen && isDesktopSidebarOpen) {
                                            Icons.AutoMirrored.Filled.MenuOpen
                                        } else {
                                            Icons.Filled.Menu
                                        },
                                        contentDescription = "Toggle chat history sidebar"
                                    )
                                }

                                if (isExpandedScreen && !isDesktopSidebarOpen) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                                        modifier = Modifier
                                            .padding(end = 10.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { viewModel.startNewChat() }
                                            .testTag("desktop_topbar_new_chat")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Add,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = "New Chat",
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    color = MaterialTheme.colorScheme.primary,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            )
                                        }
                                    }
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = activeConversation?.title ?: "MY AI",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.Bold
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box {
                                            val modelOpt = AiModelOption.fromId(prefs.preferredModel)
                                            Row(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable { showModelMenu = true }
                                                    .padding(vertical = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.AutoAwesome,
                                                    contentDescription = null,
                                                    tint = NeonCyan,
                                                    modifier = Modifier.size(12.dp)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = modelOpt.displayName,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                )
                                                Icon(
                                                    imageVector = Icons.Filled.KeyboardArrowDown,
                                                    contentDescription = "Select AI model",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            }

                                            DropdownMenu(
                                                expanded = showModelMenu,
                                                onDismissRequest = { showModelMenu = false }
                                            ) {
                                                AiModelOption.entries.forEach { option ->
                                                    DropdownMenuItem(
                                                        text = {
                                                            Column {
                                                                Text(
                                                                    option.displayName,
                                                                    fontWeight = if (prefs.preferredModel == option.modelId)
                                                                        FontWeight.Bold else FontWeight.Normal
                                                                )
                                                                Text(
                                                                    option.description,
                                                                    style = MaterialTheme.typography.bodySmall,
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                                )
                                                            }
                                                        },
                                                        onClick = {
                                                            viewModel.updateModel(option.modelId)
                                                            showModelMenu = false
                                                        }
                                                    )
                                                }
                                            }
                                        }

                                        if (isExpandedScreen) {
                                            val activeLang = LanguageOption.fromCode(prefs.preferredLanguage)
                                            Row(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                                                    .clickable { showSettings = true }
                                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Language,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(11.dp)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = activeLang.displayName,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }

                                if (activeConversation != null) {
                                    IconButton(
                                        onClick = { shareConversationExport(activeConversation.id) },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("top_export_chat_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Share,
                                            contentDescription = "Export conversation",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                IconButton(
                                    onClick = { showAutomationDashboard = true },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("top_automation_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Schedule,
                                        contentDescription = "Automation & Task Scheduler",
                                        tint = NeonCyan
                                    )
                                }

                                IconButton(
                                    onClick = { showDeviceControlSheet = true },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("mobile_device_control_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.PhoneAndroid,
                                        contentDescription = "Mobile Device Control",
                                        tint = ElectricBlue
                                    )
                                }

                                IconButton(
                                    onClick = { showVoiceOverlay = true },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("top_voice_mode_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.GraphicEq,
                                        contentDescription = "Live voice conversation",
                                        tint = NeonCyan
                                    )
                                }

                                IconButton(
                                    onClick = { showSettings = true },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("top_settings_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Settings,
                                        contentDescription = "Settings"
                                    )
                                }
                            }

                            // Hybrid Connectivity + Auto/Online/Offline Mode Bar
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (connectivityStatus.isOnline) {
                                        EmeraldSuccess.copy(alpha = 0.14f)
                                    } else {
                                        MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                                    },
                                    modifier = Modifier.testTag("connectivity_status_pill")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = if (connectivityStatus.isOnline) Icons.Filled.CloudDone else Icons.Filled.CloudOff,
                                            contentDescription = null,
                                            tint = if (connectivityStatus.isOnline) EmeraldSuccess else MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = connectivityStatus.label,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                color = if (connectivityStatus.isOnline) EmeraldSuccess else MaterialTheme.colorScheme.error,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        )
                                    }
                                }

                                AiEngineMode.entries.forEach { mode ->
                                    val isModeSelected = activeEngineStatus.mode == mode
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (isModeSelected) {
                                            ElectricBlue.copy(alpha = 0.22f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                        },
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(12.dp))
                                            .border(
                                                width = if (isModeSelected) 1.dp else 0.dp,
                                                color = if (isModeSelected) ElectricBlue else Color.Transparent,
                                                shape = RoundedCornerShape(12.dp)
                                            )
                                            .clickable { viewModel.updateEngineMode(mode) }
                                            .testTag("mode_chip_${mode.name.lowercase()}")
                                    ) {
                                        Text(
                                            text = when (mode) {
                                                AiEngineMode.AUTO -> "Auto"
                                                AiEngineMode.ONLINE_ONLY -> "Online"
                                                AiEngineMode.OFFLINE_ONLY -> "Offline"
                                            },
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = if (isModeSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isModeSelected) NeonCyan else MaterialTheme.colorScheme.onSurfaceVariant
                                            ),
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = when {
                                        activeEngineStatus.isModelUnavailable -> MaterialTheme.colorScheme.error.copy(alpha = 0.16f)
                                        activeEngineStatus.isLoadingModel -> ElectricBlue.copy(alpha = 0.2f)
                                        activeEngineStatus.isUsingOffline -> LuminousViolet.copy(alpha = 0.22f)
                                        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    },
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { showModelManager = true }
                                        .testTag("active_engine_badge_button")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = if (activeEngineStatus.isUsingOffline) Icons.Filled.OfflineBolt else Icons.Filled.Memory,
                                            contentDescription = "Open Model Manager",
                                            tint = when {
                                                activeEngineStatus.isModelUnavailable -> MaterialTheme.colorScheme.error
                                                activeEngineStatus.isUsingOffline -> NeonCyan
                                                else -> ElectricBlue
                                            },
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = activeEngineStatus.badgeLabel,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                color = if (activeEngineStatus.isModelUnavailable) {
                                                    MaterialTheme.colorScheme.error
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                }
                                            ),
                                            maxLines = 1
                                        )
                                    }
                                }
                            }

                            if (activeEngineStatus.isUsingOffline ||
                                localDebugInfo.inferenceStartEpochMs > 0L ||
                                !localDebugInfo.lastError.isNullOrBlank()
                            ) {
                                OfflineTelemetryStrip(
                                    debugInfo = localDebugInfo,
                                    expanded = showOfflineTelemetry,
                                    onToggleExpanded = { showOfflineTelemetry = !showOfflineTelemetry },
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                )
                            }

                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                            )
                        }
                    }
                }
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .navigationBarsPadding()
                        .imePadding(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Chat Stream / Welcome Hero
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .widthIn(max = chatContentMaxWidth)
                            .fillMaxWidth()
                    ) {
                        when (val state = messagesState) {
                            is UiState.Loading -> {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator()
                                }
                            }

                            is UiState.Error -> {
                                Box(
                                    modifier = Modifier.fillMaxSize().padding(24.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                                        shape = RoundedCornerShape(16.dp)
                                    ) {
                                        Text(
                                            text = state.message,
                                            color = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.padding(16.dp)
                                        )
                                    }
                                }
                            }

                            is UiState.Success -> {
                                val messages = state.data
                                if (messages.isEmpty() && !isGenerating) {
                                    WelcomeHeroView(
                                        userDisplayName = userDisplayName,
                                        selectedLanguageCode = prefs.preferredLanguage,
                                        onSelectPrompt = { prompt ->
                                            viewModel.sendMessage(prompt, context = context) { msgId, text ->
                                                if (prefs.autoSpeakResponses) {
                                                    val ttsLang = if (prefs.preferredLanguage == "auto") {
                                                        activeConversationLanguage
                                                    } else {
                                                        prefs.preferredLanguage
                                                    }
                                                    voiceController.speak(
                                                        msgId,
                                                        text,
                                                        ttsLang,
                                                        prefs.speechRate.toFloat()
                                                    )
                                                }
                                            }
                                        },
                                        onOpenVoiceMode = { showVoiceOverlay = true },
                                        onOpenDeviceControls = { showDeviceControlSheet = true },
                                        activeEngineStatus = activeEngineStatus,
                                        onOpenModelManager = { showModelManager = true }
                                    )
                                } else {
                                    val listState = rememberLazyListState()
                                    val lastModelId = remember(messages) {
                                        messages.lastOrNull { it.role == "model" }?.id
                                    }

                                    LaunchedEffect(messages.size, isGenerating) {
                                        val lastIdx = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                                        if (lastIdx > 0) {
                                            listState.animateScrollToItem(lastIdx)
                                        }
                                    }

                                    LaunchedEffect(streamingText.length) {
                                        if (isGenerating && streamingText.isNotEmpty()) {
                                            val lastIdx = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                                            if (lastIdx > 0) {
                                                listState.scrollToItem(lastIdx)
                                            }
                                        }
                                    }

                                    LazyColumn(
                                        state = listState,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        item { Spacer(modifier = Modifier.height(8.dp)) }
                                        items(messages, key = { it.id }) { msg ->
                                            ChatMessageBubble(
                                                message = msg,
                                                isLastModelMessage = msg.id == lastModelId,
                                                isSpeaking = voiceState.speakingMessageId == msg.id,
                                                isGenerating = isGenerating,
                                                onEditClick = { viewModel.beginEditMessage(msg) },
                                                onRegenerateClick = {
                                                    viewModel.regenerateLastResponse(context = context) { msgId, text ->
                                                        if (prefs.autoSpeakResponses) {
                                                            voiceController.speak(
                                                                msgId,
                                                                text,
                                                                prefs.preferredLanguage,
                                                                prefs.speechRate.toFloat()
                                                            )
                                                        }
                                                    }
                                                },
                                                onSpeakToggle = {
                                                    if (voiceState.speakingMessageId == msg.id) {
                                                        voiceController.stopSpeaking()
                                                    } else {
                                                        voiceController.speak(
                                                            msg.id,
                                                            msg.content,
                                                            prefs.preferredLanguage,
                                                            prefs.speechRate.toFloat()
                                                        )
                                                    }
                                                }
                                            )
                                        }

                                        if (isGenerating) {
                                            item(key = "streaming_bubble") {
                                                StreamingAiBubble(
                                                    streamingText = streamingText,
                                                    generatingEngineLabel = activeGeneratingEngineLabel
                                                )
                                            }
                                        }
                                        item { Spacer(modifier = Modifier.height(10.dp)) }
                                    }
                                }
                            }
                        }
                    }

                    // AI Error Banner
                    if (!aiError.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .widthIn(max = chatContentMaxWidth)
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 4.dp)
                                .border(
                                    1.dp,
                                    MaterialTheme.colorScheme.error.copy(alpha = 0.45f),
                                    RoundedCornerShape(14.dp)
                                )
                                .testTag("ai_error_banner")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = aiError!!,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = MaterialTheme.colorScheme.error
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "Retry",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            viewModel.retryAfterError(context = context) { msgId, text ->
                                                if (prefs.autoSpeakResponses) {
                                                    voiceController.speak(
                                                        msgId,
                                                        text,
                                                        prefs.preferredLanguage,
                                                        prefs.speechRate.toFloat()
                                                    )
                                                }
                                            }
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                        .testTag("ai_error_retry_button")
                                )
                                IconButton(
                                    onClick = viewModel::dismissAiError,
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Dismiss error",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Bottom Composer Area
                    Column(
                        modifier = Modifier
                            .widthIn(max = chatContentMaxWidth)
                            .fillMaxWidth()
                            .padding(horizontal = if (isExpandedScreen) 18.dp else 12.dp, vertical = 8.dp)
                    ) {
                        if (isProcessingAttachment) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 6.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                        }

                        // Editing Message Banner
                        if (editingMessage != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Editing message — resending will regenerate replies below it",
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = {
                                            viewModel.cancelEditMessage()
                                            inputText = ""
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "Cancel edit",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Pending Attachments Preview Strip
                        if (pendingAttachments.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                pendingAttachments.forEach { attachment ->
                                    PendingAttachmentChip(
                                        attachment = attachment,
                                        onRemove = { viewModel.removeAttachment(attachment.id) }
                                    )
                                }
                            }
                        }

                        // Voice dictation live bar
                        if (voiceState.isListening) {
                            Surface(
                                color = ElectricBlue.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Mic,
                                        contentDescription = null,
                                        tint = NeonCyan,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = voiceState.partialTranscript.ifBlank { "Listening… speak in any language" },
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 2
                                    )
                                    Text(
                                        text = "Stop",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            color = MaterialTheme.colorScheme.error,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        modifier = Modifier
                                            .clickable { voiceController.stopListening() }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        // Confirmation-Gated Android Device Action Banner
                        pendingDeviceAction?.let { proposal ->
                            DeviceActionConfirmationCard(
                                proposal = proposal,
                                onConfirm = { viewModel.confirmPendingDeviceAction() },
                                onOpenAccessibilitySettings = {
                                    DeviceActionHandler.openAccessibilitySettings(context)
                                        .onFailure { err ->
                                            viewModel.showMessage(
                                                err.localizedMessage ?: "Unable to open Accessibility Settings."
                                            )
                                        }
                                },
                                onDismiss = { viewModel.dismissPendingDeviceAction() }
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        // Confirmation-Gated Scheduled Task Banner
                        pendingScheduledTask?.let { scheduleProposal ->
                            ScheduledTaskConfirmationCard(
                                proposal = scheduleProposal,
                                onConfirm = { viewModel.confirmPendingScheduledTask() },
                                onDismiss = { viewModel.dismissPendingScheduledTask() }
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        // Glassmorphic Input Row
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(
                                    1.dp,
                                    MaterialTheme.colorScheme.outline.copy(alpha = 0.65f),
                                    RoundedCornerShape(24.dp)
                                )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.Bottom
                            ) {
                                IconButton(
                                    onClick = { showAttachmentSheet = true },
                                    enabled = !isGenerating,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("attach_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Add,
                                        contentDescription = "Attach image or document",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }

                                val submitMessage: () -> Unit = {
                                    if (!isGenerating && (inputText.isNotBlank() || pendingAttachments.isNotEmpty())) {
                                        val msg = inputText
                                        inputText = ""
                                        viewModel.sendMessage(msg, context = context) { msgId, resText ->
                                            if (prefs.autoSpeakResponses) {
                                                voiceController.speak(
                                                    msgId,
                                                    resText,
                                                    prefs.preferredLanguage,
                                                    prefs.speechRate.toFloat()
                                                )
                                            }
                                        }
                                    }
                                }

                                val inputRtl = remember(inputText, prefs.preferredLanguage) {
                                    if (inputText.isNotBlank()) isRtlDominant(inputText)
                                    else LanguageOption.fromCode(prefs.preferredLanguage).isRtl
                                }
                                CompositionLocalProvider(
                                    LocalLayoutDirection provides if (inputRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                                ) {
                                    OutlinedTextField(
                                        value = inputText,
                                        onValueChange = { inputText = it },
                                        placeholder = {
                                            Text(
                                                text = "Ask MY AI in any language…",
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            )
                                        },
                                        maxLines = if (isExpandedScreen) 6 else 5,
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                        keyboardActions = KeyboardActions(
                                            onSend = { submitMessage() }
                                        ),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = Color.Transparent,
                                            unfocusedBorderColor = Color.Transparent,
                                            focusedContainerColor = Color.Transparent,
                                            unfocusedContainerColor = Color.Transparent
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .onPreviewKeyEvent { keyEvent ->
                                                if (keyEvent.type == KeyEventType.KeyDown &&
                                                    (keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter) &&
                                                    !keyEvent.isShiftPressed &&
                                                    !keyEvent.isCtrlPressed &&
                                                    !keyEvent.isAltPressed
                                                ) {
                                                    if (!isGenerating && (inputText.isNotBlank() || pendingAttachments.isNotEmpty())) {
                                                        submitMessage()
                                                    }
                                                    true
                                                } else {
                                                    false
                                                }
                                            }
                                            .testTag("message_input")
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        if (voiceState.isListening) voiceController.stopListening()
                                        else requestMicWithPermission(PendingMicPurpose.DICTATION)
                                    },
                                    enabled = !isGenerating,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("mic_input_button")
                                ) {
                                    Icon(
                                        imageVector = if (voiceState.isListening) Icons.Filled.Stop else Icons.Filled.Mic,
                                        contentDescription = "Voice input",
                                        tint = if (voiceState.isListening) MaterialTheme.colorScheme.error else NeonCyan
                                    )
                                }

                                val canSend = inputText.isNotBlank() || pendingAttachments.isNotEmpty()
                                Box(
                                    modifier = Modifier
                                        .padding(start = 2.dp, bottom = 0.dp)
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                isGenerating -> Brush.linearGradient(
                                                    listOf(Color(0xFFEF4444), Color(0xFFDC2626))
                                                )
                                                canSend -> Brush.linearGradient(
                                                    listOf(ElectricBlue, LuminousViolet)
                                                )
                                                else -> Brush.linearGradient(
                                                    listOf(
                                                        MaterialTheme.colorScheme.surfaceVariant,
                                                        MaterialTheme.colorScheme.surfaceVariant
                                                    )
                                                )
                                            }
                                        )
                                        .clickable(enabled = isGenerating || canSend) {
                                            if (isGenerating) {
                                                viewModel.stopGeneration(savePartial = true)
                                            } else {
                                                submitMessage()
                                            }
                                        }
                                        .testTag(if (isGenerating) "stop_button" else "send_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (isGenerating) Icons.Filled.Stop else Icons.AutoMirrored.Filled.Send,
                                        contentDescription = if (isGenerating) "Stop generating" else "Send message",
                                        tint = if (isGenerating || canSend) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (isExpandedScreen) {
                                "Enter to send • Shift+Enter for new line • Android Intents ask confirmation (no PC control) • Devolped by ABDULLAH CHEEMA"
                            } else {
                                "MY AI chat assistant (no PC control) • Devolped by ABDULLAH CHEEMA"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                            ),
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .testTag("chat_footer_credit")
                        )
                    }
                }
            }
        }

        if (isExpandedScreen) {
            Row(modifier = Modifier.fillMaxSize()) {
                AnimatedVisibility(visible = isDesktopSidebarOpen) {
                    Row(modifier = Modifier.fillMaxHeight()) {
                        sidebarComposable()
                        VerticalDivider(
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                        )
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    mainChatPane()
                }
            }
        } else {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(
                        drawerContainerColor = MaterialTheme.colorScheme.surface
                    ) {
                        sidebarComposable()
                    }
                }
            ) {
                mainChatPane()
            }
        }
    }

    if (showAttachmentSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAttachmentSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Attach to MY AI",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = "Analyze photos, camera captures, PDFs, DOCX documents, TXT, CSV, JSON, and code files.",
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
                Spacer(modifier = Modifier.height(6.dp))

                AttachmentOptionRow(
                    icon = Icons.Filled.PhotoLibrary,
                    title = "Photo Gallery",
                    subtitle = "Select an image from your device",
                    onClick = {
                        showAttachmentSheet = false
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                )
                AttachmentOptionRow(
                    icon = Icons.Filled.CameraAlt,
                    title = "Take Photo",
                    subtitle = "Capture with camera and ask MY AI",
                    onClick = {
                        showAttachmentSheet = false
                        launchCamera()
                    }
                )
                AttachmentOptionRow(
                    icon = Icons.Filled.AttachFile,
                    title = "Upload Document (PDF, DOCX, TXT)",
                    subtitle = "Extract & analyze files up to 18 MB",
                    onClick = {
                        showAttachmentSheet = false
                        documentPickerLauncher.launch(
                            arrayOf(
                                "application/pdf",
                                "text/*",
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                "application/json"
                            )
                        )
                    }
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    if (showDeviceControlSheet) {
        MobileDeviceControlSheet(
            permissionStatus = DeviceActionHandler.getPermissionStatus(context),
            onDismiss = { showDeviceControlSheet = false },
            onRequestAction = { action ->
                showDeviceControlSheet = false
                viewModel.proposeDeviceAction(action)
            },
            onOpenAppPermissions = {
                showDeviceControlSheet = false
                DeviceActionHandler.openAppPermissionsSettings(context)
                    .onFailure { err ->
                        viewModel.showMessage(err.localizedMessage ?: "Unable to open App Permissions.")
                    }
            },
            onOpenAccessibilitySettings = {
                showDeviceControlSheet = false
                DeviceActionHandler.openAccessibilitySettings(context)
                    .onFailure { err ->
                        viewModel.showMessage(err.localizedMessage ?: "Unable to open Accessibility Settings.")
                    }
            }
        )
    }
}

@Composable
private fun DeviceActionConfirmationCard(
    proposal: DeviceActionProposal,
    onConfirm: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                Brush.horizontalGradient(listOf(ElectricBlue.copy(alpha = 0.75f), LuminousViolet.copy(alpha = 0.75f))),
                RoundedCornerShape(16.dp)
            )
            .testTag("device_action_confirmation_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Security,
                    contentDescription = null,
                    tint = NeonCyan,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = proposal.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Dismiss action",
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = proposal.description,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Permission scope: ${proposal.permissionScope}",
                style = MaterialTheme.typography.labelSmall.copy(
                    color = NeonCyan
                )
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (proposal.requiresAccessibility && !proposal.isAvailable) {
                    Button(
                        onClick = onOpenAccessibilitySettings,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("open_accessibility_settings_from_chat_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Accessibility Settings")
                    }
                } else {
                    Button(
                        onClick = onConfirm,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricBlue,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("confirm_device_action_button")
                    ) {
                        Text("Confirm & Run")
                    }
                }
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("dismiss_device_action_button")
                ) {
                    Text("Cancel")
                }
            }
        }
    }
}

@Composable
private fun ScheduledTaskConfirmationCard(
    proposal: ScheduledTaskProposal,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                Brush.horizontalGradient(listOf(NeonCyan.copy(alpha = 0.75f), ElectricBlue.copy(alpha = 0.75f))),
                RoundedCornerShape(16.dp)
            )
            .testTag("scheduled_task_confirmation_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Schedule,
                    contentDescription = null,
                    tint = NeonCyan,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = proposal.parsed.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = "Dismiss schedule", modifier = Modifier.size(16.dp))
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = proposal.parsed.displayScheduleLabel +
                    if (proposal.parsed.repeatIntervalMillis > 0L) " • Repeats Daily" else "",
                style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onConfirm,
                    colors = ButtonDefaults.buttonColors(containerColor = ElectricBlue, contentColor = Color.White),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("confirm_scheduled_task_button")
                ) {
                    Text("Confirm & Schedule")
                }
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("dismiss_scheduled_task_button")
                ) {
                    Text("Cancel")
                }
            }
        }
    }
}

@Composable
private fun PendingAttachmentChip(
    attachment: PendingAttachment,
    onRemove: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .border(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                RoundedCornerShape(14.dp)
            )
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (attachment.kind == AttachmentKind.IMAGE && attachment.bitmap != null) {
                AsyncImage(
                    model = attachment.bitmap,
                    contentDescription = attachment.displayName,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (attachment.kind == AttachmentKind.PDF)
                            Icons.Filled.PictureAsPdf else Icons.Filled.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.widthIn(max = 150.dp)) {
                Text(
                    text = attachment.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = AttachmentProcessor.formatFileSize(attachment.sizeBytes),
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Remove attachment",
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun AttachmentOptionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(ElectricBlue, LuminousViolet))),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            }
        }
    }
}
