package com.example.ai.local

import com.example.data.ChatMessage
import java.util.Locale

data class LocalInferenceDebugInfo(
    val modelId: String = "",
    val modelName: String = "",
    val modelFileSizeBytes: Long = 0L,
    val quantization: String = "",
    val backendUsed: String = "CPU",
    val cpuThreads: Int = 0,
    val supportsThinking: Boolean = false,
    val thinkingEnabled: Boolean = false,
    val maxContextTokensConfigured: Int = 0,
    val maxOutputTokensConfigured: Int = 0,
    val conversationReused: Boolean = false,
    val conversationId: String = "",
    val totalConversationTokens: Int = 0,
    val modelInitTimeMs: Long = 0L,
    val inferenceStartEpochMs: Long = 0L,
    val timeToFirstTokenMs: Long = 0L,
    val promptTokenCount: Int = 0,
    val generatedTokenCount: Int = 0,
    val thoughtTokensSkipped: Int = 0,
    val prefillTokensPerSec: Float = 0f,
    val decodeTokensPerSec: Float = 0f,
    val totalResponseTimeMs: Long = 0L,
    val deviceAvailableRamBytes: Long = 0L,
    val deviceTotalRamBytes: Long = 0L,
    val hardwareWarning: String? = null,
    val lastError: String? = null,
    val lastPromptPreview: String = ""
)

data class ConversationTurnSeed(
    val role: String,
    val content: String
)

/**
 * Stateful streaming filter that strips inline `<think>...</think>` blocks if a model emits
 * chain-of-thought tags inside regular text content chunks instead of the dedicated `thought` channel.
 */
class StreamingThinkTagFilter {
    private val pending = StringBuilder()
    private var insideThink = false
    private var trimNextLeadingWhitespace = false

    var skippedThoughtChars: Int = 0
        private set

    fun pushChunk(chunk: String): String {
        if (chunk.isEmpty()) return ""
        pending.append(chunk)
        val out = StringBuilder()

        while (pending.isNotEmpty()) {
            val current = pending.toString()
            if (insideThink) {
                val closeIdx = current.indexOf(CLOSE_TAG, ignoreCase = true)
                if (closeIdx >= 0) {
                    skippedThoughtChars += closeIdx
                    pending.delete(0, closeIdx + CLOSE_TAG.length)
                    insideThink = false
                    trimNextLeadingWhitespace = true
                } else {
                    val keepTail = findSuffixPrefixMatchLength(current, CLOSE_TAG)
                    val discardCount = (current.length - keepTail).coerceAtLeast(0)
                    if (discardCount > 0) {
                        skippedThoughtChars += discardCount
                        pending.delete(0, discardCount)
                    }
                    break
                }
            } else {
                val openIdx = current.indexOf(OPEN_TAG, ignoreCase = true)
                if (openIdx >= 0) {
                    val visible = current.substring(0, openIdx)
                    appendVisible(out, visible)
                    pending.delete(0, openIdx + OPEN_TAG.length)
                    insideThink = true
                } else {
                    val keepTail = findSuffixPrefixMatchLength(current, OPEN_TAG)
                    val safeLen = (current.length - keepTail).coerceAtLeast(0)
                    if (safeLen > 0) {
                        appendVisible(out, current.substring(0, safeLen))
                        pending.delete(0, safeLen)
                    }
                    break
                }
            }
        }
        return out.toString()
    }

    fun flushRemainder(): String {
        if (pending.isEmpty()) return ""
        return if (insideThink) {
            skippedThoughtChars += pending.length
            pending.setLength(0)
            ""
        } else {
            val out = StringBuilder()
            appendVisible(out, pending.toString())
            pending.setLength(0)
            out.toString()
        }
    }

    private fun appendVisible(out: StringBuilder, text: String) {
        if (text.isEmpty()) return
        val cleaned = if (trimNextLeadingWhitespace) {
            val trimmed = text.trimStart()
            if (trimmed.isNotEmpty()) trimNextLeadingWhitespace = false
            trimmed
        } else {
            text
        }
        if (cleaned.isNotEmpty()) {
            out.append(cleaned)
        }
    }

    private fun findSuffixPrefixMatchLength(source: String, tag: String): Int {
        val maxCheck = minOf(source.length, tag.length - 1)
        for (len in maxCheck downTo 1) {
            if (source.regionMatches(source.length - len, tag, 0, len, ignoreCase = true)) {
                return len
            }
        }
        return 0
    }

    companion object {
        private const val OPEN_TAG = "<think>"
        private const val CLOSE_TAG = "</think>"
    }
}

object LocalResponseSanitizer {
    private val pureGreetingRegex = Regex(
        "^(hi|hello|hey|salam|assalam\\s*o?\\s*alaikum|good\\s+(morning|afternoon|evening)|namaste|hola)[!.,?\\s]*$",
        RegexOption.IGNORE_CASE
    )

    private val cannedOfflinePhraseRegex = Regex(
        "i\\s*(am|'m)\\s*(an\\s+)?offline\\s+(ai\\s+)?(model|assistant)([!.,\\s]*how\\s+(can|may)\\s+i\\s+help(\\s+you)?[!.,?\\s]*)?$",
        RegexOption.IGNORE_CASE
    )

    fun isPureGreeting(prompt: String): Boolean {
        val trimmed = prompt.trim()
        return trimmed.isNotEmpty() && pureGreetingRegex.matches(trimmed)
    }

    fun isDegenerateCannedGreeting(prompt: String, reply: String): Boolean {
        val trimmedReply = reply.trim()
        if (trimmedReply.isEmpty()) return true
        if (isPureGreeting(prompt)) return false
        val normalized = trimmedReply
            .lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cannedOfflinePhraseRegex.matches(normalized)) return true
        if (normalized.contains("i am an offline model") && normalized.length <= 140) return true
        return false
    }
}

object OfflineConversationPolicy {
    const val DEFAULT_MAX_HISTORY_TURNS = 6

    fun selectInitialHistoryWindow(
        history: List<ChatMessage>,
        maxTurns: Int = DEFAULT_MAX_HISTORY_TURNS,
        maxCharsPerTurn: Int = 400
    ): List<ConversationTurnSeed> {
        return history
            .asSequence()
            .filter { it.content.isNotBlank() }
            .toList()
            .takeLast(maxTurns)
            .map { msg ->
                ConversationTurnSeed(
                    role = if (msg.role == "model") "model" else "user",
                    content = msg.content.trim().take(maxCharsPerTurn)
                )
            }
    }

    fun shouldReuseConversation(
        hasActiveConversation: Boolean,
        activeModelPath: String?,
        requestedModelPath: String,
        activeSystemInstruction: String,
        requestedSystemInstruction: String,
        activeConversationKey: String,
        requestedConversationKey: String,
        activeHistorySnapshot: List<ConversationTurnSeed>,
        incomingHistoryWindow: List<ConversationTurnSeed>,
        currentContextTokensUsed: Int,
        maxContextTokens: Int
    ): Boolean {
        if (!hasActiveConversation) return false
        if (activeModelPath != requestedModelPath) return false
        if (activeSystemInstruction != requestedSystemInstruction) return false
        if (requestedConversationKey.isNotBlank() &&
            activeConversationKey.isNotBlank() &&
            activeConversationKey != requestedConversationKey
        ) {
            return false
        }
        val safeCap = (maxContextTokens * 0.75).toInt().coerceAtLeast(256)
        if (currentContextTokensUsed >= safeCap) return false
        return incomingHistoryWindow == activeHistorySnapshot
    }
}

data class ExtractedMessageDiagnostics(
    val text: String,
    val thoughtChannelChars: Int = 0,
    val usedFallbackChannel: Boolean = false
)

object OfflineThinkingPolicy {
    private val thoughtChannelKeys = setOf("thought", "thinking", "reasoning", "scratchpad")
    private val finalChannelKeys = setOf("final", "response", "answer", "output", "text")

    /**
     * Disables thinking mode by default on chat/verification turns for any model that reports
     * `supportsThinking() == true` OR belongs to the Qwen3 family (even if metadata inspection
     * fails or omits the capability flag on quantized builds).
     */
    fun shouldDisableThinkingByDefault(
        modelId: String,
        fileName: String,
        modelReportedThinking: Boolean
    ): Boolean {
        if (modelReportedThinking) return true
        val normalizedId = modelId.lowercase(Locale.ROOT)
        val normalizedFile = fileName.lowercase(Locale.ROOT)
        return normalizedId.contains("qwen3") ||
            normalizedId.contains("qwen-3") ||
            normalizedFile.contains("qwen3") ||
            normalizedFile.contains("qwen-3")
    }

    /**
     * Extracts visible text from LiteRT-LM `Content.Text` parts while tracking dedicated
     * thought-channel tokens and salvaging explicit final/answer channels if `contents` is empty.
     */
    fun extractMessageDiagnostics(
        textParts: List<String>,
        channels: Map<String, String>
    ): ExtractedMessageDiagnostics {
        var thoughtChars = 0
        var fallbackText = ""
        for ((key, value) in channels) {
            if (value.isEmpty()) continue
            val lower = key.lowercase(Locale.ROOT)
            if (lower in thoughtChannelKeys || lower.contains("thought") || lower.contains("think")) {
                thoughtChars += value.length
            } else if (fallbackText.isEmpty() && lower in finalChannelKeys) {
                fallbackText = value
            }
        }
        val directText = textParts.joinToString("")
        return if (directText.isNotEmpty()) {
            ExtractedMessageDiagnostics(
                text = directText,
                thoughtChannelChars = thoughtChars,
                usedFallbackChannel = false
            )
        } else if (fallbackText.isNotEmpty()) {
            ExtractedMessageDiagnostics(
                text = fallbackText,
                thoughtChannelChars = thoughtChars,
                usedFallbackChannel = true
            )
        } else {
            ExtractedMessageDiagnostics(
                text = "",
                thoughtChannelChars = thoughtChars,
                usedFallbackChannel = false
            )
        }
    }
}

