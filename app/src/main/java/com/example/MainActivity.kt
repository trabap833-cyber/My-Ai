package com.example

import android.content.ComponentCallbacks2
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.actions.DeviceActionHandler
import com.example.ai.GeminiAiService
import com.example.ai.local.DeviceHardwareEvaluator
import com.example.ai.local.LiteRtLmEngine
import com.example.ai.local.ModelDownloadManager
import com.example.ai.local.ModelDownloadManagerRegistry
import com.example.auth.AuthSessionPolicy
import com.example.auth.signOut
import com.example.automation.AutonomousTaskExecutor
import com.example.automation.SocialMediaAutomationManager
import com.example.automation.TaskSchedulerEngine
import com.example.connectivity.NetworkMonitor
import com.example.data.ChatRepository
import com.example.data.HybridChatRepository
import com.example.data.LocalAppPreferences
import com.example.data.PreferencesRepository
import com.example.data.local.LocalEncryptionManager
import com.example.data.local.MyAiDatabase
import com.example.firebase.configureAppCheck
import com.example.ui.ChatViewModel
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.ChatScreen
import com.example.ui.theme.MyAiTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.PersistentCacheSettings
import com.google.firebase.firestore.firestoreSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

private class AppRuntimeDependencies(
    val prefsRepo: PreferencesRepository,
    val initialPrefs: LocalAppPreferences,
    val firestore: FirebaseFirestore,
    val networkMonitor: NetworkMonitor,
    val localEngine: LiteRtLmEngine,
    val localDb: MyAiDatabase,
    val modelDownloads: ModelDownloadManager,
    val schedulerEngine: TaskSchedulerEngine,
    val socialManager: SocialMediaAutomationManager,
    val autonomousTaskExecutor: AutonomousTaskExecutor,
    val encryptionMgr: LocalEncryptionManager,
    val remoteChatRepo: ChatRepository
)

class MainActivity : ComponentActivity() {
    @Volatile
    private var activeLocalEngineRef: WeakReference<LiteRtLmEngine>? = null

    @Volatile
    private var activeNetworkMonitorRef: WeakReference<NetworkMonitor>? = null

    private val trimScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Must configure Firebase App Check synchronously before any Firebase.ai/Firestore access
        configureAppCheck(this, intent)
        enableEdgeToEdge()

        val initialLaunchIntent = intent
        val openAutomationOnLaunch =
            initialLaunchIntent?.getBooleanExtra("open_automation_dashboard", false) == true

        setContent {
            MyAiAppRoot(
                launchIntent = initialLaunchIntent,
                openAutomationOnLaunch = openAutomationOnLaunch,
                onEngineReady = { engine ->
                    activeLocalEngineRef = WeakReference(engine)
                },
                onNetworkMonitorReady = { monitor ->
                    activeNetworkMonitorRef = WeakReference(monitor)
                }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        configureAppCheck(applicationContext, intent)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            activeLocalEngineRef?.get()?.let { engine ->
                trimScope.launch { engine.unloadModel() }
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            activeLocalEngineRef?.get()?.shutdown()
            activeNetworkMonitorRef?.get()?.release()
        }
        super.onDestroy()
    }
}

@Composable
private fun MyAiAppRoot(
    launchIntent: Intent?,
    openAutomationOnLaunch: Boolean = false,
    onEngineReady: (LiteRtLmEngine) -> Unit = {},
    onNetworkMonitorReady: (NetworkMonitor) -> Unit = {}
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val scope = rememberCoroutineScope()

    var deps by remember { mutableStateOf<AppRuntimeDependencies?>(null) }
    var currentUser by remember { mutableStateOf<FirebaseUser?>(null) }

    // Pre-initialize App Check, Auth, Room, DataStore, Firestore, and ModelDownloadManager
    // off the Main Thread after Compose renders its first lightweight frame (<8ms),
    // preventing SurfaceSyncGroup 1000ms main-thread stalls on cold start.
    LaunchedEffect(appContext) {
        val loaded = withContext(Dispatchers.IO) {
            // App Check is already initialized synchronously in MainActivity.onCreate()
            val _ignoredIntent = launchIntent

            val prefsRepo = PreferencesRepository(appContext)
            val initialPrefs = runCatching { prefsRepo.preferencesFlow.first() }
                .getOrDefault(LocalAppPreferences())

            val databaseId = appContext.getString(R.string.firestore_database_id)
            val db = FirebaseFirestore.getInstance(databaseId).apply {
                runCatching {
                    firestoreSettings = firestoreSettings {
                        setLocalCacheSettings(PersistentCacheSettings.newBuilder().build())
                    }
                }
            }
            val networkMonitor = NetworkMonitor(appContext).also(onNetworkMonitorReady)
            val localEngine = LiteRtLmEngine(appContext).also(onEngineReady)
            val localDb = MyAiDatabase.getInstance(appContext)
            val modelDownloads = ModelDownloadManagerRegistry.getOrCreate(
                context = appContext,
                database = localDb,
                connectivityObserver = networkMonitor,
                onLlmReadyHook = { spec, file ->
                    val latestPreferGpu = runCatching { prefsRepo.preferencesFlow.first().preferGpuForLocalLlm }
                        .getOrDefault(initialPrefs.preferGpuForLocalLlm)
                    val verifiedSummary = localEngine.testModel(spec, file.absolutePath, latestPreferGpu).getOrThrow()
                    require(verifiedSummary.isNotBlank()) {
                        "Model initialized but returned empty inference output."
                    }
                }
            )
            val schedulerEngine = TaskSchedulerEngine(appContext, localDb)
            val socialManager = SocialMediaAutomationManager(appContext, localDb, schedulerEngine)
            val autonomousExecutor = AutonomousTaskExecutor(appContext, localDb, networkMonitor)
            val encryptionMgr = LocalEncryptionManager(appContext)
            val remoteChatRepo = ChatRepository(db)

            val authUser = runCatching { Firebase.auth.currentUser }.getOrNull()
            Pair(
                AppRuntimeDependencies(
                    prefsRepo = prefsRepo,
                    initialPrefs = initialPrefs,
                    firestore = db,
                    networkMonitor = networkMonitor,
                    localEngine = localEngine,
                    localDb = localDb,
                    modelDownloads = modelDownloads,
                    schedulerEngine = schedulerEngine,
                    socialManager = socialManager,
                    autonomousTaskExecutor = autonomousExecutor,
                    encryptionMgr = encryptionMgr,
                    remoteChatRepo = remoteChatRepo
                ),
                authUser
            )
        }
        loaded.first.autonomousTaskExecutor.observeConnectivityAndAutoRetry(this)
        launch(Dispatchers.IO) {
            runCatching { loaded.first.schedulerEngine.rescheduleAllPending() }
            runCatching { loaded.first.autonomousTaskExecutor.retryWaitingInternetTasks() }
        }
        currentUser = loaded.second
        deps = loaded.first
    }

    val runtimeDeps = deps
    if (runtimeDeps == null) {
        MyAiTheme(darkTheme = true) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
            )
        }
        return
    }

    val localPrefs by runtimeDeps.prefsRepo.preferencesFlow.collectAsStateWithLifecycle(
        initialValue = runtimeDeps.initialPrefs
    )

    DisposableEffect(runtimeDeps) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    MyAiTheme(darkTheme = localPrefs.darkMode) {
        val user = currentUser
        if (user == null) {
            AuthScreen(
                rememberDevice = localPrefs.rememberDevice,
                onToggleRememberDevice = { enabled ->
                    scope.launch { runtimeDeps.prefsRepo.updatePreferences(rememberDevice = enabled) }
                },
                onAuthSuccess = {
                    currentUser = Firebase.auth.currentUser
                }
            )
        } else {
            val uid = user.uid
            // Verify user session silently without forcing logout on offline/transient network errors
            LaunchedEffect(uid) {
                try {
                    user.reload().await()
                } catch (e: Exception) {
                    if (AuthSessionPolicy.isInvalidOrRevokedCredentialError(e)) {
                        signOut(
                            credentialManager = CredentialManager.create(context),
                            scope = scope
                        )
                    }
                }
            }

            var latestPrefs by remember { mutableStateOf(runtimeDeps.initialPrefs) }
            LaunchedEffect(runtimeDeps) {
                runtimeDeps.prefsRepo.preferencesFlow.collect { latestPrefs = it }
            }

            key(uid) {
                val chatViewModel: ChatViewModel = viewModel(
                    key = uid,
                    factory = viewModelFactory {
                        initializer {
                            val app = checkNotNull(this[APPLICATION_KEY]) {
                                "APPLICATION_KEY missing from CreationExtras"
                            }
                            val hybridRepository = HybridChatRepository(
                                localDb = runtimeDeps.localDb,
                                encryptionManager = runtimeDeps.encryptionMgr,
                                remoteStore = runtimeDeps.remoteChatRepo,
                                firestoreDb = runtimeDeps.firestore,
                                isOnlineProvider = { runtimeDeps.networkMonitor.status.value.isOnline },
                                isCloudSyncEnabledProvider = { latestPrefs.cloudSyncEnabled },
                                isEncryptionEnabledProvider = { latestPrefs.encryptLocalStorage }
                            )

                            ChatViewModel(
                                chatRepository = hybridRepository,
                                preferencesRepository = runtimeDeps.prefsRepo,
                                geminiAiService = GeminiAiService(),
                                currentUserId = uid,
                                userDisplayName = user.displayName ?: "MY AI User",
                                userEmail = user.email,
                                deviceActionResolver = { action ->
                                    DeviceActionHandler.buildProposal(app, action)
                                },
                                deviceActionExecutor = { action ->
                                    DeviceActionHandler.executeDeviceAction(app, action)
                                },
                                connectivityObserver = runtimeDeps.networkMonitor,
                                localInferenceClient = runtimeDeps.localEngine,
                                modelDownloadManager = runtimeDeps.modelDownloads,
                                hardwareProfileProvider = { DeviceHardwareEvaluator.evaluate(app) },
                                taskSchedulerEngine = runtimeDeps.schedulerEngine,
                                socialMediaAutomationManager = runtimeDeps.socialManager,
                                autonomousTaskExecutor = runtimeDeps.autonomousTaskExecutor,
                                ownsEngineLifecycle = false
                            )
                        }
                    }
                )

                ChatScreen(
                    viewModel = chatViewModel,
                    userDisplayName = user.displayName ?: "MY AI User",
                    userEmail = user.email,
                    openAutomationOnLaunch = openAutomationOnLaunch,
                    onSignOut = {
                        signOut(
                            credentialManager = CredentialManager.create(context),
                            scope = scope
                        )
                    }
                )
            }
        }
    }
}
