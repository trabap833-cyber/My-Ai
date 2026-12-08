package com.example.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.example.ai.local.LocalModelCatalog
import com.example.ai.local.ModelDownloadManager
import com.example.data.AiEngineMode
import com.example.data.DetectedLanguage
import com.example.data.LanguageDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

private const val TAG = "VoiceController"

class VoiceController(
    context: Context,
    private val modelDownloadManager: ModelDownloadManager? = null
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val voskEngine = VoskOfflineSpeechEngine()

    private data class QueuedUtterance(
        val messageId: String,
        val rawText: String,
        val detectedLanguage: DetectedLanguage,
        val speechRate: Float,
        val flushQueue: Boolean,
        val isFinalSegment: Boolean,
        val sessionToken: Long,
        val onAllCompleted: (() -> Unit)?
    )

    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private val coordinator = VoiceSessionCoordinator()
    private val utteranceMeta = mutableMapOf<String, Pair<Long, (() -> Unit)?>>()

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var isTtsInitializing = false
    private val pendingSpeakQueue = mutableListOf<QueuedUtterance>()

    private var activeDictationCallback: ((String) -> Unit)? = null
    private var liveTurnCallback: ((String) -> Unit)? = null
    private var liveLanguageCode: String = "auto"
    private var liveActiveConversationLang: String? = null
    private var liveSpeechRate: Float = 1.0f

    private var currentIsOnline: Boolean = true
    private var currentEngineMode: AiEngineMode = AiEngineMode.AUTO
    private var preferOfflineVoiceEngine: Boolean = true
    private var wakeWordEnabled: Boolean = false
    private var wakeWordUnlockedForSession: Boolean = false
    private var selectedTtsVoiceName: String = ""

    private var manualStopRequested = false
    private var retriedLocaleFallback = false
    private var retriedBusy = false
    private var audioFocusRequest: AudioFocusRequest? = null

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    fun configureHybridSpeech(
        isOnline: Boolean,
        engineMode: AiEngineMode,
        preferOfflineVoice: Boolean,
        wakeWordEnabled: Boolean,
        selectedTtsVoiceName: String
    ) {
        this.currentIsOnline = isOnline
        this.currentEngineMode = engineMode
        this.preferOfflineVoiceEngine = preferOfflineVoice
        this.wakeWordEnabled = wakeWordEnabled
        this.selectedTtsVoiceName = selectedTtsVoiceName
        val label = computeActiveSpeechLabel(liveLanguageCode)
        _state.value = _state.value.copy(
            speechEngineLabel = label.first,
            isOfflineSpeechActive = label.second
        )
    }

    suspend fun prepareAsync() {
        val androidAvail = withContext(Dispatchers.Main) {
            runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)
        }
        val hasVosk = (modelDownloadManager?.installedVoicePacks?.value?.isNotEmpty() == true)
        _state.value = _state.value.copy(isSpeechRecognitionAvailable = androidAvail || hasVosk)
        runOnMain { ensureTtsInitialized() }
    }

    private fun ensureTtsInitialized() {
        if (tts != null || isTtsInitializing) return
        isTtsInitializing = true
        runOnMain {
            try {
                tts = TextToSpeech(appContext) { status ->
                    runOnMain {
                        isTtsInitializing = false
                        if (status == TextToSpeech.SUCCESS) {
                            val usage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                AudioAttributes.USAGE_ASSISTANT
                            } else {
                                AudioAttributes.USAGE_MEDIA
                            }
                            tts?.setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(usage)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build()
                            )
                            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {}

                                override fun onDone(utteranceId: String?) {
                                    runOnMain { handleUtteranceFinished(utteranceId, hadError = false) }
                                }

                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    runOnMain { handleUtteranceFinished(utteranceId, hadError = true) }
                                }

                                override fun onError(utteranceId: String?, errorCode: Int) {
                                    runOnMain { handleUtteranceFinished(utteranceId, hadError = true) }
                                }
                            })
                            val voices = extractInstalledVoices(tts)
                            _state.value = _state.value.copy(
                                isTtsReady = true,
                                availableTtsVoices = voices
                            )
                            val queued = pendingSpeakQueue.toList()
                            pendingSpeakQueue.clear()
                            queued.forEach { speakItem(it) }
                        } else {
                            pendingSpeakQueue.clear()
                            Log.w(TAG, "TextToSpeech init failed with status=$status")
                            _state.value = _state.value.copy(
                                isTtsReady = false,
                                errorMessage = "Text-to-Speech engine unavailable on this device."
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                isTtsInitializing = false
                pendingSpeakQueue.clear()
                Log.e(TAG, "TextToSpeech constructor failed", e)
            }
        }
    }

    private fun extractInstalledVoices(engine: TextToSpeech?): List<TtsVoiceInfo> {
        if (engine == null) return emptyList()
        return runCatching {
            engine.voices.orEmpty()
                .filter { it.locale != null }
                .sortedWith(
                    compareBy<Voice> { it.isNetworkConnectionRequired }
                        .thenBy { it.locale.displayName }
                        .thenBy { it.name }
                )
                .take(40)
                .map { voice ->
                    val offlineLabel = if (voice.isNetworkConnectionRequired) "Online" else "Offline"
                    TtsVoiceInfo(
                        name = voice.name,
                        localeTag = voice.locale.toLanguageTag(),
                        displayLabel = "${voice.locale.displayName} • ${voice.name.substringAfterLast('-')} ($offlineLabel)",
                        isOfflineCapable = !voice.isNetworkConnectionRequired
                    )
                }
        }.getOrDefault(emptyList())
    }

    private fun handleUtteranceFinished(utteranceId: String?, hadError: Boolean) {
        val meta = utteranceId?.let { utteranceMeta.remove(it) }
        val isFinal = meta != null
        if (!isFinal && utteranceMeta.isNotEmpty()) {
            return
        }
        if (utteranceMeta.isEmpty()) {
            abandonAudioFocus()
            _state.value = _state.value.copy(speakingMessageId = null)
        }
        val token = meta?.first
        val completion = meta?.second
        if (token != null && token == coordinator.generationToken) {
            completion?.invoke()
            if (hadError) {
                Log.w(TAG, "TTS utterance error for id=$utteranceId")
            }
        }
    }

    // --- Single-Turn Voice Dictation (Composer Mic) ---

    fun startListening(
        languageCode: String,
        activeConversationLanguage: String? = null,
        onResult: (String) -> Unit
    ) {
        runOnMain {
            stopSpeakingInternal(abandonFocus = true)
            activeDictationCallback = onResult
            retriedLocaleFallback = false
            retriedBusy = false
            manualStopRequested = false

            val lang = resolveDisplayLanguage(languageCode, activeConversationLanguage)
            val voskDir = resolveVoskPackIfPreferredOrOffline(lang.code)

            if (shouldUseOfflineVosk(lang.code, voskDir)) {
                if (voskDir == null) {
                    val supportNote = LocalModelCatalog.getOfflineSpeechSupportNote(lang.code)
                    _state.value = _state.value.copy(
                        isListening = false,
                        errorMessage = "Offline speech pack needed. $supportNote"
                    )
                    return@runOnMain
                }
                startVoskRecognizerInternal(
                    voskDir = voskDir,
                    isLiveSession = false,
                    sessionToken = coordinator.generationToken
                )
                return@runOnMain
            }

            if (currentEngineMode == AiEngineMode.OFFLINE_ONLY || !currentIsOnline) {
                _state.value = _state.value.copy(
                    isListening = false,
                    errorMessage = "No offline Vosk speech pack downloaded for this language. Download one in Model Manager."
                )
                return@runOnMain
            }

            if (!checkAndroidRecognitionAvailable()) return@runOnMain
            startAndroidRecognizerInternal(
                bcp47Tag = lang.speechRecognitionTag,
                isLiveSession = false,
                sessionToken = coordinator.generationToken
            )
        }
    }

    fun stopListening() {
        runOnMain {
            manualStopRequested = true
            voskEngine.stopListening(emitPending = false)
            runCatching { speechRecognizer?.stopListening() }
            val partial = _state.value.partialTranscript.trim()
            _state.value = _state.value.copy(isListening = false, rmsDb = 0f)
            if (partial.isNotEmpty() && !coordinator.sessionActive) {
                val cb = activeDictationCallback
                activeDictationCallback = null
                cb?.invoke(partial)
            }
        }
    }

    // --- Continuous Real-Time Live Voice Session ---

    fun startLiveSession(
        preferredLanguageCode: String,
        activeConversationLanguage: String? = null,
        speechRate: Float = 1.0f,
        onUserUtterance: (String) -> Unit
    ) {
        runOnMain {
            liveLanguageCode = preferredLanguageCode
            liveActiveConversationLang = activeConversationLanguage
            liveSpeechRate = speechRate
            liveTurnCallback = onUserUtterance
            wakeWordUnlockedForSession = !wakeWordEnabled
            retriedLocaleFallback = false
            retriedBusy = false
            manualStopRequested = false

            val resolvedLang = resolveDisplayLanguage(preferredLanguageCode, activeConversationLanguage)
            val voskDir = resolveVoskPackIfPreferredOrOffline(resolvedLang.code)
            val useVosk = shouldUseOfflineVosk(resolvedLang.code, voskDir)

            if (!useVosk && (currentEngineMode == AiEngineMode.OFFLINE_ONLY || !currentIsOnline)) {
                coordinator.onFatalError()
                _state.value = _state.value.copy(
                    liveSessionActive = true,
                    livePhase = LiveVoicePhase.ERROR,
                    errorMessage = "Offline Voice Mode requires an installed Vosk speech pack in Model Manager."
                )
                return@runOnMain
            }

            if (!useVosk && !checkAndroidRecognitionAvailable()) {
                coordinator.onFatalError()
                _state.value = _state.value.copy(
                    liveSessionActive = true,
                    livePhase = LiveVoicePhase.ERROR
                )
                return@runOnMain
            }

            stopSpeakingInternal(abandonFocus = true)
            val token = coordinator.startSession()
            val engineLabel = if (useVosk) "Offline Vosk STT" else "Online Android STT"

            _state.value = _state.value.copy(
                liveSessionActive = true,
                livePhase = LiveVoicePhase.LISTENING,
                partialTranscript = "",
                errorMessage = null,
                activeLanguageCode = resolvedLang.code,
                activeLanguageDisplay = resolvedLang.displayName,
                speechEngineLabel = engineLabel,
                isOfflineSpeechActive = useVosk,
                wakeWordStandby = wakeWordEnabled && !wakeWordUnlockedForSession
            )

            if (useVosk && voskDir != null) {
                startVoskRecognizerInternal(voskDir, isLiveSession = true, sessionToken = token)
            } else {
                startAndroidRecognizerInternal(
                    bcp47Tag = resolvedLang.speechRecognitionTag,
                    isLiveSession = true,
                    sessionToken = token
                )
            }
        }
    }

    fun notifyLiveThinking(detectedLanguage: DetectedLanguage? = null) {
        runOnMain {
            if (!coordinator.sessionActive) return@runOnMain
            coordinator.onTranscriptCaptured()
            _state.value = _state.value.copy(
                livePhase = coordinator.phase,
                activeLanguageCode = detectedLanguage?.code ?: _state.value.activeLanguageCode,
                activeLanguageDisplay = detectedLanguage?.displayName ?: _state.value.activeLanguageDisplay
            )
            detectedLanguage?.let { liveActiveConversationLang = it.code }
        }
    }

    fun speakLiveSegment(
        messageId: String,
        segmentText: String,
        detectedLanguage: DetectedLanguage,
        speechRate: Float,
        flushFirst: Boolean,
        isFinalSegment: Boolean
    ) {
        runOnMain {
            if (!coordinator.sessionActive) return@runOnMain
            val token = coordinator.generationToken
            coordinator.onAiSpeakingStarted()
            liveActiveConversationLang = detectedLanguage.code
            liveSpeechRate = speechRate

            _state.value = _state.value.copy(
                livePhase = LiveVoicePhase.SPEAKING,
                activeLanguageCode = detectedLanguage.code,
                activeLanguageDisplay = detectedLanguage.displayName,
                errorMessage = null
            )

            enqueueSpeak(
                QueuedUtterance(
                    messageId = messageId,
                    rawText = segmentText,
                    detectedLanguage = detectedLanguage,
                    speechRate = speechRate,
                    flushQueue = flushFirst,
                    isFinalSegment = isFinalSegment,
                    sessionToken = token,
                    onAllCompleted = if (isFinalSegment) {
                        {
                            mainHandler.postDelayed({
                                if (coordinator.onAiSpeechCompleted(token)) {
                                    _state.value = _state.value.copy(
                                        livePhase = LiveVoicePhase.LISTENING,
                                        partialTranscript = ""
                                    )
                                    val resolved = resolveDisplayLanguage(liveLanguageCode, liveActiveConversationLang)
                                    val voskDir = resolveVoskPackIfPreferredOrOffline(resolved.code)
                                    if (shouldUseOfflineVosk(resolved.code, voskDir) && voskDir != null) {
                                        startVoskRecognizerInternal(voskDir, isLiveSession = true, sessionToken = token)
                                    } else {
                                        retriedLocaleFallback = false
                                        retriedBusy = false
                                        startAndroidRecognizerInternal(
                                            resolved.speechRecognitionTag,
                                            isLiveSession = true,
                                            sessionToken = token
                                        )
                                    }
                                }
                            }, 240L)
                        }
                    } else null
                )
            )
        }
    }

    fun interruptLiveAndListen(onCancelAiGeneration: () -> Unit) {
        runOnMain {
            onCancelAiGeneration()
            if (!coordinator.sessionActive) return@runOnMain
            stopSpeakingInternal(abandonFocus = true)
            destroyAllRecognizers()

            val token = coordinator.interruptForUserSpeech()
            retriedLocaleFallback = false
            retriedBusy = false
            manualStopRequested = false

            _state.value = _state.value.copy(
                livePhase = LiveVoicePhase.LISTENING,
                partialTranscript = "",
                errorMessage = null
            )
            val resolved = resolveDisplayLanguage(liveLanguageCode, liveActiveConversationLang)
            val voskDir = resolveVoskPackIfPreferredOrOffline(resolved.code)
            mainHandler.postDelayed({
                if (coordinator.sessionActive && coordinator.generationToken == token &&
                    coordinator.phase == LiveVoicePhase.LISTENING
                ) {
                    if (shouldUseOfflineVosk(resolved.code, voskDir) && voskDir != null) {
                        startVoskRecognizerInternal(voskDir, isLiveSession = true, sessionToken = token)
                    } else {
                        startAndroidRecognizerInternal(
                            resolved.speechRecognitionTag,
                            isLiveSession = true,
                            sessionToken = token
                        )
                    }
                }
            }, 100L)
        }
    }

    fun pauseLiveSession(onCancelAiGeneration: () -> Unit = {}) {
        runOnMain {
            coordinator.pauseSession()
            onCancelAiGeneration()
            stopSpeakingInternal(abandonFocus = true)
            destroyAllRecognizers()
            _state.value = _state.value.copy(
                isListening = false,
                rmsDb = 0f,
                livePhase = if (coordinator.sessionActive) LiveVoicePhase.PAUSED else LiveVoicePhase.IDLE
            )
        }
    }

    fun resumeLiveSession() {
        runOnMain {
            val resolved = resolveDisplayLanguage(liveLanguageCode, liveActiveConversationLang)
            val voskDir = resolveVoskPackIfPreferredOrOffline(resolved.code)
            val useVosk = shouldUseOfflineVosk(resolved.code, voskDir)

            if (!useVosk && !checkAndroidRecognitionAvailable()) {
                coordinator.onFatalError()
                _state.value = _state.value.copy(livePhase = LiveVoicePhase.ERROR)
                return@runOnMain
            }
            stopSpeakingInternal(abandonFocus = true)
            val token = coordinator.resumeSession()
            retriedLocaleFallback = false
            retriedBusy = false
            manualStopRequested = false

            _state.value = _state.value.copy(
                liveSessionActive = true,
                livePhase = LiveVoicePhase.LISTENING,
                partialTranscript = "",
                errorMessage = null,
                speechEngineLabel = if (useVosk) "Offline Vosk STT" else "Online Android STT",
                isOfflineSpeechActive = useVosk
            )
            if (useVosk && voskDir != null) {
                startVoskRecognizerInternal(voskDir, isLiveSession = true, sessionToken = token)
            } else {
                startAndroidRecognizerInternal(resolved.speechRecognitionTag, isLiveSession = true, sessionToken = token)
            }
        }
    }

    fun endLiveSession(onCancelAiGeneration: () -> Unit = {}) {
        runOnMain {
            coordinator.endSession()
            liveTurnCallback = null
            wakeWordUnlockedForSession = false
            onCancelAiGeneration()
            stopSpeakingInternal(abandonFocus = true)
            destroyAllRecognizers()
            _state.value = _state.value.copy(
                isListening = false,
                rmsDb = 0f,
                partialTranscript = "",
                errorMessage = null,
                liveSessionActive = false,
                livePhase = LiveVoicePhase.IDLE,
                wakeWordStandby = false
            )
        }
    }

    fun reportLiveAiError(message: String) {
        runOnMain {
            if (!coordinator.sessionActive) return@runOnMain
            coordinator.onFatalError()
            stopSpeakingInternal(abandonFocus = true)
            _state.value = _state.value.copy(
                livePhase = LiveVoicePhase.ERROR,
                errorMessage = message
            )
        }
    }

    // --- Standard Message TTS ---

    fun speak(
        messageId: String,
        rawText: String,
        preferredLanguageCode: String,
        speechRate: Float = 1.0f
    ) {
        runOnMain {
            val detected = LanguageDetector.detectLanguage(
                text = rawText,
                fallbackLanguageCode = if (preferredLanguageCode == "auto") "en" else preferredLanguageCode
            )
            enqueueSpeak(
                QueuedUtterance(
                    messageId = messageId,
                    rawText = rawText,
                    detectedLanguage = detected,
                    speechRate = speechRate,
                    flushQueue = true,
                    isFinalSegment = true,
                    sessionToken = coordinator.generationToken,
                    onAllCompleted = null
                )
            )
        }
    }

    fun stopSpeaking() {
        runOnMain {
            stopSpeakingInternal(abandonFocus = true)
        }
    }

    fun clearError() {
        _state.value = _state.value.copy(errorMessage = null)
    }

    fun release() {
        runOnMain {
            try {
                coordinator.endSession()
                pendingSpeakQueue.clear()
                utteranceMeta.clear()
                isTtsInitializing = false
                destroyAllRecognizers()
                voskEngine.release()
                stopSpeakingInternal(abandonFocus = true)
                tts?.shutdown()
                tts = null
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing voice controller: ${e.message}")
            }
        }
    }

    // --- Engine Selection Helpers ---

    private fun resolveVoskPackIfPreferredOrOffline(languageCode: String): File? {
        return modelDownloadManager?.getBestInstalledVoicePackDir(languageCode)
    }

    private fun shouldUseOfflineVosk(languageCode: String, voskDir: File?): Boolean {
        if (currentEngineMode == AiEngineMode.OFFLINE_ONLY) return true
        if (!currentIsOnline) return true
        if (currentEngineMode == AiEngineMode.ONLINE_ONLY) return false
        // In AUTO mode while online: use Vosk if user explicitly prefers offline speech AND a pack matching language exists
        if (preferOfflineVoiceEngine && voskDir != null) {
            val exactPack = modelDownloadManager?.installedVoicePacks?.value?.any {
                it.spec.languageCode.equals(languageCode, ignoreCase = true)
            } == true
            if (exactPack) return true
        }
        return false
    }

    private fun computeActiveSpeechLabel(languageCode: String): Pair<String, Boolean> {
        val voskDir = resolveVoskPackIfPreferredOrOffline(languageCode)
        val useVosk = shouldUseOfflineVosk(languageCode, voskDir)
        return if (useVosk) {
            "Offline Vosk STT" to true
        } else {
            "Online Android STT" to false
        }
    }

    // --- Vosk Offline Streaming Recognizer ---

    private fun startVoskRecognizerInternal(
        voskDir: File,
        isLiveSession: Boolean,
        sessionToken: Long
    ) {
        if (isLiveSession && (!coordinator.sessionActive || coordinator.generationToken != sessionToken)) {
            return
        }
        destroyAllRecognizers()
        _state.value = _state.value.copy(
            isListening = true,
            partialTranscript = "",
            errorMessage = null,
            speechEngineLabel = "Offline Vosk STT",
            isOfflineSpeechActive = true,
            livePhase = if (isLiveSession) LiveVoicePhase.LISTENING else _state.value.livePhase
        )

        voskEngine.startListening(
            modelDirectory = voskDir,
            onRmsDb = { db ->
                runOnMain { _state.value = _state.value.copy(rmsDb = db) }
            },
            onPartial = { partial ->
                runOnMain {
                    if (!isLiveSession || coordinator.generationToken == sessionToken) {
                        _state.value = _state.value.copy(partialTranscript = partial)
                    }
                }
            },
            onFinalResult = { text ->
                runOnMain {
                    if (isLiveSession && coordinator.generationToken != sessionToken) return@runOnMain
                    handleCapturedSpeechResult(
                        rawText = text,
                        isLiveSession = isLiveSession,
                        sessionToken = sessionToken,
                        restartBlock = {
                            startVoskRecognizerInternal(voskDir, isLiveSession = true, sessionToken = sessionToken)
                        }
                    )
                }
            },
            onError = { err ->
                runOnMain {
                    if (isLiveSession && coordinator.generationToken != sessionToken) return@runOnMain
                    if (isLiveSession) {
                        coordinator.onFatalError()
                        _state.value = _state.value.copy(
                            isListening = false,
                            rmsDb = 0f,
                            livePhase = LiveVoicePhase.ERROR,
                            errorMessage = err
                        )
                    } else {
                        _state.value = _state.value.copy(
                            isListening = false,
                            rmsDb = 0f,
                            errorMessage = err
                        )
                    }
                }
            }
        )
    }

    private fun handleCapturedSpeechResult(
        rawText: String,
        isLiveSession: Boolean,
        sessionToken: Long,
        restartBlock: () -> Unit
    ) {
        val text = rawText.trim()
        _state.value = _state.value.copy(
            isListening = false,
            partialTranscript = text,
            finalTranscript = text,
            rmsDb = 0f,
            errorMessage = null
        )

        if (text.isNotBlank()) {
            if (isLiveSession) {
                if (wakeWordEnabled && !wakeWordUnlockedForSession) {
                    val (triggered, cleanPrompt) = WakeWordMatcher.extractPromptIfWakeWordTriggered(text)
                    if (!triggered) {
                        _state.value = _state.value.copy(
                            wakeWordStandby = true,
                            partialTranscript = "Say \"Hey MY AI\" to activate…"
                        )
                        mainHandler.postDelayed({
                            if (coordinator.sessionActive && coordinator.generationToken == sessionToken &&
                                coordinator.phase == LiveVoicePhase.LISTENING
                            ) {
                                restartBlock()
                            }
                        }, 180L)
                        return
                    }
                    wakeWordUnlockedForSession = true
                    _state.value = _state.value.copy(wakeWordStandby = false)
                    val promptToSend = cleanPrompt.ifBlank { text }
                    coordinator.onTranscriptCaptured()
                    _state.value = _state.value.copy(livePhase = LiveVoicePhase.THINKING)
                    liveTurnCallback?.invoke(promptToSend)
                } else {
                    coordinator.onTranscriptCaptured()
                    _state.value = _state.value.copy(livePhase = LiveVoicePhase.THINKING)
                    liveTurnCallback?.invoke(text)
                }
            } else {
                val cb = activeDictationCallback
                activeDictationCallback = null
                cb?.invoke(text)
            }
        } else if (isLiveSession) {
            val shouldRetry = coordinator.onRecoverableSilence()
            if (shouldRetry) {
                mainHandler.postDelayed({
                    if (coordinator.sessionActive && coordinator.generationToken == sessionToken &&
                        coordinator.phase == LiveVoicePhase.LISTENING
                    ) {
                        restartBlock()
                    }
                }, 200L)
            } else {
                _state.value = _state.value.copy(
                    livePhase = LiveVoicePhase.PAUSED,
                    errorMessage = "Didn't catch any words. Tap Resume to speak again."
                )
            }
        }
    }

    // --- Android SpeechRecognizer (Online / System STT) ---

    private fun checkAndroidRecognitionAvailable(): Boolean {
        val available = runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)
        if (!available) {
            _state.value = _state.value.copy(
                isSpeechRecognitionAvailable = modelDownloadManager?.installedVoicePacks?.value?.isNotEmpty() == true,
                isListening = false,
                errorMessage = "System speech recognition service is unavailable. Download an offline Vosk voice pack in Model Manager."
            )
            return false
        }
        _state.value = _state.value.copy(isSpeechRecognitionAvailable = true)
        return true
    }

    private fun destroyAllRecognizers() {
        voskEngine.stopListening(emitPending = false)
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        } finally {
            speechRecognizer = null
        }
    }

    private fun startAndroidRecognizerInternal(
        bcp47Tag: String,
        isLiveSession: Boolean,
        sessionToken: Long
    ) {
        if (isLiveSession && (!coordinator.sessionActive || coordinator.generationToken != sessionToken)) {
            return
        }
        try {
            destroyAllRecognizers()
            val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
            speechRecognizer = recognizer

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (isLiveSession && coordinator.generationToken != sessionToken) return
                    _state.value = _state.value.copy(
                        isListening = true,
                        partialTranscript = "",
                        errorMessage = null,
                        speechEngineLabel = "Online Android STT",
                        isOfflineSpeechActive = false,
                        livePhase = if (isLiveSession) LiveVoicePhase.LISTENING else _state.value.livePhase
                    )
                }

                override fun onBeginningOfSpeech() {}

                override fun onRmsChanged(rmsdB: Float) {
                    _state.value = _state.value.copy(rmsDb = rmsdB)
                }

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    _state.value = _state.value.copy(isListening = false, rmsDb = 0f)
                }

                override fun onError(error: Int) {
                    if (isLiveSession && coordinator.generationToken != sessionToken) return

                    if ((error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                            error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) && !retriedLocaleFallback
                    ) {
                        retriedLocaleFallback = true
                        startAndroidRecognizerInternal(Locale.getDefault().toLanguageTag(), isLiveSession, sessionToken)
                        return
                    }

                    if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY && !retriedBusy) {
                        retriedBusy = true
                        destroyAllRecognizers()
                        mainHandler.postDelayed({
                            startAndroidRecognizerInternal(bcp47Tag, isLiveSession, sessionToken)
                        }, 180L)
                        return
                    }

                    val salvaged = _state.value.partialTranscript.trim()
                    if (manualStopRequested && salvaged.isNotEmpty() && !isLiveSession) {
                        manualStopRequested = false
                        _state.value = _state.value.copy(isListening = false, rmsDb = 0f)
                        val cb = activeDictationCallback
                        activeDictationCallback = null
                        cb?.invoke(salvaged)
                        return
                    }

                    if (isLiveSession &&
                        (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                    ) {
                        val shouldRetry = coordinator.onRecoverableSilence()
                        if (shouldRetry) {
                            _state.value = _state.value.copy(
                                isListening = false,
                                rmsDb = 0f,
                                errorMessage = null
                            )
                            mainHandler.postDelayed({
                                if (coordinator.sessionActive && coordinator.generationToken == sessionToken &&
                                    coordinator.phase == LiveVoicePhase.LISTENING
                                ) {
                                    startAndroidRecognizerInternal(bcp47Tag, isLiveSession = true, sessionToken = sessionToken)
                                }
                            }, 250L)
                            return
                        } else {
                            _state.value = _state.value.copy(
                                isListening = false,
                                rmsDb = 0f,
                                livePhase = LiveVoicePhase.PAUSED,
                                errorMessage = "No speech detected. Tap Resume or the orb when you're ready to speak."
                            )
                            return
                        }
                    }

                    val msg = mapRecognizerError(error)
                    if (isLiveSession) {
                        coordinator.onFatalError()
                        _state.value = _state.value.copy(
                            isListening = false,
                            rmsDb = 0f,
                            livePhase = LiveVoicePhase.ERROR,
                            errorMessage = msg
                        )
                    } else {
                        _state.value = _state.value.copy(
                            isListening = false,
                            rmsDb = 0f,
                            errorMessage = msg
                        )
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (isLiveSession && coordinator.generationToken != sessionToken) return
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull()?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?: _state.value.partialTranscript.trim()

                    handleCapturedSpeechResult(
                        rawText = text,
                        isLiveSession = isLiveSession,
                        sessionToken = sessionToken,
                        restartBlock = {
                            startAndroidRecognizerInternal(bcp47Tag, isLiveSession = true, sessionToken = sessionToken)
                        }
                    )
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) {
                        _state.value = _state.value.copy(partialTranscript = text)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, bcp47Tag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, bcp47Tag)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            }
            recognizer.startListening(intent)
        } catch (e: SecurityException) {
            Log.e(TAG, "Microphone permission denied", e)
            if (isLiveSession) coordinator.onFatalError()
            _state.value = _state.value.copy(
                isListening = false,
                livePhase = if (isLiveSession) LiveVoicePhase.ERROR else _state.value.livePhase,
                errorMessage = "Microphone permission is required for voice input."
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start SpeechRecognizer", e)
            if (isLiveSession) coordinator.onFatalError()
            _state.value = _state.value.copy(
                isListening = false,
                livePhase = if (isLiveSession) LiveVoicePhase.ERROR else _state.value.livePhase,
                errorMessage = e.localizedMessage ?: "Could not activate microphone."
            )
        }
    }

    private fun enqueueSpeak(item: QueuedUtterance) {
        if (!_state.value.isTtsReady || tts == null) {
            if (item.flushQueue) {
                pendingSpeakQueue.clear()
            }
            pendingSpeakQueue.add(item)
            ensureTtsInitialized()
            return
        }
        speakItem(item)
    }

    private fun speakItem(item: QueuedUtterance) {
        val engine = tts ?: return
        val cleanText = stripMarkdownForSpeech(item.rawText)
        if (cleanText.isBlank()) {
            if (item.isFinalSegment && item.sessionToken == coordinator.generationToken) {
                item.onAllCompleted?.invoke()
            }
            return
        }

        requestAudioFocusForSpeech()
        selectBestTtsVoiceAndLocale(engine, item.detectedLanguage)
        engine.setSpeechRate(item.speechRate.coerceIn(0.5f, 2.0f))

        val utteranceId = UUID.randomUUID().toString()
        if (item.isFinalSegment) {
            utteranceMeta[utteranceId] = item.sessionToken to item.onAllCompleted
        } else {
            utteranceMeta[utteranceId] = item.sessionToken to null
        }

        _state.value = _state.value.copy(
            speakingMessageId = item.messageId,
            errorMessage = null
        )

        val queueMode = if (item.flushQueue) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val result = engine.speak(cleanText, queueMode, null, utteranceId)
        if (result == TextToSpeech.ERROR) {
            utteranceMeta.remove(utteranceId)
            abandonAudioFocus()
            _state.value = _state.value.copy(
                speakingMessageId = null,
                errorMessage = "Unable to play voice audio on this device."
            )
            if (item.isFinalSegment && item.sessionToken == coordinator.generationToken) {
                item.onAllCompleted?.invoke()
            }
        }
    }

    private fun stopSpeakingInternal(abandonFocus: Boolean) {
        pendingSpeakQueue.clear()
        utteranceMeta.clear()
        runCatching { tts?.stop() }
        if (abandonFocus) {
            abandonAudioFocus()
        }
        _state.value = _state.value.copy(speakingMessageId = null)
    }

    private fun selectBestTtsVoiceAndLocale(engine: TextToSpeech, detected: DetectedLanguage) {
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
        if (selectedTtsVoiceName.isNotBlank()) {
            val customVoice = voices.firstOrNull { it.name == selectedTtsVoiceName }
            if (customVoice != null) {
                val matchesLang = customVoice.locale?.language.equals(detected.code, ignoreCase = true)
                if (matchesLang || detected.code == "en") {
                    runCatching { engine.voice = customVoice }
                    return
                }
            }
        }

        val mustBeOffline = !currentIsOnline || currentEngineMode == AiEngineMode.OFFLINE_ONLY || preferOfflineVoiceEngine
        // First scan installed voices matching the exact target language (e.g. ur-PK before hi-IN)
        val preferredVoice = voices
            .filter { it.locale?.language.equals(detected.code, ignoreCase = true) }
            .sortedWith(
                compareBy<Voice> { mustBeOffline && it.isNetworkConnectionRequired }
                    .thenByDescending {
                        val tag = it.locale?.toLanguageTag().orEmpty()
                        detected.ttsFallbackTags.indexOfFirst { f -> f.equals(tag, ignoreCase = true) }
                            .let { idx -> if (idx >= 0) 100 - idx else 0 }
                    }
            )
            .firstOrNull()
        if (preferredVoice != null) {
            runCatching { engine.voice = preferredVoice }
            return
        }

        for (tag in detected.ttsFallbackTags) {
            val locale = Locale.forLanguageTag(tag)
            val availability = runCatching { engine.isLanguageAvailable(locale) }
                .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (availability >= TextToSpeech.LANG_AVAILABLE) {
                if (mustBeOffline) {
                    val offlineVoice = voices.firstOrNull {
                        !it.isNetworkConnectionRequired &&
                            it.locale?.language.equals(locale.language, ignoreCase = true)
                    }
                    if (offlineVoice != null) {
                        runCatching { engine.voice = offlineVoice }
                        return
                    }
                }
                engine.language = locale
                return
            }
        }

        val deviceLocale = Locale.getDefault()
        val deviceAvail = runCatching { engine.isLanguageAvailable(deviceLocale) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (deviceAvail >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = deviceLocale
        }
    }

    private fun resolveDisplayLanguage(
        preferredLanguageCode: String,
        activeConversationLanguage: String?
    ): DetectedLanguage {
        val activeCode = when {
            preferredLanguageCode != "auto" -> preferredLanguageCode
            !activeConversationLanguage.isNullOrBlank() && activeConversationLanguage != "auto" -> activeConversationLanguage
            else -> Locale.getDefault().language.takeIf { it.isNotBlank() } ?: "en"
        }
        return LanguageDetector.fromCodeOrDefault(activeCode)
    }

    private fun requestAudioFocusForSpeech() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = audioFocusRequest ?: AudioFocusRequest.Builder(
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            )
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAcceptsDelayedFocusGain(false)
                .build()
                .also { audioFocusRequest = it }
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                null,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            )
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(null)
        }
    }

    private fun mapRecognizerError(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that clearly. Please try speaking again."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected. Please speak closer to the microphone."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error. Check that no other app is locking the microphone."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer was busy. Please tap again."
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Selected voice language pack is unavailable on this device."
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network error during speech recognition. Try offline Vosk packs in Model Manager."
        SpeechRecognizer.ERROR_SERVER -> "Speech recognition server error. Please try again."
        else -> "Voice input error (code $error)."
    }

    private fun stripMarkdownForSpeech(markdown: String): String {
        return markdown
            .replace(Regex("```[\\s\\S]*?```"), " code block omitted. ")
            .replace(Regex("`([^`]*)`"), "$1")
            .replace(Regex("\\*\\*([^*]*)\\*\\*"), "$1")
            .replace(Regex("\\*([^*]*)\\*"), "$1")
            .replace(Regex("^#{1,6}\\s+", RegexOption.MULTILINE), "")
            .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(3500)
    }
}
