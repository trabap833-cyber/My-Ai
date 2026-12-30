package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Person
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import coil.compose.AsyncImage
import com.example.BuildConfig
import com.example.R
import com.example.actions.DeviceActionHandler
import com.example.actions.MyAiAccessibilityService
import com.example.ai.local.InstalledLocalModelInfo
import com.example.ai.local.LocalEngineState
import com.example.ai.local.LocalLlmModelSpec
import com.example.ai.local.LocalModelCatalog
import com.example.data.AiEngineMode
import com.example.data.AiModelOption
import com.example.data.LanguageOption
import com.example.data.LocalAppPreferences
import com.example.firebase.AppCheckStatus
import com.example.firebase.getActiveAppCheckDebugToken
import com.example.firebase.getSavedAppCheckDebugToken
import com.example.firebase.regenerateAppCheckDebugToken
import com.example.firebase.saveCustomAppCheckDebugToken
import com.example.media.AttachmentProcessor
import com.example.share.ApkShareHelper
import com.example.ui.ActiveEngineStatus
import com.example.ui.theme.ElectricBlue
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.LuminousViolet
import com.example.ui.theme.NeonCyan
import com.example.voice.TtsVoiceInfo

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    prefs: LocalAppPreferences,
    userDisplayName: String,
    userEmail: String?,
    connectionTestStatus: String?,
    isTestingConnection: Boolean,
    onBack: () -> Unit,
    onToggleDarkMode: (Boolean) -> Unit,
    onSelectLanguage: (String) -> Unit,
    onSelectModel: (String) -> Unit,
    onToggleAutoSpeak: (Boolean) -> Unit,
    onToggleStreamResponses: (Boolean) -> Unit,
    onToggleRememberDevice: (Boolean) -> Unit = {},
    onChangeSpeechRate: (Double) -> Unit,
    onTestConnection: () -> Unit,
    onClearAllHistory: () -> Unit,
    onSignOut: () -> Unit,
    activeEngineStatus: ActiveEngineStatus = ActiveEngineStatus(),
    localEngineState: LocalEngineState = LocalEngineState(),
    installedLocalLlms: List<InstalledLocalModelInfo> = emptyList(),
    customLocalModels: List<LocalLlmModelSpec> = emptyList(),
    availableTtsVoices: List<TtsVoiceInfo> = emptyList(),
    onSelectEngineMode: (AiEngineMode) -> Unit = {},
    onToggleGoogleSearchGrounding: (Boolean) -> Unit = {},
    onToggleUseOfflineVoice: (Boolean) -> Unit = {},
    onToggleWakeWord: (Boolean) -> Unit = {},
    onSelectTtsVoice: (String) -> Unit = {},
    onOpenModelManager: () -> Unit = {},
    onOpenMemoryManager: () -> Unit = {},
    onOpenAutomationDashboard: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    onToggleWifiOnlyDownloads: (Boolean) -> Unit = {},
    onLoadLocalModel: () -> Unit = {},
    onUnloadLocalModel: () -> Unit = {}
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isServiceConnected by MyAiAccessibilityService.isConnected.collectAsStateWithLifecycle()
    var isAccessibilityEnabled by remember(context) {
        mutableStateOf(DeviceActionHandler.isAccessibilityServiceEnabled(context))
    }
    var accessibilityStatusFeedback by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isAccessibilityEnabled = DeviceActionHandler.isAccessibilityServiceEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val accessibilityActive = isAccessibilityEnabled || isServiceConnected

    var showClearDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showTtsVoiceDialog by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("MY AI Settings", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to chat"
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
                    .widthIn(max = 820.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Appearance
                SettingsSectionCard(title = "Appearance", icon = Icons.Filled.Palette) {
                    SettingsSwitchRow(
                        title = "Dark Mode",
                        subtitle = "Obsidian dark theme with blue & violet accents",
                        checked = prefs.darkMode,
                        onCheckedChange = onToggleDarkMode,
                        testTag = "settings_dark_mode_switch"
                    )
                }

                // Language Preferences
                SettingsSectionCard(title = "Language & RTL", icon = Icons.Filled.Language) {
                    val currentLang = LanguageOption.fromCode(prefs.preferredLanguage)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { showLanguageDialog = true }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Assistant Language", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${currentLang.displayName} (${currentLang.nativeLabel}) — Auto-detects Urdu, Roman Urdu, Arabic & more",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Change",
                            style = MaterialTheme.typography.labelLarge.copy(
                                color = MaterialTheme.colorScheme.primary
                            )
                        )
                    }
                }

                // Hybrid Online & Offline Engine Mode
                SettingsSectionCard(title = "Hybrid Online & Offline Mode", icon = Icons.Filled.Memory) {
                    Text(
                        text = activeEngineStatus.statusDetail,
                        style = MaterialTheme.typography.bodySmall.copy(color = NeonCyan)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AiEngineMode.entries.forEach { mode ->
                            val selected = activeEngineStatus.mode == mode
                            FilterChip(
                                selected = selected,
                                onClick = { onSelectEngineMode(mode) },
                                label = { Text(mode.displayName) },
                                modifier = Modifier.testTag("settings_mode_${mode.name.lowercase()}")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Installed Offline LLMs: ${installedLocalLlms.size} • Runtime: ${localEngineState.lifecycle.name}",
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    SettingsSwitchRow(
                        title = "Wi-Fi Only Model Downloads",
                        subtitle = "Pause large AI downloads on mobile data and auto-resume on Wi-Fi",
                        checked = prefs.wifiOnlyDownloads,
                        onCheckedChange = onToggleWifiOnlyDownloads,
                        testTag = "settings_wifi_only_downloads_switch"
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onOpenModelManager,
                            modifier = Modifier.testTag("settings_open_model_manager_button")
                        ) {
                            Icon(Icons.Filled.Memory, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Model & Voice Manager")
                        }
                        OutlinedButton(
                            onClick = onOpenAutomationDashboard,
                            modifier = Modifier.testTag("settings_open_automation_button")
                        ) {
                            Icon(Icons.Filled.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Automation & Scheduler")
                        }
                        OutlinedButton(
                            onClick = onOpenMemoryManager,
                            modifier = Modifier.testTag("settings_open_memory_manager_button")
                        ) {
                            Icon(Icons.Filled.Psychology, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Memory & Privacy Vault")
                        }
                        if (localEngineState.isLoaded) {
                            OutlinedButton(onClick = onUnloadLocalModel) {
                                Text("Unload RAM Model")
                            }
                        } else if (installedLocalLlms.isNotEmpty()) {
                            OutlinedButton(onClick = onLoadLocalModel) {
                                Text("Preload Offline Model")
                            }
                        }
                    }
                }

                // Gemini Online Model & Grounding Selection
                SettingsSectionCard(title = "Online Gemini Engine", icon = Icons.Filled.AutoAwesome) {
                    AiModelOption.entries.forEach { option ->
                        val selected = prefs.preferredModel == option.modelId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSelectModel(option.modelId) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { onSelectModel(option.modelId) }
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(option.displayName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    option.description,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                )
                            }
                        }
                    }

                    SettingsSwitchRow(
                        title = "Google Search Grounding (Online)",
                        subtitle = "Allow online Gemini to search live web information for current facts & news",
                        checked = prefs.googleSearchGrounding,
                        onCheckedChange = onToggleGoogleSearchGrounding,
                        testTag = "settings_search_grounding_switch"
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    // Firebase AI Logic Connection Status & Test
                    var activeDebugToken by remember(context, AppCheckStatus.activeDebugToken) {
                        mutableStateOf(
                            if (BuildConfig.DEBUG) getActiveAppCheckDebugToken(context).orEmpty() else ""
                        )
                    }
                    var debugTokenInput by remember(context) {
                        mutableStateOf(
                            if (BuildConfig.DEBUG) getSavedAppCheckDebugToken(context).orEmpty() else ""
                        )
                    }
                    var debugTokenSavedNotice by remember { mutableStateOf<String?>(null) }
                    val appCheckHealthy = AppCheckStatus.isInitialized &&
                        AppCheckStatus.lastInitError == null &&
                        !AppCheckStatus.isRuntimeAttestationDegraded

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = if (appCheckHealthy) EmeraldSuccess else NeonCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = when {
                                        AppCheckStatus.isRuntimeAttestationDegraded ->
                                            "App Check Rejection (HTTP 403 — Action Needed)"
                                        AppCheckStatus.isInitialized ->
                                            "Firebase AI Logic • ${AppCheckStatus.providerName}"
                                        else -> "Firebase AI Logic (Initializing)"
                                    },
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = when {
                                    BuildConfig.DEBUG && AppCheckStatus.isRuntimeAttestationDegraded ->
                                        "Cloud attestation rejected (${AppCheckStatus.runtimeFailureDetail ?: "unregistered debug token"}). Register the debug token below in Firebase Console to enable online Gemini. Auto mode uses a verified offline model only if installed."
                                    BuildConfig.DEBUG ->
                                        "Debug build uses DebugAppCheckProviderFactory. Register the token below in Firebase Console so online Gemini requests succeed."
                                    AppCheckStatus.isRuntimeAttestationDegraded ->
                                        "Production App Check attestation failed (${AppCheckStatus.runtimeFailureDetail ?: "reCAPTCHA verification unavailable"}). Verify network connectivity and app integrity."
                                    else ->
                                        "Secured with Firebase App Check (reCAPTCHA Enterprise). Production attestation is always enforced."
                                },
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                            if (BuildConfig.DEBUG) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Surface(
                                    color = MaterialTheme.colorScheme.background.copy(alpha = 0.7f),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(
                                            1.dp,
                                            MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                            RoundedCornerShape(10.dp)
                                        )
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text(
                                            text = "Active Debug Token (Debug Builds Only)",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                color = NeonCyan
                                            )
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        SelectionContainer {
                                            Text(
                                                text = activeDebugToken.ifBlank {
                                                    "Not generated yet — tap New Token below."
                                                },
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    fontFamily = FontFamily.Monospace
                                                ),
                                                modifier = Modifier.testTag("settings_active_appcheck_debug_token_text")
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = "1. Firebase Console → App Check → Apps\n" +
                                                "2. Select MY AI Android (${context.packageName})\n" +
                                                "3. Manage debug tokens → Add debug token → Paste & Save\n" +
                                                "4. Tap Test Gemini Connection below",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            OutlinedButton(
                                                onClick = {
                                                    if (activeDebugToken.isNotBlank()) {
                                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                        clipboard?.setPrimaryClip(
                                                            ClipData.newPlainText("Firebase App Check Debug Token", activeDebugToken)
                                                        )
                                                        debugTokenSavedNotice = "Debug token copied to clipboard."
                                                    }
                                                },
                                                enabled = activeDebugToken.isNotBlank(),
                                                modifier = Modifier.testTag("settings_copy_appcheck_token_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.ContentCopy,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text("Copy Token")
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    val next = regenerateAppCheckDebugToken(context).orEmpty()
                                                    activeDebugToken = next
                                                    debugTokenInput = next
                                                    debugTokenSavedNotice = "New debug token generated. Register it in Firebase Console, then restart MY AI."
                                                },
                                                modifier = Modifier.testTag("settings_regenerate_appcheck_token_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Refresh,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text("New Token")
                                            }
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                OutlinedTextField(
                                    value = debugTokenInput,
                                    onValueChange = {
                                        debugTokenInput = it
                                        debugTokenSavedNotice = null
                                    },
                                    label = { Text("Override with Custom Debug Token (optional)") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("settings_appcheck_debug_token_input")
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            val resolved = saveCustomAppCheckDebugToken(context, debugTokenInput).orEmpty()
                                            activeDebugToken = resolved
                                            debugTokenSavedNotice = if (debugTokenInput.isBlank()) {
                                                "Cleared custom override; active token preserved."
                                            } else if (AppCheckStatus.requiresRestartForNewToken) {
                                                "Token saved. Restart MY AI so App Check reloads it."
                                            } else {
                                                "Debug token saved & App Check configured."
                                            }
                                        },
                                        modifier = Modifier.testTag("settings_save_appcheck_token_button")
                                    ) {
                                        Text("Apply Debug Token")
                                    }
                                }
                                if (debugTokenSavedNotice != null) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = debugTokenSavedNotice!!,
                                        style = MaterialTheme.typography.labelSmall.copy(color = EmeraldSuccess)
                                    )
                                }
                            }
                            if (connectionTestStatus != null) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = connectionTestStatus,
                                    style = MaterialTheme.typography.bodySmall.copy(color = NeonCyan)
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = onTestConnection,
                                enabled = !isTestingConnection,
                                modifier = Modifier.testTag("test_ai_connection_button")
                            ) {
                                if (isTestingConnection) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                Text("Test Gemini Connection")
                            }
                        }
                    }
                }

                // Voice & Chat Preferences
                SettingsSectionCard(title = "Voice & Chat", icon = Icons.Filled.RecordVoiceOver) {
                    SettingsSwitchRow(
                        title = "Stream Responses",
                        subtitle = "Show AI replies word-by-word as they generate",
                        checked = prefs.streamResponses,
                        onCheckedChange = onToggleStreamResponses,
                        testTag = "settings_stream_switch"
                    )
                    SettingsSwitchRow(
                        title = "Auto-Speak AI Responses",
                        subtitle = "Automatically read completed replies aloud",
                        checked = prefs.autoSpeakResponses,
                        onCheckedChange = onToggleAutoSpeak,
                        testTag = "settings_autospeak_switch"
                    )
                    SettingsSwitchRow(
                        title = "Offline Vosk Speech Recognition",
                        subtitle = "Use downloaded on-device Vosk voice packs when offline or preferred",
                        checked = prefs.useOfflineVoiceEngine,
                        onCheckedChange = onToggleUseOfflineVoice,
                        testTag = "settings_offline_voice_switch"
                    )
                    SettingsSwitchRow(
                        title = "Wake Word (\"Hey MY AI\") in Live Voice",
                        subtitle = "Require saying \"Hey MY AI\" to trigger a turn during active Live Voice standby",
                        checked = prefs.wakeWordEnabled,
                        onCheckedChange = onToggleWakeWord,
                        testTag = "settings_wake_word_switch"
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { showTtsVoiceDialog = true }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(
                                imageVector = Icons.Filled.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text("TTS Voice Profile", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = if (prefs.selectedTtsVoiceName.isBlank()) {
                                        "Auto (Prefer offline voice for detected language)"
                                    } else {
                                        prefs.selectedTtsVoiceName
                                    },
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                )
                            }
                        }
                        Text(
                            text = "Select",
                            style = MaterialTheme.typography.labelLarge.copy(color = MaterialTheme.colorScheme.primary)
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Speed,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Voice Playback Speed", style = MaterialTheme.typography.titleSmall)
                        }
                        Text(
                            text = "${"%.1f".format(prefs.speechRate)}x",
                            style = MaterialTheme.typography.labelLarge.copy(color = ElectricBlue)
                        )
                    }
                    Slider(
                        value = prefs.speechRate.toFloat(),
                        onValueChange = { onChangeSpeechRate(it.toDouble()) },
                        valueRange = 0.5f..2.0f,
                        steps = 5
                    )
                }

                // Device Actions & Optional Accessibility Permission
                SettingsSectionCard(
                    title = "Device Actions & Accessibility",
                    icon = Icons.Filled.AccessibilityNew
                ) {
                    Surface(
                        color = if (accessibilityActive) {
                            EmeraldSuccess.copy(alpha = 0.14f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Accessibility Helper",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Surface(
                                    color = if (accessibilityActive) {
                                        EmeraldSuccess.copy(alpha = 0.22f)
                                    } else {
                                        MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                                    },
                                    shape = RoundedCornerShape(20.dp)
                                ) {
                                    Text(
                                        text = if (accessibilityActive) "Enabled" else "Optional • Not Enabled",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = if (accessibilityActive) EmeraldSuccess else MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Safe Android Intents (opening installed apps, Wi-Fi/Bluetooth/System Settings, web links, dialer prefill, share sheet) work even without Accessibility and always ask for your confirmation in chat.",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "When you manually enable MY AI Accessibility Service, MY AI can read active screen text/nodes on your request and execute confirmed UI controls—such as tapping a visible button/label (e.g. \"tap Wi-Fi\"), scrolling (\"scroll down\"), or Back/Home/Recents/Notifications. Nothing runs silently in the background.",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Scope note: Device actions apply only to this Android phone with your explicit confirmation. MY AI does not control PCs, laptops, or external computers.",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = NeonCyan
                                )
                            )
                            if (accessibilityStatusFeedback != null) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = accessibilityStatusFeedback!!,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                DeviceActionHandler.openAccessibilitySettings(context)
                                    .onFailure { err ->
                                        accessibilityStatusFeedback = err.localizedMessage
                                            ?: "Could not open Accessibility Settings."
                                    }
                            },
                            modifier = Modifier.testTag("open_accessibility_settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Accessibility Settings")
                        }

                        OutlinedButton(
                            onClick = {
                                DeviceActionHandler.openAppPermissionsSettings(context)
                                    .onFailure { err ->
                                        accessibilityStatusFeedback = err.localizedMessage
                                            ?: "Could not open App Permissions."
                                    }
                            },
                            modifier = Modifier.testTag("open_app_permissions_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("App Permissions")
                        }

                        OutlinedButton(
                            onClick = {
                                val updated = DeviceActionHandler.isAccessibilityServiceEnabled(context)
                                isAccessibilityEnabled = updated
                                accessibilityStatusFeedback = if (updated || isServiceConnected) {
                                    "Status refreshed: Accessibility Service is enabled."
                                } else {
                                    "Status refreshed: Accessibility Service is currently off."
                                }
                            },
                            modifier = Modifier.testTag("refresh_accessibility_status_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Refresh status",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Refresh")
                        }
                    }
                }

                // About Developer & Offline Models
                SettingsSectionCard(title = stringResource(R.string.about_my_ai), icon = Icons.Filled.Person) {
                    val allOfflineCatalog = remember(customLocalModels) {
                        LocalModelCatalog.curatedLlmModels + customLocalModels
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .border(2.dp, ElectricBlue.copy(alpha = 0.7f), CircleShape)
                        ) {
                            AsyncImage(
                                model = R.drawable.img_creator_abdullah,
                                contentDescription = "Developer portrait of Abdullah Cheema",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .testTag("settings_creator_photo")
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Name: ${stringResource(R.string.creator_name)}",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                modifier = Modifier.testTag("settings_creator_name")
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "WhatsApp: ${stringResource(R.string.creator_whatsapp)}",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = EmeraldSuccess,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                modifier = Modifier.testTag("settings_creator_whatsapp")
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.Top) {
                                Icon(
                                    imageVector = Icons.Filled.Favorite,
                                    contentDescription = null,
                                    tint = LuminousViolet,
                                    modifier = Modifier
                                        .padding(top = 2.dp)
                                        .size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.creator_bio_message),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontStyle = FontStyle.Italic,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    modifier = Modifier.testTag("settings_creator_message")
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "Offline Models (${installedLocalLlms.size}/${allOfflineCatalog.size} installed)",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    color = NeonCyan,
                                    fontWeight = FontWeight.SemiBold
                                )
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            allOfflineCatalog.forEach { spec ->
                                val installed = installedLocalLlms.firstOrNull { it.spec.id == spec.id }
                                val isLoaded = localEngineState.isLoaded && localEngineState.loadedModelId == spec.id
                                val badge = when {
                                    isLoaded -> "Loaded"
                                    installed != null -> "Installed"
                                    else -> AttachmentProcessor.formatFileSize(spec.expectedSizeBytes)
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "• ${spec.name}",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = badge,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = if (isLoaded || installed != null) {
                                                EmeraldSuccess
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onOpenAbout,
                            modifier = Modifier.testTag("settings_open_about_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Info,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.open_about_screen))
                        }

                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            "https://wa.me/923054337813".toUri()
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }.onFailure {
                                    accessibilityStatusFeedback = "WhatsApp unavailable. Number: 03054337813"
                                }
                            },
                            modifier = Modifier.testTag("settings_whatsapp_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Chat,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("WhatsApp")
                        }
                    }
                }

                // Account & Data
                SettingsSectionCard(title = "Account & Data", icon = Icons.Filled.Info) {
                    Text(
                        text = "Signed in as $userDisplayName${if (!userEmail.isNullOrBlank()) " ($userEmail)" else ""}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SettingsSwitchRow(
                        title = "Remember This Device",
                        subtitle = "Keep you signed in across restarts & offline launches until you tap Sign Out",
                        checked = prefs.rememberDevice,
                        onCheckedChange = onToggleRememberDevice,
                        testTag = "remember_device_switch"
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "MY AI v1.0 • Powered by Google Gemini via Firebase AI Logic & Cloud Firestore",
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Devolped by ABDULLAH CHEEMA",
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = ElectricBlue,
                            fontWeight = FontWeight.SemiBold
                        ),
                        modifier = Modifier.testTag("developer_credit_text")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            ApkShareHelper.launchShareApk(context)
                                .onFailure { err ->
                                    accessibilityStatusFeedback = err.localizedMessage
                                        ?: "Unable to share MY AI APK."
                                }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_share_apk_button")
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Share MY AI Application (.apk)")
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showClearDialog = true },
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("clear_history_button")
                        ) {
                            Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Clear History")
                        }
                        Button(
                            onClick = onSignOut,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("sign_out_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sign Out")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    if (showLanguageDialog) {
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            title = { Text("Select Language") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    LanguageOption.entries.forEach { lang ->
                        val selected = prefs.preferredLanguage == lang.code
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onSelectLanguage(lang.code)
                                    showLanguageDialog = false
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = {
                                    onSelectLanguage(lang.code)
                                    showLanguageDialog = false
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(lang.displayName, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    lang.nativeLabel,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLanguageDialog = false }) { Text("Close") }
            }
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear All Chat History?") },
            text = { Text("This will permanently delete every saved conversation and message from your account.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        onClearAllHistory()
                    }
                ) {
                    Text("Clear Everything", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showTtsVoiceDialog) {
        AlertDialog(
            onDismissRequest = { showTtsVoiceDialog = false },
            title = { Text("Select TTS Voice") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                onSelectTtsVoice("")
                                showTtsVoiceDialog = false
                            }
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = prefs.selectedTtsVoiceName.isBlank(),
                            onClick = {
                                onSelectTtsVoice("")
                                showTtsVoiceDialog = false
                            }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Auto (Match detected language, prefer offline)")
                    }
                    availableTtsVoices.take(40).forEach { voice ->
                        val selected = prefs.selectedTtsVoiceName == voice.name
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onSelectTtsVoice(voice.name)
                                    showTtsVoiceDialog = false
                                }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = {
                                    onSelectTtsVoice(voice.name)
                                    showTtsVoiceDialog = false
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(voice.displayLabel, style = MaterialTheme.typography.bodyMedium)
                                Text(voice.name, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTtsVoiceDialog = false }) { Text("Close") }
            }
        )
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                RoundedCornerShape(18.dp)
            )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
