package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.local.DeviceHardwareEvaluator
import com.example.data.ChatMessage
import com.example.data.ChatStore
import com.example.data.Conversation
import com.example.data.HybridChatRepository
import com.example.data.LocalAppPreferences
import com.example.data.UserProfile
import com.example.data.local.LocalEncryptionManager
import com.example.data.local.MyAiDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HybridOfflineRobolectricTest {

    private lateinit var context: Context
    private lateinit var db: MyAiDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MyAiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `aes256 encryption manager encrypts and decrypts bilingual text cleanly`() {
        val manager = LocalEncryptionManager(
            context = null,
            overrideSecretKey = LocalEncryptionManager.generateEphemeralTestKey()
        )
        val secretText = "Assalam o Alaikum! میری خفیہ یادداشت"
        val cipherText = manager.encrypt(secretText)

        assertTrue(manager.isEncrypted(cipherText))
        assertNotEquals(secretText, cipherText)
        assertEquals(secretText, manager.decrypt(cipherText))
    }

    @Test
    fun `hybrid repository persists encrypted chats offline across restart and isolates localOnly chats`() = runBlocking {
        val enc = LocalEncryptionManager(
            context = null,
            overrideSecretKey = LocalEncryptionManager.generateEphemeralTestKey()
        )
        var isOnline = false
        var cloudSync = true
        val remoteCalls = mutableListOf<String>()
        val recordingRemote = RecordingRemoteStore(remoteCalls)

        val repo1 = HybridChatRepository(
            localDb = db,
            encryptionManager = enc,
            remoteStore = recordingRemote,
            isOnlineProvider = { isOnline },
            isCloudSyncEnabledProvider = { cloudSync },
            isEncryptionEnabledProvider = { true }
        )

        // 1. Offline local-only chat must NOT enqueue cloud sync items
        val localConvId = repo1.createHybridConversationAndFirstMessage(
            userId = "u1",
            title = "Private Offline Chat",
            content = "How do black holes evaporate?",
            isLocalOnly = true
        ).getOrThrow()
        repo1.addHybridMessage(
            userId = "u1",
            conversationId = localConvId,
            role = "model",
            content = "Hawking radiation causes slow mass loss.",
            engineUsed = "Offline • Qwen3 0.6B",
            isOfflineGenerated = true
        ).getOrThrow()

        assertEquals(0, db.syncQueueDao().observePendingCount("u1").first())

        // 2. Non-local chat edited offline MUST queue sync operations and push when online
        val queuedConvId = repo1.createHybridConversationAndFirstMessage(
            userId = "u1",
            title = "Queued Cloud Chat",
            content = "Write a Kotlin singleton",
            isLocalOnly = false
        ).getOrThrow()
        assertTrue(db.syncQueueDao().observePendingCount("u1").first() > 0)

        // Verify stored raw entity content in SQLite is actually encrypted on disk!
        val rawStored = db.messageDao().getMessagesSnapshot("u1", localConvId)
        assertTrue(enc.isEncrypted(rawStored.first().content))

        // 3. Simulate app restart with a fresh repository instance over the same DB
        val repoAfterRestart = HybridChatRepository(
            localDb = db,
            encryptionManager = enc,
            remoteStore = recordingRemote,
            isOnlineProvider = { isOnline },
            isCloudSyncEnabledProvider = { cloudSync },
            isEncryptionEnabledProvider = { true }
        )

        val loadedMessages = repoAfterRestart.observeMessages("u1", localConvId).first()
        assertEquals(2, loadedMessages.size)
        assertEquals("How do black holes evaporate?", loadedMessages[0].content)
        assertEquals("Offline • Qwen3 0.6B", loadedMessages[1].engineUsed)
        assertTrue(loadedMessages[1].isOfflineGenerated)

        // Search inside message contents finds decrypted text
        val searchHits = repoAfterRestart.searchMatchingConversationIds("u1", "Hawking")
        assertTrue(searchHits.contains(localConvId))
        assertFalse(searchHits.contains(queuedConvId))

        // Markdown export works offline
        val exported = repoAfterRestart.exportConversationText("u1", localConvId, asMarkdown = true).getOrThrow()
        assertTrue(exported.contains("Private Offline Chat"))
        assertTrue(exported.contains("Hawking radiation"))

        // 4. Bring network online -> flushPendingSync syncs ONLY the non-local queued conversation
        isOnline = true
        val pushed = repoAfterRestart.flushPendingSync("u1").getOrThrow()
        assertTrue(pushed > 0)
        assertEquals(0, db.syncQueueDao().observePendingCount("u1").first())
        assertTrue(remoteCalls.any { it.contains("create:$queuedConvId") || it.contains("Kotlin singleton") })
        assertFalse(remoteCalls.any { it.contains("Hawking radiation") })

        // 5. Explicit user action uploads localOnly chat to cloud
        repoAfterRestart.uploadLocalConversationToCloud("u1", localConvId).getOrThrow()
        assertTrue(remoteCalls.any { it.contains("Hawking radiation") })
    }

    @Test
    fun `memory notes crud and hardware evaluator work cleanly`() = runBlocking {
        val enc = LocalEncryptionManager(
            context = null,
            overrideSecretKey = LocalEncryptionManager.generateEphemeralTestKey()
        )
        val repo = HybridChatRepository(
            localDb = db,
            encryptionManager = enc,
            isEncryptionEnabledProvider = { true }
        )
        val noteId = repo.addMemoryNote("u1", "Prefer Roman Urdu explanations", "Language").getOrThrow()
        val notes = repo.observeMemoryNotes("u1").first()
        assertEquals(1, notes.size)
        assertEquals("Prefer Roman Urdu explanations", notes.first().content)
        assertEquals("Language", notes.first().category)

        repo.deleteMemoryNote("u1", noteId).getOrThrow()
        assertTrue(repo.observeMemoryNotes("u1").first().isEmpty())

        val hw = DeviceHardwareEvaluator.evaluate(context)
        assertTrue(hw.totalRamBytes > 0L)
        assertTrue(hw.cpuCores >= 1)
        assertTrue(hw.recommendedLlmModelId.isNotBlank())
    }
}

private class RecordingRemoteStore(
    private val events: MutableList<String>
) : ChatStore {
    override fun observeUserProfile(userId: String): Flow<UserProfile?> = flowOf(null)
    override suspend fun ensureUserProfile(userId: String, displayName: String, email: String?, defaults: LocalAppPreferences): Result<Unit> = Result.success(Unit)
    override suspend fun updateUserPreferences(userId: String, preferredLanguage: String?, preferredModel: String?, darkMode: Boolean?, autoSpeakResponses: Boolean?, streamResponses: Boolean?, speechRate: Double?): Result<Unit> = Result.success(Unit)
    override fun observeConversations(userId: String): Flow<List<Conversation>> = flowOf(emptyList())
    override fun observeMessages(userId: String, conversationId: String): Flow<List<ChatMessage>> = flowOf(emptyList())
    override suspend fun createConversation(userId: String, title: String, folder: String, modelName: String): Result<String> {
        events.add("create:$title")
        return Result.success("remote-${events.size}")
    }
    override suspend fun updateConversationMeta(userId: String, conversationId: String, title: String?, folder: String?, pinned: Boolean?, modelName: String?, lastMessagePreview: String?, messageCount: Long?): Result<Unit> {
        events.add("meta:$conversationId")
        return Result.success(Unit)
    }
    override suspend fun addMessage(userId: String, conversationId: String, role: String, content: String, attachmentNames: List<String>, attachmentTypes: List<String>, languageCode: String): Result<String> {
        events.add("msg:$conversationId:$content")
        return Result.success("rmsg-${events.size}")
    }
    override suspend fun updateMessageContent(userId: String, conversationId: String, messageId: String, content: String, languageCode: String, edited: Boolean): Result<Unit> = Result.success(Unit)
    override suspend fun deleteMessagesByIds(userId: String, conversationId: String, messageIds: List<String>): Result<Unit> = Result.success(Unit)
    override suspend fun deleteConversation(userId: String, conversationId: String): Result<Unit> = Result.success(Unit)
    override suspend fun clearAllHistory(userId: String): Result<Unit> = Result.success(Unit)
}
