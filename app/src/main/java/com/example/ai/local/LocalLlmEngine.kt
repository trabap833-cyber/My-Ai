package com.example.ai.local

import android.content.Context
import com.example.ai.safeLogE
import com.example.ai.safeLogI
import com.example.ai.safeLogW
import com.example.data.ChatMessage
import com.example.data.DetectedLanguage
import com.example.data.LanguageOption
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.LlmCapability
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.SamplerParameters
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToLong

private const val TAG = "LocalLlmEngine"
private const val CANNED_GUARD_BUFFER_CHARS = 52
private const val VOICE_MAX_OUTPUT_TOKENS = 256
private const val CHAT_MAX_OUTPUT_TOKENS = 512

private val EMPTY_DEBUG_INFO_FLOW: StateFlow<LocalInferenceDebugInfo> =
    MutableStateFlow(LocalInferenceDebugInfo()).asStateFlow()

enum class LocalEngineLifecycle {
    UNLOADED,
    LOADING,
    READY,
    GENERATING,
    ERROR
}

data class LocalEngineState(
    val lifecycle: LocalEngineLifecycle = LocalEngineLifecycle.UNLOADED,
    val loadedModelId: String? = null,
    val loadedModelName: String? = null,
    val backendLabel: String = "CPU",
    val statusMessage: String = "Local model unloaded (saves RAM & battery)",
    val errorMessage: String? = null
) {
    val isReady: Boolean get() = lifecycle == LocalEngineLifecycle.READY
    val isLoaded: Boolean get() = lifecycle == LocalEngineLifecycle.READY || lifecycle == LocalEngineLifecycle.GENERATING
}

interface LocalInferenceClient {
    val state: StateFlow<LocalEngineState>
    val debugInfo: StateFlow<LocalInferenceDebugInfo>
        get() = EMPTY_DEBUG_INFO_FLOW

    suspend fun loadModel(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean): Result<Unit>
    suspend fun testModel(spec: LocalLlmModelSpec, modelPath: String, preferGpu: Boolean): Result<String>
    suspend fun unloadModel()
    fun streamReply(
        spec: LocalLlmModelSpec,
        modelPath: String,
        preferGpu: Boolean,
        systemInstruction: String,
        historyMessages: List<ChatMessage>,
        userPrompt: String
    ): Flow<String>

    fun streamReply(
        spec: LocalLlmModelSpec,
        modelPath: String,
        preferGpu: Boolean,
        systemInstruction: String,
        historyMessages: List<ChatMessage>,
        userPrompt: String,
        conversationKey: String,
        isVoiceMode: Boolean
    ): Flow<String> = streamReply(
        spec = spec,
        modelPath = modelPath,
        preferGpu = preferGpu,
        systemInstruction = systemInstruction,
        historyMessages = historyMessages,
        userPrompt = userPrompt
    )

    fun cancelCurrentGeneration()
    fun shutdown()
}

private data class InspectedModelMetadata(
    val modelMaxContextTokens: Int = 2048,
    val supportsThinking: Boolean = false,
    val supportsSpeculativeDecoding: Boolean = false,
    val defaultSamplerParams: SamplerParameters? = null
)

/**
 * Real on-device LLM inference powered by Google LiteRT-LM (`com.google.ai.edge.litertlm`).
 * Enforces single-thread ownership, CPU thread sizing, thinking-mode disablement on chat turns,
 * KV-cache Conversation reuse across turns, and real `BenchmarkInfo` diagnostics.
 */
class LiteRtLmEngine(context: Context) : LocalInferenceClient {
    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MYAI-LiteRT-LM").apply { isDaemon = true }
    }
    private val engineDispatcher = executor.asCoroutineDispatcher()
    private val engineScope = CoroutineScope(SupervisorJob() + engineDispatcher)
    private val mutex = Mutex()

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var activeModelPath: String? = null
    private var activeSystemInstruction: String = ""
    private var activeConversationKey: String = ""
    private var activeHistorySnapshot: List<ConversationTurnSeed> = emptyList()
    private var activeMetadata: InspectedModelMetadata = InspectedModelMetadata()
    private var activeMaxContextTokens: Int = 2048
    private var activeCpuThreads: Int = 4
    private var activeModelInitTimeMs: Long = 0L
    private var lastContextTokensUsed: Int = 0

    private val _state = MutableStateFlow(LocalEngineState())
    override val state: StateFlow<LocalEngineState> = _state.asStateFlow()

    private val _debugInfo = MutableStateFlow(LocalInferenceDebugInfo())
    override val debugInfo: StateFlow<LocalInferenceDebugInfo> = _debugInfo.asStateFlow()

    override suspend fun loadModel(
        spec: LocalLlmModelSpec,
        modelPath: String,
        preferGpu: Boolean
    ): Result<Unit> = withContext(engineDispatcher) {
        mutex.withLock {
            loadModelInternalLocked(spec, modelPath, preferGpu)
        }
    }

    override suspend fun testModel(
        spec: LocalLlmModelSpec,
        modelPath: String,
        preferGpu: Boolean
    ): Result<String> = withContext(engineDispatcher) {
        mutex.withLock {
            val loadRes = loadModelInternalLocked(spec, modelPath, preferGpu)
            if (loadRes.isFailure) {
                return@withContext Result.failure(
                    loadRes.exceptionOrNull() ?: IllegalStateException("Engine failed to initialize ${spec.name}.")
                )
            }
            val loadedEngine = engine ?: return@withContext Result.failure(
                IllegalStateException("LiteRT-LM engine instance was null after initialization.")
            )
            resetActiveConversationLocked()

            var testConv: Conversation? = null
            val startEpochMs = System.currentTimeMillis()
            val startNs = System.nanoTime()
            var firstTokenMs = 0L
            val filter = StreamingThinkTagFilter()
            try {
                val thinkingCfg = if (activeMetadata.supportsThinking) ThinkingConfig(false, 0) else null
                testConv = loadedEngine.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of("Reply directly and briefly."),
                        samplerConfig = SamplerConfig(topK = 8, topP = 0.9, temperature = 0.2),
                        maxOutputToken = 32,
                        thinkingConfig = thinkingCfg
                    )
                )
                val outputBuilder = StringBuilder()
                testConv.sendMessageAsync(
                    text = "Reply with one word: OK.",
                    maxOutputToken = 32,
                    thinkingConfig = thinkingCfg
                ).collect { chunk ->
                    val piece = filter.pushChunk(extractTextFromMessage(chunk))
                    if (piece.isNotEmpty()) {
                        if (firstTokenMs == 0L) {
                            firstTokenMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                        }
                        outputBuilder.append(piece)
                    }
                }
                outputBuilder.append(filter.flushRemainder())
                val reply = outputBuilder.toString().trim()
                if (reply.isEmpty()) {
                    throw IllegalStateException("Model initialized but returned empty inference output.")
                }
                val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                publishBenchmarkLocked(
                    conv = testConv,
                    spec = spec,
                    conversationKey = "model-test",
                    reused = false,
                    maxOutputTokens = 32,
                    startEpochMs = startEpochMs,
                    firstTokenMs = firstTokenMs,
                    totalResponseMs = totalMs,
                    thoughtCharsSkipped = filter.skippedThoughtChars,
                    promptPreview = "Reply with one word: OK.",
                    error = null
                )
                val backendUsed = _state.value.backendLabel
                _state.value = _state.value.copy(
                    lifecycle = LocalEngineLifecycle.READY,
                    statusMessage = "Verified ($backendUsed) • ${spec.name}",
                    errorMessage = null
                )
                Result.success("Verified ($backendUsed) in ${totalMs}ms: \"${reply.take(60)}\"")
            } catch (e: Throwable) {
                safeLogE(TAG, "LiteRT-LM testModel inference failed for ${spec.name}", e)
                val errMsg = e.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "LiteRT-LM runtime inference test failed."
                _debugInfo.value = _debugInfo.value.copy(
                    lastError = errMsg,
                    totalResponseTimeMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                )
                _state.value = LocalEngineState(
                    lifecycle = LocalEngineLifecycle.ERROR,
                    loadedModelId = spec.id,
                    loadedModelName = spec.name,
                    statusMessage = "Model verification failed",
                    errorMessage = errMsg
                )
                Result.failure(IllegalStateException(errMsg, e))
            } finally {
                runCatching { testConv?.close() }
            }
        }
    }

    private suspend fun loadModelInternalLocked(
        spec: LocalLlmModelSpec,
        modelPath: String,
        preferGpu: Boolean
    ): Result<Unit> {
        val file = File(modelPath)
        if (!file.exists() || !file.isFile) {
            val msg = "Model file missing at $modelPath. Download or import a .litertlm model first."
            recordLoadFailureLocked(spec, "Local model unavailable", msg)
            return Result.failure(IllegalStateException(msg))
        }
        if (file.length() < spec.minAcceptableBytes || !LocalModelFormatValidator.hasValidLiteRtLmHeader(file)) {
            val msg = "Invalid or corrupted .litertlm file (${file.name}, ${file.length()} bytes). Delete and re-download the model."
            recordLoadFailureLocked(spec, "Model file corrupted", msg)
            return Result.failure(IllegalStateException(msg))
        }
        val hw = runCatching { DeviceHardwareEvaluator.evaluate(appContext) }.getOrNull()
        val compat = DeviceHardwareEvaluator.evaluateModelCompatibility(spec, hw, file.length())
        if (!compat.isCompatible) {
            val msg = compat.blockingReason ?: "Model incompatible with this device hardware."
            recordLoadFailureLocked(spec, "Hardware incompatible", msg)
            return Result.failure(IllegalStateException(msg))
        }

        if (engine != null && activeModelPath == modelPath) {
            _debugInfo.value = _debugInfo.value.copy(
                deviceAvailableRamBytes = hw?.availableRamBytes ?: _debugInfo.value.deviceAvailableRamBytes,
                deviceTotalRamBytes = hw?.totalRamBytes ?: _debugInfo.value.deviceTotalRamBytes,
                hardwareWarning = compat.ramWarning
            )
            return Result.success(Unit)
        }

        releaseInternalLocked()
        _state.value = LocalEngineState(
            lifecycle = LocalEngineLifecycle.LOADING,
            loadedModelId = spec.id,
            loadedModelName = spec.name,
            backendLabel = if (preferGpu) "GPU" else "CPU",
            statusMessage = "Loading ${spec.name} into memory…"
        )

        val meta = inspectModelMetadata(modelPath)
        val cpuThreads = DeviceHardwareEvaluator.recommendedCpuThreads(
            hw?.cpuCores ?: Runtime.getRuntime().availableProcessors()
        )
        val maxContext = DeviceHardwareEvaluator.recommendedMaxContextTokens(
            modelMaxContext = meta.modelMaxContextTokens,
            profile = hw
        )

        val backendsToTry = if (preferGpu) {
            listOf(Backend.GPU() to "GPU", Backend.CPU(threadCount = cpuThreads) to "CPU ($cpuThreads threads)")
        } else {
            listOf(Backend.CPU(threadCount = cpuThreads) to "CPU ($cpuThreads threads)")
        }

        var lastError: Throwable? = null
        for ((backend, label) in backendsToTry) {
            var initializedEngine: Engine? = null
            try {
                val initStartNs = System.nanoTime()
                val config = EngineConfig(
                    modelPath = modelPath,
                    backend = backend,
                    maxNumTokens = maxContext,
                    cacheDir = appContext.cacheDir.path
                )
                val created = Engine(config)
                created.initialize()
                val initMs = ((System.nanoTime() - initStartNs) / 1_000_000L).coerceAtLeast(1L)
                initializedEngine = created

                engine = created
                activeModelPath = modelPath
                activeMetadata = meta
                activeMaxContextTokens = maxContext
                activeCpuThreads = cpuThreads
                activeModelInitTimeMs = initMs

                _debugInfo.value = LocalInferenceDebugInfo(
                    modelId = spec.id,
                    modelName = spec.name,
                    modelFileSizeBytes = file.length(),
                    quantization = spec.quantization,
                    backendUsed = label,
                    cpuThreads = cpuThreads,
                    supportsThinking = meta.supportsThinking,
                    thinkingEnabled = false,
                    maxContextTokensConfigured = maxContext,
                    modelInitTimeMs = initMs,
                    deviceAvailableRamBytes = hw?.availableRamBytes ?: 0L,
                    deviceTotalRamBytes = hw?.totalRamBytes ?: 0L,
                    hardwareWarning = compat.ramWarning,
                    lastError = null
                )

                _state.value = LocalEngineState(
                    lifecycle = LocalEngineLifecycle.READY,
                    loadedModelId = spec.id,
                    loadedModelName = spec.name,
                    backendLabel = label,
                    statusMessage = "Ready ($label) • ${spec.name} (${initMs}ms)",
                    errorMessage = null
                )
                safeLogI(TAG, "LiteRT-LM initialized ${spec.name} on $label in ${initMs}ms (maxTokens=$maxContext, thinking=${meta.supportsThinking})")
                return Result.success(Unit)
            } catch (e: Throwable) {
                lastError = e
                safeLogW(TAG, "LiteRT-LM failed to initialize ${spec.name} on $label: ${e.message}", e)
                resetActiveConversationLocked()
                runCatching { initializedEngine?.close() }
                engine = null
            }
        }

        val errMsg = lastError?.localizedMessage?.takeIf { it.isNotBlank() }
            ?: "Unable to initialize local LLM on this device."
        recordLoadFailureLocked(spec, "Local model load failed", errMsg, hw, compat.ramWarning)
        return Result.failure(lastError ?: IllegalStateException(errMsg))
    }

    private fun recordLoadFailureLocked(
        spec: LocalLlmModelSpec,
        status: String,
        errMsg: String,
        hw: DeviceHardwareProfile? = null,
        ramWarning: String? = null
    ) {
        _debugInfo.value = _debugInfo.value.copy(
            modelId = spec.id,
            modelName = spec.name,
            quantization = spec.quantization,
            deviceAvailableRamBytes = hw?.availableRamBytes ?: _debugInfo.value.deviceAvailableRamBytes,
            deviceTotalRamBytes = hw?.totalRamBytes ?: _debugInfo.value.deviceTotalRamBytes,
            hardwareWarning = ramWarning ?: _debugInfo.value.hardwareWarning,
            lastError = errMsg
        )
        _state.value = LocalEngineState(
            lifecycle = LocalEngineLifecycle.ERROR,
            loadedModelId = spec.id,
            loadedModelName = spec.name,
            statusMessage = status,
            errorMessage = errMsg
        )
    }

    override suspend fun unloadModel() {
        withContext(engineDispatcher) {
            mutex.withLock {
                releaseInternalLocked()
            }
        }
    }

    override fun cancelCurrentGeneration() {
        engineScope.launch {
            runCatching { conversation?.cancelProcess() }
        }
    }

    override fun streamReply(
        spec: LocalLlmModelSpec,
        modelPath: String,
        preferGpu: Boolean,
        systemInstruction: String,
        historyMessages: List<ChatMessage>,
        userPrompt: String
    ): Flow<String> = streamReply(
        spec = spec,
        modelPath = modelPath,
        preferGpu = preferGpu,
        systemInstruction = systemInstruction,
        historyMessages = historyMessages,
        userPrompt = userPrompt,
        conversationKey = "",
        isVoiceMode = false
    )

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
        mutex.withLock {
            loadModelInternalLocked(spec, modelPath, preferGpu).getOrThrow()

            val loadedEngine = checkNotNull(engine) { "Local engine failed to initialize." }
            val cleanPrompt = userPrompt.trim()
            if (cleanPrompt.isEmpty()) {
                throw IllegalArgumentException("Prompt cannot be empty for offline inference.")
            }

            val maxOutputTokens = if (isVoiceMode) VOICE_MAX_OUTPUT_TOKENS else CHAT_MAX_OUTPUT_TOKENS
            val incomingWindow = OfflineConversationPolicy.selectInitialHistoryWindow(historyMessages)
            val reuseExisting = OfflineConversationPolicy.shouldReuseConversation(
                hasActiveConversation = conversation != null,
                activeModelPath = activeModelPath,
                requestedModelPath = modelPath,
                activeSystemInstruction = activeSystemInstruction,
                requestedSystemInstruction = systemInstruction,
                activeConversationKey = activeConversationKey,
                requestedConversationKey = conversationKey,
                activeHistorySnapshot = activeHistorySnapshot,
                incomingHistoryWindow = incomingWindow,
                currentContextTokensUsed = lastContextTokensUsed,
                maxContextTokens = activeMaxContextTokens
            )

            val conv = if (reuseExisting && conversation != null) {
                conversation!!
            } else {
                createConversationLocked(
                    loadedEngine = loadedEngine,
                    systemInstruction = systemInstruction,
                    historyWindow = incomingWindow,
                    conversationKey = conversationKey,
                    maxOutputTokens = maxOutputTokens,
                    temperatureOverride = null
                )
            }

            _state.value = _state.value.copy(
                lifecycle = LocalEngineLifecycle.GENERATING,
                statusMessage = "Generating on-device (${_state.value.backendLabel})…",
                errorMessage = null
            )

            val thinkingCfg = if (activeMetadata.supportsThinking) ThinkingConfig(false, 0) else null
            val startEpochMs = System.currentTimeMillis()
            val startNs = System.nanoTime()
            _debugInfo.value = _debugInfo.value.copy(
                conversationReused = reuseExisting,
                conversationId = conversationKey.ifBlank { "active" },
                maxOutputTokensConfigured = maxOutputTokens,
                thinkingEnabled = false,
                inferenceStartEpochMs = startEpochMs,
                timeToFirstTokenMs = 0L,
                promptTokenCount = 0,
                generatedTokenCount = 0,
                thoughtTokensSkipped = 0,
                prefillTokensPerSec = 0f,
                decodeTokensPerSec = 0f,
                totalResponseTimeMs = 0L,
                lastError = null,
                lastPromptPreview = cleanPrompt.take(100)
            )

            try {
                var activeConv = conv
                var usedReuse = reuseExisting
                var attempt = 0
                var finalAnswer = ""
                var firstTokenMs = 0L
                var skippedThoughtChars = 0

                while (attempt < 2) {
                    val filter = StreamingThinkTagFilter()
                    val guardBuffer = StringBuilder()
                    var guardReleased = false
                    val attemptReply = StringBuilder()
                    var attemptFirstTokenMs = 0L

                    activeConv.sendMessageAsync(
                        text = cleanPrompt,
                        maxOutputToken = maxOutputTokens,
                        thinkingConfig = thinkingCfg
                    ).collect { chunk ->
                        val piece = filter.pushChunk(extractTextFromMessage(chunk))
                        if (piece.isNotEmpty()) {
                            if (attemptFirstTokenMs == 0L) {
                                attemptFirstTokenMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                            }
                            attemptReply.append(piece)
                            if (guardReleased) {
                                emit(piece)
                            } else {
                                guardBuffer.append(piece)
                                if (guardBuffer.length >= CANNED_GUARD_BUFFER_CHARS &&
                                    !guardBuffer.toString().lowercase().contains("offline model")
                                ) {
                                    guardReleased = true
                                    emit(guardBuffer.toString())
                                    guardBuffer.setLength(0)
                                }
                            }
                        }
                    }

                    val tail = filter.flushRemainder()
                    if (tail.isNotEmpty()) {
                        attemptReply.append(tail)
                        if (guardReleased) {
                            emit(tail)
                        } else {
                            guardBuffer.append(tail)
                        }
                    }

                    val candidate = attemptReply.toString().trim()
                    val isDegenerate = LocalResponseSanitizer.isDegenerateCannedGreeting(cleanPrompt, candidate)
                    if (!guardReleased && isDegenerate && attempt == 0) {
                        safeLogW(TAG, "Detected canned/empty offline reply on attempt 0; resetting Conversation cleanly and retrying once.")
                        activeConv = createConversationLocked(
                            loadedEngine = loadedEngine,
                            systemInstruction = "Answer the user's question directly and concisely.",
                            historyWindow = emptyList(),
                            conversationKey = conversationKey,
                            maxOutputTokens = maxOutputTokens,
                            temperatureOverride = 0.55
                        )
                        usedReuse = false
                        attempt++
                        continue
                    }

                    if (!guardReleased && isDegenerate) {
                        throw IllegalStateException(
                            "Offline model returned a generic or empty response instead of answering the prompt. Run Test Model or switch models in Model Manager."
                        )
                    }

                    if (!guardReleased && guardBuffer.isNotEmpty()) {
                        emit(guardBuffer.toString())
                    }

                    finalAnswer = candidate
                    firstTokenMs = attemptFirstTokenMs
                    skippedThoughtChars = filter.skippedThoughtChars
                    break
                }

                val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                activeHistorySnapshot = (if (usedReuse) activeHistorySnapshot else incomingWindow) +
                    listOf(
                        ConversationTurnSeed("user", cleanPrompt.take(400)),
                        ConversationTurnSeed("model", finalAnswer.take(400))
                    )
                if (activeHistorySnapshot.size > OfflineConversationPolicy.DEFAULT_MAX_HISTORY_TURNS) {
                    activeHistorySnapshot = activeHistorySnapshot.takeLast(OfflineConversationPolicy.DEFAULT_MAX_HISTORY_TURNS)
                }

                publishBenchmarkLocked(
                    conv = activeConv,
                    spec = spec,
                    conversationKey = conversationKey.ifBlank { "active" },
                    reused = usedReuse,
                    maxOutputTokens = maxOutputTokens,
                    startEpochMs = startEpochMs,
                    firstTokenMs = firstTokenMs,
                    totalResponseMs = totalMs,
                    thoughtCharsSkipped = skippedThoughtChars,
                    promptPreview = cleanPrompt.take(100),
                    error = null
                )

                _state.value = _state.value.copy(
                    lifecycle = LocalEngineLifecycle.READY,
                    statusMessage = "Ready (${_state.value.backendLabel}) • ${spec.name}"
                )
            } catch (e: CancellationException) {
                runCatching { conversation?.cancelProcess() }
                _state.value = _state.value.copy(
                    lifecycle = LocalEngineLifecycle.READY,
                    statusMessage = "Ready (${_state.value.backendLabel}) • ${spec.name}"
                )
                throw e
            } catch (e: Exception) {
                safeLogE(TAG, "LiteRT-LM generation error", e)
                val errMsg = e.localizedMessage ?: "Offline generation failed"
                _debugInfo.value = _debugInfo.value.copy(
                    totalResponseTimeMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L),
                    lastError = errMsg
                )
                _state.value = _state.value.copy(
                    lifecycle = LocalEngineLifecycle.READY,
                    errorMessage = errMsg
                )
                throw e
            }
        }
    }.flowOn(engineDispatcher)

    private fun createConversationLocked(
        loadedEngine: Engine,
        systemInstruction: String,
        historyWindow: List<ConversationTurnSeed>,
        conversationKey: String,
        maxOutputTokens: Int,
        temperatureOverride: Double?
    ): Conversation {
        resetActiveConversationLocked()
        val initialMessages = historyWindow.map { turn ->
            if (turn.role == "model") Message.model(turn.content) else Message.user(turn.content)
        }
        val params = activeMetadata.defaultSamplerParams
        val topK = params?.topK?.takeIf { it in 1..40 } ?: 24
        val topP = params?.topP?.toDouble()?.takeIf { it in 0.1..1.0 } ?: 0.90
        val temp = temperatureOverride ?: (params?.temperature?.toDouble()?.takeIf { it in 0.05..1.2 } ?: 0.65)
        val thinkingCfg = if (activeMetadata.supportsThinking) ThinkingConfig(false, 0) else null

        val created = loadedEngine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(systemInstruction),
                initialMessages = initialMessages,
                samplerConfig = SamplerConfig(topK = topK, topP = topP, temperature = temp),
                maxOutputToken = maxOutputTokens,
                thinkingConfig = thinkingCfg,
                enableSpeculativeDecoding = if (activeMetadata.supportsSpeculativeDecoding) true else null
            )
        )
        conversation = created
        activeSystemInstruction = systemInstruction
        activeConversationKey = conversationKey
        activeHistorySnapshot = historyWindow
        lastContextTokensUsed = 0
        return created
    }

    @OptIn(ExperimentalApi::class)
    private fun publishBenchmarkLocked(
        conv: Conversation,
        spec: LocalLlmModelSpec,
        conversationKey: String,
        reused: Boolean,
        maxOutputTokens: Int,
        startEpochMs: Long,
        firstTokenMs: Long,
        totalResponseMs: Long,
        thoughtCharsSkipped: Int,
        promptPreview: String,
        error: String?
    ) {
        val bench = runCatching { conv.getBenchmarkInfo() }.getOrNull()
        val totalTokens = runCatching { conv.getTokenCount() }.getOrDefault(0)
        lastContextTokensUsed = totalTokens
        val hw = runCatching { DeviceHardwareEvaluator.evaluate(appContext) }.getOrNull()

        val initMs = bench?.initTimeInSecond
            ?.takeIf { it > 0.0 }
            ?.let { (it * 1000.0).roundToLong() }
            ?: activeModelInitTimeMs
        val ttftMs = bench?.timeToFirstTokenInSecond
            ?.takeIf { it > 0.0 }
            ?.let { (it * 1000.0).roundToLong() }
            ?: firstTokenMs
        val prefillTokens = bench?.lastPrefillTokenCount ?: 0
        val decodeTokens = bench?.lastDecodeTokenCount ?: 0
        val prefillRate = bench?.lastPrefillTokensPerSecond?.toFloat() ?: 0f
        val decodeRate = bench?.lastDecodeTokensPerSecond?.toFloat() ?: 0f

        _debugInfo.value = _debugInfo.value.copy(
            modelId = spec.id,
            modelName = spec.name,
            quantization = spec.quantization,
            backendUsed = _state.value.backendLabel,
            cpuThreads = activeCpuThreads,
            supportsThinking = activeMetadata.supportsThinking,
            thinkingEnabled = false,
            maxContextTokensConfigured = activeMaxContextTokens,
            maxOutputTokensConfigured = maxOutputTokens,
            conversationReused = reused,
            conversationId = conversationKey,
            totalConversationTokens = totalTokens,
            modelInitTimeMs = initMs,
            inferenceStartEpochMs = startEpochMs,
            timeToFirstTokenMs = ttftMs,
            promptTokenCount = prefillTokens,
            generatedTokenCount = decodeTokens,
            thoughtTokensSkipped = thoughtCharsSkipped,
            prefillTokensPerSec = prefillRate,
            decodeTokensPerSec = decodeRate,
            totalResponseTimeMs = totalResponseMs,
            deviceAvailableRamBytes = hw?.availableRamBytes ?: _debugInfo.value.deviceAvailableRamBytes,
            deviceTotalRamBytes = hw?.totalRamBytes ?: _debugInfo.value.deviceTotalRamBytes,
            lastError = error,
            lastPromptPreview = promptPreview
        )
    }

    private fun resetActiveConversationLocked() {
        runCatching { conversation?.close() }
        conversation = null
        activeSystemInstruction = ""
        activeConversationKey = ""
        activeHistorySnapshot = emptyList()
        lastContextTokensUsed = 0
    }

    private suspend fun releaseInternalLocked() {
        if (_state.value.lifecycle == LocalEngineLifecycle.GENERATING) {
            runCatching { conversation?.cancelProcess() }
            delay(100L)
        }
        resetActiveConversationLocked()
        runCatching { engine?.close() }
        engine = null
        activeModelPath = null
        activeMetadata = InspectedModelMetadata()
        activeModelInitTimeMs = 0L
        _state.value = LocalEngineState(
            lifecycle = LocalEngineLifecycle.UNLOADED,
            statusMessage = "Local model unloaded (saves RAM & battery)"
        )
    }

    override fun shutdown() {
        engineScope.launch {
            mutex.withLock {
                releaseInternalLocked()
            }
            executor.shutdown()
        }.invokeOnCompletion {
            engineScope.cancel()
        }
    }

    companion object {
        private fun inspectModelMetadata(modelPath: String): InspectedModelMetadata {
            return runCatching {
                ModelInfo.from(modelPath).use { info ->
                    val maxCtx = runCatching { info.maxContextTokens() }.getOrDefault(2048)
                        .takeIf { it > 0 } ?: 2048
                    val llmCap = info as? LlmCapability
                    InspectedModelMetadata(
                        modelMaxContextTokens = maxCtx,
                        supportsThinking = runCatching { llmCap?.supportsThinking() == true }.getOrDefault(false),
                        supportsSpeculativeDecoding = runCatching { llmCap?.hasSpeculativeDecodingSupport() == true }.getOrDefault(false),
                        defaultSamplerParams = runCatching { llmCap?.defaultSamplerParams() }.getOrNull()
                    )
                }
            }.getOrDefault(InspectedModelMetadata())
        }

        internal fun extractTextFromMessage(message: Message): String {
            return message.contents.contents
                .filterIsInstance<Content.Text>()
                .joinToString("") { it.text }
        }

        fun buildOfflineSystemInstruction(
            preferredLanguageCode: String,
            detectedLanguage: DetectedLanguage,
            customInstructions: String,
            memoryNotes: List<String>,
            isVoiceMode: Boolean,
            recentTaskContext: List<String> = emptyList()
        ): String {
            val lang = LanguageOption.fromCode(preferredLanguageCode)
            val langLine = if (lang == LanguageOption.AUTO) {
                "Reply in the user's language (detected: ${detectedLanguage.displayName})."
            } else {
                "Reply in ${lang.displayName} (${lang.nativeLabel}) unless asked to translate."
            }
            val urduRule = if (lang == LanguageOption.URDU || detectedLanguage.code == "ur") {
                " Write Urdu in Urdu script (اردو), never Hindi Devanagari."
            } else ""
            val customLine = customInstructions.trim().take(240).takeIf { it.isNotBlank() }
                ?.let { "\nUser preference: $it" } ?: ""
            val memoryLine = if (memoryNotes.isNotEmpty()) {
                "\nUser memory: " + memoryNotes.take(4).joinToString("; ") { it.take(80) }
            } else ""
            val taskLine = if (recentTaskContext.isNotEmpty()) {
                "\nTasks: " + recentTaskContext.take(3).joinToString("; ") { it.take(80) }
            } else ""
            val voiceRule = if (isVoiceMode) " Keep replies to 2-3 spoken sentences." else ""

            return "You are MY AI, a helpful assistant. $langLine$urduRule " +
                "ANTI-ECHO RULE: Answer directly with clear, practical facts without repeating the question or giving generic greetings.$voiceRule$customLine$memoryLine$taskLine"
        }

        fun buildOfflineContextualPrompt(
            historyMessages: List<ChatMessage>,
            currentPrompt: String
        ): String = currentPrompt.trim()
    }
}
