package com.example.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.actions.AppInstallState
import com.example.actions.DeviceAction
import com.example.actions.DeviceActionHandler
import com.example.actions.DeviceActionProposal
import com.example.actions.ResolvedAppResult
import com.example.ai.AiTaskBrain
import com.example.ai.GeminiAiService
import com.example.ai.local.DeviceHardwareEvaluator
import com.example.ai.local.DeviceHardwareProfile
import com.example.ai.local.DownloadTaskState
import com.example.ai.local.InstalledLocalModelInfo
import com.example.ai.local.InstalledVoicePackInfo
import com.example.ai.local.LiteRtLmEngine
import com.example.ai.local.LocalEngineLifecycle
import com.example.ai.local.LocalEngineState
import com.example.ai.local.LocalInferenceClient
import com.example.ai.local.LocalInferenceDebugInfo
import com.example.ai.local.LocalLlmModelSpec
import com.example.ai.local.LocalModelCatalog
import com.example.ai.local.ModelDownloadManager
import com.example.ai.local.ModelVerificationStatus
import com.example.ai.local.OfflineDocumentAndVisionAnalyzer
import com.example.ai.local.OfflineVoiceModelSpec
import com.example.automation.AutonomousExecutionStatus
import com.example.automation.AutonomousTaskExecutor
import com.example.automation.AutonomousTaskParser
import com.example.automation.ParsedAutonomousTask
import com.example.automation.ParsedScheduledTask
import com.example.automation.PendingPermissionRequest
import com.example.automation.ScheduledActionType
import com.example.automation.SocialMediaAutomationManager
import com.example.automation.SocialPlatform
import com.example.automation.TaskScheduleParser
import com.example.automation.TaskSchedulerEngine
import com.example.ai.safeLogE
import com.example.ai.safeLogW
import com.example.BuildConfig
import com.example.connectivity.ConnectivityObserver
import com.example.connectivity.ConnectivityStatus
import com.example.firebase.AppCheckStatus
import com.example.firebase.requestFreshAppCheckToken
import com.example.data.AiEngineMode
import com.example.data.AiModelOption
import com.example.data.AttachmentKind
import com.example.data.ChatMessage
import com.example.data.ChatStore
import com.example.data.Conversation
import com.example.data.DetectedLanguage
import com.example.data.HybridChatStore
import com.example.data.LanguageDetector
import com.example.data.LocalAppPreferences
import com.example.data.LocalStorageSummary
import com.example.data.MemoryNote
import com.example.data.PendingAttachment
import com.example.data.PreferencesStore
import com.example.data.UserProfile
import com.example.data.local.ScheduledTaskEntity
import com.example.data.local.SocialPostTaskEntity
import com.example.data.local.TaskExecutionLogEntity
import com.example.media.AttachmentProcessor
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

data class ActiveEngineStatus(
    val mode: AiEngineMode = AiEngineMode.AUTO,
    val isOnline: Boolean = true,
    val isUsingOffline: Boolean = false,
    val isLoadingModel: Boolean = false,
    val isModelUnavailable: Boolean = false,
    val hasInstalledLocalModel: Boolean = false,
    val hasVerifiedLocalModel: Boolean = false,
    val engineStateLabel: String = "Online AI",
    val badgeLabel: String = "Online AI • Gemini 3.5 Flash-Lite",
    val statusDetail: String = "Online cloud engine ready"
)

private data class FailedSubmission(
    val prompt: String,
    val attachments: List<PendingAttachment>,
    val onCompletedForSpeech: ((messageId: String, text: String) -> Unit)?
)

data class ScheduledTaskProposal(
    val parsed: ParsedScheduledTask,
    val resolvedApp: ResolvedAppResult?,
    val isAvailable: Boolean
)

private const val TAG = "ChatViewModel"

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val chatRepository: ChatStore,
    private val preferencesRepository: PreferencesStore,
    private val geminiAiService: GeminiAiService,
    private val currentUserId: String,
    private val userDisplayName: String,
    private val userEmail: String?,
    private val deviceActionResolver: ((DeviceAction) -> DeviceActionProposal)? = null,
    private val deviceActionExecutor: ((DeviceAction) -> Result<String>)? = null,
    private val connectivityObserver: ConnectivityObserver? = null,
    private val localInferenceClient: LocalInferenceClient? = null,
    val modelDownloadManager: ModelDownloadManager? = null,
    private val hardwareProfileProvider: (() -> DeviceHardwareProfile)? = null,
    private val offlineAttachmentProcessor: (suspend (prompt: String, attachments: List<PendingAttachment>) -> String)? = null,
    private val taskSchedulerEngine: TaskSchedulerEngine? = null,
    private val socialMediaAutomationManager: SocialMediaAutomationManager? = null,
    private val scheduledAppResolver: ((String) -> ResolvedAppResult)? = null,
    private val autonomousTaskExecutor: AutonomousTaskExecutor? = null,
    private val ownsEngineLifecycle: Boolean = true
) : ViewModel() {

    private val hybridStore: HybridChatStore? = chatRepository as? HybridChatStore

    private val _selectedConversationId = MutableStateFlow<String?>(null)
    val selectedConversationId: StateFlow<String?> = _selectedConversationId.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _messageMatchedConversationIds = MutableStateFlow<Set<String>>(emptySet())

    private val _selectedFolderFilter = MutableStateFlow("All")
    val selectedFolderFilter: StateFlow<String> = _selectedFolderFilter.asStateFlow()

    private val _pendingAttachments = MutableStateFlow<List<PendingAttachment>>(emptyList())
    val pendingAttachments: StateFlow<List<PendingAttachment>> = _pendingAttachments.asStateFlow()

    private val _isProcessingAttachment = MutableStateFlow(false)
    val isProcessingAttachment: StateFlow<Boolean> = _isProcessingAttachment.asStateFlow()

    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _activeGeneratingEngineLabel = MutableStateFlow("")
    val activeGeneratingEngineLabel: StateFlow<String> = _activeGeneratingEngineLabel.asStateFlow()

    private val _pendingDeviceAction = MutableStateFlow<DeviceActionProposal?>(null)
    val pendingDeviceAction: StateFlow<DeviceActionProposal?> = _pendingDeviceAction.asStateFlow()

    private val _pendingScheduledTask = MutableStateFlow<ScheduledTaskProposal?>(null)
    val pendingScheduledTask: StateFlow<ScheduledTaskProposal?> = _pendingScheduledTask.asStateFlow()

    private val _pendingRuntimePermission = MutableStateFlow<PendingPermissionRequest?>(null)
    val pendingRuntimePermission: StateFlow<PendingPermissionRequest?> = _pendingRuntimePermission.asStateFlow()

    private var queuedPermissionTask: ParsedAutonomousTask? = null
    private var queuedPermissionConvId: String? = null
    private var queuedPermissionLang: DetectedLanguage? = null
    private var queuedPermissionOnCompletedWithLanguage: ((messageId: String, text: String, detectedLanguage: DetectedLanguage) -> Unit)? = null
    private var queuedPermissionOnCompletedForSpeech: ((messageId: String, text: String) -> Unit)? = null

    private val _editingMessage = MutableStateFlow<ChatMessage?>(null)
    val editingMessage: StateFlow<ChatMessage?> = _editingMessage.asStateFlow()

    private val _aiError = MutableStateFlow<String?>(null)
    val aiError: StateFlow<String?> = _aiError.asStateFlow()

    private val _activeConversationLanguage = MutableStateFlow("auto")
    val activeConversationLanguage: StateFlow<String> = _activeConversationLanguage.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _connectionTestStatus = MutableStateFlow<String?>(null)
    val connectionTestStatus: StateFlow<String?> = _connectionTestStatus.asStateFlow()

    private val _isTestingConnection = MutableStateFlow(false)
    val isTestingConnection: StateFlow<Boolean> = _isTestingConnection.asStateFlow()

    private val _hardwareProfile = MutableStateFlow<DeviceHardwareProfile?>(null)
    val hardwareProfile: StateFlow<DeviceHardwareProfile?> = _hardwareProfile.asStateFlow()

    private val _optimisticUserMessage = MutableStateFlow<ChatMessage?>(null)
    private val _optimisticallyDeletedIds = MutableStateFlow<Set<String>>(emptySet())

    private var generationJob: Job? = null
    private var activePersistDeferred: Deferred<String>? = null
    private var lastFailedSubmission: FailedSubmission? = null

    val localPrefs: StateFlow<LocalAppPreferences> = preferencesRepository.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = LocalAppPreferences()
        )

    val connectivityStatus: StateFlow<ConnectivityStatus> =
        (connectivityObserver?.status ?: flowOf(ConnectivityStatus()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = connectivityObserver?.status?.value ?: ConnectivityStatus()
            )

    val localEngineState: StateFlow<LocalEngineState> =
        (localInferenceClient?.state ?: flowOf(LocalEngineState()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = localInferenceClient?.state?.value ?: LocalEngineState()
            )

    val localDebugInfo: StateFlow<LocalInferenceDebugInfo> =
        (localInferenceClient?.debugInfo ?: flowOf(LocalInferenceDebugInfo()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = localInferenceClient?.debugInfo?.value ?: LocalInferenceDebugInfo()
            )

    val installedLocalLlms: StateFlow<List<InstalledLocalModelInfo>> =
        (modelDownloadManager?.installedLlms ?: flowOf(emptyList()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = modelDownloadManager?.installedLlms?.value ?: emptyList()
            )

    val installedVoicePacks: StateFlow<List<InstalledVoicePackInfo>> =
        (modelDownloadManager?.installedVoicePacks ?: flowOf(emptyList()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = modelDownloadManager?.installedVoicePacks?.value ?: emptyList()
            )

    val downloadsState: StateFlow<Map<String, DownloadTaskState>> =
        (modelDownloadManager?.downloads ?: flowOf(emptyMap()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = modelDownloadManager?.downloads?.value ?: emptyMap()
            )

    val customLocalModels: StateFlow<List<LocalLlmModelSpec>> =
        (modelDownloadManager?.customModels ?: flowOf(emptyList()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = modelDownloadManager?.customModels?.value ?: emptyList()
            )

    val memoryNotes: StateFlow<List<MemoryNote>> =
        (hybridStore?.observeMemoryNotes(currentUserId) ?: flowOf(emptyList()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = emptyList()
            )

    val pendingSyncCount: StateFlow<Int> =
        (hybridStore?.observePendingSyncCount(currentUserId) ?: flowOf(0))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = 0
            )

    val scheduledTasks: StateFlow<List<ScheduledTaskEntity>> =
        (taskSchedulerEngine?.scheduledTasks ?: flowOf(emptyList()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = emptyList()
            )

    val socialPostTasks: StateFlow<List<SocialPostTaskEntity>> =
        (socialMediaAutomationManager?.socialTasks ?: flowOf(emptyList()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = emptyList()
            )

    val taskExecutionLogs: StateFlow<List<TaskExecutionLogEntity>> =
        (taskSchedulerEngine?.executionLogs ?: flowOf(emptyList()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = emptyList()
            )

    val activeEngineStatus: StateFlow<ActiveEngineStatus> = combine(
        localPrefs,
        connectivityStatus,
        localEngineState,
        installedLocalLlms
    ) { prefs, net, localState, installed ->
        val mode = AiEngineMode.fromName(prefs.engineMode)
        val useOffline = when (mode) {
            AiEngineMode.ONLINE_ONLY -> false
            AiEngineMode.OFFLINE_ONLY -> true
            AiEngineMode.AUTO -> !net.isOnline
        }
        val verifiedInstalled = installed.filter { it.isVerifiedAndSelectable }
        val selectedInstalled = verifiedInstalled.firstOrNull { it.spec.id == prefs.selectedLocalModelId }
            ?: verifiedInstalled.firstOrNull()
        val anyUnverifiedOrIncompatible = installed.firstOrNull { it.spec.id == prefs.selectedLocalModelId }
            ?: installed.firstOrNull()
        val hasLocalModel = installed.isNotEmpty()
        val hasVerifiedModel = selectedInstalled != null
        val onlineOpt = AiModelOption.fromId(prefs.preferredModel)

        val isLoadingLocal = useOffline && localState.lifecycle == LocalEngineLifecycle.LOADING
        val isUnavailable = when {
            mode == AiEngineMode.ONLINE_ONLY && !net.isOnline -> true
            useOffline && !hasVerifiedModel -> true
            useOffline && localState.lifecycle == LocalEngineLifecycle.ERROR -> true
            else -> false
        }

        val stateLabel = when {
            isLoadingLocal -> "Loading Model"
            isUnavailable -> "Model Unavailable"
            useOffline -> "Offline AI"
            else -> "Online AI"
        }

        val badge = when {
            isLoadingLocal -> "Loading Model • ${selectedInstalled?.spec?.name ?: localState.loadedModelName ?: "Local LLM"}"
            isUnavailable && mode == AiEngineMode.ONLINE_ONLY && !net.isOnline -> "Model Unavailable • No Internet"
            isUnavailable && useOffline && anyUnverifiedOrIncompatible != null ->
                "Model Unavailable • ${anyUnverifiedOrIncompatible.verificationStatus.label}"
            isUnavailable && useOffline -> "Model Unavailable • No Verified LLM"
            useOffline && selectedInstalled != null -> "Offline AI • ${selectedInstalled.spec.name}"
            else -> "Online AI • ${onlineOpt.displayName}"
        }

        val detail = when {
            isLoadingLocal ->
                "Loading ${selectedInstalled?.spec?.name ?: localState.loadedModelName ?: "offline model"} into memory…"
            mode == AiEngineMode.OFFLINE_ONLY && selectedInstalled == null ->
                anyUnverifiedOrIncompatible?.let {
                    "Offline Mode blocked: ${it.spec.name} is ${it.verificationStatus.label}. ${it.verificationDetail ?: it.incompatibilityReason ?: "Run Test Model in Model Manager."}"
                } ?: "Offline Mode selected, but no verified .litertlm model is ready. Open Model Manager to download & test one."
            mode == AiEngineMode.OFFLINE_ONLY && localState.lifecycle == LocalEngineLifecycle.ERROR ->
                "Offline model error: ${localState.errorMessage ?: localState.statusMessage}"
            mode == AiEngineMode.OFFLINE_ONLY ->
                "100% on-device (${selectedInstalled?.spec?.name}) • ${localState.statusMessage}"
            mode == AiEngineMode.AUTO && !net.isOnline ->
                if (selectedInstalled != null) {
                    "Internet offline — Offline AI ready (${selectedInstalled.spec.name})"
                } else {
                    anyUnverifiedOrIncompatible?.let {
                        "Internet offline and ${it.spec.name} cannot run (${it.verificationStatus.label}: ${it.verificationDetail ?: it.incompatibilityReason.orEmpty()})."
                    } ?: "Model Unavailable offline — open Model Manager to download & verify an offline model."
                }
            mode == AiEngineMode.ONLINE_ONLY && !net.isOnline ->
                "Model Unavailable: Online-Only mode requires an active internet connection."
            else ->
                "${net.label} • ${onlineOpt.displayName}" + if (prefs.googleSearchGrounding) " + Search" else ""
        }

        ActiveEngineStatus(
            mode = mode,
            isOnline = net.isOnline,
            isUsingOffline = useOffline,
            isLoadingModel = isLoadingLocal,
            isModelUnavailable = isUnavailable,
            hasInstalledLocalModel = hasLocalModel,
            hasVerifiedLocalModel = hasVerifiedModel,
            engineStateLabel = stateLabel,
            badgeLabel = badge,
            statusDetail = detail
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = ActiveEngineStatus()
    )

    val userProfile: StateFlow<UserProfile?> = chatRepository.observeUserProfile(currentUserId)
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            safeLogW(TAG, "Error observing user profile", firestoreError ?: error)
            emit(null)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = null
        )

    val conversationsState: StateFlow<UiState<List<Conversation>>> =
        chatRepository.observeConversations(currentUserId)
            .map<List<Conversation>, UiState<List<Conversation>>> { list ->
                val sorted = list.sortedWith(
                    compareByDescending<Conversation> { it.pinned }
                        .thenByDescending { it.updatedAt?.seconds ?: 0L }
                )
                UiState.Success(sorted)
            }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                safeLogW(TAG, "Error observing conversations", rootError)
                emit(UiState.Error(GeminiAiService.formatErrorMessage(rootError)))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = UiState.Loading
            )

    val filteredConversations: StateFlow<List<Conversation>> = combine(
        conversationsState,
        _searchQuery,
        _selectedFolderFilter,
        _messageMatchedConversationIds
    ) { state, query, folder, msgMatches ->
        val items = (state as? UiState.Success)?.data ?: emptyList()
        items.filter { conv ->
            val matchesFolder = when (folder) {
                "All" -> true
                "Pinned" -> conv.pinned
                "Local Only" -> conv.isLocalOnly
                else -> conv.folder.equals(folder, ignoreCase = true)
            }
            val q = query.trim()
            val matchesQuery = q.isEmpty() ||
                conv.title.contains(q, ignoreCase = true) ||
                conv.lastMessagePreview.contains(q, ignoreCase = true) ||
                conv.id in msgMatches
            matchesFolder && matchesQuery
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = emptyList()
    )

    private val firestoreMessagesState: StateFlow<UiState<List<ChatMessage>>> =
        _selectedConversationId
            .flatMapLatest { convId ->
                if (convId.isNullOrBlank()) {
                    flowOf(UiState.Success(emptyList()))
                } else {
                    chatRepository.observeMessages(currentUserId, convId)
                        .map<List<ChatMessage>, UiState<List<ChatMessage>>> { UiState.Success(it) }
                        .catch { error ->
                            val firestoreError = generateSequence(error) { it.cause }
                                .filterIsInstance<FirebaseFirestoreException>()
                                .firstOrNull()
                            if (firestoreError == null && error is CancellationException) throw error
                            val rootError = firestoreError ?: error
                            safeLogW(TAG, "Error observing messages", rootError)
                            emit(UiState.Error(GeminiAiService.formatErrorMessage(rootError)))
                        }
                }
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = UiState.Success(emptyList())
            )

    val messagesState: StateFlow<UiState<List<ChatMessage>>> = combine(
        firestoreMessagesState,
        _optimisticUserMessage,
        _optimisticallyDeletedIds
    ) { baseState, pendingUser, deletedIds ->
        when (baseState) {
            is UiState.Success -> {
                val filtered = if (deletedIds.isEmpty()) {
                    baseState.data
                } else {
                    baseState.data.filterNot { it.id in deletedIds }
                }
                if (pendingUser == null) {
                    UiState.Success(filtered)
                } else {
                    val lastMsg = filtered.lastOrNull()
                    val alreadyPersisted = lastMsg != null &&
                        lastMsg.role == "user" &&
                        lastMsg.content == pendingUser.content
                    if (alreadyPersisted) {
                        UiState.Success(filtered)
                    } else {
                        UiState.Success(filtered + pendingUser)
                    }
                }
            }
            else -> baseState
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = UiState.Success(emptyList())
    )

    init {
        if (hardwareProfileProvider != null) {
            viewModelScope.launch(Dispatchers.IO) {
                _hardwareProfile.value = runCatching { hardwareProfileProvider.invoke() }.getOrNull()
            }
        }
        viewModelScope.launch {
            chatRepository.ensureUserProfile(
                userId = currentUserId,
                displayName = userDisplayName,
                email = userEmail,
                defaults = localPrefs.value
            )
        }
        viewModelScope.launch {
            userProfile.collect { profile ->
                if (profile != null) {
                    preferencesRepository.updatePreferences(
                        darkMode = profile.darkMode,
                        preferredLanguage = profile.preferredLanguage,
                        preferredModel = profile.preferredModel,
                        autoSpeakResponses = profile.autoSpeakResponses,
                        streamResponses = profile.streamResponses,
                        speechRate = profile.speechRate
                    )
                }
            }
        }
        viewModelScope.launch {
            messagesState.collect { state ->
                if (state is UiState.Success) {
                    val lastLang = state.data
                        .lastOrNull { it.languageCode.isNotBlank() && it.languageCode != "auto" }
                        ?.languageCode
                    if (lastLang != null) {
                        _activeConversationLanguage.value = lastLang
                    } else if (_selectedConversationId.value == null) {
                        _activeConversationLanguage.value = localPrefs.value.preferredLanguage
                    }
                }
            }
        }
        // Sync wifiOnly preference to ModelDownloadManager
        if (modelDownloadManager != null) {
            viewModelScope.launch {
                localPrefs.map { it.wifiOnlyDownloads }
                    .distinctUntilChanged()
                    .collect { wifiOnly ->
                        modelDownloadManager.setWifiOnly(wifiOnly)
                    }
            }
        }
        // Automatically flush queued cloud sync operations whenever network comes back online
        if (hybridStore != null && connectivityObserver != null) {
            viewModelScope.launch {
                connectivityObserver.status
                    .map { it.isOnline }
                    .distinctUntilChanged()
                    .collect { online ->
                        if (online && localPrefs.value.cloudSyncEnabled) {
                            hybridStore.flushPendingSync(currentUserId)
                        }
                    }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        if (ownsEngineLifecycle) {
            connectivityObserver?.release()
            localInferenceClient?.shutdown()
        }
    }

    fun onMemoryPressureTrim() {
        viewModelScope.launch {
            if (localInferenceClient?.state?.value?.isLoaded == true) {
                localInferenceClient.unloadModel()
            }
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
        val store = hybridStore ?: return
        val q = query.trim()
        if (q.isEmpty()) {
            _messageMatchedConversationIds.value = emptySet()
            return
        }
        viewModelScope.launch {
            _messageMatchedConversationIds.value = store.searchMatchingConversationIds(currentUserId, q)
        }
    }

    fun setFolderFilter(folder: String) {
        _selectedFolderFilter.value = folder
    }

    fun startNewChat() {
        stopGeneration(savePartial = false)
        _selectedConversationId.value = null
        _editingMessage.value = null
        _aiError.value = null
        _streamingText.value = ""
        _pendingDeviceAction.value = null
        _pendingScheduledTask.value = null
        _optimisticUserMessage.value = null
        _optimisticallyDeletedIds.value = emptySet()
        _activeConversationLanguage.value = localPrefs.value.preferredLanguage
        lastFailedSubmission = null
    }

    fun selectConversation(conversationId: String) {
        if (_selectedConversationId.value == conversationId) return
        stopGeneration(savePartial = false)
        _selectedConversationId.value = conversationId
        _editingMessage.value = null
        _aiError.value = null
        _streamingText.value = ""
        _pendingDeviceAction.value = null
        _pendingScheduledTask.value = null
        _optimisticUserMessage.value = null
        _optimisticallyDeletedIds.value = emptySet()
        _activeConversationLanguage.value = localPrefs.value.preferredLanguage
        lastFailedSubmission = null
    }

    fun addImageAttachment(context: Context, uri: Uri, fallbackName: String = "photo.jpg") {
        if (_pendingAttachments.value.size >= 5) {
            _snackbarMessage.value = "Maximum 5 attachments per message."
            return
        }
        viewModelScope.launch {
            _isProcessingAttachment.value = true
            val result = AttachmentProcessor.processImageUri(context, uri, fallbackName)
            _isProcessingAttachment.value = false
            result.onSuccess { attachment ->
                _pendingAttachments.value = _pendingAttachments.value + attachment
            }.onFailure { err ->
                _snackbarMessage.value = err.localizedMessage ?: "Failed to attach image."
            }
        }
    }

    fun addDocumentAttachment(context: Context, uri: Uri) {
        if (_pendingAttachments.value.size >= 5) {
            _snackbarMessage.value = "Maximum 5 attachments per message."
            return
        }
        viewModelScope.launch {
            _isProcessingAttachment.value = true
            val result = AttachmentProcessor.processDocumentUri(context, uri)
            _isProcessingAttachment.value = false
            result.onSuccess { attachment ->
                _pendingAttachments.value = _pendingAttachments.value + attachment
            }.onFailure { err ->
                _snackbarMessage.value = err.localizedMessage ?: "Failed to process document."
            }
        }
    }

    fun removeAttachment(attachmentId: String) {
        _pendingAttachments.value = _pendingAttachments.value.filterNot { it.id == attachmentId }
    }

    fun beginEditMessage(message: ChatMessage) {
        _editingMessage.value = message
    }

    fun cancelEditMessage() {
        _editingMessage.value = null
    }

    private fun resolveBestInstalledLocalModel(prefs: LocalAppPreferences): InstalledLocalModelInfo? {
        val installed = modelDownloadManager?.installedLlms?.value ?: installedLocalLlms.value
        val verified = installed.filter { it.isVerifiedAndSelectable }
        return verified.firstOrNull { it.spec.id == prefs.selectedLocalModelId } ?: verified.firstOrNull()
    }

    private fun resolveOfflineModelSpecAndPath(prefs: LocalAppPreferences): Pair<LocalLlmModelSpec, String>? {
        val info = resolveBestInstalledLocalModel(prefs)
        if (info != null) {
            return info.spec to info.file.absolutePath
        }
        val explicitPath = modelDownloadManager?.getInstalledLlmPath(prefs.selectedLocalModelId)
        val spec = LocalModelCatalog.findLlmById(prefs.selectedLocalModelId, customLocalModels.value)
        if (explicitPath != null && spec != null) {
            return spec to explicitPath
        }
        return null
    }

    private suspend fun executeHybridGeneration(
        context: Context?,
        prefs: LocalAppPreferences,
        historyForAi: List<ChatMessage>,
        prompt: String,
        attachments: List<PendingAttachment>,
        detectedTurnLanguage: DetectedLanguage,
        isVoiceMode: Boolean,
        noteStrings: List<String>,
        accumulated: StringBuilder,
        onStreamingDelta: ((delta: String, detectedLanguage: DetectedLanguage) -> Unit)?
    ): Pair<String, Boolean> {
        val mode = AiEngineMode.fromName(prefs.engineMode)
        val onlineNow = connectivityObserver?.refresh()?.isOnline ?: connectivityStatus.value.isOnline
        val taskContextLines = AiTaskBrain.formatTaskMemoryContext(
            scheduledTasks = scheduledTasks.value,
            executionLogs = taskExecutionLogs.value
        )

        val shouldTryOnline = when (mode) {
            AiEngineMode.ONLINE_ONLY -> {
                if (!onlineNow) {
                    throw IllegalStateException(
                        "Internet is unavailable in Online Mode (Online-Only selected). Switch to Auto or Offline Mode in the top bar or Settings."
                    )
                }
                true
            }
            AiEngineMode.OFFLINE_ONLY -> false
            AiEngineMode.AUTO -> onlineNow
        }

        var isAppCheckFallback = false
        val hasImageAttachment = attachments.any { it.kind == AttachmentKind.IMAGE }
        if (shouldTryOnline) {
            val requestedOption = AiModelOption.fromId(prefs.preferredModel)
            val initialLabel = requestedOption.displayName +
                if (prefs.googleSearchGrounding) " + Search" else ""
            var actualOnlineLabel = initialLabel
            _activeGeneratingEngineLabel.value = initialLabel
            try {
                geminiAiService.streamResponse(
                    modelId = prefs.preferredModel,
                    languageCode = prefs.preferredLanguage,
                    historyMessages = historyForAi,
                    userPrompt = prompt,
                    attachments = attachments,
                    streamEnabled = prefs.streamResponses,
                    detectedLanguage = detectedTurnLanguage,
                    isVoiceMode = isVoiceMode,
                    customInstructions = prefs.customInstructions,
                    memoryNotes = noteStrings,
                    enableGoogleSearch = prefs.googleSearchGrounding,
                    recentTaskContext = taskContextLines,
                    onModelActivated = { activeModelId, switchedFromPrimary ->
                        val activeOption = AiModelOption.fromId(activeModelId)
                        actualOnlineLabel = activeOption.displayName +
                            if (prefs.googleSearchGrounding) " + Search" else ""
                        _activeGeneratingEngineLabel.value = actualOnlineLabel
                        if (switchedFromPrimary) {
                            _snackbarMessage.value =
                                "${requestedOption.displayName} unavailable — answered with ${activeOption.displayName}"
                        }
                    }
                ).collect { chunk ->
                    accumulated.append(chunk)
                    _streamingText.value = accumulated.toString()
                    onStreamingDelta?.invoke(chunk, detectedTurnLanguage)
                }
                AppCheckStatus.clearRuntimeFailure()
                return actualOnlineLabel to false
            } catch (e: Exception) {
                if (e is CancellationException && !kotlinx.coroutines.currentCoroutineContext().isActive) {
                    throw e
                }
                val isAppCheck = GeminiAiService.isAppCheckError(e)
                val isConnectivity = GeminiAiService.isConnectivityError(e)
                if (isAppCheck && accumulated.isEmpty()) {
                    AppCheckStatus.recordRuntimeAttestationFailure(
                        e.localizedMessage ?: "App Check token invalid"
                    )
                    if (mode == AiEngineMode.ONLINE_ONLY) {
                        val guidance = if (BuildConfig.DEBUG) {
                            "Firebase App Check rejected online Gemini (HTTP 403). Open Settings → Online Gemini Engine, copy the Debug Token, register it in Firebase Console → App Check → Manage debug tokens, and retry."
                        } else {
                            "Firebase App Check rejected online Gemini (HTTP 403). Ensure this release build passes reCAPTCHA Enterprise attestation and has network access."
                        }
                        throw IllegalStateException(guidance, e)
                    }
                    isAppCheckFallback = true
                    safeLogW(TAG, "App Check rejected request in AUTO mode; checking verified Offline Mode fallback.", e)
                    if (!hasImageAttachment) {
                        _snackbarMessage.value = "App Check unavailable — checking Offline Mode fallback"
                    }
                } else {
                    val offlinePair = resolveOfflineModelSpecAndPath(prefs)
                    val canConnectivityFallback = mode == AiEngineMode.AUTO &&
                        accumulated.isEmpty() &&
                        isConnectivity &&
                        localInferenceClient != null &&
                        offlinePair != null &&
                        (!hasImageAttachment || offlinePair.first.supportsVision)
                    if (!canConnectivityFallback) {
                        throw e
                    }
                    safeLogW(TAG, "Online Gemini failed with connectivity issue in AUTO mode; switching to Offline LLM.", e)
                    _snackbarMessage.value = "Connection lost — switched smoothly to Offline AI"
                }
            }
        }

        // Offline Local LLM Path (strictly real verified inference — no simulated/fake answers)
        val client = localInferenceClient
        val modelPair = resolveOfflineModelSpecAndPath(prefs)
        if (client != null && modelPair != null) {
            val (spec, path) = modelPair
            if (hasImageAttachment && !spec.supportsVision) {
                throw IllegalStateException(
                    "Vision model required: '${spec.name}' is an offline text-only model and cannot read or translate images directly. Connect to the internet for Online Vision Mode (Gemini 4 Hydrogen / Flash-Lite)."
                )
            }
            val offlineLabel = "${spec.name} (Offline)"
            _activeGeneratingEngineLabel.value = offlineLabel

            val processedPrompt = when {
                attachments.isEmpty() -> prompt
                offlineAttachmentProcessor != null -> offlineAttachmentProcessor.invoke(prompt, attachments)
                context != null -> OfflineDocumentAndVisionAnalyzer.buildOfflinePromptWithAttachments(context, prompt, attachments)
                else -> prompt
            }

            val offlineSysPrompt = LiteRtLmEngine.buildOfflineSystemInstruction(
                preferredLanguageCode = prefs.preferredLanguage,
                detectedLanguage = detectedTurnLanguage,
                customInstructions = prefs.customInstructions,
                memoryNotes = noteStrings,
                isVoiceMode = isVoiceMode,
                recentTaskContext = taskContextLines
            )

            val localStreamResult = runCatching {
                client.streamReply(
                    spec = spec,
                    modelPath = path,
                    preferGpu = prefs.preferGpuForLocalLlm,
                    systemInstruction = offlineSysPrompt,
                    historyMessages = historyForAi,
                    userPrompt = processedPrompt,
                    conversationKey = _selectedConversationId.value.orEmpty(),
                    isVoiceMode = isVoiceMode
                ).collect { chunk ->
                    accumulated.append(chunk)
                    _streamingText.value = accumulated.toString()
                    onStreamingDelta?.invoke(chunk, detectedTurnLanguage)
                }
            }
            if (localStreamResult.isSuccess && accumulated.isNotEmpty()) {
                return offlineLabel to true
            }
            localStreamResult.exceptionOrNull()?.let { throw it }
            throw IllegalStateException("Local model ${spec.name} returned an empty response. Run Test Model in Model Manager.")
        }

        val unverifiedOrIncompatible = modelDownloadManager?.getInstalledLlmInfo(prefs.selectedLocalModelId)
            ?: (modelDownloadManager?.installedLlms?.value ?: installedLocalLlms.value).firstOrNull()
        val blockDetail = unverifiedOrIncompatible?.let {
            "${it.spec.name} is ${it.verificationStatus.label}: ${it.incompatibilityReason ?: it.verificationDetail ?: "tap Test Model in Model Manager"}."
        }

        if (isAppCheckFallback) {
            throw IllegalStateException(
                when {
                    hasImageAttachment ->
                        "Image analysis requires Online Vision Mode, but Firebase App Check rejected the request. Register your debug token in Settings or verify internet/Firebase configuration."
                    blockDetail != null ->
                        "Model Unavailable: Online App Check rejected the request and offline model could not run ($blockDetail)"
                    else ->
                        "Model Unavailable: Online App Check rejected the request and no verified offline .litertlm model is ready. Open Model Manager to download & verify one, or register your debug token in Settings."
                }
            )
        }

        if (hasImageAttachment) {
            throw IllegalStateException(
                "Vision model required: image reading and multilingual image translation require a vision-capable model. Connect to the internet to use Online Vision Mode (no local vision model is installed)."
            )
        }

        if (client == null) {
            throw IllegalStateException("Model Unavailable: Local offline LLM engine is unavailable on this device.")
        }
        if (blockDetail != null) {
            throw IllegalStateException("Model Unavailable: $blockDetail")
        }
        throw IllegalStateException(
            "Model Unavailable: No verified offline .litertlm model is installed yet. Open Model Manager to download Qwen3 0.6B (~328 MB) or import and test your own .litertlm model."
        )
    }

    fun sendMessage(
        rawPrompt: String,
        isVoiceMode: Boolean = false,
        context: Context? = null,
        onStreamingDelta: ((delta: String, detectedLanguage: DetectedLanguage) -> Unit)? = null,
        onCompletedWithLanguage: ((messageId: String, text: String, detectedLanguage: DetectedLanguage) -> Unit)? = null,
        onCompletedForSpeech: ((messageId: String, text: String) -> Unit)? = null
    ) {
        val prompt = rawPrompt.trim()
        val attachments = _pendingAttachments.value
        if (prompt.isEmpty() && attachments.isEmpty()) return
        if (_isGenerating.value) return

        val prefs = localPrefs.value
        val activeModel = prefs.preferredModel
        val activeLang = prefs.preferredLanguage
        val editingTarget = _editingMessage.value
        val parsedAutonomousSteps = if (autonomousTaskExecutor != null && attachments.isEmpty() && editingTarget == null) {
            AiTaskBrain.decomposeCompoundCommand(prompt)
        } else {
            emptyList()
        }
        val parsedAutonomous = parsedAutonomousSteps.firstOrNull()
        val parsedAction = if (parsedAutonomous == null && attachments.isEmpty() && editingTarget == null) {
            DeviceActionHandler.parseDeviceActionRequest(prompt)
        } else {
            null
        }
        val parsedSchedule = if (parsedAutonomous == null && parsedAction == null && attachments.isEmpty() && editingTarget == null) {
            TaskScheduleParser.parse(prompt)
        } else {
            null
        }

        val engineMode = AiEngineMode.fromName(prefs.engineMode)
        val onlineNow = connectivityObserver?.refresh()?.isOnline ?: connectivityStatus.value.isOnline
        val willStartOffline = engineMode == AiEngineMode.OFFLINE_ONLY ||
            (engineMode == AiEngineMode.AUTO && !onlineNow)

        _aiError.value = null
        _pendingDeviceAction.value = null
        _pendingScheduledTask.value = null
        _pendingAttachments.value = emptyList()
        _editingMessage.value = null
        lastFailedSubmission = FailedSubmission(
            prompt = prompt,
            attachments = attachments,
            onCompletedForSpeech = onCompletedForSpeech
        )

        generationJob = viewModelScope.launch {
            _isGenerating.value = true
            _streamingText.value = ""
            _activeGeneratingEngineLabel.value = ""
            val existingConvId = _selectedConversationId.value
            val currentMessages = (firestoreMessagesState.value as? UiState.Success)?.data ?: emptyList()

            val historyForAi: List<ChatMessage>
            val persistDeferred: Deferred<String>
            val historySliceForLang = if (editingTarget != null && !existingConvId.isNullOrBlank()) {
                val editIndex = currentMessages.indexOfFirst { it.id == editingTarget.id }
                if (editIndex > 0) currentMessages.subList(0, editIndex) else emptyList()
            } else {
                currentMessages
            }
            val detectedTurnLanguage = LanguageDetector.resolveConversationLanguage(
                userPrompt = prompt,
                preferredLanguageCode = activeLang,
                historyMessages = historySliceForLang,
                previousActiveLanguage = _activeConversationLanguage.value
            )
            val turnLanguageCode = detectedTurnLanguage.code
            _activeConversationLanguage.value = turnLanguageCode

            if (editingTarget != null && !existingConvId.isNullOrBlank()) {
                val editIndex = currentMessages.indexOfFirst { it.id == editingTarget.id }
                historyForAi = historySliceForLang
                val trailingIds = if (editIndex >= 0 && editIndex + 1 < currentMessages.size) {
                    currentMessages.subList(editIndex + 1, currentMessages.size).map { it.id }
                } else emptyList()
                _optimisticallyDeletedIds.value = trailingIds.toSet()

                persistDeferred = viewModelScope.async {
                    withContext(NonCancellable) {
                        chatRepository.updateMessageContent(
                            userId = currentUserId,
                            conversationId = existingConvId,
                            messageId = editingTarget.id,
                            content = prompt,
                            languageCode = turnLanguageCode,
                            edited = true
                        ).getOrThrow()
                        if (trailingIds.isNotEmpty()) {
                            chatRepository.deleteMessagesByIds(currentUserId, existingConvId, trailingIds)
                                .getOrThrow()
                        }
                        existingConvId
                    }
                }
            } else {
                historyForAi = currentMessages
                val displayPrompt = prompt.ifBlank {
                    "Analyze attached: ${attachments.joinToString(", ") { it.displayName }}"
                }
                val attachmentNames = attachments.map { it.displayName }
                val attachmentTypes = attachments.map { it.kind.typeLabel }

                _optimisticUserMessage.value = ChatMessage(
                    id = "optimistic-${System.nanoTime()}",
                    userId = currentUserId,
                    conversationId = existingConvId.orEmpty(),
                    role = "user",
                    content = displayPrompt,
                    attachmentNames = attachmentNames,
                    attachmentTypes = attachmentTypes,
                    languageCode = turnLanguageCode
                )

                persistDeferred = viewModelScope.async {
                    withContext(NonCancellable) {
                        if (existingConvId.isNullOrBlank()) {
                            val initialTitle = prompt.ifBlank {
                                attachments.firstOrNull()?.displayName ?: "New Chat"
                            }.take(50)
                            val newConvId = if (hybridStore != null) {
                                hybridStore.createHybridConversationAndFirstMessage(
                                    userId = currentUserId,
                                    title = initialTitle,
                                    folder = "General",
                                    modelName = if (willStartOffline) {
                                        resolveOfflineModelSpecAndPath(prefs)?.first?.id ?: activeModel
                                    } else activeModel,
                                    role = "user",
                                    content = displayPrompt,
                                    attachmentNames = attachmentNames,
                                    attachmentTypes = attachmentTypes,
                                    languageCode = turnLanguageCode,
                                    isLocalOnly = willStartOffline || !prefs.cloudSyncEnabled
                                ).getOrThrow()
                            } else {
                                chatRepository.createConversationAndFirstMessage(
                                    userId = currentUserId,
                                    title = initialTitle,
                                    folder = "General",
                                    modelName = activeModel,
                                    role = "user",
                                    content = displayPrompt,
                                    attachmentNames = attachmentNames,
                                    attachmentTypes = attachmentTypes,
                                    languageCode = turnLanguageCode
                                ).getOrThrow()
                            }
                            _selectedConversationId.value = newConvId
                            newConvId
                        } else {
                            chatRepository.addMessage(
                                userId = currentUserId,
                                conversationId = existingConvId,
                                role = "user",
                                content = displayPrompt,
                                attachmentNames = attachmentNames,
                                attachmentTypes = attachmentTypes,
                                languageCode = turnLanguageCode
                            ).getOrThrow()
                            chatRepository.updateConversationMeta(
                                userId = currentUserId,
                                conversationId = existingConvId,
                                modelName = activeModel,
                                lastMessagePreview = displayPrompt.take(280),
                                messageCount = (currentMessages.size + 1).toLong()
                            )
                            existingConvId
                        }
                    }
                }
            }

            activePersistDeferred = persistDeferred

            try {
                if (parsedAutonomousSteps.isNotEmpty() && autonomousTaskExecutor != null) {
                    val convIdNonNull = persistDeferred.await()
                    lastFailedSubmission = null
                    _optimisticUserMessage.value = null
                    _optimisticallyDeletedIds.value = emptySet()

                    val execResults = withContext(Dispatchers.IO) {
                        parsedAutonomousSteps.map { stepTask ->
                            autonomousTaskExecutor.executeParsedTask(
                                parsed = stepTask,
                                allowPermissionPrompt = true
                            )
                        }
                    }
                    val firstPermNeeded = execResults.firstOrNull {
                        it.status == AutonomousExecutionStatus.NEEDS_PERMISSION && it.requiresContactsPermission
                    }
                    val primaryResult = execResults.last()
                    val combinedMessage = if (execResults.size == 1) {
                        primaryResult.userMessage
                    } else {
                        execResults.mapIndexed { idx, res ->
                            "${idx + 1}. ${res.userMessage}"
                        }.joinToString("\n\n")
                    }

                    if (firstPermNeeded != null && parsedAutonomousSteps.size == 1) {
                        queuedPermissionTask = parsedAutonomousSteps.first()
                        queuedPermissionConvId = convIdNonNull
                        queuedPermissionLang = detectedTurnLanguage
                        queuedPermissionOnCompletedWithLanguage = onCompletedWithLanguage
                        queuedPermissionOnCompletedForSpeech = onCompletedForSpeech
                        _pendingRuntimePermission.value = PendingPermissionRequest(
                            permission = android.Manifest.permission.READ_CONTACTS,
                            originalPrompt = prompt,
                            reason = firstPermNeeded.userMessage
                        )
                    } else {
                        val savedMsgId = if (hybridStore != null) {
                            hybridStore.addHybridMessage(
                                userId = currentUserId,
                                conversationId = convIdNonNull,
                                role = "model",
                                content = combinedMessage,
                                languageCode = turnLanguageCode,
                                engineUsed = "MY AI Autonomous Executor",
                                isOfflineGenerated = true
                            ).getOrThrow()
                        } else {
                            chatRepository.addMessage(
                                userId = currentUserId,
                                conversationId = convIdNonNull,
                                role = "model",
                                content = combinedMessage,
                                languageCode = turnLanguageCode
                            ).getOrThrow()
                        }

                        viewModelScope.launch {
                            chatRepository.updateConversationMeta(
                                userId = currentUserId,
                                conversationId = convIdNonNull,
                                modelName = activeModel,
                                lastMessagePreview = combinedMessage.replace("\n", " ").take(280),
                                messageCount = (historyForAi.size + 2).toLong()
                            )
                        }

                        val needsAccResult = execResults.firstOrNull {
                            it.requiresAccessibility && it.fallbackDeviceAction != null
                        }
                        if (needsAccResult != null) {
                            _pendingDeviceAction.value = deviceActionResolver?.invoke(needsAccResult.fallbackDeviceAction!!)
                        }
                        onCompletedWithLanguage?.invoke(savedMsgId, combinedMessage, detectedTurnLanguage)
                        onCompletedForSpeech?.invoke(savedMsgId, combinedMessage)
                    }
                } else if (parsedAction != null) {
                    val proposal = deviceActionResolver?.invoke(parsedAction)
                        ?: DeviceActionProposal(
                            action = parsedAction,
                            title = "Confirm Device Action",
                            description = "Confirm to launch this Android Intent action.",
                            isAvailable = true
                        )

                    val convIdNonNull = persistDeferred.await()
                    lastFailedSubmission = null
                    _optimisticUserMessage.value = null
                    _optimisticallyDeletedIds.value = emptySet()

                    val assistantReply = DeviceActionHandler.formatProposalReply(proposal, turnLanguageCode)

                    val savedMsgId = if (hybridStore != null) {
                        hybridStore.addHybridMessage(
                            userId = currentUserId,
                            conversationId = convIdNonNull,
                            role = "model",
                            content = assistantReply,
                            languageCode = turnLanguageCode,
                            engineUsed = "On-Device Action Control",
                            isOfflineGenerated = true
                        ).getOrThrow()
                    } else {
                        chatRepository.addMessage(
                            userId = currentUserId,
                            conversationId = convIdNonNull,
                            role = "model",
                            content = assistantReply,
                            languageCode = turnLanguageCode
                        ).getOrThrow()
                    }

                    viewModelScope.launch {
                        chatRepository.updateConversationMeta(
                            userId = currentUserId,
                            conversationId = convIdNonNull,
                            modelName = activeModel,
                            lastMessagePreview = assistantReply.replace("\n", " ").take(280),
                            messageCount = (historyForAi.size + 2).toLong()
                        )
                    }

                    if (proposal.isAvailable || proposal.requiresAccessibility) {
                        _pendingDeviceAction.value = proposal
                    }
                    onCompletedWithLanguage?.invoke(savedMsgId, assistantReply, detectedTurnLanguage)
                    onCompletedForSpeech?.invoke(savedMsgId, assistantReply)
                } else if (parsedSchedule != null) {
                    val resolvedApp = if (parsedSchedule.actionType == ScheduledActionType.OPEN_APP) {
                        scheduledAppResolver?.invoke(parsedSchedule.targetQuery)
                            ?: context?.let { com.example.actions.AppCatalogResolver.resolveApp(it, parsedSchedule.targetQuery) }
                    } else null
                    val available = resolvedApp == null || resolvedApp.installState == AppInstallState.INSTALLED

                    val convIdNonNull = persistDeferred.await()
                    lastFailedSubmission = null
                    _optimisticUserMessage.value = null
                    _optimisticallyDeletedIds.value = emptySet()

                    val assistantReply = TaskScheduleParser.formatProposalReply(
                        parsed = parsedSchedule,
                        resolvedApp = resolvedApp,
                        languageCode = turnLanguageCode
                    )

                    val savedMsgId = if (hybridStore != null) {
                        hybridStore.addHybridMessage(
                            userId = currentUserId,
                            conversationId = convIdNonNull,
                            role = "model",
                            content = assistantReply,
                            languageCode = turnLanguageCode,
                            engineUsed = "MY AI Task Scheduler",
                            isOfflineGenerated = true
                        ).getOrThrow()
                    } else {
                        chatRepository.addMessage(
                            userId = currentUserId,
                            conversationId = convIdNonNull,
                            role = "model",
                            content = assistantReply,
                            languageCode = turnLanguageCode
                        ).getOrThrow()
                    }

                    viewModelScope.launch {
                        chatRepository.updateConversationMeta(
                            userId = currentUserId,
                            conversationId = convIdNonNull,
                            modelName = activeModel,
                            lastMessagePreview = assistantReply.replace("\n", " ").take(280),
                            messageCount = (historyForAi.size + 2).toLong()
                        )
                    }

                    if (available && taskSchedulerEngine != null) {
                        _pendingScheduledTask.value = ScheduledTaskProposal(
                            parsed = parsedSchedule,
                            resolvedApp = resolvedApp,
                            isAvailable = true
                        )
                    }
                    onCompletedWithLanguage?.invoke(savedMsgId, assistantReply, detectedTurnLanguage)
                    onCompletedForSpeech?.invoke(savedMsgId, assistantReply)
                } else {
                    val noteStrings = memoryNotes.value.map { "[${it.category}] ${it.content}" }
                    val accumulated = StringBuilder()

                    val (engineUsedLabel, usedOfflineEngine) = executeHybridGeneration(
                        context = context,
                        prefs = prefs,
                        historyForAi = historyForAi,
                        prompt = prompt,
                        attachments = attachments,
                        detectedTurnLanguage = detectedTurnLanguage,
                        isVoiceMode = isVoiceMode,
                        noteStrings = noteStrings,
                        accumulated = accumulated,
                        onStreamingDelta = onStreamingDelta
                    )

                    val convIdNonNull = persistDeferred.await()
                    lastFailedSubmission = null
                    _optimisticUserMessage.value = null
                    _optimisticallyDeletedIds.value = emptySet()

                    val finalResponse = accumulated.toString().trim()
                    if (finalResponse.isNotBlank()) {
                        val savedMsgId = if (hybridStore != null) {
                            hybridStore.addHybridMessage(
                                userId = currentUserId,
                                conversationId = convIdNonNull,
                                role = "model",
                                content = finalResponse,
                                languageCode = turnLanguageCode,
                                engineUsed = engineUsedLabel,
                                isOfflineGenerated = usedOfflineEngine
                            ).getOrThrow()
                        } else {
                            chatRepository.addMessage(
                                userId = currentUserId,
                                conversationId = convIdNonNull,
                                role = "model",
                                content = finalResponse,
                                languageCode = turnLanguageCode
                            ).getOrThrow()
                        }

                        viewModelScope.launch {
                            chatRepository.updateConversationMeta(
                                userId = currentUserId,
                                conversationId = convIdNonNull,
                                modelName = if (usedOfflineEngine) engineUsedLabel else activeModel,
                                lastMessagePreview = finalResponse.replace("\n", " ").take(280),
                                messageCount = (historyForAi.size + 2).toLong()
                            )
                        }
                        if (existingConvId.isNullOrBlank() && prompt.isNotBlank() && !usedOfflineEngine) {
                            viewModelScope.launch {
                                val smartTitle = geminiAiService.generateConversationTitle(prompt)
                                chatRepository.updateConversationMeta(
                                    userId = currentUserId,
                                    conversationId = convIdNonNull,
                                    title = smartTitle
                                )
                            }
                        }
                        onCompletedWithLanguage?.invoke(savedMsgId, finalResponse, detectedTurnLanguage)
                        onCompletedForSpeech?.invoke(savedMsgId, finalResponse)
                    } else {
                        _aiError.value = "MY AI returned an empty response. Please tap Retry to try again."
                    }
                }
            } catch (e: TimeoutCancellationException) {
                safeLogE(TAG, "AI generation timed out", e)
                val persisted = runCatching { persistDeferred.await() }.isSuccess
                if (persisted) lastFailedSubmission = null
                _optimisticUserMessage.value = null
                _optimisticallyDeletedIds.value = emptySet()
                _aiError.value = GeminiAiService.formatErrorMessage(e)
            } catch (e: CancellationException) {
                if (!coroutineContext.isActive) {
                    throw e
                }
                safeLogE(TAG, "Unexpected internal cancellation during AI generation", e)
                val persisted = runCatching { persistDeferred.await() }.isSuccess
                if (persisted) lastFailedSubmission = null
                _optimisticUserMessage.value = null
                _optimisticallyDeletedIds.value = emptySet()
                _aiError.value = GeminiAiService.formatErrorMessage(e)
            } catch (e: Exception) {
                safeLogE(TAG, "AI generation failed", e)
                val persisted = runCatching { persistDeferred.await() }.isSuccess
                if (persisted) lastFailedSubmission = null
                _optimisticUserMessage.value = null
                _optimisticallyDeletedIds.value = emptySet()
                _aiError.value = GeminiAiService.formatErrorMessage(e)
            } finally {
                _streamingText.value = ""
                _isGenerating.value = false
                _activeGeneratingEngineLabel.value = ""
                if (activePersistDeferred == persistDeferred) {
                    activePersistDeferred = null
                }
            }
        }
    }

    fun confirmPendingDeviceAction() {
        val proposal = _pendingDeviceAction.value ?: return
        if (!proposal.isAvailable) return
        _pendingDeviceAction.value = null
        val executor = deviceActionExecutor
        if (executor == null) {
            _snackbarMessage.value = "Device actions are only available on Android devices."
            return
        }
        executor(proposal.action)
            .onSuccess { message ->
                if (proposal.action is DeviceAction.ReadScreenContent) {
                    val convId = _selectedConversationId.value
                    if (!convId.isNullOrBlank()) {
                        viewModelScope.launch {
                            chatRepository.addMessage(
                                userId = currentUserId,
                                conversationId = convId,
                                role = "model",
                                content = message,
                                languageCode = localPrefs.value.preferredLanguage
                            )
                            chatRepository.updateConversationMeta(
                                userId = currentUserId,
                                conversationId = convId,
                                lastMessagePreview = message.replace("\n", " ").take(280)
                            )
                        }
                    }
                    _snackbarMessage.value = "Active screen text read into chat."
                } else {
                    _snackbarMessage.value = message
                }
            }
            .onFailure { err ->
                _snackbarMessage.value = err.localizedMessage ?: "Unable to run Android device action."
            }
    }

    fun proposeDeviceAction(action: DeviceAction) {
        val proposal = deviceActionResolver?.invoke(action)
            ?: DeviceActionProposal(
                action = action,
                title = "Confirm Device Action",
                description = "Confirm to launch this Android action.",
                isAvailable = true
            )
        _pendingDeviceAction.value = proposal
    }

    fun dismissPendingDeviceAction() {
        _pendingDeviceAction.value = null
    }

    fun confirmPendingScheduledTask() {
        val proposal = _pendingScheduledTask.value ?: return
        _pendingScheduledTask.value = null
        val engine = taskSchedulerEngine ?: run {
            _snackbarMessage.value = "Task scheduler unavailable."
            return
        }
        viewModelScope.launch {
            val saved = engine.scheduleParsedTask(proposal.parsed)
            _snackbarMessage.value = "Scheduled: ${saved.title}"
        }
    }

    fun dismissPendingScheduledTask() {
        _pendingScheduledTask.value = null
    }

    fun resumePendingRuntimePermission(granted: Boolean) {
        _pendingRuntimePermission.value = null
        val task = queuedPermissionTask ?: return
        val convId = queuedPermissionConvId
        val lang = queuedPermissionLang
        val onDoneWithLang = queuedPermissionOnCompletedWithLanguage
        val onDoneSpeech = queuedPermissionOnCompletedForSpeech
        queuedPermissionTask = null
        queuedPermissionConvId = null
        queuedPermissionLang = null
        queuedPermissionOnCompletedWithLanguage = null
        queuedPermissionOnCompletedForSpeech = null

        val executor = autonomousTaskExecutor ?: return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                executor.executeParsedTask(
                    parsed = task,
                    allowPermissionPrompt = false
                )
            }
            if (!convId.isNullOrBlank()) {
                val resolvedLang = lang ?: LanguageDetector.fromCodeOrDefault(_activeConversationLanguage.value)
                val langCode = resolvedLang.code
                val savedMsgId = if (hybridStore != null) {
                    hybridStore.addHybridMessage(
                        userId = currentUserId,
                        conversationId = convId,
                        role = "model",
                        content = res.userMessage,
                        languageCode = langCode,
                        engineUsed = "MY AI Autonomous Executor",
                        isOfflineGenerated = true
                    ).getOrElse { "" }
                } else {
                    chatRepository.addMessage(
                        userId = currentUserId,
                        conversationId = convId,
                        role = "model",
                        content = res.userMessage,
                        languageCode = langCode
                    ).getOrElse { "" }
                }
                chatRepository.updateConversationMeta(
                    userId = currentUserId,
                    conversationId = convId,
                    lastMessagePreview = res.userMessage.replace("\n", " ").take(280)
                )
                onDoneWithLang?.invoke(savedMsgId, res.userMessage, resolvedLang)
                onDoneSpeech?.invoke(savedMsgId, res.userMessage)
            } else {
                _snackbarMessage.value = res.userMessage
            }
            if (!granted && res.status == AutonomousExecutionStatus.FAILED) {
                _snackbarMessage.value = res.detail
            }
        }
    }

    // --- Scheduler & Social Media Automation Controls ---

    fun canScheduleExactAlarms(): Boolean = taskSchedulerEngine?.canScheduleExactAlarms() ?: true

    fun openExactAlarmSettings() {
        taskSchedulerEngine?.openExactAlarmSettings()
            ?.onFailure { _snackbarMessage.value = it.localizedMessage ?: "Unable to open Exact Alarm Settings." }
    }

    fun isIgnoringBatteryOptimizations(): Boolean = taskSchedulerEngine?.isIgnoringBatteryOptimizations() ?: true

    fun openBatteryOptimizationSettings() {
        taskSchedulerEngine?.openBatteryOptimizationSettings()
            ?.onFailure { _snackbarMessage.value = it.localizedMessage ?: "Unable to open Battery Settings." }
    }

    fun scheduleCustomAppTask(
        appQuery: String,
        delayMinutes: Int,
        repeatDaily: Boolean,
        repeatWeekly: Boolean = false
    ) {
        val engine = taskSchedulerEngine ?: return
        viewModelScope.launch {
            val triggerAt = System.currentTimeMillis() + (delayMinutes.coerceAtLeast(1) * 60_000L)
            val saved = engine.scheduleCustomAppTask(
                appQuery = appQuery,
                triggerAtMillis = triggerAt,
                repeatDaily = repeatDaily,
                repeatWeekly = repeatWeekly
            )
            _snackbarMessage.value = "Scheduled ${saved.title}"
        }
    }

    fun scheduleReminder(
        message: String,
        delayMinutes: Int,
        repeatDaily: Boolean,
        repeatWeekly: Boolean = false
    ) {
        val engine = taskSchedulerEngine ?: return
        viewModelScope.launch {
            val triggerAt = System.currentTimeMillis() + (delayMinutes.coerceAtLeast(1) * 60_000L)
            val saved = engine.scheduleReminder(
                message = message,
                triggerAtMillis = triggerAt,
                repeatDaily = repeatDaily,
                repeatWeekly = repeatWeekly
            )
            _snackbarMessage.value = "Scheduled ${saved.title}"
        }
    }

    fun runScheduledTaskNow(taskId: String) {
        val engine = taskSchedulerEngine ?: return
        viewModelScope.launch {
            val outcome = engine.runTaskById(taskId, fromUserTap = true)
            _snackbarMessage.value = "Task run status: ${outcome.name}"
        }
    }

    fun pauseScheduledTask(taskId: String) {
        val engine = taskSchedulerEngine ?: return
        viewModelScope.launch {
            engine.pauseTask(taskId)
            _snackbarMessage.value = "Scheduled task paused."
        }
    }

    fun resumeScheduledTask(taskId: String) {
        val engine = taskSchedulerEngine ?: return
        viewModelScope.launch {
            engine.resumeTask(taskId)
            _snackbarMessage.value = "Scheduled task resumed."
        }
    }

    fun editScheduledTaskDelay(taskId: String, newTitle: String, addMinutes: Int) {
        val engine = taskSchedulerEngine ?: return
        viewModelScope.launch {
            val nextTrigger = System.currentTimeMillis() + (addMinutes.coerceAtLeast(1) * 60_000L)
            engine.updateTask(taskId, newTitle = newTitle, newTriggerAtMillis = nextTrigger)
            _snackbarMessage.value = "Scheduled task updated."
        }
    }

    fun cancelScheduledTask(taskId: String) {
        val engine = taskSchedulerEngine ?: return
        viewModelScope.launch {
            engine.cancelTask(taskId)
            _snackbarMessage.value = "Scheduled task cancelled."
        }
    }

    fun deleteScheduledTask(taskId: String) {
        val engine = taskSchedulerEngine ?: return
        viewModelScope.launch {
            engine.deleteTask(taskId)
            _snackbarMessage.value = "Scheduled task deleted."
        }
    }

    fun clearTaskHistory() {
        val engine = taskSchedulerEngine ?: return
        viewModelScope.launch {
            engine.clearHistory()
            _snackbarMessage.value = "Automation history cleared."
        }
    }

    fun createSocialPostTask(
        platform: SocialPlatform,
        videoUri: Uri,
        videoName: String,
        title: String,
        caption: String,
        description: String,
        delayMinutes: Int,
        mediaMimeType: String = "video/*"
    ) {
        val mgr = socialMediaAutomationManager ?: return
        viewModelScope.launch {
            val scheduledAt = if (delayMinutes > 0) {
                System.currentTimeMillis() + delayMinutes * 60_000L
            } else null
            val created = mgr.createSocialTask(
                platform = platform,
                videoUriString = videoUri.toString(),
                videoDisplayName = videoName,
                title = title,
                caption = caption,
                description = description,
                scheduledAtMillis = scheduledAt,
                mediaMimeType = mediaMimeType
            )
            _snackbarMessage.value = "${platform.displayName} workflow saved (${created.status})."
        }
    }

    fun attachMediaAndLaunchSocialTask(taskId: String, uri: Uri, mediaName: String, mimeType: String) {
        val mgr = socialMediaAutomationManager ?: return
        viewModelScope.launch {
            mgr.attachMediaToTask(taskId, uri.toString(), mediaName, mimeType)
            mgr.launchConfirmedComposer(taskId)
                .onSuccess { _snackbarMessage.value = it }
                .onFailure { _snackbarMessage.value = it.localizedMessage ?: "Failed to open composer." }
        }
    }

    fun launchConfirmedSocialComposer(taskId: String) {
        val mgr = socialMediaAutomationManager ?: return
        viewModelScope.launch {
            mgr.launchConfirmedComposer(taskId)
                .onSuccess { _snackbarMessage.value = it }
                .onFailure { _snackbarMessage.value = it.localizedMessage ?: "Failed to open composer." }
        }
    }

    fun cancelSocialPostTask(taskId: String) {
        val mgr = socialMediaAutomationManager ?: return
        viewModelScope.launch {
            mgr.cancelSocialTask(taskId)
            _snackbarMessage.value = "Social upload cancelled."
        }
    }

    fun deleteSocialPostTask(taskId: String) {
        val mgr = socialMediaAutomationManager ?: return
        viewModelScope.launch {
            mgr.deleteSocialTask(taskId)
            _snackbarMessage.value = "Social upload task removed."
        }
    }

    fun stopGeneration(savePartial: Boolean = true) {
        val partial = _streamingText.value.trim()
        val convId = _selectedConversationId.value
        val pendingPersist = activePersistDeferred
        localInferenceClient?.cancelCurrentGeneration()
        generationJob?.cancel()
        generationJob = null
        activePersistDeferred = null
        _isGenerating.value = false
        _streamingText.value = ""
        _activeGeneratingEngineLabel.value = ""

        if (savePartial && partial.isNotBlank()) {
            viewModelScope.launch {
                val resolvedConvId = convId ?: runCatching { pendingPersist?.await() }.getOrNull()
                _optimisticUserMessage.value = null
                _optimisticallyDeletedIds.value = emptySet()
                if (!resolvedConvId.isNullOrBlank()) {
                    val count = ((firestoreMessagesState.value as? UiState.Success)?.data?.size ?: 0) + 1L
                    chatRepository.addMessage(
                        userId = currentUserId,
                        conversationId = resolvedConvId,
                        role = "model",
                        content = "$partial\n\n*(Generation stopped)*",
                        languageCode = localPrefs.value.preferredLanguage
                    )
                    chatRepository.updateConversationMeta(
                        userId = currentUserId,
                        conversationId = resolvedConvId,
                        lastMessagePreview = partial.take(280),
                        messageCount = count
                    )
                }
            }
        } else if (pendingPersist != null) {
            viewModelScope.launch {
                runCatching { pendingPersist.await() }
                _optimisticUserMessage.value = null
                _optimisticallyDeletedIds.value = emptySet()
            }
        }
    }

    fun retryAfterError(
        context: Context? = null,
        onCompletedForSpeech: ((messageId: String, text: String) -> Unit)? = null
    ) {
        if (_isGenerating.value) return
        val msgs = (messagesState.value as? UiState.Success)?.data.orEmpty()
        if (!_selectedConversationId.value.isNullOrBlank() && msgs.any { it.role == "user" }) {
            regenerateLastResponse(context = context, onCompletedForSpeech = onCompletedForSpeech)
            return
        }
        val failed = lastFailedSubmission ?: return
        _pendingAttachments.value = failed.attachments
        sendMessage(
            rawPrompt = failed.prompt,
            context = context,
            onCompletedForSpeech = onCompletedForSpeech ?: failed.onCompletedForSpeech
        )
    }

    fun regenerateLastResponse(
        context: Context? = null,
        onCompletedForSpeech: ((messageId: String, text: String) -> Unit)? = null
    ) {
        if (_isGenerating.value) return
        val convId = _selectedConversationId.value ?: return
        val msgs = (firestoreMessagesState.value as? UiState.Success)?.data ?: return
        val lastUserIdx = msgs.indexOfLast { it.role == "user" }
        if (lastUserIdx < 0) return

        val lastUserMsg = msgs[lastUserIdx]
        val historyBeforeUser = if (lastUserIdx > 0) msgs.subList(0, lastUserIdx) else emptyList()
        val trailingModelMsgs = msgs.subList(lastUserIdx + 1, msgs.size)
        val trailingModelIds = trailingModelMsgs.map { it.id }

        val prefs = localPrefs.value
        _aiError.value = null

        generationJob = viewModelScope.launch {
            _isGenerating.value = true
            _streamingText.value = ""
            _optimisticallyDeletedIds.value = trailingModelIds.toSet()

            val deleteDeferred = if (trailingModelIds.isNotEmpty()) {
                viewModelScope.async {
                    withContext(NonCancellable) {
                        chatRepository.deleteMessagesByIds(currentUserId, convId, trailingModelIds)
                            .getOrThrow()
                    }
                }
            } else null

            try {
                val detectedLang = LanguageDetector.resolveConversationLanguage(
                    userPrompt = lastUserMsg.content,
                    preferredLanguageCode = prefs.preferredLanguage,
                    historyMessages = historyBeforeUser,
                    previousActiveLanguage = _activeConversationLanguage.value
                )
                _activeConversationLanguage.value = detectedLang.code
                val noteStrings = memoryNotes.value.map { "[${it.category}] ${it.content}" }

                val accumulated = StringBuilder()
                val (engineUsedLabel, usedOffline) = executeHybridGeneration(
                    context = context,
                    prefs = prefs,
                    historyForAi = historyBeforeUser,
                    prompt = lastUserMsg.content,
                    attachments = emptyList(),
                    detectedTurnLanguage = detectedLang,
                    isVoiceMode = false,
                    noteStrings = noteStrings,
                    accumulated = accumulated,
                    onStreamingDelta = null
                )

                deleteDeferred?.await()
                _optimisticallyDeletedIds.value = emptySet()

                val finalResponse = accumulated.toString().trim()
                if (finalResponse.isNotBlank()) {
                    val savedId = if (hybridStore != null) {
                        hybridStore.addHybridMessage(
                            userId = currentUserId,
                            conversationId = convId,
                            role = "model",
                            content = finalResponse,
                            languageCode = detectedLang.code,
                            engineUsed = engineUsedLabel,
                            isOfflineGenerated = usedOffline
                        ).getOrThrow()
                    } else {
                        chatRepository.addMessage(
                            userId = currentUserId,
                            conversationId = convId,
                            role = "model",
                            content = finalResponse,
                            languageCode = detectedLang.code
                        ).getOrThrow()
                    }
                    viewModelScope.launch {
                        chatRepository.updateConversationMeta(
                            userId = currentUserId,
                            conversationId = convId,
                            lastMessagePreview = finalResponse.replace("\n", " ").take(280),
                            messageCount = (lastUserIdx + 2).toLong()
                        )
                    }
                    onCompletedForSpeech?.invoke(savedId, finalResponse)
                } else {
                    _aiError.value = "MY AI returned an empty response. Please tap Retry."
                }
            } catch (e: TimeoutCancellationException) {
                safeLogE(TAG, "Regenerate timed out", e)
                runCatching { deleteDeferred?.await() }
                _optimisticallyDeletedIds.value = emptySet()
                _aiError.value = GeminiAiService.formatErrorMessage(e)
            } catch (e: CancellationException) {
                if (!coroutineContext.isActive) {
                    throw e
                }
                safeLogE(TAG, "Unexpected internal cancellation during regeneration", e)
                runCatching { deleteDeferred?.await() }
                _optimisticallyDeletedIds.value = emptySet()
                _aiError.value = GeminiAiService.formatErrorMessage(e)
            } catch (e: Exception) {
                safeLogE(TAG, "Regenerate failed", e)
                runCatching { deleteDeferred?.await() }
                _optimisticallyDeletedIds.value = emptySet()
                _aiError.value = GeminiAiService.formatErrorMessage(e)
            } finally {
                _streamingText.value = ""
                _isGenerating.value = false
                _activeGeneratingEngineLabel.value = ""
            }
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            chatRepository.updateConversationMeta(
                userId = currentUserId,
                conversationId = conversationId,
                title = trimmed
            ).onFailure {
                _snackbarMessage.value = "Failed to rename conversation."
            }
        }
    }

    fun togglePinConversation(conversation: Conversation) {
        viewModelScope.launch {
            chatRepository.updateConversationMeta(
                userId = currentUserId,
                conversationId = conversation.id,
                pinned = !conversation.pinned
            ).onFailure {
                _snackbarMessage.value = "Failed to update pin status."
            }
        }
    }

    fun moveConversationToFolder(conversationId: String, folder: String) {
        viewModelScope.launch {
            chatRepository.updateConversationMeta(
                userId = currentUserId,
                conversationId = conversationId,
                folder = folder
            ).onFailure {
                _snackbarMessage.value = "Failed to update folder."
            }
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            if (_selectedConversationId.value == conversationId) {
                startNewChat()
            }
            chatRepository.deleteConversation(currentUserId, conversationId)
                .onSuccess {
                    _snackbarMessage.value = "Conversation deleted"
                }
                .onFailure {
                    _snackbarMessage.value = "Could not delete conversation."
                }
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            startNewChat()
            chatRepository.clearAllHistory(currentUserId)
                .onSuccess {
                    _snackbarMessage.value = "All chat history cleared."
                }
                .onFailure {
                    _snackbarMessage.value = "Failed to clear chat history."
                }
        }
    }

    fun clearLocalOnlyConversations() {
        val store = hybridStore ?: return
        viewModelScope.launch {
            store.clearLocalOnlyConversations(currentUserId)
                .onSuccess { _snackbarMessage.value = "Local-only offline chats cleared." }
                .onFailure { _snackbarMessage.value = "Failed to clear local chats." }
        }
    }

    fun uploadLocalConversationToCloud(conversationId: String) {
        val store = hybridStore ?: return
        viewModelScope.launch {
            store.uploadLocalConversationToCloud(currentUserId, conversationId)
                .onSuccess { _snackbarMessage.value = "Conversation synced with cloud." }
                .onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Failed to sync conversation."
                }
        }
    }

    fun flushCloudSyncNow() {
        val store = hybridStore ?: return
        viewModelScope.launch {
            store.flushPendingSync(currentUserId)
                .onSuccess { count ->
                    _snackbarMessage.value = if (count > 0) "Synced $count pending item(s) to cloud." else "Everything is up to date."
                }
                .onFailure {
                    _snackbarMessage.value = "Sync paused — will retry automatically when online."
                }
        }
    }

    fun exportConversation(conversationId: String, asMarkdown: Boolean = true, onExported: (String) -> Unit) {
        val store = hybridStore
        if (store != null) {
            viewModelScope.launch {
                store.exportConversationText(currentUserId, conversationId, asMarkdown)
                    .onSuccess(onExported)
                    .onFailure { _snackbarMessage.value = "Unable to export conversation." }
            }
            return
        }
        val msgs = (messagesState.value as? UiState.Success)?.data.orEmpty()
        val text = msgs.joinToString("\n\n") {
            val speaker = if (it.role == "user") "You" else "MY AI"
            "### $speaker\n${it.content}"
        }
        onExported(text)
    }

    // --- Memory Notes & Custom Instructions ---

    fun addMemoryNote(content: String, category: String = "Preference") {
        val store = hybridStore ?: return
        viewModelScope.launch {
            store.addMemoryNote(currentUserId, content, category)
                .onSuccess { _snackbarMessage.value = "Memory saved on-device." }
                .onFailure { err -> _snackbarMessage.value = err.localizedMessage ?: "Unable to save memory." }
        }
    }

    fun deleteMemoryNote(noteId: String) {
        val store = hybridStore ?: return
        viewModelScope.launch {
            store.deleteMemoryNote(currentUserId, noteId)
        }
    }

    fun clearMemoryNotes() {
        val store = hybridStore ?: return
        viewModelScope.launch {
            store.clearMemoryNotes(currentUserId)
                .onSuccess { _snackbarMessage.value = "Memory notes cleared." }
        }
    }

    fun updateCustomInstructions(instructions: String) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(customInstructions = instructions)
            _snackbarMessage.value = "Custom instructions updated."
        }
    }

    // --- Offline Model & Download Controls ---

    fun refreshHardwareAndModels() {
        viewModelScope.launch(Dispatchers.IO) {
            _hardwareProfile.value = runCatching { hardwareProfileProvider?.invoke() }.getOrNull()
            modelDownloadManager?.refreshInstalledInventory()
        }
    }

    fun downloadLlmModel(spec: LocalLlmModelSpec) {
        val hw = _hardwareProfile.value
        val compat = DeviceHardwareEvaluator.evaluateModelCompatibility(spec, hw, spec.expectedSizeBytes)
        if (!compat.isCompatible) {
            _snackbarMessage.value = compat.blockingReason
                ?: "${spec.name} is incompatible with this device hardware."
            return
        }
        if (compat.ramWarning != null && spec.id != "qwen3-0.6b-int4") {
            _snackbarMessage.value = "Memory caution: ${compat.ramWarning}"
        }
        modelDownloadManager?.downloadLlmModel(spec)
    }

    fun downloadVoiceModel(spec: OfflineVoiceModelSpec) {
        modelDownloadManager?.downloadVoiceModel(spec)
    }

    fun pauseDownload(id: String) {
        modelDownloadManager?.pauseDownload(id)
    }

    fun resumeDownload(id: String) {
        modelDownloadManager?.resumeDownload(id)
    }

    fun retryDownload(id: String) {
        modelDownloadManager?.retryDownload(id)
    }

    fun setDownloadPriority(id: String, priority: Int) {
        modelDownloadManager?.setPriority(id, priority)
    }

    fun cancelDownload(id: String) {
        modelDownloadManager?.cancelDownload(id)
    }

    fun updateWifiOnlyDownloads(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(wifiOnlyDownloads = enabled)
            modelDownloadManager?.setWifiOnly(enabled)
            _snackbarMessage.value = if (enabled) {
                "Background model downloads restricted to Wi-Fi."
            } else {
                "Mobile data downloads enabled for models."
            }
        }
    }

    fun deleteLlmModel(modelId: String) {
        viewModelScope.launch {
            if (localInferenceClient?.state?.value?.loadedModelId == modelId) {
                localInferenceClient.unloadModel()
            }
            modelDownloadManager?.deleteLlmModel(modelId)
            _snackbarMessage.value = "Local model deleted to free storage."
        }
    }

    fun deleteVoiceModel(voiceId: String) {
        modelDownloadManager?.deleteVoiceModel(voiceId)
        _snackbarMessage.value = "Voice pack removed."
    }

    fun importLocalLlmUri(uri: Uri) {
        val mgr = modelDownloadManager ?: return
        viewModelScope.launch {
            mgr.importLocalLlmUri(uri)
                .onSuccess { spec ->
                    val info = mgr.getInstalledLlmInfo(spec.id)
                    if (info?.isVerifiedAndSelectable == true) {
                        updateSelectedLocalModel(spec.id)
                        _snackbarMessage.value = "Imported & verified ${spec.name} for offline inference."
                    } else {
                        _snackbarMessage.value = info?.incompatibilityReason
                            ?: info?.verificationDetail
                            ?: "Imported ${spec.name} — tap Test Model to verify on this device."
                    }
                }
                .onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Failed to import .litertlm model."
                }
        }
    }

    fun testLocalModel(modelId: String = localPrefs.value.selectedLocalModelId) {
        val mgr = modelDownloadManager ?: return
        val client = localInferenceClient
        if (client == null) {
            _snackbarMessage.value = "Local offline LLM engine is unavailable on this device."
            return
        }
        viewModelScope.launch {
            _snackbarMessage.value = "Running real inference test for $modelId…"
            mgr.verifyAndTestModel(modelId) { spec, file ->
                client.testModel(spec, file.absolutePath, localPrefs.value.preferGpuForLocalLlm)
            }.onSuccess { summary ->
                updateSelectedLocalModel(modelId)
                _snackbarMessage.value = summary
            }.onFailure { err ->
                _snackbarMessage.value = err.localizedMessage ?: "Model verification test failed."
            }
        }
    }

    fun exportLocalModel(context: Context, modelId: String) {
        val mgr = modelDownloadManager ?: return
        mgr.prepareExportModelUri(context, modelId)
            .onSuccess { (file, uri) ->
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/octet-stream"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "MY AI Offline Model: ${file.name}")
                    putExtra(
                        Intent.EXTRA_TEXT,
                        "MY AI offline LiteRT-LM model (${file.name}). Open Model Manager -> Import .litertlm to use it offline."
                    )
                    clipData = ClipData.newUri(context.contentResolver, file.name, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(sendIntent, "Export .litertlm Model").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching { context.startActivity(chooser) }
                    .onFailure { _snackbarMessage.value = it.localizedMessage ?: "Unable to export model." }
            }
            .onFailure { err ->
                _snackbarMessage.value = err.localizedMessage ?: "Unable to export .litertlm model."
            }
    }

    fun loadLocalModel(modelId: String = localPrefs.value.selectedLocalModelId) {
        val client = localInferenceClient ?: return
        val mgr = modelDownloadManager ?: return
        val info = mgr.getInstalledLlmInfo(modelId)
        if (info == null) {
            _snackbarMessage.value = "Download or import a .litertlm model first."
            return
        }
        if (!info.isHardwareCompatible) {
            _snackbarMessage.value = info.incompatibilityReason ?: "${info.spec.name} is incompatible with this device."
            return
        }
        if (info.verificationStatus != ModelVerificationStatus.VERIFIED_READY) {
            _snackbarMessage.value = info.verificationDetail
                ?: "Model ${info.spec.name} has not passed Test Model verification yet."
            return
        }
        val memGuard = DeviceHardwareEvaluator.evaluateLoadMemoryGuard(
            info.spec,
            _hardwareProfile.value,
            info.sizeBytes
        )
        if (!memGuard.isCompatible) {
            _snackbarMessage.value = memGuard.blockingReason
                ?: "Insufficient free RAM to load ${info.spec.name} safely."
            return
        }
        val ramWarn = memGuard.ramWarning
        viewModelScope.launch {
            client.loadModel(info.spec, info.file.absolutePath, localPrefs.value.preferGpuForLocalLlm)
                .onSuccess {
                    _snackbarMessage.value = if (!ramWarn.isNullOrBlank()) {
                        "${info.spec.name} loaded. Warning: $ramWarn"
                    } else {
                        "${info.spec.name} loaded into RAM."
                    }
                }
                .onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Failed to load local model."
                }
        }
    }

    fun unloadLocalModel() {
        val client = localInferenceClient ?: return
        viewModelScope.launch {
            client.unloadModel()
            _snackbarMessage.value = "Local LLM unloaded from memory."
        }
    }

    // --- Preferences Updaters ---

    fun updateEngineMode(mode: AiEngineMode) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(engineMode = mode.name)
        }
    }

    fun updateSelectedLocalModel(modelId: String) {
        val mgr = modelDownloadManager
        if (mgr != null) {
            val info = mgr.getInstalledLlmInfo(modelId)
            if (info == null || !info.isVerifiedAndSelectable) {
                _snackbarMessage.value = info?.incompatibilityReason
                    ?: info?.verificationDetail
                    ?: "Download and verify ${modelId} with Test Model before selecting it."
                return
            }
        }
        viewModelScope.launch {
            preferencesRepository.updatePreferences(selectedLocalModelId = modelId)
        }
    }

    fun updatePreferGpuLocalLlm(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(preferGpuForLocalLlm = enabled)
        }
    }

    fun updateCloudSyncEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(cloudSyncEnabled = enabled)
            if (enabled && connectivityStatus.value.isOnline) {
                hybridStore?.flushPendingSync(currentUserId)
            }
        }
    }

    fun updateEncryptLocalStorage(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(encryptLocalStorage = enabled)
            _snackbarMessage.value = if (enabled) {
                "AES-256 local encryption enabled for new offline messages & notes."
            } else {
                "Local encryption for new records disabled."
            }
        }
    }

    fun updateUseOfflineVoiceEngine(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(useOfflineVoiceEngine = enabled)
        }
    }

    fun updateWakeWordEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(wakeWordEnabled = enabled)
        }
    }

    fun updateSelectedTtsVoiceName(voiceName: String) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(selectedTtsVoiceName = voiceName)
        }
    }

    fun updateGoogleSearchGrounding(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(googleSearchGrounding = enabled)
        }
    }

    fun updateDarkMode(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(darkMode = enabled)
            chatRepository.updateUserPreferences(currentUserId, darkMode = enabled)
        }
    }

    fun updateLanguage(code: String) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(preferredLanguage = code)
            chatRepository.updateUserPreferences(currentUserId, preferredLanguage = code)
        }
    }

    fun updateModel(modelId: String) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(preferredModel = modelId)
            chatRepository.updateUserPreferences(currentUserId, preferredModel = modelId)
        }
    }

    fun updateAutoSpeak(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(autoSpeakResponses = enabled)
            chatRepository.updateUserPreferences(currentUserId, autoSpeakResponses = enabled)
        }
    }

    fun updateStreamResponses(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(streamResponses = enabled)
            chatRepository.updateUserPreferences(currentUserId, streamResponses = enabled)
        }
    }

    fun updateSpeechRate(rate: Double) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(speechRate = rate)
            chatRepository.updateUserPreferences(currentUserId, speechRate = rate)
        }
    }

    fun updateRememberDevice(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(rememberDevice = enabled)
        }
    }

    fun testAiConnection() {
        if (_isTestingConnection.value) return
        viewModelScope.launch {
            _isTestingConnection.value = true
            _connectionTestStatus.value = "Testing App Check & Gemini AI connection…"
            val result = geminiAiService.testConnection()
            _isTestingConnection.value = false
            _connectionTestStatus.value = result.fold(
                onSuccess = {
                    AppCheckStatus.clearRuntimeFailure()
                    it
                },
                onFailure = { err ->
                    if (GeminiAiService.isAppCheckError(err)) {
                        val tokenProbeErr = requestFreshAppCheckToken(forceRefresh = true).exceptionOrNull()
                        val detail = tokenProbeErr?.localizedMessage ?: err.localizedMessage ?: "HTTP 403 App Check rejection"
                        AppCheckStatus.recordRuntimeAttestationFailure(detail)
                        if (BuildConfig.DEBUG) {
                            "App Check rejected (HTTP 403): register the Active Debug Token shown above in Firebase Console → App Check → Manage debug tokens, then retry."
                        } else {
                            "App Check rejected (HTTP 403): verify production reCAPTCHA Enterprise attestation and internet connection."
                        }
                    } else {
                        "Connection failed: ${GeminiAiService.formatErrorMessage(err)}"
                    }
                }
            )
        }
    }

    fun dismissAiError() {
        _aiError.value = null
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }
}
