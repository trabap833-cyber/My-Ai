package com.example.voice

enum class LiveVoicePhase {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    PAUSED,
    ERROR
}

data class TtsVoiceInfo(
    val name: String,
    val localeTag: String,
    val displayLabel: String,
    val isOfflineCapable: Boolean
)

data class VoiceUiState(
    val isListening: Boolean = false,
    val partialTranscript: String = "",
    val finalTranscript: String = "",
    val rmsDb: Float = 0f,
    val isSpeechRecognitionAvailable: Boolean = true,
    val speakingMessageId: String? = null,
    val isTtsReady: Boolean = false,
    val errorMessage: String? = null,
    val liveSessionActive: Boolean = false,
    val livePhase: LiveVoicePhase = LiveVoicePhase.IDLE,
    val activeLanguageCode: String = "auto",
    val activeLanguageDisplay: String = "Auto-Detect",
    val speechEngineLabel: String = "Auto",
    val isOfflineSpeechActive: Boolean = false,
    val wakeWordStandby: Boolean = false,
    val availableTtsVoices: List<TtsVoiceInfo> = emptyList()
)

object WakeWordMatcher {
    private val WAKE_PREFIXES = listOf(
        "hey my ai",
        "hi my ai",
        "ok my ai",
        "okay my ai",
        "hello my ai"
    )

    fun extractPromptIfWakeWordTriggered(transcript: String): Pair<Boolean, String> {
        val clean = transcript.trim()
        val lower = clean.lowercase()
        for (prefix in WAKE_PREFIXES) {
            val idx = lower.indexOf(prefix)
            if (idx >= 0) {
                val remainder = clean.substring(idx + prefix.length).trim().trimStart(',', ':', '-', ' ')
                return true to remainder
            }
        }
        return false to clean
    }
}

/**
 * Pure JVM-testable state coordinator for the real-time Live Voice conversation loop
 * and streaming sentence-boundary TTS buffer.
 */
class VoiceSessionCoordinator {
    var sessionActive: Boolean = false
        private set

    var phase: LiveVoicePhase = LiveVoicePhase.IDLE
        private set

    var generationToken: Long = 0L
        private set

    var consecutiveSilenceCount: Int = 0
        private set

    fun startSession(): Long {
        generationToken++
        sessionActive = true
        consecutiveSilenceCount = 0
        phase = LiveVoicePhase.LISTENING
        return generationToken
    }

    fun onTranscriptCaptured(): Boolean {
        if (!sessionActive) return false
        consecutiveSilenceCount = 0
        phase = LiveVoicePhase.THINKING
        return true
    }

    fun onAiSpeakingStarted(): Boolean {
        if (!sessionActive) return false
        phase = LiveVoicePhase.SPEAKING
        return true
    }

    fun onAiSpeechCompleted(token: Long): Boolean {
        if (!sessionActive || token != generationToken) return false
        if (phase != LiveVoicePhase.SPEAKING && phase != LiveVoicePhase.THINKING) return false
        consecutiveSilenceCount = 0
        phase = LiveVoicePhase.LISTENING
        return true
    }

    fun interruptForUserSpeech(): Long {
        generationToken++
        consecutiveSilenceCount = 0
        if (sessionActive) {
            phase = LiveVoicePhase.LISTENING
        }
        return generationToken
    }

    fun pauseSession(): Long {
        generationToken++
        if (sessionActive) {
            phase = LiveVoicePhase.PAUSED
        }
        return generationToken
    }

    fun resumeSession(): Long {
        generationToken++
        sessionActive = true
        consecutiveSilenceCount = 0
        phase = LiveVoicePhase.LISTENING
        return generationToken
    }

    fun endSession(): Long {
        generationToken++
        sessionActive = false
        consecutiveSilenceCount = 0
        phase = LiveVoicePhase.IDLE
        return generationToken
    }

    fun onRecoverableSilence(): Boolean {
        if (!sessionActive || phase != LiveVoicePhase.LISTENING) return false
        consecutiveSilenceCount++
        return if (consecutiveSilenceCount <= MAX_CONSECUTIVE_SILENCE_RETRIES) {
            true
        } else {
            phase = LiveVoicePhase.PAUSED
            false
        }
    }

    fun onFatalError(): Long {
        generationToken++
        if (sessionActive) {
            phase = LiveVoicePhase.ERROR
        }
        return generationToken
    }

    companion object {
        const val MAX_CONSECUTIVE_SILENCE_RETRIES = 2
    }
}

/**
 * Buffers streaming LLM tokens into speakable sentence/clause segments
 * so TTS starts speaking early with low latency.
 */
class StreamingSpeechBuffer(
    private val minChunkChars: Int = 24
) {
    private val buffer = StringBuilder()

    fun appendDelta(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        buffer.append(delta)
        val emitted = mutableListOf<String>()

        while (true) {
            val current = buffer.toString()
            val cutIndex = findSentenceBoundary(current) ?: break
            val segment = current.substring(0, cutIndex + 1).trim()
            buffer.delete(0, cutIndex + 1)
            if (segment.isNotBlank()) {
                emitted.add(segment)
            }
        }
        return emitted
    }

    fun flushRemaining(): String? {
        val remaining = buffer.toString().trim()
        buffer.clear()
        return remaining.takeIf { it.isNotBlank() }
    }

    fun clear() {
        buffer.clear()
    }

    private fun findSentenceBoundary(text: String): Int? {
        for (i in text.indices) {
            val ch = text[i]
            val isBoundaryChar = ch == '.' || ch == '!' || ch == '?' ||
                ch == '؟' || ch == '۔' || ch == '।' || ch == '\n'
            if (!isBoundaryChar) continue
            if (i + 1 < minChunkChars) continue

            // Avoid splitting abbreviations or decimal numbers like 3.5 unless followed by whitespace or newline
            val next = text.getOrNull(i + 1)
            if (ch == '\n' || next == null || next.isWhitespace()) {
                return i
            }
        }
        return null
    }
}
