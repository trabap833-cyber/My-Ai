package com.example

import com.example.ai.AiBackendClient
import com.example.ai.FirebaseAiBackendClient
import com.example.ai.GeminiAiService
import com.example.ai.local.ConversationTurnSeed
import com.example.ai.local.OfflineConversationPolicy
import com.example.data.AiModelOption
import com.example.data.ChatMessage
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.content
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.UnknownHostException

@OptIn(ExperimentalCoroutinesApi::class)
class OnlineAndOfflineFlowTest {

    @Test
    fun candidateModels_areStrictlyCappedToTwo_andPairWithFlashLiteOrHydrogen() {
        val service = GeminiAiService(NoOpBackend)

        assertEquals(
            listOf(AiModelOption.GEMINI_4_HYDROGEN.modelId, AiModelOption.GEMINI_3_5_FLASH_LITE.modelId),
            service.buildCandidateModels(AiModelOption.GEMINI_4_HYDROGEN.modelId)
        )
        assertEquals(
            listOf(AiModelOption.GEMINI_3_5_FLASH_LITE.modelId, AiModelOption.GEMINI_4_HYDROGEN.modelId),
            service.buildCandidateModels(AiModelOption.GEMINI_3_5_FLASH_LITE.modelId)
        )
        assertEquals(
            listOf(AiModelOption.GEMINI_4_ARGON.modelId, AiModelOption.GEMINI_3_5_FLASH_LITE.modelId),
            service.buildCandidateModels(AiModelOption.GEMINI_4_ARGON.modelId)
        )
        assertEquals(
            listOf(AiModelOption.GEMINI_3_8_FLASH.modelId, AiModelOption.GEMINI_3_5_FLASH_LITE.modelId),
            service.buildCandidateModels(AiModelOption.GEMINI_3_8_FLASH.modelId)
        )
    }

    @Test
    fun testConnection_fastFailsOnAppCheck403_andFallsBackOn503() = runTest {
        val appCheckBackend = object : AiBackendClient {
            var calls = 0
            override fun generateContentStream(modelId: String, systemInstruction: Content, contents: List<Content>): Flow<String> = flow {}
            override suspend fun generateContent(modelId: String, systemInstruction: Content?, contents: List<Content>): String {
                calls++
                throw IllegalStateException("HTTP 403 App Check token is invalid")
            }
        }
        val appCheckResult = GeminiAiService(appCheckBackend).testConnection()
        assertTrue(appCheckResult.isFailure)
        assertEquals(1, appCheckBackend.calls)

        val fallbackBackend = object : AiBackendClient {
            val triedModels = mutableListOf<String>()
            override fun generateContentStream(modelId: String, systemInstruction: Content, contents: List<Content>): Flow<String> = flow {}
            override suspend fun generateContent(modelId: String, systemInstruction: Content?, contents: List<Content>): String {
                triedModels.add(modelId)
                if (modelId == AiModelOption.GEMINI_3_5_FLASH_LITE.modelId) {
                    throw IllegalStateException("HTTP 503 UNAVAILABLE: High demand")
                }
                return "MY AI connected."
            }
        }
        val fallbackResult = GeminiAiService(fallbackBackend).testConnection()
        assertTrue(fallbackResult.isSuccess)
        assertEquals(
            listOf(AiModelOption.GEMINI_3_5_FLASH_LITE.modelId, AiModelOption.GEMINI_4_HYDROGEN.modelId),
            fallbackBackend.triedModels
        )
    }

    @Test
    fun errorClassification_separatesServerErrorsFromRealNetworkLoss_andRefinesAppCheck403() {
        assertFalse(GeminiAiService.isConnectivityError(IllegalStateException("HTTP 503 UNAVAILABLE: Overloaded")))
        assertFalse(GeminiAiService.isConnectivityError(IllegalStateException("HTTP 429 RESOURCE_EXHAUSTED")))
        assertFalse(GeminiAiService.isConnectivityError(IllegalStateException("Request timed out")))

        assertTrue(GeminiAiService.isConnectivityError(UnknownHostException("Unable to resolve host")))
        assertTrue(GeminiAiService.isConnectivityError(ConnectException("Failed to connect to server")))
        assertTrue(GeminiAiService.isConnectivityError(IllegalStateException("Device is offline")))

        assertTrue(GeminiAiService.isAppCheckError(IllegalStateException("Firebase App Check token is invalid")))
        assertTrue(GeminiAiService.isAppCheckError(IllegalStateException("HTTP 403 PERMISSION_DENIED")))
        assertFalse(GeminiAiService.isAppCheckError(IllegalStateException("HTTP 403: billing account disabled")))
        assertFalse(GeminiAiService.isAppCheckError(IllegalStateException("HTTP 403: Generative Language API is disabled")))
    }

    @Test
    fun streamResponse_skipsUnaryAfterStreamError_andDoesNotRetryFallbackModel() = runTest {
        var streamCalls = 0
        var unaryCalls = 0
        val failingBackend = object : AiBackendClient {
            override fun generateContentStream(modelId: String, systemInstruction: Content, contents: List<Content>): Flow<String> = flow {
                streamCalls++
                throw IllegalStateException("HTTP 503 UNAVAILABLE: temporary overload")
            }
            override suspend fun generateContent(modelId: String, systemInstruction: Content?, contents: List<Content>): String {
                unaryCalls++
                return "should not be called"
            }
        }
        val result = runCatching {
            GeminiAiService(failingBackend).streamResponse(
                modelId = AiModelOption.GEMINI_4_HYDROGEN.modelId,
                languageCode = "en",
                historyMessages = emptyList(),
                userPrompt = "Hello",
                attachments = emptyList(),
                streamEnabled = true
            ).toList()
        }
        assertTrue(result.isFailure)
        assertEquals(3, streamCalls) // 2 on primary + 1 on fallback (no retry storm)
        assertEquals(0, unaryCalls)  // No redundant unary wait after stream failure
    }

    @Test
    fun firebaseBackendClient_cacheKeyUsesInstructionTextAndSearchFlag() {
        val client = FirebaseAiBackendClient()
        val sysA1 = content { text("You are MY AI") }
        val sysA2 = content { text("You are MY AI") }
        val sysB = content { text("Different instruction") }

        val key1 = client.cacheKeyFor(AiModelOption.GEMINI_4_HYDROGEN.modelId, sysA1, enableGoogleSearch = false)
        val key2 = client.cacheKeyFor(AiModelOption.GEMINI_4_HYDROGEN.modelId, sysA2, enableGoogleSearch = false)
        val keySearch = client.cacheKeyFor(AiModelOption.GEMINI_4_HYDROGEN.modelId, sysA1, enableGoogleSearch = true)
        val keyDiffSys = client.cacheKeyFor(AiModelOption.GEMINI_4_HYDROGEN.modelId, sysB, enableGoogleSearch = false)

        assertEquals(key1, key2)
        assertNotEquals(key1, keySearch)
        assertNotEquals(key1, keyDiffSys)
    }

    @Test
    fun offlineKvCacheReuse_remainsActiveAfterTurnFour() {
        val maxTurns = OfflineConversationPolicy.DEFAULT_MAX_HISTORY_TURNS
        val history8 = (1..4).flatMap { turn ->
            listOf(
                ChatMessage(id = "u$turn", role = "user", content = "Question $turn"),
                ChatMessage(id = "m$turn", role = "model", content = "Answer $turn")
            )
        }
        val incomingWindow = OfflineConversationPolicy.selectInitialHistoryWindow(history8)
        assertEquals(maxTurns, incomingWindow.size)

        val trimmedSnapshot = history8
            .map { ConversationTurnSeed(it.role, it.content) }
            .takeLast(maxTurns)

        assertTrue(
            OfflineConversationPolicy.shouldReuseConversation(
                hasActiveConversation = true,
                activeModelPath = "/models/qwen3.litertlm",
                requestedModelPath = "/models/qwen3.litertlm",
                activeSystemInstruction = "sys",
                requestedSystemInstruction = "sys",
                activeConversationKey = "conv-1",
                requestedConversationKey = "conv-1",
                activeHistorySnapshot = trimmedSnapshot,
                incomingHistoryWindow = incomingWindow,
                currentContextTokensUsed = 400,
                maxContextTokens = 2048
            )
        )
    }

    private object NoOpBackend : AiBackendClient {
        override fun generateContentStream(modelId: String, systemInstruction: Content, contents: List<Content>): Flow<String> = flow {}
        override suspend fun generateContent(modelId: String, systemInstruction: Content?, contents: List<Content>): String = ""
    }
}
