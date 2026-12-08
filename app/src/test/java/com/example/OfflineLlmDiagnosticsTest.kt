package com.example

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiAiService
import com.example.ai.local.ConversationTurnSeed
import com.example.ai.local.DeviceHardwareEvaluator
import com.example.ai.local.DeviceHardwareProfile
import com.example.ai.local.LiteRtLmEngine
import com.example.ai.local.LocalEngineLifecycle
import com.example.ai.local.LocalEngineState
import com.example.ai.local.LocalInferenceClient
import com.example.ai.local.LocalInferenceDebugInfo
import com.example.ai.local.LocalLlmModelSpec
import com.example.ai.local.LocalModelCatalog
import com.example.ai.local.LocalResponseSanitizer
import com.example.ai.local.ModelDownloadManager
import com.example.ai.local.OfflineConversationPolicy
import com.example.ai.local.StreamingThinkTagFilter
import com.example.connectivity.ConnectivityObserver
import com.example.connectivity.ConnectivityStatus
import com.example.data.AiEngineMode
import com.example.data.ChatMessage
import com.example.data.ChatStore
import com.example.data.Conversation
import com.example.data.LanguageDetector
import com.example.data.LocalAppPreferences
import com.example.data.PreferencesStore
import com.example.data.UserProfile
import com.example.data.local.MyAiDatabase
import com.example.ui.ChatViewModel
import com.example.ui.UiState
import com.example.ui.components.OfflineDebugTelemetryCard
import com.example.ui.theme.MyAiTheme
import com.google.firebase.Timestamp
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineLlmDiagnosticsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun streamingThinkTagFilter_stripsFragmentedThinkBlocks_andPreservesNormalText() {
        val filter = StreamingThinkTagFilter()
        val chunks = listOf(
            "<thi",
            "nk>Step 1: add 2 + 2.\nThis is internal.",
            "</thi",
            "nk>\n\n",
            "2 + 2 equals 4."
        )
        val emitted = StringBuilder()
        chunks.forEach { chunk ->
            emitted.append(filter.pushChunk(chunk))
        }
        emitted.append(filter.flushRemainder())

        assertEquals("2 + 2 equals 4.", emitted.toString())
        assertTrue(filter.skippedThoughtChars > 20)

        val comparisonFilter = StreamingThinkTagFilter()
        val mathOut = comparisonFilter.pushChunk("Note: 2 < 5 and 5 > 2.") + comparisonFilter.flushRemainder()
        assertEquals("Note: 2 < 5 and 5 > 2.", mathOut)
        assertEquals(0, comparisonFilter.skippedThoughtChars)

        val unclosedFilter = StreamingThinkTagFilter()
        val unclosedOut = unclosedFilter.pushChunk("<think>stuck thinking loop") + unclosedFilter.flushRemainder()
        assertEquals("", unclosedOut)
        assertTrue(unclosedFilter.skippedThoughtChars > 10)
    }

    @Test
    fun localResponseSanitizer_rejectsGenericOfflineGreeting_forRealPrompts() {
        val canned = "I am an offline model. How can I help you?"
        assertTrue(LocalResponseSanitizer.isDegenerateCannedGreeting("What is 2 + 2?", canned))
        assertTrue(LocalResponseSanitizer.isDegenerateCannedGreeting("Explain artificial intelligence.", canned))
        assertTrue(LocalResponseSanitizer.isDegenerateCannedGreeting("Write a short story about a cat.", canned))
        assertTrue(LocalResponseSanitizer.isDegenerateCannedGreeting("Translate Hello into Urdu.", canned))
        assertTrue(LocalResponseSanitizer.isDegenerateCannedGreeting("What is 2 + 2?", "   "))

        assertFalse(LocalResponseSanitizer.isDegenerateCannedGreeting("Hello!", canned))
        assertFalse(LocalResponseSanitizer.isDegenerateCannedGreeting("What is 2 + 2?", "4"))
        assertFalse(
            LocalResponseSanitizer.isDegenerateCannedGreeting(
                "Explain artificial intelligence.",
                "Artificial intelligence is software that learns patterns from data to solve tasks."
            )
        )
    }

    @Test
    fun hardwareEvaluator_flagsTightFreeRam_andComputesSafeThreadsAndContext() {
        assertEquals(4, DeviceHardwareEvaluator.recommendedCpuThreads(8))
        assertEquals(3, DeviceHardwareEvaluator.recommendedCpuThreads(4))
        assertEquals(2, DeviceHardwareEvaluator.recommendedCpuThreads(2))

        val gemma = LocalModelCatalog.findLlmById("gemma-4-e2b-it")!!
        val qwenInt4 = LocalModelCatalog.findLlmById("qwen3-0.6b-int4")!!

        val tightRamProfile = DeviceHardwareProfile(
            totalRamBytes = 6L * 1024L * 1024L * 1024L,
            availableRamBytes = (1.6 * 1024.0 * 1024.0 * 1024.0).toLong(),
            isLowMemory = false,
            availableStorageBytes = 10L * 1024L * 1024L * 1024L,
            cpuCores = 8,
            supportedAbis = listOf("arm64-v8a"),
            supportsArm64 = true,
            supportsLiteRtNativeAbi = true,
            supportsOpenClGpuHint = true,
            recommendedLlmModelId = qwenInt4.id,
            compatibilitySummary = "6.0 GB RAM (1.6 GB free)"
        )

        val gemmaCompat = DeviceHardwareEvaluator.evaluateModelCompatibility(gemma, tightRamProfile)
        assertTrue(gemmaCompat.isCompatible)
        assertNotNull(gemmaCompat.ramWarning)
        assertTrue(gemmaCompat.ramWarning!!.contains("Tight free RAM", ignoreCase = true))

        val qwenHealthyProfile = tightRamProfile.copy(
            availableRamBytes = 3L * 1024L * 1024L * 1024L
        )
        val qwenCompat = DeviceHardwareEvaluator.evaluateModelCompatibility(qwenInt4, qwenHealthyProfile)
        assertTrue(qwenCompat.isCompatible)
        assertNull(qwenCompat.ramWarning)

        assertEquals(1536, DeviceHardwareEvaluator.recommendedMaxContextTokens(4096, tightRamProfile))
        assertEquals(3072, DeviceHardwareEvaluator.recommendedMaxContextTokens(4096, qwenHealthyProfile))
    }

    @Test
    fun offlineSystemInstruction_andKvReusePolicy_avoidBloatedPrefillLoops() {
        val urduLang = LanguageDetector.detectLanguage("ہیلو")
        val sys = LiteRtLmEngine.buildOfflineSystemInstruction(
            preferredLanguageCode = "ur",
            detectedLanguage = urduLang,
            customInstructions = "",
            memoryNotes = emptyList(),
            isVoiceMode = false
        )
        assertTrue(sys.contains("ANTI-ECHO RULE"))
        assertTrue(sys.contains("practical"))
        assertTrue(sys.contains("اردو"))
        assertTrue(sys.contains("Devanagari"))
        assertFalse(sys.contains("offline model", ignoreCase = true))
        assertTrue("System prompt should stay concise (< 400 chars), got ${sys.length}", sys.length < 400)

        assertEquals(
            "What is 2 + 2?",
            LiteRtLmEngine.buildOfflineContextualPrompt(
                listOf(ChatMessage(role = "user", content = "Earlier"), ChatMessage(role = "model", content = "Reply")),
                "  What is 2 + 2?  "
            )
        )

        val window = listOf(
            ConversationTurnSeed("user", "What is 2 + 2?"),
            ConversationTurnSeed("model", "4")
        )
        assertTrue(
            OfflineConversationPolicy.shouldReuseConversation(
                hasActiveConversation = true,
                activeModelPath = "/models/qwen3.litertlm",
                requestedModelPath = "/models/qwen3.litertlm",
                activeSystemInstruction = sys,
                requestedSystemInstruction = sys,
                activeConversationKey = "conv-1",
                requestedConversationKey = "conv-1",
                activeHistorySnapshot = window,
                incomingHistoryWindow = window,
                currentContextTokensUsed = 320,
                maxContextTokens = 2048
            )
        )
        // Regenerated / edited history mismatch must reset KV cache
        assertFalse(
            OfflineConversationPolicy.shouldReuseConversation(
                hasActiveConversation = true,
                activeModelPath = "/models/qwen3.litertlm",
                requestedModelPath = "/models/qwen3.litertlm",
                activeSystemInstruction = sys,
                requestedSystemInstruction = sys,
                activeConversationKey = "conv-1",
                requestedConversationKey = "conv-1",
                activeHistorySnapshot = window,
                incomingHistoryWindow = emptyList(),
                currentContextTokensUsed = 320,
                maxContextTokens = 2048
            )
        )
        // Approaching context window cap (>= 75%) must reset KV cache cleanly
        assertFalse(
            OfflineConversationPolicy.shouldReuseConversation(
                hasActiveConversation = true,
                activeModelPath = "/models/qwen3.litertlm",
                requestedModelPath = "/models/qwen3.litertlm",
                activeSystemInstruction = sys,
                requestedSystemInstruction = sys,
                activeConversationKey = "conv-1",
                requestedConversationKey = "conv-1",
                activeHistorySnapshot = window,
                incomingHistoryWindow = window,
                currentContextTokensUsed = 1600,
                maxContextTokens = 2048
            )
        )
    }

    @Test
    fun offlineChatViewModel_streamsDistinctContextAwareAnswersAndUpdatesTelemetry() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MyAiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val connectivity = object : ConnectivityObserver {
            private val st = MutableStateFlow(ConnectivityStatus(isOnline = false))
            override val status: StateFlow<ConnectivityStatus> = st.asStateFlow()
            override fun refresh(): ConnectivityStatus = st.value
        }
        val manager = ModelDownloadManager(
            context = context,
            database = db,
            connectivityObserver = connectivity,
            autoStartForegroundService = false,
            hardwareEvaluator = {
                DeviceHardwareProfile(
                    totalRamBytes = 8L * 1024L * 1024L * 1024L,
                    availableRamBytes = 4L * 1024L * 1024L * 1024L,
                    isLowMemory = false,
                    availableStorageBytes = 20L * 1024L * 1024L * 1024L,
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

        val validModelFile = File(context.cacheDir, "diag-qwen3-test.litertlm").apply {
            writeBytes(ByteArray(2048).also { bytes ->
                "LITERTLM".toByteArray().copyInto(bytes)
            })
        }
        val customSpec = manager.importLocalLlmUri(Uri.fromFile(validModelFile)).getOrThrow()

        val recordedPrompts = mutableListOf<String>()
        val telemetryClient = object : LocalInferenceClient {
            private val _st = MutableStateFlow(LocalEngineState(lifecycle = LocalEngineLifecycle.READY))
            override val state: StateFlow<LocalEngineState> = _st.asStateFlow()

            private val _dbg = MutableStateFlow(LocalInferenceDebugInfo())
            override val debugInfo: StateFlow<LocalInferenceDebugInfo> = _dbg.asStateFlow()

            override suspend fun loadModel(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean) = Result.success(Unit)
            override suspend fun testModel(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean) = Result.success("Verified (CPU): OK")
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
            ): Flow<String> = streamReply(spec, modelPath, preferGpu, systemInstruction, historyMessages, userPrompt, "", false)

            override fun streamReply(
                spec: LocalLlmModelSpec,
                modelPath: String,
                preferGpu: Boolean,
                systemInstruction: String,
                historyMessages: List<ChatMessage>,
                userPrompt: String,
                conversationKey: String,
                isVoiceMode: Boolean
            ): Flow<String> = flow {
                recordedPrompts += userPrompt
                val tokens = when {
                    userPrompt.contains("2 + 2") -> listOf("2 + 2 ", "equals 4.")
                    userPrompt.contains("artificial intelligence", ignoreCase = true) ->
                        listOf("Artificial intelligence ", "allows computers to learn patterns and solve tasks.")
                    userPrompt.contains("cat", ignoreCase = true) ->
                        listOf("Milo the orange cat ", "chased moonbeams across the quiet rooftop.")
                    userPrompt.contains("Urdu", ignoreCase = true) ->
                        listOf("Hello in Urdu ", "is ہیلو / السلام علیکم.")
                    else -> listOf("Direct answer: ", userPrompt)
                }
                tokens.forEach { emit(it) }
                _dbg.value = LocalInferenceDebugInfo(
                    modelId = spec.id,
                    modelName = spec.name,
                    quantization = spec.quantization,
                    backendUsed = "CPU (4 threads)",
                    cpuThreads = 4,
                    supportsThinking = true,
                    thinkingEnabled = false,
                    maxContextTokensConfigured = 2048,
                    maxOutputTokensConfigured = 512,
                    conversationReused = historyMessages.isNotEmpty(),
                    conversationId = conversationKey,
                    totalConversationTokens = 48 + recordedPrompts.size * 20,
                    modelInitTimeMs = 140L,
                    inferenceStartEpochMs = System.currentTimeMillis(),
                    timeToFirstTokenMs = 85L,
                    promptTokenCount = 24,
                    generatedTokenCount = 14,
                    prefillTokensPerSec = 42.5f,
                    decodeTokensPerSec = 18.4f,
                    totalResponseTimeMs = 760L,
                    lastPromptPreview = userPrompt
                )
            }
        }

        val verifyRes = manager.verifyAndTestModel(customSpec.id) { s, f ->
            telemetryClient.testModel(s, f.absolutePath, false)
        }
        assertTrue(verifyRes.isSuccess)

        val prefs = DiagFakePreferencesStore()
        prefs.updatePreferences(
            engineMode = AiEngineMode.OFFLINE_ONLY.name,
            selectedLocalModelId = customSpec.id
        )
        val chatStore = DiagFakeChatStore()
        val vm = ChatViewModel(
            chatRepository = chatStore,
            preferencesRepository = prefs,
            geminiAiService = GeminiAiService(),
            currentUserId = "diag-user",
            userDisplayName = "Tester",
            userEmail = null,
            connectivityObserver = connectivity,
            localInferenceClient = telemetryClient,
            modelDownloadManager = manager
        )
        val msgJob = CoroutineScope(Dispatchers.Main.immediate).launch { vm.messagesState.collect {} }
        val dbgJob = CoroutineScope(Dispatchers.Main.immediate).launch { vm.localDebugInfo.collect {} }

        try {
            val testPrompts = listOf(
                "What is 2 + 2?",
                "Explain artificial intelligence.",
                "Write a short story about a cat.",
                "Translate Hello into Urdu."
            )
            testPrompts.forEachIndexed { idx, prompt ->
                vm.sendMessage(prompt)
                withTimeout(5_000L) {
                    while (true) {
                        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                        val msgs = (vm.messagesState.value as? UiState.Success)?.data.orEmpty()
                        if (!vm.isGenerating.value && msgs.count { it.role == "model" } >= idx + 1) break
                        delay(20L)
                    }
                }
            }

            assertEquals(testPrompts, recordedPrompts)
            val modelReplies = ((vm.messagesState.value as UiState.Success).data)
                .filter { it.role == "model" }
                .map { it.content }
            assertEquals(4, modelReplies.size)
            assertEquals(4, modelReplies.toSet().size)
            assertTrue(modelReplies[0].contains("4"))
            assertTrue(modelReplies[1].contains("Artificial intelligence"))
            assertTrue(modelReplies[2].contains("cat"))
            assertTrue(modelReplies[3].contains("ہیلو"))
            assertNotEquals(modelReplies[0], modelReplies[1])

            val latestTelemetry = vm.localDebugInfo.value
            assertEquals(140L, latestTelemetry.modelInitTimeMs)
            assertEquals(24, latestTelemetry.promptTokenCount)
            assertEquals(14, latestTelemetry.generatedTokenCount)
            assertTrue(latestTelemetry.decodeTokensPerSec > 10f)
            assertTrue(latestTelemetry.conversationReused)
        } finally {
            msgJob.cancel()
            dbgJob.cancel()
            validModelFile.delete()
            db.close()
        }
    }

    @Test
    fun offlineDebugTelemetryCard_displaysMetricsAndWarnings() {
        val sampleDebug = LocalInferenceDebugInfo(
            modelId = "qwen3-0.6b-int4",
            modelName = "Qwen3 0.6B (Compact INT4)",
            quantization = "INT4",
            backendUsed = "CPU (4 threads)",
            cpuThreads = 4,
            supportsThinking = true,
            thinkingEnabled = false,
            maxContextTokensConfigured = 2048,
            conversationReused = true,
            totalConversationTokens = 128,
            modelInitTimeMs = 420L,
            inferenceStartEpochMs = 1_700_000_000_000L,
            timeToFirstTokenMs = 180L,
            promptTokenCount = 46,
            generatedTokenCount = 38,
            prefillTokensPerSec = 55.2f,
            decodeTokensPerSec = 19.6f,
            totalResponseTimeMs = 2120L,
            hardwareWarning = "Tight free RAM: 1.5 GB free"
        )

        composeRule.setContent {
            MyAiTheme(darkTheme = true) {
                OfflineDebugTelemetryCard(
                    debugInfo = sampleDebug,
                    engineState = LocalEngineState(lifecycle = LocalEngineLifecycle.READY)
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("offline_debug_telemetry_card").assertIsDisplayed()
        composeRule.onNodeWithText("420ms").assertIsDisplayed()
        composeRule.onNodeWithText("2.12s").assertIsDisplayed()
        composeRule.onNodeWithText("46").assertIsDisplayed()
        composeRule.onNodeWithText("38").assertIsDisplayed()
        composeRule.onNodeWithText("19.6 tok/s").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_telemetry_ram_warning").assertIsDisplayed()
    }
}

private class DiagFakePreferencesStore : PreferencesStore {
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

private class DiagFakeChatStore : ChatStore {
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
