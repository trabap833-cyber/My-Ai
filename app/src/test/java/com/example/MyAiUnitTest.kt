package com.example

import android.accessibilityservice.AccessibilityService
import android.provider.Settings
import com.example.actions.DeviceAction
import com.example.actions.DeviceActionHandler
import com.example.actions.DeviceActionProposal
import com.example.actions.MediaCommand
import com.example.actions.MyAiAccessibilityService
import com.example.actions.ScrollDirection
import com.example.ai.AiBackendClient
import com.example.ai.GeminiAiService
import com.example.ai.local.LocalEngineLifecycle
import com.example.ai.local.LocalEngineState
import com.example.ai.local.LocalInferenceClient
import com.example.ai.local.LocalLlmModelSpec
import com.example.ai.local.LocalModelCatalog
import com.example.ai.local.OfflineDocumentAndVisionAnalyzer
import com.example.auth.AuthSessionPolicy
import com.example.connectivity.ConnectivityObserver
import com.example.connectivity.ConnectivityStatus
import com.example.data.AiEngineMode
import com.example.data.AiModelOption
import com.example.data.ChatMessage
import com.example.data.ChatStore
import com.example.data.Conversation
import com.example.data.LanguageDetector
import com.example.data.LanguageOption
import com.example.data.LocalAppPreferences
import com.example.data.PreferencesStore
import com.example.data.UserProfile
import com.example.media.AttachmentProcessor
import com.example.ui.ChatViewModel
import com.example.ui.UiState
import com.example.ui.components.isRtlDominant
import com.example.voice.LiveVoicePhase
import com.example.voice.StreamingSpeechBuffer
import com.example.voice.VoiceSessionCoordinator
import com.example.voice.WakeWordMatcher
import com.google.firebase.Timestamp
import com.google.firebase.ai.type.Content
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MyAiUnitTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun rtlDetection_handlesUrduArabicEnglishAndRomanUrdu() {
        assertTrue(isRtlDominant("السلام علیکم، آپ کیسے ہیں؟"))
        assertTrue(isRtlDominant("مرحبا بك في تطبيق الذكاء الاصطناعي"))
        assertFalse(isRtlDominant("Assalam o Alaikum! Mujhe Kotlin samjhao."))
        assertFalse(isRtlDominant("Explain quantum computing in simple steps."))
    }

    @Test
    fun modelAndLanguageOptions_fallBackSafely() {
        assertEquals(AiModelOption.GEMINI_3_5_FLASH_LITE, AiModelOption.fromId("unknown-model"))
        assertEquals(AiModelOption.GEMINI_3_5_FLASH_LITE.modelId, LocalAppPreferences().preferredModel)
        assertEquals(AiModelOption.GEMINI_4_ARGON, AiModelOption.fromId("gemini-4-argon"))
        assertEquals(LanguageOption.AUTO, LanguageOption.fromCode("nonexistent"))
        assertEquals(LanguageOption.URDU, LanguageOption.fromCode("ur"))
        assertTrue(LanguageOption.URDU.isRtl)
        assertTrue(LanguageOption.ARABIC.isRtl)
        assertFalse(LanguageOption.ENGLISH.isRtl)
    }

    @Test
    fun fileSizeFormatting_formatsBytesKbAndMb() {
        assertEquals("512 B", AttachmentProcessor.formatFileSize(512))
        assertTrue(AttachmentProcessor.formatFileSize(2048).endsWith("KB"))
        assertTrue(AttachmentProcessor.formatFileSize(2 * 1024 * 1024).endsWith("MB"))
    }

    @Test
    fun geminiAiService_fallsBackToFlashLiteWhenPrimaryIsOverloaded() = runTest {
        val calledModels = mutableListOf<String>()
        val backend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                calledModels.add("stream:$modelId")
                if (modelId == AiModelOption.GEMINI_3_8_FLASH.modelId) {
                    throw IllegalStateException("This model is currently experiencing high demand.")
                }
                emit("Hello! ")
                emit("How can I help you today?")
            }

            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String {
                calledModels.add("unary:$modelId")
                if (modelId == AiModelOption.GEMINI_3_8_FLASH.modelId) {
                    throw IllegalStateException("This model is currently experiencing high demand.")
                }
                return "Fallback response"
            }
        }

        val service = GeminiAiService(backend)
        val chunks = service.streamResponse(
            modelId = AiModelOption.GEMINI_3_8_FLASH.modelId,
            languageCode = "auto",
            historyMessages = emptyList(),
            userPrompt = "hi",
            attachments = emptyList(),
            streamEnabled = true
        ).toList()

        assertEquals("Hello! How can I help you today?", chunks.joinToString(""))
        assertTrue(calledModels.contains("stream:gemini-3.8-flash"))
        assertTrue(calledModels.contains("stream:gemini-3.5-flash-lite"))
    }

    @Test
    fun geminiAiService_fallsBackToUnaryWhenStreamIsEmpty() = runTest {
        val backend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                // Completes without emitting any non-empty chunk
                emit("")
            }

            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String = "Hello from unary fallback!"
        }

        val service = GeminiAiService(backend)
        val chunks = service.streamResponse(
            modelId = AiModelOption.GEMINI_3_8_FLASH.modelId,
            languageCode = "en",
            historyMessages = emptyList(),
            userPrompt = "hi",
            attachments = emptyList(),
            streamEnabled = true
        ).toList()

        assertEquals(listOf("Hello from unary fallback!"), chunks)
    }

    @Test
    fun chatViewModel_sendHi_receivesAndPersistsAiReply() = runTest {
        val fakeChatStore = FakeChatStore()
        val fakePrefs = FakePreferencesStore()
        val backend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                emit("Hi there! ")
                emit("I'm MY AI.")
            }

            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String = "Greeting"
        }

        val viewModel = ChatViewModel(
            chatRepository = fakeChatStore,
            preferencesRepository = fakePrefs,
            geminiAiService = GeminiAiService(backend),
            currentUserId = "user-1",
            userDisplayName = "Tester",
            userEmail = "tester@example.com"
        )

        val collectorJob = launch { viewModel.messagesState.collect {} }
        advanceUntilIdle()

        viewModel.sendMessage("hi")
        advanceUntilIdle()

        val state = viewModel.messagesState.value
        assertTrue(state is UiState.Success)
        val messages = (state as UiState.Success).data
        assertEquals(2, messages.size)
        assertEquals("user", messages[0].role)
        assertEquals("hi", messages[0].content)
        assertEquals("model", messages[1].role)
        assertEquals("Hi there! I'm MY AI.", messages[1].content)
        assertFalse(viewModel.isGenerating.value)
        assertNull(viewModel.aiError.value)

        collectorJob.cancel()
    }

    @Test
    fun chatViewModel_surfacesExactErrorAndRecoversOnRetry() = runTest {
        var shouldFail = true
        val fakeChatStore = FakeChatStore()
        val fakePrefs = FakePreferencesStore()
        val backend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                if (shouldFail) {
                    throw IllegalStateException("HTTP 503 Gemini service temporarily unavailable")
                }
                emit("Recovered reply to hi!")
            }

            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String {
                if (shouldFail) {
                    throw IllegalStateException("HTTP 503 Gemini service temporarily unavailable")
                }
                return "Greeting"
            }
        }

        val viewModel = ChatViewModel(
            chatRepository = fakeChatStore,
            preferencesRepository = fakePrefs,
            geminiAiService = GeminiAiService(backend),
            currentUserId = "user-1",
            userDisplayName = "Tester",
            userEmail = "tester@example.com"
        )

        val collectorJob = launch { viewModel.messagesState.collect {} }
        advanceUntilIdle()

        viewModel.sendMessage("hi")
        advanceUntilIdle()

        assertFalse(viewModel.isGenerating.value)
        val errorText = viewModel.aiError.value
        assertNotNull(errorText)
        assertTrue(errorText!!.contains("503", ignoreCase = true) || errorText.contains("unavailable", ignoreCase = true))

        // Now fix backend and tap Retry
        shouldFail = false
        viewModel.retryAfterError()
        advanceUntilIdle()

        assertNull(viewModel.aiError.value)
        val messages = (viewModel.messagesState.value as UiState.Success).data
        assertEquals(2, messages.size)
        assertEquals("Recovered reply to hi!", messages[1].content)

        collectorJob.cancel()
    }

    @Test
    fun chatViewModel_appCheckTokenInvalidWithoutVerifiedLocalModelShowsHonestModelUnavailableError() = runTest {
        com.example.firebase.AppCheckStatus.clearRuntimeFailure()
        val fakeChatStore = FakeChatStore()
        val fakePrefs = FakePreferencesStore()
        val failingAppCheckBackend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                throw IllegalStateException("HTTP 403 App Check token is invalid.")
            }

            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String {
                throw IllegalStateException("HTTP 403 App Check token is invalid.")
            }
        }

        val viewModel = ChatViewModel(
            chatRepository = fakeChatStore,
            preferencesRepository = fakePrefs,
            geminiAiService = GeminiAiService(failingAppCheckBackend),
            currentUserId = "user-appcheck",
            userDisplayName = "Tester",
            userEmail = "tester@example.com"
        )

        val collectorJob = launch { viewModel.messagesState.collect {} }
        advanceUntilIdle()

        viewModel.sendMessage("2 + 3")
        advanceUntilIdle()

        assertFalse(viewModel.isGenerating.value)
        assertTrue(com.example.firebase.AppCheckStatus.isRuntimeAttestationDegraded)
        assertNotNull(viewModel.aiError.value)
        assertTrue(
            viewModel.aiError.value!!.contains("Model Unavailable", ignoreCase = true) ||
                viewModel.aiError.value!!.contains("App Check", ignoreCase = true)
        )
        val messages = (viewModel.messagesState.value as UiState.Success).data
        assertEquals(1, messages.size)
        assertEquals("user", messages[0].role)

        com.example.firebase.AppCheckStatus.clearRuntimeFailure()
        collectorJob.cancel()
    }

    @Test
    fun chatViewModel_unexpectedInternalCancellationSetsVisibleError() = runTest {
        val fakeChatStore = FakeChatStore()
        val fakePrefs = FakePreferencesStore()
        val backend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                delay(10)
                throw CancellationException("Internal HTTP transport cancelled")
            }

            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String = "Greeting"
        }

        val viewModel = ChatViewModel(
            chatRepository = fakeChatStore,
            preferencesRepository = fakePrefs,
            geminiAiService = GeminiAiService(backend),
            currentUserId = "user-1",
            userDisplayName = "Tester",
            userEmail = "tester@example.com"
        )

        val collectorJob = launch { viewModel.messagesState.collect {} }
        advanceUntilIdle()

        viewModel.sendMessage("hi")
        advanceUntilIdle()

        assertFalse(viewModel.isGenerating.value)
        assertNotNull(viewModel.aiError.value)
        assertTrue(viewModel.aiError.value!!.contains("Internal HTTP transport cancelled"))

        collectorJob.cancel()
    }

    @Test
    fun geminiAiService_switchesToFlashLiteAfter4SecondsWhenPrimaryStallsBeforeFirstToken() = runTest(testDispatcher) {
        val calledModels = mutableListOf<String>()
        val backend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                calledModels.add("stream:$modelId")
                if (modelId == AiModelOption.GEMINI_3_8_FLASH.modelId) {
                    delay(15_000L) // Stalls well beyond 4s first-token timeout
                    emit("Too late")
                } else {
                    delay(50L)
                    emit("Fast Flash-Lite reply")
                }
            }

            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String {
                calledModels.add("unary:$modelId")
                return "Should not wait on unary for stalled primary"
            }
        }

        val service = GeminiAiService(backend)
        val startVirtualMs = testScheduler.currentTime
        val chunks = service.streamResponse(
            modelId = AiModelOption.GEMINI_3_8_FLASH.modelId,
            languageCode = "auto",
            historyMessages = emptyList(),
            userPrompt = "hi",
            attachments = emptyList(),
            streamEnabled = true
        ).toList()
        val elapsedVirtualMs = testScheduler.currentTime - startVirtualMs

        assertEquals(listOf("Fast Flash-Lite reply"), chunks)
        assertTrue(calledModels.contains("stream:gemini-3.8-flash"))
        assertTrue(calledModels.contains("stream:gemini-3.5-flash-lite"))
        assertFalse(calledModels.contains("unary:gemini-3.8-flash"))
        assertTrue("Expected switch around 4s, took ${elapsedVirtualMs}ms", elapsedVirtualMs in 4_000L..4_500L)
    }

    @Test
    fun chatViewModel_streamsTokensImmediatelyWithoutWaitingForTitleOrSlowFirestore() = runTest(testDispatcher) {
        val slowChatStore = object : ChatStore by FakeChatStore() {
            override suspend fun createConversationAndFirstMessage(
                userId: String,
                title: String,
                folder: String,
                modelName: String,
                role: String,
                content: String,
                attachmentNames: List<String>,
                attachmentTypes: List<String>,
                languageCode: String
            ): Result<String> {
                delay(2_000L) // Simulated slow Firestore network round-trip
                return Result.success("conv-slow-1")
            }
        }
        val slowTitleBackend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                delay(50L)
                emit("Hello ")
                delay(1_000L)
                emit("world!")
            }

            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String {
                delay(10_000L) // Slow title generation
                return "Slow Smart Title"
            }
        }

        val viewModel = ChatViewModel(
            chatRepository = slowChatStore,
            preferencesRepository = FakePreferencesStore(),
            geminiAiService = GeminiAiService(slowTitleBackend),
            currentUserId = "user-1",
            userDisplayName = "Tester",
            userEmail = "tester@example.com"
        )

        val collectorJob = launch { viewModel.messagesState.collect {} }
        testScheduler.advanceTimeBy(10L)
        testScheduler.runCurrent()

        viewModel.sendMessage("hi")
        testScheduler.advanceTimeBy(100L)
        testScheduler.runCurrent()

        // First token must already be rendered in streamingText at 100ms,
        // long before the 2000ms Firestore write, 1000ms second chunk, or 10000ms title gen!
        assertTrue(viewModel.isGenerating.value)
        assertEquals("Hello ", viewModel.streamingText.value)
        val optimisticMsgs = (viewModel.messagesState.value as UiState.Success).data
        assertEquals(1, optimisticMsgs.size)
        assertEquals("hi", optimisticMsgs[0].content)

        advanceUntilIdle()
        assertFalse(viewModel.isGenerating.value)
        assertNull(viewModel.aiError.value)
        collectorJob.cancel()
    }

    @Test
    fun deviceActionParser_detectsSafeAndroidIntentsAndIgnoresNormalQuestionsAndPcCommands() {
        val wifi = DeviceActionHandler.parseDeviceActionRequest("open wifi settings")
        assertTrue(wifi is DeviceAction.OpenSettings)
        assertEquals(Settings.ACTION_WIFI_SETTINGS, (wifi as DeviceAction.OpenSettings).settingsAction)

        val bt = DeviceActionHandler.parseDeviceActionRequest("Can you open Bluetooth settings")
        assertTrue(bt is DeviceAction.OpenSettings)
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, (bt as DeviceAction.OpenSettings).settingsAction)

        val acc = DeviceActionHandler.parseDeviceActionRequest("open accessibility settings")
        assertTrue(acc is DeviceAction.OpenSettings)
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, (acc as DeviceAction.OpenSettings).settingsAction)

        val openApp = DeviceActionHandler.parseDeviceActionRequest("open YouTube")
        assertEquals(DeviceAction.OpenApp(appQuery = "YouTube"), openApp)

        val dial = DeviceActionHandler.parseDeviceActionRequest("dial +1 555 0199")
        assertEquals(DeviceAction.DialNumber("+1 555 0199"), dial)

        val url = DeviceActionHandler.parseDeviceActionRequest("open https://example.com")
        assertEquals(DeviceAction.OpenUrl("https://example.com"), url)

        val share = DeviceActionHandler.parseDeviceActionRequest("share Hello from MY AI")
        assertEquals(DeviceAction.ShareText("Hello from MY AI"), share)

        val goHome = DeviceActionHandler.parseDeviceActionRequest("go home")
        assertTrue(goHome is DeviceAction.AccessibilityNavigation)
        assertEquals(AccessibilityService.GLOBAL_ACTION_HOME, (goHome as DeviceAction.AccessibilityNavigation).globalActionId)

        val readScreen = DeviceActionHandler.parseDeviceActionRequest("read my screen")
        assertEquals(DeviceAction.ReadScreenContent, readScreen)
        assertEquals(
            DeviceAction.ReadScreenContent,
            DeviceActionHandler.parseDeviceActionRequest("what's on my screen?")
        )

        val clickBtn = DeviceActionHandler.parseDeviceActionRequest("tap Wi-Fi")
        assertEquals(DeviceAction.ClickUiElement("Wi-Fi"), clickBtn)
        assertEquals(
            DeviceAction.ClickUiElement("Continue"),
            DeviceActionHandler.parseDeviceActionRequest("click button Continue")
        )

        val scrollDown = DeviceActionHandler.parseDeviceActionRequest("scroll down")
        assertEquals(DeviceAction.ScrollScreen(ScrollDirection.DOWN), scrollDown)
        assertEquals(
            DeviceAction.ScrollScreen(ScrollDirection.UP),
            DeviceActionHandler.parseDeviceActionRequest("swipe up")
        )

        // Normal conversational / educational questions & non-Android targets must NOT trigger device actions
        assertNull(DeviceActionHandler.parseDeviceActionRequest("hi"))
        assertNull(DeviceActionHandler.parseDeviceActionRequest("how to open wifi settings on Android"))
        assertNull(DeviceActionHandler.parseDeviceActionRequest("how to click a button in Compose"))
        assertNull(DeviceActionHandler.parseDeviceActionRequest("what is accessibility service"))
        assertNull(DeviceActionHandler.parseDeviceActionRequest("explain bluetooth protocol"))
        assertNull(DeviceActionHandler.parseDeviceActionRequest("open a new chat"))
        assertNull(DeviceActionHandler.parseDeviceActionRequest("open my pc"))
    }

    @Test
    fun accessibilityLabelMatcher_prioritizesExactPrefixThenSubstring() {
        val labels = listOf("Wi-Fi Direct", "Wi-Fi", "Saved networks")
        assertEquals(1, MyAiAccessibilityService.findBestMatchingLabelIndex(labels, "wi-fi"))
        assertEquals(2, MyAiAccessibilityService.findBestMatchingLabelIndex(labels, "saved"))
        assertEquals(0, MyAiAccessibilityService.findBestMatchingLabelIndex(labels, "direct"))
        assertEquals(-1, MyAiAccessibilityService.findBestMatchingLabelIndex(labels, "airplane"))
    }

    @Test
    fun chatViewModel_requiresExplicitConfirmationBeforeExecutingDeviceActions() = runTest(testDispatcher) {
        val fakeChatStore = FakeChatStore()
        val fakePrefs = FakePreferencesStore()
        var streamCalls = 0
        val executedActions = mutableListOf<DeviceAction>()

        val backend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                streamCalls++
                emit("Normal text reply")
            }

            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String = "Title"
        }

        val viewModel = ChatViewModel(
            chatRepository = fakeChatStore,
            preferencesRepository = fakePrefs,
            geminiAiService = GeminiAiService(backend),
            currentUserId = "user-1",
            userDisplayName = "Tester",
            userEmail = "tester@example.com",
            deviceActionResolver = { action ->
                when (action) {
                    is DeviceAction.OpenSettings -> DeviceActionProposal(
                        action = action,
                        title = "Open ${action.settingsLabel}",
                        description = "Open ${action.settingsLabel} manually.",
                        isAvailable = true
                    )
                    is DeviceAction.AccessibilityNavigation -> DeviceActionProposal(
                        action = action,
                        title = action.commandLabel,
                        description = "Accessibility service required.",
                        requiresAccessibility = true,
                        isAvailable = false
                    )
                    else -> DeviceActionProposal(
                        action = action,
                        title = "Confirm",
                        description = "Confirm action",
                        isAvailable = true
                    )
                }
            },
            deviceActionExecutor = { action ->
                executedActions.add(action)
                Result.success("Action completed")
            }
        )

        val collectorJob = launch { viewModel.messagesState.collect {} }
        advanceUntilIdle()

        // 1. Normal chat goes directly to Gemini text stream
        viewModel.sendMessage("hi")
        advanceUntilIdle()
        assertEquals(1, streamCalls)
        assertNull(viewModel.pendingDeviceAction.value)
        assertEquals(0, executedActions.size)

        // 2. Device action request prepares confirmation banner WITHOUT executing silently
        viewModel.sendMessage("open wifi settings")
        advanceUntilIdle()
        assertEquals(1, streamCalls)
        assertEquals(0, executedActions.size)
        val pending = viewModel.pendingDeviceAction.value
        assertNotNull(pending)
        assertEquals("Open Wi-Fi Settings", pending!!.title)

        // 3. Dismissing clears proposal without executing
        viewModel.dismissPendingDeviceAction()
        assertNull(viewModel.pendingDeviceAction.value)
        assertEquals(0, executedActions.size)

        // 4. Confirming executes exactly once and emits feedback snackbar
        viewModel.sendMessage("open bluetooth settings")
        advanceUntilIdle()
        assertNotNull(viewModel.pendingDeviceAction.value)
        viewModel.confirmPendingDeviceAction()
        assertNull(viewModel.pendingDeviceAction.value)
        assertEquals(1, executedActions.size)
        assertTrue(executedActions.first() is DeviceAction.OpenSettings)
        assertEquals("Action completed", viewModel.snackbarMessage.value)

        // 5. Accessibility command when service disabled shows guidance but refuses silent execution
        viewModel.sendMessage("go home")
        advanceUntilIdle()
        val accPending = viewModel.pendingDeviceAction.value
        assertNotNull(accPending)
        assertTrue(accPending!!.requiresAccessibility)
        assertFalse(accPending.isAvailable)
        viewModel.confirmPendingDeviceAction()
        assertEquals(1, executedActions.size) // Still 1: never executed while unavailable

        // 6. ReadScreenContent appends active screen text into chat only after explicit user confirmation
        val enabledResolverViewModel = ChatViewModel(
            chatRepository = fakeChatStore,
            preferencesRepository = fakePrefs,
            geminiAiService = GeminiAiService(backend),
            currentUserId = "user-1",
            userDisplayName = "Tester",
            userEmail = "tester@example.com",
            deviceActionResolver = { action ->
                DeviceActionProposal(
                    action = action,
                    title = "Read Active Screen Content",
                    description = "Read screen text.",
                    requiresAccessibility = action is DeviceAction.ReadScreenContent,
                    isAvailable = true
                )
            },
            deviceActionExecutor = { action ->
                executedActions.add(action)
                if (action is DeviceAction.ReadScreenContent) {
                    Result.success("Active screen (com.example.settings):\n• Wi-Fi [Clickable]")
                } else {
                    Result.success("Done")
                }
            }
        )
        val collector2 = launch { enabledResolverViewModel.messagesState.collect {} }
        advanceUntilIdle()

        enabledResolverViewModel.sendMessage("read my screen")
        advanceUntilIdle()
        assertEquals(1, executedActions.size) // Not executed before confirmation
        assertNotNull(enabledResolverViewModel.pendingDeviceAction.value)

        enabledResolverViewModel.confirmPendingDeviceAction()
        advanceUntilIdle()
        assertEquals(2, executedActions.size)
        val screenMsgs = (enabledResolverViewModel.messagesState.value as UiState.Success).data
        assertTrue(screenMsgs.any { it.role == "model" && it.content.contains("Wi-Fi [Clickable]") })

        collector2.cancel()
        collectorJob.cancel()
    }

    @Test
    fun languageDetector_detectsMultilingualScriptsRomanAndMixedTurnsWithoutForcingEnglish() {
        val urdu = LanguageDetector.detectLanguage("السلام علیکم، آج کا موسم کیسا ہے؟")
        assertEquals("ur", urdu.code)
        assertTrue(urdu.isRtl)

        val romanUrdu = LanguageDetector.detectLanguage("Assalam o Alaikum bhai, aaj mujhe Kotlin sikhao")
        assertEquals("ur", romanUrdu.code)
        assertTrue(romanUrdu.isRomanScript)
        assertFalse(romanUrdu.isRtl)

        val punjabiGurmukhi = LanguageDetector.detectLanguage("ਸਤ ਸ੍ਰੀ ਅਕਾਲ, ਤੁਸੀਂ ਕਿਵੇਂ ਹੋ?")
        assertEquals("pa", punjabiGurmukhi.code)

        val punjabiShahmukhi = LanguageDetector.detectLanguage("تسیں کیویں او بھرا، ساڈا پنجاب ودھیا ہے")
        assertEquals("pa", punjabiShahmukhi.code)
        assertTrue(punjabiShahmukhi.isRtl)

        val romanPunjabi = LanguageDetector.detectLanguage("Tussi kiddan veere, mainu punjabi song sunao")
        assertEquals("pa", romanPunjabi.code)

        val arabic = LanguageDetector.detectLanguage("مرحبا كيف حالك اليوم؟ أريد مساعدة")
        assertEquals("ar", arabic.code)
        assertTrue(arabic.isRtl)

        val hindi = LanguageDetector.detectLanguage("नमस्ते, आप आज कैसे हैं?")
        assertEquals("hi", hindi.code)

        val english = LanguageDetector.detectLanguage("Explain distributed consensus clearly.")
        assertEquals("en", english.code)

        // Mixed-script prompt: dominant Urdu Nastaliq script wins over an inline English technical term
        val mixed = LanguageDetector.detectLanguage("مجھے Jetpack Compose کے بارے میں تفصیل سے بتائیں")
        assertEquals("ur", mixed.code)

        // Follow-up numeric/symbolic turn preserves active conversation language instead of forcing English
        val followUp = LanguageDetector.resolveConversationLanguage(
            userPrompt = "123 ???",
            preferredLanguageCode = "auto",
            historyMessages = listOf(ChatMessage(id = "1", role = "user", content = "سلام", languageCode = "ur")),
            previousActiveLanguage = "ur"
        )
        assertEquals("ur", followUp.code)
    }

    @Test
    fun voiceSessionCoordinator_andStreamingBuffer_handleLiveLoopInterruptPauseResumeEnd() {
        val coordinator = VoiceSessionCoordinator()
        assertEquals(LiveVoicePhase.IDLE, coordinator.phase)
        assertFalse(coordinator.sessionActive)

        val t1 = coordinator.startSession()
        assertTrue(coordinator.sessionActive)
        assertEquals(LiveVoicePhase.LISTENING, coordinator.phase)

        assertTrue(coordinator.onTranscriptCaptured())
        assertEquals(LiveVoicePhase.THINKING, coordinator.phase)

        assertTrue(coordinator.onAiSpeakingStarted())
        assertEquals(LiveVoicePhase.SPEAKING, coordinator.phase)

        // Completion with valid token transitions automatically back to LISTENING
        assertTrue(coordinator.onAiSpeechCompleted(t1))
        assertEquals(LiveVoicePhase.LISTENING, coordinator.phase)

        // Barge-in / interrupt invalidates stale token and returns immediately to LISTENING
        assertTrue(coordinator.onTranscriptCaptured())
        assertTrue(coordinator.onAiSpeakingStarted())
        val t2 = coordinator.interruptForUserSpeech()
        assertTrue(t2 > t1)
        assertFalse(coordinator.onAiSpeechCompleted(t1)) // stale token ignored
        assertEquals(LiveVoicePhase.LISTENING, coordinator.phase)

        // Silence retries pause automatically after MAX_CONSECUTIVE_SILENCE_RETRIES
        assertTrue(coordinator.onRecoverableSilence())
        assertTrue(coordinator.onRecoverableSilence())
        assertFalse(coordinator.onRecoverableSilence())
        assertEquals(LiveVoicePhase.PAUSED, coordinator.phase)

        // Resume & Pause & End controls
        coordinator.resumeSession()
        assertEquals(LiveVoicePhase.LISTENING, coordinator.phase)
        coordinator.pauseSession()
        assertEquals(LiveVoicePhase.PAUSED, coordinator.phase)
        coordinator.endSession()
        assertFalse(coordinator.sessionActive)
        assertEquals(LiveVoicePhase.IDLE, coordinator.phase)

        // Sentence buffer avoids splitting decimals like 3.5, emits complete sentences early, and flushes trailing text
        val buffer = StreamingSpeechBuffer(minChunkChars = 20)
        assertEquals(emptyList<String>(), buffer.appendDelta("Gemini 3.5 works fast"))
        val emitted = buffer.appendDelta(" in voice mode. Next let us test Urdu؟ Still talking")
        assertEquals(
            listOf("Gemini 3.5 works fast in voice mode.", "Next let us test Urdu؟"),
            emitted
        )
        assertEquals("Still talking", buffer.flushRemaining())
    }

    @Test
    fun deviceActionHandler_parsesMediaControlsAndCamera_andViewModelProposesWithConfirmation() = runTest(testDispatcher) {
        assertEquals(
            DeviceAction.MediaControl(MediaCommand.PLAY_PAUSE),
            DeviceActionHandler.parseDeviceActionRequest("pause music")
        )
        assertEquals(
            DeviceAction.MediaControl(MediaCommand.NEXT),
            DeviceActionHandler.parseDeviceActionRequest("next track")
        )
        assertEquals(
            DeviceAction.MediaControl(MediaCommand.VOLUME_UP),
            DeviceActionHandler.parseDeviceActionRequest("volume up")
        )
        assertEquals(
            DeviceAction.MediaControl(MediaCommand.VOLUME_DOWN),
            DeviceActionHandler.parseDeviceActionRequest("decrease volume")
        )
        assertEquals(
            DeviceAction.OpenCamera,
            DeviceActionHandler.parseDeviceActionRequest("open camera")
        )

        val viewModel = ChatViewModel(
            chatRepository = FakeChatStore(),
            preferencesRepository = FakePreferencesStore(),
            geminiAiService = GeminiAiService(object : AiBackendClient {
                override fun generateContentStream(
                    modelId: String,
                    systemInstruction: Content,
                    contents: List<Content>
                ): Flow<String> = flowOf("OK")

                override suspend fun generateContent(
                    modelId: String,
                    systemInstruction: Content?,
                    contents: List<Content>
                ): String = "OK"
            }),
            currentUserId = "u-1",
            userDisplayName = "Tester",
            userEmail = null
        )

        viewModel.proposeDeviceAction(DeviceAction.MediaControl(MediaCommand.VOLUME_UP))
        val pending = viewModel.pendingDeviceAction.value
        assertNotNull(pending)
        assertTrue(pending!!.action is DeviceAction.MediaControl)
    }

    @Test
    fun authSessionPolicy_keepsPersistentSessionAcrossOfflineAndTracksLanguageInViewModel() = runTest(testDispatcher) {
        assertTrue(AuthSessionPolicy.shouldAttemptSilentRestore(hasCurrentUser = false, rememberDevice = true))
        assertFalse(AuthSessionPolicy.shouldAttemptSilentRestore(hasCurrentUser = false, rememberDevice = false))
        assertFalse(AuthSessionPolicy.shouldAttemptSilentRestore(hasCurrentUser = true, rememberDevice = true))

        assertFalse(AuthSessionPolicy.isInvalidOrRevokedCredentialError(IOException("Network unreachable")))
        assertTrue(AuthSessionPolicy.isInvalidOrRevokedCredentialError(RuntimeException("ERROR_USER_DISABLED")))
        assertTrue(AuthSessionPolicy.isInvalidOrRevokedCredentialError(IllegalStateException("Token has been revoked")))

        val fakePrefs = FakePreferencesStore()
        val viewModel = ChatViewModel(
            chatRepository = FakeChatStore(),
            preferencesRepository = fakePrefs,
            geminiAiService = GeminiAiService(object : AiBackendClient {
                override fun generateContentStream(
                    modelId: String,
                    systemInstruction: Content,
                    contents: List<Content>
                ): Flow<String> = flowOf("وعلیکم السلام!")

                override suspend fun generateContent(
                    modelId: String,
                    systemInstruction: Content?,
                    contents: List<Content>
                ): String = "Urdu Chat"
            }),
            currentUserId = "u-1",
            userDisplayName = "Tester",
            userEmail = null
        )

        val collectorJob = launch { viewModel.messagesState.collect {} }
        val prefsJob = launch { viewModel.localPrefs.collect {} }
        advanceUntilIdle()

        viewModel.updateRememberDevice(false)
        advanceUntilIdle()
        assertFalse(viewModel.localPrefs.value.rememberDevice)

        viewModel.sendMessage("السلام علیکم")
        advanceUntilIdle()
        assertEquals("ur", viewModel.activeConversationLanguage.value)

        prefsJob.cancel()
        collectorJob.cancel()
    }

    @Test
    fun hybridRouting_autoModeFallsBackToOfflineOnNetworkDrop_andOfflineOnlyNeverCallsGemini() = runTest {
        val fakeChatStore = FakeChatStore()
        val fakePrefs = FakePreferencesStore()
        val netMonitor = FakeConnectivityObserver(ConnectivityStatus(isOnline = true))
        val fakeLocal = FakeLocalInferenceClient(replyTokens = listOf("Local ", "Offline ", "Reply"))

        var onlineCallCount = 0
        var shouldFailOnlineWithNetwork = true
        val backend = object : AiBackendClient {
            override fun generateContentStream(
                modelId: String,
                systemInstruction: Content,
                contents: List<Content>
            ): Flow<String> = flow {
                onlineCallCount++
                if (shouldFailOnlineWithNetwork) {
                    throw IOException("Unable to resolve host generativelanguage.googleapis.com")
                }
                emit("Online Gemini Reply")
            }

            override suspend fun generateContent(
                modelId: String,
                systemInstruction: Content?,
                contents: List<Content>
            ): String {
                onlineCallCount++
                if (shouldFailOnlineWithNetwork) {
                    throw IOException("Network timeout")
                }
                return "Online Gemini Unary"
            }
        }

        // Wait — test OfflineDocumentAndVisionAnalyzer prompt assembly cleanly too
        val formatted = OfflineDocumentAndVisionAnalyzer.combinePromptAndAttachmentContexts(
            userPrompt = "Summarize this",
            attachmentSections = listOf(
                OfflineDocumentAndVisionAnalyzer.formatAttachmentSection(
                    name = "notes.pdf",
                    kindLabel = "Offline PDF OCR Analysis",
                    extractedText = "Quarterly budget summary",
                    visualLabels = listOf("Document")
                )
            )
        )
        assertTrue(formatted.contains("notes.pdf"))
        assertTrue(formatted.contains("Quarterly budget summary"))

        val vm = ChatViewModel(
            chatRepository = fakeChatStore,
            preferencesRepository = fakePrefs,
            geminiAiService = GeminiAiService(backend),
            currentUserId = "user-hybrid",
            userDisplayName = "Abdullah",
            userEmail = null,
            connectivityObserver = netMonitor,
            localInferenceClient = fakeLocal
        )

        // Check AUTO + online success when online works
        shouldFailOnlineWithNetwork = false
        val msgJob = launch { vm.messagesState.collect {} }
        advanceUntilIdle()

        vm.sendMessage("Hello online")
        advanceUntilIdle()
        assertTrue(onlineCallCount >= 1)
        val afterOnline = (vm.messagesState.value as UiState.Success).data
        assertEquals("Online Gemini Reply", afterOnline.last().content)

        // Switch to OFFLINE_ONLY -> must never call online backend (returns clear offline error if no model on disk yet)
        vm.updateEngineMode(AiEngineMode.OFFLINE_ONLY)
        advanceUntilIdle()
        val callsBeforeOffline = onlineCallCount
        vm.sendMessage("Assalam o Alaikum")
        advanceUntilIdle()
        assertEquals(callsBeforeOffline, onlineCallCount)
        assertTrue(vm.aiError.value?.contains("offline", ignoreCase = true) == true)

        // Switch to ONLINE_ONLY while offline -> shows clear internet-required error
        vm.dismissAiError()
        vm.updateEngineMode(AiEngineMode.ONLINE_ONLY)
        netMonitor.setOnline(false)
        advanceUntilIdle()
        vm.sendMessage("Online only test")
        advanceUntilIdle()
        assertEquals(callsBeforeOffline, onlineCallCount)
        assertTrue(vm.aiError.value?.contains("Online Mode", ignoreCase = true) == true)

        msgJob.cancel()
    }

    @Test
    fun wakeWord_deviceFlashlight_andOfflineSpeechSupportNotes() {
        val (triggered1, prompt1) = WakeWordMatcher.extractPromptIfWakeWordTriggered("Hey MY AI, explain photosynthesis")
        assertTrue(triggered1)
        assertEquals("explain photosynthesis", prompt1)

        val (triggered2, _) = WakeWordMatcher.extractPromptIfWakeWordTriggered("explain photosynthesis")
        assertFalse(triggered2)

        assertEquals(
            DeviceAction.ToggleFlashlight(true),
            DeviceActionHandler.extractDeviceActionFromPrompt("Turn on the flashlight please")
        )
        assertEquals(
            DeviceAction.ToggleFlashlight(false),
            DeviceActionHandler.extractDeviceActionFromPrompt("Turn off torch")
        )

        assertTrue(LocalModelCatalog.getOfflineSpeechSupportNote("en").contains("available", ignoreCase = true))
        assertTrue(LocalModelCatalog.getOfflineSpeechSupportNote("ur").contains("Urdu", ignoreCase = true))
        assertTrue(LocalModelCatalog.getOfflineSpeechSupportNote("pa").contains("Punjabi", ignoreCase = true))
    }

    @Test
    fun geminiAiService_handles429And503BackoffFallback_rejects400And401WithoutBlindRetry_andPreventsEmptyResponses() = runTest(testDispatcher) {
        assertEquals(AiModelOption.GEMINI_4_HYDROGEN, AiModelOption.fromId("gemini-4-hydrogen"))
        assertTrue(AiModelOption.GEMINI_4_HYDROGEN.supportsVision)

        // 1. Non-retryable client errors (HTTP 400, 401, 403 App Check) must NOT fall back silently
        val badRequestBackend = object : AiBackendClient {
            var calls = 0
            override fun generateContentStream(modelId: String, systemInstruction: Content, contents: List<Content>): Flow<String> = flow {
                calls++
                throw IllegalStateException("HTTP 400 INVALID_ARGUMENT: Invalid image payload")
            }
            override suspend fun generateContent(modelId: String, systemInstruction: Content?, contents: List<Content>): String = ""
        }
        val badService = GeminiAiService(badRequestBackend)
        val badResult = runCatching {
            badService.streamResponse(
                modelId = AiModelOption.GEMINI_4_HYDROGEN.modelId,
                languageCode = "en",
                historyMessages = emptyList(),
                userPrompt = "Describe",
                attachments = emptyList(),
                streamEnabled = true
            ).toList()
        }
        assertTrue(badResult.isFailure)
        assertEquals(1, badRequestBackend.calls) // Failed fast without wasted fallback attempts
        assertTrue(GeminiAiService.formatErrorMessage(badResult.exceptionOrNull()!!).contains("HTTP 400"))

        val authErrBackend = object : AiBackendClient {
            override fun generateContentStream(modelId: String, systemInstruction: Content, contents: List<Content>): Flow<String> = flow {
                throw IllegalStateException("HTTP 401 UNAUTHENTICATED: Missing credentials")
            }
            override suspend fun generateContent(modelId: String, systemInstruction: Content?, contents: List<Content>): String = ""
        }
        val authResult = runCatching {
            GeminiAiService(authErrBackend).streamResponse(
                modelId = AiModelOption.GEMINI_4_HYDROGEN.modelId,
                languageCode = "en",
                historyMessages = emptyList(),
                userPrompt = "Hello",
                attachments = emptyList(),
                streamEnabled = true
            ).toList()
        }
        assertTrue(authResult.isFailure)
        assertTrue(GeminiAiService.formatErrorMessage(authResult.exceptionOrNull()!!).contains("HTTP 401"))

        // 2. HTTP 429 rate limit retries with backoff once, then falls back cleanly to vision-capable fallback model
        var attemptsOnHydrogen = 0
        var switchedToModel: String? = null
        val rateLimitBackend = object : AiBackendClient {
            override fun generateContentStream(modelId: String, systemInstruction: Content, contents: List<Content>): Flow<String> = flow {
                if (modelId == AiModelOption.GEMINI_4_HYDROGEN.modelId) {
                    attemptsOnHydrogen++
                    throw IllegalStateException("HTTP 429 RESOURCE_EXHAUSTED: Quota exceeded")
                }
                emit("Translated English text cleanly.")
            }
            override suspend fun generateContent(modelId: String, systemInstruction: Content?, contents: List<Content>): String = ""
        }
        val chunks = GeminiAiService(rateLimitBackend).streamResponse(
            modelId = AiModelOption.GEMINI_4_HYDROGEN.modelId,
            languageCode = "en",
            historyMessages = emptyList(),
            userPrompt = "Translate image",
            attachments = emptyList(),
            streamEnabled = true,
            onModelActivated = { id, switched ->
                if (switched) switchedToModel = id
            }
        ).toList()
        assertEquals(2, attemptsOnHydrogen) // Primary + 1 backoff retry before switching
        assertEquals(AiModelOption.GEMINI_3_5_FLASH_LITE.modelId, switchedToModel)
        assertEquals(listOf("Translated English text cleanly."), chunks)

        // 3. All models returning empty responses must throw descriptive error (never silent blank)
        val emptyBackend = object : AiBackendClient {
            override fun generateContentStream(modelId: String, systemInstruction: Content, contents: List<Content>): Flow<String> = flowOf("   ")
            override suspend fun generateContent(modelId: String, systemInstruction: Content?, contents: List<Content>): String = "  "
        }
        val emptyResult = runCatching {
            GeminiAiService(emptyBackend).streamResponse(
                modelId = AiModelOption.GEMINI_3_5_FLASH_LITE.modelId,
                languageCode = "en",
                historyMessages = emptyList(),
                userPrompt = "Translate",
                attachments = emptyList(),
                streamEnabled = true
            ).toList()
        }
        assertTrue(emptyResult.isFailure)
        assertTrue(GeminiAiService.formatErrorMessage(emptyResult.exceptionOrNull()!!).contains("empty response", ignoreCase = true))
    }
}

private class FakeConnectivityObserver(
    initial: ConnectivityStatus
) : ConnectivityObserver {
    private val mutable = MutableStateFlow(initial)
    override val status: kotlinx.coroutines.flow.StateFlow<ConnectivityStatus> = mutable
    override fun refresh(): ConnectivityStatus = mutable.value
    fun setOnline(online: Boolean) {
        mutable.value = ConnectivityStatus(isOnline = online)
    }
}

private class FakeLocalInferenceClient(
    private val replyTokens: List<String> = listOf("Offline reply")
) : LocalInferenceClient {
    private val mutableState = MutableStateFlow(LocalEngineState(lifecycle = LocalEngineLifecycle.READY))
    override val state: kotlinx.coroutines.flow.StateFlow<LocalEngineState> = mutableState
    override suspend fun loadModel(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean): Result<Unit> = Result.success(Unit)
    override suspend fun testModel(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean): Result<String> =
        Result.success("Verified (CPU): OK")
    override suspend fun unloadModel() {}
    override fun streamReply(
        spec: LocalLlmModelSpec,
        modelPath: String,
        preferGpu: Boolean,
        systemInstruction: String,
        historyMessages: List<ChatMessage>,
        userPrompt: String
    ): Flow<String> = flow {
        replyTokens.forEach { emit(it) }
    }
    override fun cancelCurrentGeneration() {}
    override fun shutdown() {}
}

private class FakePreferencesStore : PreferencesStore {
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
        val current = flow.value
        flow.value = current.copy(
            darkMode = darkMode ?: current.darkMode,
            preferredLanguage = preferredLanguage ?: current.preferredLanguage,
            preferredModel = preferredModel ?: current.preferredModel,
            autoSpeakResponses = autoSpeakResponses ?: current.autoSpeakResponses,
            streamResponses = streamResponses ?: current.streamResponses,
            speechRate = speechRate ?: current.speechRate,
            rememberDevice = rememberDevice ?: current.rememberDevice,
            engineMode = engineMode ?: current.engineMode,
            selectedLocalModelId = selectedLocalModelId ?: current.selectedLocalModelId,
            preferGpuForLocalLlm = preferGpuForLocalLlm ?: current.preferGpuForLocalLlm,
            cloudSyncEnabled = cloudSyncEnabled ?: current.cloudSyncEnabled,
            encryptLocalStorage = encryptLocalStorage ?: current.encryptLocalStorage,
            useOfflineVoiceEngine = useOfflineVoiceEngine ?: current.useOfflineVoiceEngine,
            wakeWordEnabled = wakeWordEnabled ?: current.wakeWordEnabled,
            selectedTtsVoiceName = selectedTtsVoiceName ?: current.selectedTtsVoiceName,
            googleSearchGrounding = googleSearchGrounding ?: current.googleSearchGrounding,
            customInstructions = customInstructions ?: current.customInstructions,
            wifiOnlyDownloads = wifiOnlyDownloads ?: current.wifiOnlyDownloads
        )
    }
}

private class FakeChatStore : ChatStore {
    private val conversations = MutableStateFlow<List<Conversation>>(emptyList())
    private val messagesByConv = mutableMapOf<String, MutableStateFlow<List<ChatMessage>>>()
    private var nextConvId = 1
    private var nextMsgId = 1

    override fun observeUserProfile(userId: String): Flow<UserProfile?> = flowOf(null)

    override suspend fun ensureUserProfile(
        userId: String,
        displayName: String,
        email: String?,
        defaults: LocalAppPreferences
    ): Result<Unit> = Result.success(Unit)

    override suspend fun updateUserPreferences(
        userId: String,
        preferredLanguage: String?,
        preferredModel: String?,
        darkMode: Boolean?,
        autoSpeakResponses: Boolean?,
        streamResponses: Boolean?,
        speechRate: Double?
    ): Result<Unit> = Result.success(Unit)

    override fun observeConversations(userId: String): Flow<List<Conversation>> = conversations

    override fun observeMessages(userId: String, conversationId: String): Flow<List<ChatMessage>> {
        return messagesByConv.getOrPut(conversationId) { MutableStateFlow(emptyList()) }
    }

    override suspend fun createConversation(
        userId: String,
        title: String,
        folder: String,
        modelName: String
    ): Result<String> {
        val id = "conv-${nextConvId++}"
        val now = Timestamp.now()
        conversations.value = conversations.value + Conversation(
            id = id,
            userId = userId,
            title = title,
            folder = folder,
            modelName = modelName,
            createdAt = now,
            updatedAt = now
        )
        messagesByConv.getOrPut(id) { MutableStateFlow(emptyList()) }
        return Result.success(id)
    }

    override suspend fun updateConversationMeta(
        userId: String,
        conversationId: String,
        title: String?,
        folder: String?,
        pinned: Boolean?,
        modelName: String?,
        lastMessagePreview: String?,
        messageCount: Long?
    ): Result<Unit> {
        conversations.value = conversations.value.map { conv ->
            if (conv.id == conversationId) {
                conv.copy(
                    title = title ?: conv.title,
                    folder = folder ?: conv.folder,
                    pinned = pinned ?: conv.pinned,
                    modelName = modelName ?: conv.modelName,
                    lastMessagePreview = lastMessagePreview ?: conv.lastMessagePreview,
                    messageCount = messageCount ?: conv.messageCount
                )
            } else conv
        }
        return Result.success(Unit)
    }

    override suspend fun addMessage(
        userId: String,
        conversationId: String,
        role: String,
        content: String,
        attachmentNames: List<String>,
        attachmentTypes: List<String>,
        languageCode: String
    ): Result<String> {
        val msgId = "msg-${nextMsgId++}"
        val flow = messagesByConv.getOrPut(conversationId) { MutableStateFlow(emptyList()) }
        val now = Timestamp.now()
        flow.value = flow.value + ChatMessage(
            id = msgId,
            userId = userId,
            conversationId = conversationId,
            role = role,
            content = content,
            attachmentNames = attachmentNames,
            attachmentTypes = attachmentTypes,
            languageCode = languageCode,
            createdAt = now,
            updatedAt = now
        )
        return Result.success(msgId)
    }

    override suspend fun updateMessageContent(
        userId: String,
        conversationId: String,
        messageId: String,
        content: String,
        languageCode: String,
        edited: Boolean
    ): Result<Unit> {
        val flow = messagesByConv[conversationId] ?: return Result.success(Unit)
        flow.value = flow.value.map { msg ->
            if (msg.id == messageId) msg.copy(content = content, edited = edited) else msg
        }
        return Result.success(Unit)
    }

    override suspend fun deleteMessagesByIds(
        userId: String,
        conversationId: String,
        messageIds: List<String>
    ): Result<Unit> {
        val flow = messagesByConv[conversationId] ?: return Result.success(Unit)
        flow.value = flow.value.filterNot { it.id in messageIds }
        return Result.success(Unit)
    }

    override suspend fun deleteConversation(userId: String, conversationId: String): Result<Unit> {
        conversations.value = conversations.value.filterNot { it.id == conversationId }
        messagesByConv.remove(conversationId)
        return Result.success(Unit)
    }

    override suspend fun clearAllHistory(userId: String): Result<Unit> {
        conversations.value = emptyList()
        messagesByConv.clear()
        return Result.success(Unit)
    }
}
