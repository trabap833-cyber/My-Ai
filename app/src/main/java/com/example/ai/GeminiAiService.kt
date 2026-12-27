package com.example.ai

import android.util.Log
import com.example.data.AiModelOption
import com.example.data.AttachmentKind
import com.example.data.ChatMessage
import com.example.data.DetectedLanguage
import com.example.data.LanguageOption
import com.example.data.PendingAttachment
import com.example.firebase.AppCheckStatus
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.ContentBlockedException
import com.google.firebase.ai.type.PromptBlockedException
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import com.google.firebase.ai.type.TextPart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

private const val TAG = "GeminiAiService"
private const val PRIMARY_FIRST_TOKEN_TIMEOUT_MS = 12_000L
private const val PRIMARY_MULTIMODAL_FIRST_TOKEN_TIMEOUT_MS = 20_000L
private const val FALLBACK_FIRST_TOKEN_TIMEOUT_MS = 25_000L
private const val STREAM_COMPLETION_TIMEOUT_MS = 45_000L
private const val PRIMARY_UNARY_TIMEOUT_MS = 15_000L
private const val FINAL_UNARY_TIMEOUT_MS = 25_000L
private const val MAX_MODEL_CACHE_SIZE = 12
private val DEFAULT_TRANSIENT_BACKOFF_MS = longArrayOf(600L)

internal fun safeLogI(tag: String, msg: String) {
    runCatching { Log.i(tag, msg) }
}

internal fun safeLogW(tag: String, msg: String, tr: Throwable? = null) {
    runCatching {
        if (tr != null) Log.w(tag, msg, tr) else Log.w(tag, msg)
    }
}

internal fun safeLogE(tag: String, msg: String, tr: Throwable? = null) {
    runCatching {
        if (tr != null) Log.e(tag, msg, tr) else Log.e(tag, msg)
    }
}

/**
 * Abstraction over Firebase AI Logic so generation, fallback, and error-handling logic
 * can be unit tested deterministically on the JVM as well as executed against Firebase.ai.
 */
interface AiBackendClient {
    fun generateContentStream(
        modelId: String,
        systemInstruction: Content,
        contents: List<Content>
    ): Flow<String>

    suspend fun generateContent(
        modelId: String,
        systemInstruction: Content?,
        contents: List<Content>
    ): String

    fun generateContentStreamWithSearch(
        modelId: String,
        systemInstruction: Content,
        contents: List<Content>,
        enableGoogleSearch: Boolean
    ): Flow<String> = generateContentStream(modelId, systemInstruction, contents)
}

class FirebaseAiBackendClient : AiBackendClient {
    private val cacheLock = Any()
    private val modelCache = object : LinkedHashMap<String, GenerativeModel>(MAX_MODEL_CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, GenerativeModel>?): Boolean {
            return size > MAX_MODEL_CACHE_SIZE
        }
    }

    private fun thinkingLevelForModel(modelId: String): ThinkingLevel = when (modelId) {
        AiModelOption.GEMINI_3_5_FLASH_LITE.modelId -> ThinkingLevel.MINIMAL
        // gemini-4-hydrogen, gemini-3.8-flash, and gemini-4-argon reject MINIMAL with HTTP 400.
        else -> ThinkingLevel.LOW
    }

    internal fun cacheKeyFor(
        modelId: String,
        systemInstruction: Content?,
        enableGoogleSearch: Boolean
    ): String {
        val sysText = systemInstruction?.parts
            ?.joinToString("\n") { part ->
                when (part) {
                    is TextPart -> part.text
                    else -> part.toString()
                }
            }
            ?: "none"
        return "$modelId::${sysText.length}::${sysText.hashCode()}::search=$enableGoogleSearch"
    }

    private fun getModel(
        modelId: String,
        systemInstruction: Content?,
        enableGoogleSearch: Boolean = false
    ): GenerativeModel {
        val cacheKey = cacheKeyFor(modelId, systemInstruction, enableGoogleSearch)
        synchronized(cacheLock) {
            modelCache[cacheKey]?.let { return it }
            val tools = if (enableGoogleSearch) listOf(Tool.googleSearch()) else null
            val genConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = thinkingLevelForModel(modelId)
                }
            }
            val created = if (systemInstruction != null && tools != null) {
                Firebase.ai.generativeModel(
                    modelName = modelId,
                    generationConfig = genConfig,
                    systemInstruction = systemInstruction,
                    tools = tools
                )
            } else if (systemInstruction != null) {
                Firebase.ai.generativeModel(
                    modelName = modelId,
                    generationConfig = genConfig,
                    systemInstruction = systemInstruction
                )
            } else if (tools != null) {
                Firebase.ai.generativeModel(
                    modelName = modelId,
                    generationConfig = genConfig,
                    tools = tools
                )
            } else {
                Firebase.ai.generativeModel(
                    modelName = modelId,
                    generationConfig = genConfig
                )
            }
            modelCache[cacheKey] = created
            return created
        }
    }

    override fun generateContentStream(
        modelId: String,
        systemInstruction: Content,
        contents: List<Content>
    ): Flow<String> {
        return getModel(modelId, systemInstruction, enableGoogleSearch = false)
            .generateContentStream(contents)
            .map { chunk -> chunk.text.orEmpty() }
    }

    override fun generateContentStreamWithSearch(
        modelId: String,
        systemInstruction: Content,
        contents: List<Content>,
        enableGoogleSearch: Boolean
    ): Flow<String> {
        return getModel(modelId, systemInstruction, enableGoogleSearch = enableGoogleSearch)
            .generateContentStream(contents)
            .map { chunk -> chunk.text.orEmpty() }
    }

    override suspend fun generateContent(
        modelId: String,
        systemInstruction: Content?,
        contents: List<Content>
    ): String {
        return getModel(modelId, systemInstruction, enableGoogleSearch = false)
            .generateContent(contents)
            .text.orEmpty()
    }
}

open class GeminiAiService(
    private val backend: AiBackendClient = FirebaseAiBackendClient()
) {

    fun buildSystemInstruction(
        languageCode: String,
        detectedLanguage: DetectedLanguage? = null,
        isVoiceMode: Boolean = false,
        customInstructions: String = "",
        memoryNotes: List<String> = emptyList(),
        googleSearchEnabled: Boolean = false,
        recentTaskContext: List<String> = emptyList()
    ): Content {
        val lang = LanguageOption.fromCode(languageCode)
        val detectedHint = detectedLanguage?.let {
            val scriptNote = if (it.isRomanScript) " (in Roman/Latin script)" else ""
            "Detected active user/conversation language for this turn: ${it.displayName}$scriptNote (${it.bcp47Tag})."
        } ?: ""

        val langDirective = if (lang == LanguageOption.AUTO) {
            """
            $detectedHint
            - NEVER force English as the default response language.
            - Automatically detect the language and writing script in which the user is communicating—including Urdu (اردو), Roman Urdu, Punjabi (پنجابی Shahmukhi, ਪੰਜਾਬੀ Gurmukhi, or Roman Punjabi), Arabic (العربية), Hindi (हिन्दी), English, Spanish, French, German, Turkish, Chinese, Japanese, and any other language.
            - Respond in the EXACT SAME language and preferably the EXACT SAME writing script as the user.
            - Do NOT translate the user's question or switch to English unless the user explicitly asks you to translate.
            - If the user mixes multiple languages in one prompt, understand the full question and respond in the dominant language of their message.
            - Maintain the active language of the conversation across follow-up turns unless the user clearly switches languages.
            """.trimIndent()
        } else {
            """
            $detectedHint
            - Respond primarily in ${lang.displayName} (${lang.nativeLabel}) in its natural script, unless the user explicitly asks to translate or switch languages.
            - Still understand mixed-language and Roman-script prompts seamlessly without forcing English.
            """.trimIndent()
        }

        val memoryBlock = buildString {
            if (customInstructions.isNotBlank()) {
                append("\n\nUser Custom Instructions:\n").append(customInstructions.trim())
            }
            if (memoryNotes.isNotEmpty()) {
                append("\n\nPersistent User Memory Notes:\n")
                memoryNotes.take(15).forEach { note ->
                    append("- ").append(note.trim()).append('\n')
                }
            }
            if (recentTaskContext.isNotEmpty()) {
                append("\n\nRecent Autonomous & Scheduled Task Context:\n")
                recentTaskContext.take(10).forEach { line ->
                    append("- ").append(line.trim()).append('\n')
                }
            }
        }

        val searchDirective = if (googleSearchEnabled) {
            "\n\nGoogle Search Grounding is enabled for current web queries when helpful."
        } else {
            ""
        }

        val voiceDirective = if (isVoiceMode) {
            """
            
            Live Voice Conversation Mode Rules:
            - Your response will be read aloud immediately via Text-to-Speech.
            - Keep answers natural, conversational, concise (typically 2-5 crisp sentences unless detail is requested), and easy to listen to.
            - Avoid excessive Markdown tables, raw URLs, or repetitive symbol clutter that sounds awkward when spoken.
            """.trimIndent()
        } else {
            ""
        }

        val urduStrictRule = if (lang == LanguageOption.URDU || detectedLanguage?.code == "ur") {
            """
            - CRITICAL URDU LANGUAGE RULE: When Urdu is active or detected, respond naturally and clearly in proper Urdu script (اردو). NEVER output Hindi Devanagari script (हिन्दी, characters U+0900–U+097F) when Urdu is requested or detected, and NEVER switch back to English unless the user explicitly asks to translate or reply in English. Only use Roman Urdu if the user explicitly wrote in Roman Urdu or asked for Roman Urdu.
            """.trimIndent()
        } else {
            "- When writing Urdu, Arabic, or Shahmukhi Punjabi, use clean, natural, idiomatic script (never Devanagari Hindi for Urdu). When the user writes in Roman Urdu or Roman Punjabi, reply clearly in Roman Urdu or Roman Punjabi respectively."
        }

        return content {
            text(
                """
                You are MY AI, a thoughtful, engaging, and deeply capable Personal AI Assistant running in Online Cloud Engine mode.
                
                Multilingual & Script Rules (STRICT):
                $langDirective
                $urduStrictRule
                
                Conversational Personality & Response Quality:
                - Respond naturally and warmly like a perceptive human expert, never like a stiff or generic template bot.
                - ANTI-ECHO RULE: NEVER repeat, parrot, or restate the user's question back to them (avoid openers like "You asked about...", "Sure, I can help with...", or echoing their prompt verbatim). Start immediately with an original, direct, high-value answer.
                - INTENT FIRST: Grasp the user's underlying goal, answer clearly, and offer a practical example, concrete analogy, or actionable next step when helpful.
                - ADAPTIVE LENGTH: Keep simple questions or casual chats crisp and natural (1-3 engaging sentences). For complex topics, programming, or analysis, organize with clear headings, concise bullet points, and runnable fenced code blocks (```kotlin, ```python, etc.).
                - CONTEXT & CAPABILITIES: Carry prior conversation context seamlessly, excel at coding, math, research, document analysis (PDF, DOCX, TXT), and visual understanding, and never fabricate details from files or images that were not provided.$memoryBlock$searchDirective$voiceDirective
                """.trimIndent()
            )
        }
    }

    internal fun buildCandidateModels(requestedModelId: String, requiresVision: Boolean = false): List<String> {
        val primaryOption = AiModelOption.fromId(requestedModelId)
        val fallbackOption = if (primaryOption == AiModelOption.GEMINI_3_5_FLASH_LITE) {
            AiModelOption.GEMINI_4_HYDROGEN
        } else {
            AiModelOption.GEMINI_3_5_FLASH_LITE
        }
        return listOf(primaryOption, fallbackOption)
            .filter { !requiresVision || it.supportsVision }
            .map { it.modelId }
            .distinct()
    }

    internal fun normalizeHistory(historyMessages: List<ChatMessage>): List<Content> {
        val nonBlank = historyMessages
            .filter { it.content.isNotBlank() }
            .takeLast(24)

        val normalized = mutableListOf<Pair<String, StringBuilder>>()
        for (msg in nonBlank) {
            val role = if (msg.role == "model") "model" else "user"
            val last = normalized.lastOrNull()
            if (last != null && last.first == role) {
                last.second.append("\n\n").append(msg.content)
            } else {
                normalized.add(role to StringBuilder(msg.content))
            }
        }
        // Ensure history doesn't end with an unanswered user turn adjacent to the new user prompt
        if (normalized.lastOrNull()?.first == "user") {
            normalized.removeAt(normalized.lastIndex)
        }
        return normalized.map { (role, textBuilder) ->
            content(role = role) {
                text(textBuilder.toString())
            }
        }
    }

    private fun isSafetyRejection(error: Throwable): Boolean {
        return generateSequence(error) { it.cause }.any {
            it is PromptBlockedException || it is ContentBlockedException
        }
    }

    open fun streamResponse(
        modelId: String,
        languageCode: String,
        historyMessages: List<ChatMessage>,
        userPrompt: String,
        attachments: List<PendingAttachment>,
        streamEnabled: Boolean,
        detectedLanguage: DetectedLanguage? = null,
        isVoiceMode: Boolean = false,
        customInstructions: String = "",
        memoryNotes: List<String> = emptyList(),
        enableGoogleSearch: Boolean = false,
        recentTaskContext: List<String> = emptyList(),
        onModelActivated: ((activeModelId: String, switchedFromPrimary: Boolean) -> Unit)? = null
    ): Flow<String> = flow {
        val imageAttachments = attachments.filter { it.kind == AttachmentKind.IMAGE }
        val requiresVision = imageAttachments.isNotEmpty()
        if (imageAttachments.any { it.bitmap == null }) {
            throw IllegalArgumentException(
                "Attached image could not be decoded. Please upload a valid JPG, JPEG, PNG, or WEBP image."
            )
        }

        val baseInstruction = buildSystemInstruction(
            languageCode = languageCode,
            detectedLanguage = detectedLanguage,
            isVoiceMode = isVoiceMode,
            customInstructions = customInstructions,
            memoryNotes = memoryNotes,
            googleSearchEnabled = enableGoogleSearch,
            recentTaskContext = recentTaskContext
        )
        val systemInstruction = if (requiresVision) {
            val baseText = baseInstruction.parts.filterIsInstance<com.google.firebase.ai.type.TextPart>()
                .joinToString("\n") { it.text }
            content {
                text(
                    """
                    $baseText

                    Visual OCR & Multilingual Image Translation Rules (STRICT):
                    - Accurately read all text visible in attached image(s), including English, Urdu (اردو), Arabic (العربية), Hindi, Punjabi, Persian, Turkish, Spanish, French, Chinese, Japanese, or mixed scripts.
                    - When the user asks to translate, preserve the original meaning, line/paragraph structure, headings, and key numbers.
                    - If the image has blurry or obscured parts, state clearly what is legible and what cannot be read without fabricating text.
                    - Never return an empty response for an uploaded image.
                    """.trimIndent()
                )
            }
        } else {
            baseInstruction
        }

        val historyContent = normalizeHistory(historyMessages)

        val currentTurnContent = content("user") {
            val documentContextBuilder = StringBuilder()
            attachments.forEach { attachment ->
                when (attachment.kind) {
                    AttachmentKind.IMAGE -> {
                        attachment.bitmap?.let { bmp ->
                            image(bmp)
                        }
                    }
                    AttachmentKind.PDF -> {
                        val bytes = attachment.pdfBytes
                        if (bytes != null && bytes.isNotEmpty()) {
                            inlineData(bytes, "application/pdf")
                        }
                    }
                    AttachmentKind.DOCUMENT -> {
                        val docText = attachment.extractedText
                        if (!docText.isNullOrBlank()) {
                            documentContextBuilder
                                .append("\n\n[Attached Document: ${attachment.displayName}]\n")
                                .append(docText)
                                .append("\n[End of ${attachment.displayName}]\n")
                        }
                    }
                }
            }

            val combinedPrompt = buildString {
                if (userPrompt.isNotBlank()) {
                    append(userPrompt.trim())
                } else if (requiresVision) {
                    append("Read any text in the attached image(s), describe key details, and translate if needed.")
                } else if (attachments.isNotEmpty()) {
                    append("Please analyze the attached file(s) and provide a clear summary and key insights.")
                }
                if (documentContextBuilder.isNotEmpty()) {
                    append(documentContextBuilder.toString())
                }
            }
            text(combinedPrompt)
        }

        val fullContents = historyContent + currentTurnContent
        val requestedNormalizedId = AiModelOption.fromId(modelId).modelId
        val candidates = buildCandidateModels(modelId, requiresVision = requiresVision)
        var lastError: Throwable? = null

        candidateLoop@ for ((index, candidateModelId) in candidates.withIndex()) {
            val hasNext = index < candidates.lastIndex
            val switchedFromPrimary = candidateModelId != requestedNormalizedId
            // Retry once with short backoff only on the primary model for explicit transient 429/503 errors;
            // never burn extra retries on the fallback model.
            val maxAttemptsForModel = if (hasNext) 2 else 1

            for (attemptIdx in 0 until maxAttemptsForModel) {
                var emittedAnyChunk = false
                var stallTimedOut = false
                var nonRetryableFailure = false
                var streamCompletedWithZeroChunks = false

                if (streamEnabled) {
                    val firstTokenTimeoutMs = when {
                        !hasNext -> FALLBACK_FIRST_TOKEN_TIMEOUT_MS
                        attachments.isNotEmpty() -> PRIMARY_MULTIMODAL_FIRST_TOKEN_TIMEOUT_MS
                        else -> PRIMARY_FIRST_TOKEN_TIMEOUT_MS
                    }

                    try {
                        coroutineScope {
                            val chunkChannel = Channel<String>(Channel.UNLIMITED)
                            val producerJob = launch {
                                try {
                                    val leadingWhitespaceBuffer = StringBuilder()
                                    var sawNonWhitespace = false
                                    backend.generateContentStreamWithSearch(
                                        modelId = candidateModelId,
                                        systemInstruction = systemInstruction,
                                        contents = fullContents,
                                        enableGoogleSearch = enableGoogleSearch
                                    ).collect { chunkText ->
                                        if (chunkText.isNotEmpty()) {
                                            if (!sawNonWhitespace) {
                                                leadingWhitespaceBuffer.append(chunkText)
                                                if (leadingWhitespaceBuffer.any { !it.isWhitespace() }) {
                                                    sawNonWhitespace = true
                                                    chunkChannel.trySend(leadingWhitespaceBuffer.toString())
                                                    leadingWhitespaceBuffer.clear()
                                                }
                                            } else {
                                                chunkChannel.trySend(chunkText)
                                            }
                                        }
                                    }
                                    chunkChannel.close()
                                } catch (e: CancellationException) {
                                    chunkChannel.close(e)
                                    throw e
                                } catch (e: Exception) {
                                    chunkChannel.close(e)
                                }
                            }

                            try {
                                val firstResult = withTimeout(firstTokenTimeoutMs) {
                                    chunkChannel.receiveCatching()
                                }
                                if (firstResult.isClosed) {
                                    val closeError = firstResult.exceptionOrNull()
                                    if (closeError != null) {
                                        throw closeError
                                    }
                                    streamCompletedWithZeroChunks = true
                                } else {
                                    val firstChunk = firstResult.getOrThrow()
                                    onModelActivated?.invoke(candidateModelId, switchedFromPrimary)
                                    emittedAnyChunk = true
                                    emit(firstChunk)

                                    withTimeout(STREAM_COMPLETION_TIMEOUT_MS) {
                                        for (nextChunk in chunkChannel) {
                                            emit(nextChunk)
                                        }
                                    }
                                }
                            } finally {
                                producerJob.cancel()
                                chunkChannel.close()
                            }
                        }

                        if (emittedAnyChunk) {
                            return@flow
                        }
                        safeLogW(TAG, "Stream returned 0 characters on $candidateModelId; attempting unary fallback.")
                    } catch (e: TimeoutCancellationException) {
                        if (!currentCoroutineContext().isActive) {
                            throw e
                        }
                        lastError = e
                        stallTimedOut = true
                        safeLogW(TAG, "First token timed out after ${firstTokenTimeoutMs}ms on $candidateModelId", e)
                        if (emittedAnyChunk) throw e
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastError = e
                        safeLogW(TAG, "Streaming failed on $candidateModelId (attempt ${attemptIdx + 1}): ${formatErrorMessage(e)}", e)
                        if (emittedAnyChunk || isSafetyRejection(e) || isNonRetryableClientError(e)) {
                            throw e
                        }
                        nonRetryableFailure = !isTransientRetryableError(e)
                    }
                }

                // Stall timeouts switch immediately to the next fallback candidate (without extra backoff/unary wait)
                if (stallTimedOut && hasNext) {
                    safeLogI(TAG, "Switching immediately from $candidateModelId to ${candidates[index + 1]}")
                    continue@candidateLoop
                }

                // If stream threw an explicit transient/other error (not empty stream), retry once with backoff on same model before switching
                if (streamEnabled && !streamCompletedWithZeroChunks && lastError != null) {
                    if (!nonRetryableFailure && isTransientRetryableError(lastError) && attemptIdx + 1 < maxAttemptsForModel) {
                        val backoff = DEFAULT_TRANSIENT_BACKOFF_MS[attemptIdx.coerceAtMost(DEFAULT_TRANSIENT_BACKOFF_MS.lastIndex)]
                        safeLogW(TAG, "Transient failure on $candidateModelId; retrying after ${backoff}ms before switching models.")
                        delay(backoff)
                        continue
                    }
                    if (hasNext) {
                        safeLogI(TAG, "Switching from $candidateModelId to ${candidates[index + 1]} after transient failure.")
                        continue@candidateLoop
                    }
                }

                // Unary generation: used only when streaming is disabled or stream completed cleanly with 0 chunks.
                // Never stall on a second unary wait after a stream timeout or error.
                val shouldRunUnary = !streamEnabled || streamCompletedWithZeroChunks
                if (!shouldRunUnary) {
                    if (hasNext) continue@candidateLoop
                    break
                }
                val unaryTimeoutMs = if (hasNext) PRIMARY_UNARY_TIMEOUT_MS else FINAL_UNARY_TIMEOUT_MS
                try {
                    val unaryText = withTimeout(unaryTimeoutMs) {
                        backend.generateContent(
                            modelId = candidateModelId,
                            systemInstruction = systemInstruction,
                            contents = fullContents
                        )
                    }
                    if (unaryText.isNotBlank()) {
                        onModelActivated?.invoke(candidateModelId, switchedFromPrimary)
                        emit(unaryText)
                        return@flow
                    } else {
                        lastError = IllegalStateException("Model $candidateModelId returned an empty response.")
                        safeLogW(TAG, "Unary generation returned empty response on $candidateModelId")
                        if (hasNext) {
                            continue@candidateLoop
                        }
                    }
                } catch (e: TimeoutCancellationException) {
                    if (!currentCoroutineContext().isActive) {
                        throw e
                    }
                    lastError = e
                    safeLogW(TAG, "Unary generation timed out after ${unaryTimeoutMs}ms on $candidateModelId", e)
                    if (hasNext) continue@candidateLoop
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    safeLogW(TAG, "Unary generation failed on $candidateModelId: ${formatErrorMessage(e)}", e)
                    if (isSafetyRejection(e) || isNonRetryableClientError(e)) {
                        throw e
                    }
                    if (isTransientRetryableError(e) && attemptIdx + 1 < maxAttemptsForModel) {
                        val backoff = DEFAULT_TRANSIENT_BACKOFF_MS[attemptIdx.coerceAtMost(DEFAULT_TRANSIENT_BACKOFF_MS.lastIndex)]
                        delay(backoff)
                        continue
                    }
                    if (hasNext) continue@candidateLoop
                }
            }
        }

        throw (lastError ?: IllegalStateException("All Gemini vision/text models returned an empty or unavailable response."))
    }

    open suspend fun generateConversationTitle(firstPrompt: String): String {
        val fallback = firstPrompt.trim().replace("\n", " ").take(42).ifBlank { "New Chat" }
        return try {
            val response = withTimeout(15_000L) {
                backend.generateContent(
                    modelId = AiModelOption.GEMINI_3_5_FLASH_LITE.modelId,
                    systemInstruction = null,
                    contents = listOf(
                        content("user") {
                            text(
                                "Generate a very short 2-to-5 word title (in the same language as the message, no quotes, no punctuation at end) summarizing this message: ${firstPrompt.take(300)}"
                            )
                        }
                    )
                )
            }
            response.trim().trim('"', '\'', '.')
                .take(80)
                .takeIf { it.isNotBlank() }
                ?: fallback
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            safeLogW(TAG, "Title generation fell back to prompt snippet: ${formatErrorMessage(e)}")
            fallback
        }
    }

    open suspend fun testConnection(): Result<String> {
        val candidates = listOf(
            AiModelOption.GEMINI_3_5_FLASH_LITE.modelId,
            AiModelOption.GEMINI_4_HYDROGEN.modelId
        )
        var lastError: Throwable? = null

        for (candidate in candidates) {
            try {
                val start = System.currentTimeMillis()
                val text = withTimeout(12_000L) {
                    backend.generateContent(
                        modelId = candidate,
                        systemInstruction = null,
                        contents = listOf(content("user") { text("Reply with only: MY AI connected.") })
                    )
                }.trim()
                val elapsed = System.currentTimeMillis() - start
                if (text.isNotBlank()) {
                    val label = AiModelOption.fromId(candidate).displayName
                    return Result.success("Connected ($label, ${elapsed}ms) • App Check: ${AppCheckStatus.providerName}")
                } else {
                    lastError = IllegalStateException("Model $candidate returned an empty response.")
                }
            } catch (e: TimeoutCancellationException) {
                lastError = IllegalStateException("Connection timed out after 12s on $candidate.", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                safeLogE(TAG, "AI connection test failed on $candidate", e)
                lastError = e
                // Fail fast on App Check, auth, invalid request, or safety rejections instead of waiting on fallback
                if (isSafetyRejection(e) || isNonRetryableClientError(e)) {
                    return Result.failure(e)
                }
            }
        }
        return Result.failure(lastError ?: IllegalStateException("AI connection test failed."))
    }

    companion object {
        private val TRANSIENT_STATUS_REGEX = Regex("\\b(?:429|500|502|503|504)\\b")
        private val NON_RETRYABLE_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
        private val TRANSIENT_PHRASES = listOf(
            "high demand",
            "overloaded",
            "unavailable",
            "resource exhausted",
            "resource_exhausted",
            "quota",
            "rate limit",
            "too many requests",
            "deadline exceeded",
            "try again later"
        )

        fun isNonRetryableClientError(error: Throwable): Boolean {
            if (isAppCheckError(error)) return true
            val chain = generateSequence(error) { it.cause }.toList()
            if (chain.any { it is PromptBlockedException || it is ContentBlockedException || it is IllegalArgumentException }) {
                return true
            }
            val msg = chain.mapNotNull { it.message?.lowercase() ?: it.localizedMessage?.lowercase() }
                .joinToString(" ")
            return NON_RETRYABLE_STATUS_REGEX.containsMatchIn(msg) ||
                msg.contains("invalid argument") ||
                msg.contains("unsupported image format") ||
                msg.contains("api key")
        }

        fun isTransientRetryableError(error: Throwable): Boolean {
            if (isNonRetryableClientError(error)) return false
            val chain = generateSequence(error) { it.cause }.toList()
            if (chain.any {
                    it is QuotaExceededException ||
                        it is RequestTimeoutException ||
                        it is TimeoutCancellationException ||
                        it is IOException ||
                        it is ServerException
                }
            ) {
                return true
            }
            val msg = chain.mapNotNull { it.message?.lowercase() ?: it.localizedMessage?.lowercase() }
                .joinToString(" ")
            return TRANSIENT_STATUS_REGEX.containsMatchIn(msg) ||
                TRANSIENT_PHRASES.any { phrase -> msg.contains(phrase) }
        }

        fun formatErrorMessage(error: Throwable): String {
            if (error is TimeoutCancellationException) {
                return "Request timed out while waiting for Gemini AI. Please try again."
            }
            val causeChain = generateSequence(error) { it.cause }.toList()
            if (causeChain.any { it is PromptBlockedException || it is ContentBlockedException }) {
                return "The request or generated content was blocked by AI safety filters. Please adjust your prompt and try again."
            }
            if (causeChain.any { it is QuotaExceededException }) {
                return "Gemini quota or rate limit exceeded (HTTP 429). Please wait a moment and try again."
            }

            val causeMessages = causeChain
                .mapNotNull { t ->
                    t.localizedMessage?.trim()?.takeIf { it.isNotBlank() }
                        ?: t.message?.trim()?.takeIf { it.isNotBlank() }
                }
                .distinct()

            val combined = causeMessages.joinToString(" — ").ifBlank {
                "${error::class.java.simpleName}: AI request failed."
            }

            val lower = combined.lowercase()
            return when {
                lower.contains("403") || lower.contains("app check") || lower.contains("attestation") -> {
                    val initNote = AppCheckStatus.lastInitError?.let { " ($it)" } ?: ""
                    "Firebase App Check rejected the request (HTTP 403)$initNote: $combined"
                }
                lower.contains("401") || lower.contains("unauthenticated") -> {
                    "Authentication error (HTTP 401): $combined"
                }
                lower.contains("400") || lower.contains("invalid argument") -> {
                    "Invalid request or unsupported payload (HTTP 400): $combined"
                }
                lower.contains("high demand") || lower.contains("503") || lower.contains("overloaded") -> {
                    "AI servers are experiencing high demand (HTTP 503). Automatic model fallback was attempted; please retry in a moment."
                }
                lower.contains("quota") || lower.contains("429") || lower.contains("rate limit") -> {
                    "Quota or rate limit reached (HTTP 429): $combined"
                }
                lower.contains("500") || lower.contains("502") || lower.contains("504") -> {
                    "Temporary AI server error: $combined"
                }
                lower.contains("empty response") -> {
                    "The AI model returned an empty response. Please try again."
                }
                lower.contains("safety") || lower.contains("blocked") -> {
                    "Blocked by AI safety policy: $combined"
                }
                lower.contains("network") || lower.contains("unable to resolve host") || lower.contains("failed to connect") -> {
                    "Network connection issue: $combined"
                }
                else -> combined
            }
        }

        fun isAppCheckError(error: Throwable): Boolean {
            val chain = generateSequence(error) { it.cause }.toList()
            val msg = chain.mapNotNull { it.message?.lowercase() ?: it.localizedMessage?.lowercase() }
                .joinToString(" ")
            if (msg.contains("app check") ||
                msg.contains("appcheck") ||
                msg.contains("token is invalid") ||
                msg.contains("attestation") ||
                msg.contains("firebaseappcheck") ||
                msg.contains("unauthenticated app")
            ) {
                return true
            }
            val unrelatedPermissionIssue = msg.contains("has not been used in project") ||
                msg.contains("api is disabled") ||
                msg.contains("billing") ||
                msg.contains("quota")
            return msg.contains("403") && !unrelatedPermissionIssue
        }

        fun isConnectivityError(error: Throwable): Boolean {
            val chain = generateSequence(error) { it.cause }.toList()
            if (chain.any { it is ServerException || it is QuotaExceededException }) {
                return false
            }
            if (chain.any {
                    it is UnknownHostException ||
                        it is ConnectException ||
                        it is NoRouteToHostException ||
                        it is SocketException ||
                        it is SocketTimeoutException
                }
            ) {
                return true
            }
            val msg = chain.mapNotNull { it.message?.lowercase() ?: it.localizedMessage?.lowercase() }
                .joinToString(" ")
            if (msg.contains("503") || msg.contains("429") || msg.contains("403") || msg.contains("401") || msg.contains("400")) {
                return false
            }
            return msg.contains("unable to resolve host") ||
                msg.contains("failed to connect") ||
                msg.contains("no address associated with hostname") ||
                msg.contains("network is unreachable") ||
                msg.contains("software caused connection abort") ||
                msg.contains("connection reset") ||
                msg.contains("offline")
        }
    }
}
