package com.example

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AiBackendClient
import com.example.ai.GeminiAiService
import com.example.ai.local.DeviceHardwareEvaluator
import com.example.ai.local.DeviceHardwareProfile
import com.example.ai.local.LocalEngineLifecycle
import com.example.ai.local.LocalEngineState
import com.example.ai.local.LocalInferenceClient
import com.example.ai.local.LocalLlmModelSpec
import com.example.ai.local.LocalModelCatalog
import com.example.ai.local.ModelDownloadManager
import com.example.ai.local.ModelVerificationStatus
import com.example.ai.local.OfflineThinkingPolicy
import com.example.connectivity.ConnectivityObserver
import com.example.connectivity.ConnectivityStatus
import com.example.data.AiEngineMode
import com.example.data.ChatMessage
import com.example.data.ChatStore
import com.example.data.Conversation
import com.example.data.LocalAppPreferences
import com.example.data.PreferencesStore
import com.example.data.UserProfile
import com.example.data.local.MyAiDatabase
import com.example.firebase.AppCheckStatus
import com.example.firebase.getActiveAppCheckDebugToken
import com.example.firebase.getSavedAppCheckDebugToken
import com.example.firebase.regenerateAppCheckDebugToken
import com.example.firebase.saveCustomAppCheckDebugToken
import com.example.ui.ChatViewModel
import com.example.ui.UiState
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.Timestamp
import com.google.firebase.ai.type.Content
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppCheckAndQwen3FixesTest {

    private fun ensureTestFirebaseApp(context: Context) {
        if (FirebaseApp.getApps(context).isEmpty()) {
            val options = FirebaseOptions.Builder()
                .setApplicationId("1:1234567890:android:abcdef123456")
                .setApiKey("test-api-key-placeholder")
                .setProjectId("test-myai-project")
                .build()
            FirebaseApp.initializeApp(context, options)
        }
    }

    @Test
    fun appCheckDebugToken_savesPersistsAndRegeneratesInDebugBuild() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ensureTestFirebaseApp(context)

        val customToken = "11111111-2222-3333-4444-555555555555"
        val saved = saveCustomAppCheckDebugToken(context, customToken)
        assertTrue("Expected BuildConfig.DEBUG to be true in debug unit tests", BuildConfig.DEBUG)
        assertEquals(customToken, saved)
        assertEquals(customToken, getSavedAppCheckDebugToken(context))
        assertEquals(customToken, getActiveAppCheckDebugToken(context))
        assertEquals(customToken, AppCheckStatus.activeDebugToken)

        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        val storePrefs = context.getSharedPreferences(
            "com.google.firebase.appcheck.debug.store.$persistenceKey",
            Context.MODE_PRIVATE
        )
        assertEquals(
            customToken,
            storePrefs.getString("com.google.firebase.appcheck.debug.DEBUG_SECRET", null)
        )

        val regenerated = regenerateAppCheckDebugToken(context)
        assertNotNull(regenerated)
        assertNotEquals(customToken, regenerated)
        assertEquals(regenerated, getActiveAppCheckDebugToken(context))
        assertEquals(
            regenerated,
            storePrefs.getString("com.google.firebase.appcheck.debug.DEBUG_SECRET", null)
        )
    }

    @Test
    fun hardwareEvaluator_neverRecommendsInt8OrGemmaWhenFreeRamIsLow_andBlocksUnsafeLoads() {
        val gb10 = 10L * 1024L * 1024L * 1024L

        // 4 GB phone with only 1.1 GB free -> MUST pick INT4, NOT INT8
        assertEquals(
            "qwen3-0.6b-int4",
            DeviceHardwareEvaluator.selectRecommendedModelId(
                totalRamGb = 4.0,
                availableRamGb = 1.1,
                isLowMemory = false,
                availableStorageBytes = gb10
            )
        )
        // 6 GB phone in Low Memory state -> MUST pick INT4
        assertEquals(
            "qwen3-0.6b-int4",
            DeviceHardwareEvaluator.selectRecommendedModelId(
                totalRamGb = 6.0,
                availableRamGb = 2.0,
                isLowMemory = true,
                availableStorageBytes = gb10
            )
        )
        // 4 GB phone with ample free RAM (2.5 GB) -> INT8 allowed
        assertEquals(
            "qwen3-0.6b-int8",
            DeviceHardwareEvaluator.selectRecommendedModelId(
                totalRamGb = 4.0,
                availableRamGb = 2.5,
                isLowMemory = false,
                availableStorageBytes = gb10
            )
        )
        // 8 GB phone with ample free RAM (4.5 GB) -> Gemma 4 E2B allowed
        assertEquals(
            "gemma-4-e2b-it",
            DeviceHardwareEvaluator.selectRecommendedModelId(
                totalRamGb = 8.0,
                availableRamGb = 4.5,
                isLowMemory = false,
                availableStorageBytes = gb10
            )
        )

        val qwenInt4 = LocalModelCatalog.findLlmById("qwen3-0.6b-int4")!!
        val qwenInt8 = LocalModelCatalog.findLlmById("qwen3-0.6b-int8")!!

        val criticalLowRamProfile = DeviceHardwareProfile(
            totalRamBytes = 4L * 1024L * 1024L * 1024L,
            availableRamBytes = (0.60 * 1024.0 * 1024.0 * 1024.0).toLong(),
            isLowMemory = false,
            availableStorageBytes = gb10,
            cpuCores = 8,
            supportedAbis = listOf("arm64-v8a"),
            supportsArm64 = true,
            supportsLiteRtNativeAbi = true,
            supportsOpenClGpuHint = false,
            recommendedLlmModelId = "qwen3-0.6b-int4",
            compatibilitySummary = "4.0 GB RAM (0.6 GB free)"
        )
        val int4Guard = DeviceHardwareEvaluator.evaluateLoadMemoryGuard(qwenInt4, criticalLowRamProfile)
        assertFalse(int4Guard.isCompatible)
        assertTrue(int4Guard.blockingReason!!.contains("Not enough free RAM", ignoreCase = true))

        val tightForInt8Profile = criticalLowRamProfile.copy(
            availableRamBytes = (1.05 * 1024.0 * 1024.0 * 1024.0).toLong()
        )
        assertTrue(DeviceHardwareEvaluator.evaluateLoadMemoryGuard(qwenInt4, tightForInt8Profile).isCompatible)
        val int8Guard = DeviceHardwareEvaluator.evaluateLoadMemoryGuard(qwenInt8, tightForInt8Profile)
        assertFalse(int8Guard.isCompatible)
        assertTrue(int8Guard.blockingReason!!.contains("INT4", ignoreCase = true))
    }

    @Test
    fun offlineThinkingPolicy_detectsQwen3AndExtractsChannelDiagnostics() {
        assertTrue(
            OfflineThinkingPolicy.shouldDisableThinkingByDefault(
                modelId = "qwen3-0.6b-int4",
                fileName = "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
                modelReportedThinking = false
            )
        )
        assertTrue(
            OfflineThinkingPolicy.shouldDisableThinkingByDefault(
                modelId = "custom-1234",
                fileName = "my_qwen3_build.litertlm",
                modelReportedThinking = false
            )
        )
        assertTrue(
            OfflineThinkingPolicy.shouldDisableThinkingByDefault(
                modelId = "gemma-4-e2b-it",
                fileName = "gemma-4-E2B-it.litertlm",
                modelReportedThinking = true
            )
        )
        assertFalse(
            OfflineThinkingPolicy.shouldDisableThinkingByDefault(
                modelId = "custom-plain-llm",
                fileName = "plain.litertlm",
                modelReportedThinking = false
            )
        )

        val thoughtOnly = OfflineThinkingPolicy.extractMessageDiagnostics(
            textParts = emptyList(),
            channels = mapOf("thought" to "Let me reason about Hi...")
        )
        assertEquals("", thoughtOnly.text)
        assertTrue(thoughtOnly.thoughtChannelChars > 10)
        assertFalse(thoughtOnly.usedFallbackChannel)

        val salvagedFinal = OfflineThinkingPolicy.extractMessageDiagnostics(
            textParts = emptyList(),
            channels = mapOf("thought" to "thinking", "final" to "Hello! How can I help?")
        )
        assertEquals("Hello! How can I help?", salvagedFinal.text)
        assertEquals(8, salvagedFinal.thoughtChannelChars)
        assertTrue(salvagedFinal.usedFallbackChannel)
    }

    @Test
    fun verifyAndTestModel_neverMarksVerifiedReadyWhenInferenceReturnsEmptyOutput() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MyAiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val manager = ModelDownloadManager(
            context = context,
            database = db,
            autoStartForegroundService = false,
            hardwareEvaluator = {
                DeviceHardwareProfile(
                    totalRamBytes = 6L * 1024L * 1024L * 1024L,
                    availableRamBytes = 3L * 1024L * 1024L * 1024L,
                    isLowMemory = false,
                    availableStorageBytes = 10L * 1024L * 1024L * 1024L,
                    cpuCores = 8,
                    supportedAbis = listOf("arm64-v8a"),
                    supportsArm64 = true,
                    supportsLiteRtNativeAbi = true,
                    supportsOpenClGpuHint = true,
                    recommendedLlmModelId = "qwen3-0.6b-int4",
                    compatibilitySummary = "OK"
                )
            }
        )
        val tempFile = File(context.cacheDir, "empty-out-qwen3.litertlm").apply {
            writeBytes(ByteArray(2048).also { "LITERTLM".toByteArray().copyInto(it) })
        }
        try {
            val spec = manager.importLocalLlmUri(Uri.fromFile(tempFile)).getOrThrow()
            val blankResult = manager.verifyAndTestModel(spec.id) { _, _ ->
                Result.success("   ")
            }
            assertTrue(blankResult.isFailure)
            val info = manager.getInstalledLlmInfo(spec.id)
            assertNotNull(info)
            assertEquals(ModelVerificationStatus.FAILED, info!!.verificationStatus)
            assertFalse(info.isVerifiedAndSelectable)

            val realResult = manager.verifyAndTestModel(spec.id) { _, _ ->
                Result.success("Verified (CPU) in 320ms on \"Hi\": \"Hello!\"")
            }
            assertTrue(realResult.isSuccess)
            val verifiedInfo = manager.getInstalledLlmInfo(spec.id)
            assertEquals(ModelVerificationStatus.VERIFIED_READY, verifiedInfo!!.verificationStatus)
            assertTrue(verifiedInfo.isVerifiedAndSelectable)
        } finally {
            tempFile.delete()
            db.close()
        }
    }

    @Test
    fun onlineAndOfflineModes_operateIndependently_andReportAppCheck403Clearly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MyAiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val onlineState = MutableStateFlow(ConnectivityStatus(isOnline = true))
        val connectivity = object : ConnectivityObserver {
            override val status: StateFlow<ConnectivityStatus> = onlineState.asStateFlow()
            override fun refresh(): ConnectivityStatus = onlineState.value
        }

        // 1) ONLINE_ONLY succeeds with NO offline model installed
        val onlineOkBackend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                emit("Online reply to Hi.")
            }
            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String = "Online reply to Hi."
        }
        val prefsOnline = TestPrefsStore().apply {
            updatePreferences(engineMode = AiEngineMode.ONLINE_ONLY.name)
        }
        val chatOnline = TestChatStore()
        val onlineVm = ChatViewModel(
            chatRepository = chatOnline,
            preferencesRepository = prefsOnline,
            geminiAiService = GeminiAiService(onlineOkBackend),
            currentUserId = "u1",
            userDisplayName = "User",
            userEmail = null,
            connectivityObserver = connectivity,
            localInferenceClient = null,
            modelDownloadManager = null
        )
        val job1 = CoroutineScope(Dispatchers.Main.immediate).launch { onlineVm.messagesState.collect {} }
        try {
            onlineVm.sendMessage("Hi")
            withTimeout(5_000L) {
                while (true) {
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    val msgs = (onlineVm.messagesState.value as? UiState.Success)?.data.orEmpty()
                    if (!onlineVm.isGenerating.value && msgs.any { it.role == "model" }) break
                    delay(20L)
                }
            }
            val reply = (onlineVm.messagesState.value as UiState.Success).data.first { it.role == "model" }.content
            assertEquals("Online reply to Hi.", reply)
        } finally {
            job1.cancel()
        }

        // 2) ONLINE_ONLY with HTTP 403 App Check surfaces explicit registration guidance (no silent mode mix)
        val appCheck403Backend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                throw IllegalStateException("HTTP 403 App Check token is invalid")
            }
            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String = throw IllegalStateException("HTTP 403 App Check token is invalid")
        }
        val rejectedVm = ChatViewModel(
            chatRepository = TestChatStore(),
            preferencesRepository = prefsOnline,
            geminiAiService = GeminiAiService(appCheck403Backend),
            currentUserId = "u2",
            userDisplayName = "User",
            userEmail = null,
            connectivityObserver = connectivity,
            localInferenceClient = null,
            modelDownloadManager = null
        )
        try {
            rejectedVm.sendMessage("Hello")
            withTimeout(5_000L) {
                while (true) {
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    if (!rejectedVm.isGenerating.value && rejectedVm.aiError.value != null) break
                    delay(20L)
                }
            }
            assertTrue(rejectedVm.aiError.value!!.contains("App Check", ignoreCase = true))
            assertTrue(rejectedVm.aiError.value!!.contains("Debug Token", ignoreCase = true))
        } finally {
            // 3) OFFLINE_ONLY works with zero internet for both "Hi" and "Hello"
            onlineState.value = ConnectivityStatus(isOnline = false)
            val manager = ModelDownloadManager(
                context = context,
                database = db,
                connectivityObserver = connectivity,
                autoStartForegroundService = false,
                hardwareEvaluator = {
                    DeviceHardwareProfile(
                        totalRamBytes = 6L * 1024L * 1024L * 1024L,
                        availableRamBytes = 3L * 1024L * 1024L * 1024L,
                        isLowMemory = false,
                        availableStorageBytes = 10L * 1024L * 1024L * 1024L,
                        cpuCores = 8,
                        supportedAbis = listOf("arm64-v8a"),
                        supportsArm64 = true,
                        supportsLiteRtNativeAbi = true,
                        supportsOpenClGpuHint = true,
                        recommendedLlmModelId = "qwen3-0.6b-int4",
                        compatibilitySummary = "OK"
                    )
                }
            )
            val modelFile = File(context.cacheDir, "qwen3-independent-offline.litertlm").apply {
                writeBytes(ByteArray(2048).also { "LITERTLM".toByteArray().copyInto(it) })
            }
            val spec = manager.importLocalLlmUri(Uri.fromFile(modelFile)).getOrThrow()
            manager.verifyAndTestModel(spec.id) { _, _ -> Result.success("Verified: Hello!") }.getOrThrow()

            val fakeLocal = object : LocalInferenceClient {
                private val _st = MutableStateFlow(LocalEngineState(lifecycle = LocalEngineLifecycle.READY))
                override val state: StateFlow<LocalEngineState> = _st.asStateFlow()
                override suspend fun loadModel(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean) = Result.success(Unit)
                override suspend fun testModel(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean) = Result.success("Verified: Hello!")
                override suspend fun unloadModel() {}
                override fun cancelCurrentGeneration() {}
                override fun shutdown() {}
                override fun streamReply(
                    spec: LocalLlmModelSpec,
                    modelPath: String,
                    preferGpu: Boolean,
                    systemInstruction: String,
                    historyMessages: List<ChatMessage>,
                    userPrompt: String
                ): Flow<String> = flow {
                    emit(if (userPrompt.equals("Hi", true)) "Hi there! Offline Qwen3 is ready." else "Hello! Ask me anything offline.")
                }
            }
            val prefsOffline = TestPrefsStore().apply {
                updatePreferences(engineMode = AiEngineMode.OFFLINE_ONLY.name, selectedLocalModelId = spec.id)
            }
            val offlineVm = ChatViewModel(
                chatRepository = TestChatStore(),
                preferencesRepository = prefsOffline,
                geminiAiService = GeminiAiService(appCheck403Backend),
                currentUserId = "u3",
                userDisplayName = "User",
                userEmail = null,
                connectivityObserver = connectivity,
                localInferenceClient = fakeLocal,
                modelDownloadManager = manager
            )
            val job3 = CoroutineScope(Dispatchers.Main.immediate).launch { offlineVm.messagesState.collect {} }
            try {
                listOf("Hi", "Hello").forEachIndexed { idx, prompt ->
                    offlineVm.sendMessage(prompt)
                    withTimeout(5_000L) {
                        while (true) {
                            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                            val msgs = (offlineVm.messagesState.value as? UiState.Success)?.data.orEmpty()
                            if (!offlineVm.isGenerating.value && msgs.count { it.role == "model" } >= idx + 1) break
                            delay(20L)
                        }
                    }
                }
                val replies = (offlineVm.messagesState.value as UiState.Success).data
                    .filter { it.role == "model" }
                    .map { it.content }
                assertEquals(2, replies.size)
                assertNotEquals(replies[0], replies[1])
                assertTrue(replies[0].contains("Hi there"))
                assertTrue(replies[1].contains("Hello!"))
            } finally {
                job3.cancel()
                modelFile.delete()
                db.close()
            }
        }
    }
}

private class TestPrefsStore : PreferencesStore {
    private val flow = MutableStateFlow(LocalAppPreferences())
    override val preferencesFlow: Flow<LocalAppPreferences> = flow
    override suspend fun updatePreferences(
        darkMode: Boolean?,
        preferredLanguage: String?,
        preferredModel: String?,
        autoSpeakResponses: Boolean?,
        streamResponses: Boolean?,
        speechRate: Double?,
        rememberDevice: Boolean?,
        engineMode: String?,
        selectedLocalModelId: String?,
        preferGpuForLocalLlm: Boolean?,
        cloudSyncEnabled: Boolean?,
        encryptLocalStorage: Boolean?,
        useOfflineVoiceEngine: Boolean?,
        wakeWordEnabled: Boolean?,
        selectedTtsVoiceName: String?,
        googleSearchGrounding: Boolean?,
        customInstructions: String?,
        wifiOnlyDownloads: Boolean?
    ) {
        val c = flow.value
        flow.value = c.copy(
            darkMode = darkMode ?: c.darkMode,
            preferredLanguage = preferredLanguage ?: c.preferredLanguage,
            preferredModel = preferredModel ?: c.preferredModel,
            autoSpeakResponses = autoSpeakResponses ?: c.autoSpeakResponses,
            streamResponses = streamResponses ?: c.streamResponses,
            speechRate = speechRate ?: c.speechRate,
            rememberDevice = rememberDevice ?: c.rememberDevice,
            engineMode = engineMode ?: c.engineMode,
            selectedLocalModelId = selectedLocalModelId ?: c.selectedLocalModelId,
            preferGpuForLocalLlm = preferGpuForLocalLlm ?: c.preferGpuForLocalLlm,
            cloudSyncEnabled = cloudSyncEnabled ?: c.cloudSyncEnabled,
            encryptLocalStorage = encryptLocalStorage ?: c.encryptLocalStorage,
            useOfflineVoiceEngine = useOfflineVoiceEngine ?: c.useOfflineVoiceEngine,
            wakeWordEnabled = wakeWordEnabled ?: c.wakeWordEnabled,
            selectedTtsVoiceName = selectedTtsVoiceName ?: c.selectedTtsVoiceName,
            googleSearchGrounding = googleSearchGrounding ?: c.googleSearchGrounding,
            customInstructions = customInstructions ?: c.customInstructions,
            wifiOnlyDownloads = wifiOnlyDownloads ?: c.wifiOnlyDownloads
        )
    }
}

private class TestChatStore : ChatStore {
    private val conversations = MutableStateFlow<List<Conversation>>(emptyList())
    private val messagesByConv = mutableMapOf<String, MutableStateFlow<List<ChatMessage>>>()
    private var nextConvId = 1
    private var nextMsgId = 1

    override fun observeUserProfile(userId: String): Flow<UserProfile?> = flowOf(null)
    override suspend fun ensureUserProfile(userId: String, displayName: String, email: String?, defaults: LocalAppPreferences) = Result.success(Unit)
    override suspend fun updateUserPreferences(userId: String, preferredLanguage: String?, preferredModel: String?, darkMode: Boolean?, autoSpeakResponses: Boolean?, streamResponses: Boolean?, speechRate: Double?) = Result.success(Unit)
    override fun observeConversations(userId: String): Flow<List<Conversation>> = conversations
    override fun observeMessages(userId: String, conversationId: String): Flow<List<ChatMessage>> =
        messagesByConv.getOrPut(conversationId) { MutableStateFlow(emptyList()) }

    override suspend fun createConversation(userId: String, title: String, folder: String, modelName: String): Result<String> {
        val id = "conv-${nextConvId++}"
        val now = Timestamp.now()
        conversations.value = conversations.value + Conversation(id = id, userId = userId, title = title, folder = folder, modelName = modelName, createdAt = now, updatedAt = now)
        messagesByConv.getOrPut(id) { MutableStateFlow(emptyList()) }
        return Result.success(id)
    }

    override suspend fun updateConversationMeta(userId: String, conversationId: String, title: String?, folder: String?, pinned: Boolean?, modelName: String?, lastMessagePreview: String?, messageCount: Long?) = Result.success(Unit)

    override suspend fun addMessage(userId: String, conversationId: String, role: String, content: String, attachmentNames: List<String>, attachmentTypes: List<String>, languageCode: String): Result<String> {
        val id = "msg-${nextMsgId++}"
        val flow = messagesByConv.getOrPut(conversationId) { MutableStateFlow(emptyList()) }
        val now = Timestamp.now()
        flow.value = flow.value + ChatMessage(id = id, userId = userId, conversationId = conversationId, role = role, content = content, attachmentNames = attachmentNames, attachmentTypes = attachmentTypes, languageCode = languageCode, createdAt = now, updatedAt = now)
        return Result.success(id)
    }

    override suspend fun updateMessageContent(userId: String, conversationId: String, messageId: String, content: String, languageCode: String, edited: Boolean) = Result.success(Unit)
    override suspend fun deleteMessagesByIds(userId: String, conversationId: String, messageIds: List<String>) = Result.success(Unit)
    override suspend fun deleteConversation(userId: String, conversationId: String) = Result.success(Unit)
    override suspend fun clearAllHistory(userId: String) = Result.success(Unit)
}
