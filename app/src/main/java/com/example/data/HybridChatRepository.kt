package com.example.data

import com.example.ai.safeLogW
import com.example.data.local.ConversationEntity
import com.example.data.local.LocalEncryptionManager
import com.example.data.local.MemoryNoteEntity
import com.example.data.local.MessageEntity
import com.example.data.local.MyAiDatabase
import com.example.data.local.SyncQueueEntity
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val TAG = "HybridChatRepository"

data class LocalStorageSummary(
    val conversationCount: Int = 0,
    val localOnlyCount: Int = 0,
    val messageCount: Int = 0,
    val memoryNoteCount: Int = 0,
    val pendingSyncCount: Int = 0
)

interface HybridChatStore : ChatStore {
    suspend fun createHybridConversationAndFirstMessage(
        userId: String,
        title: String,
        folder: String = "General",
        modelName: String = AiModelOption.GEMINI_3_5_FLASH_LITE.modelId,
        role: String = "user",
        content: String,
        attachmentNames: List<String> = emptyList(),
        attachmentTypes: List<String> = emptyList(),
        languageCode: String = "auto",
        isLocalOnly: Boolean = false
    ): Result<String>

    suspend fun addHybridMessage(
        userId: String,
        conversationId: String,
        role: String,
        content: String,
        attachmentNames: List<String> = emptyList(),
        attachmentTypes: List<String> = emptyList(),
        languageCode: String = "auto",
        engineUsed: String = "",
        isOfflineGenerated: Boolean = false
    ): Result<String>

    fun observeMemoryNotes(userId: String): Flow<List<MemoryNote>>
    suspend fun addMemoryNote(userId: String, content: String, category: String = "Preference"): Result<String>
    suspend fun deleteMemoryNote(userId: String, noteId: String): Result<Unit>
    suspend fun clearMemoryNotes(userId: String): Result<Unit>

    fun observePendingSyncCount(userId: String): Flow<Int>
    fun observeLocalOnlyCount(userId: String): Flow<Int>
    suspend fun flushPendingSync(userId: String): Result<Int>
    suspend fun uploadLocalConversationToCloud(userId: String, conversationId: String): Result<Unit>
    suspend fun searchMatchingConversationIds(userId: String, query: String): Set<String>
    suspend fun exportConversationText(userId: String, conversationId: String, asMarkdown: Boolean = true): Result<String>
    suspend fun clearLocalOnlyConversations(userId: String): Result<Unit>
    suspend fun getLocalStorageSummary(userId: String): LocalStorageSummary
}

/**
 * Offline-first Room + optional encrypted storage + optional Firebase Firestore hybrid repository.
 * - Conversations & messages are always saved immediately in Room and survive app restarts even completely offline.
 * - Offline conversations (`isLocalOnly = true`) stay strictly on-device unless user explicitly taps Sync to Cloud.
 * - Cloud-enabled chats queue edits in SyncQueue when offline and push automatically once internet + cloudSync are active.
 */
class HybridChatRepository(
    private val localDb: MyAiDatabase,
    private val encryptionManager: LocalEncryptionManager,
    private val remoteStore: ChatStore? = null,
    private val firestoreDb: FirebaseFirestore? = null,
    private val isOnlineProvider: () -> Boolean = { true },
    private val isCloudSyncEnabledProvider: () -> Boolean = { true },
    private val isEncryptionEnabledProvider: () -> Boolean = { false }
) : HybridChatStore {

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var cloudConvSyncJob: Job? = null
    private var activeSyncedUserId: String? = null
    private val syncedMsgJobs = mutableMapOf<String, Job>()

    private fun shouldSyncWithCloud(isLocalOnly: Boolean): Boolean {
        return !isLocalOnly && isCloudSyncEnabledProvider() && (remoteStore != null || firestoreDb != null)
    }

    private fun protectText(plain: String): String {
        return if (isEncryptionEnabledProvider()) encryptionManager.encrypt(plain) else plain
    }

    private fun readText(stored: String): String {
        return encryptionManager.decrypt(stored)
    }

    override fun observeUserProfile(userId: String): Flow<UserProfile?> {
        return if (isOnlineProvider() && remoteStore != null) {
            remoteStore.observeUserProfile(userId).catch { emit(null) }
        } else {
            flow { emit(null) }
        }
    }

    override suspend fun ensureUserProfile(
        userId: String,
        displayName: String,
        email: String?,
        defaults: LocalAppPreferences
    ): Result<Unit> {
        val store = remoteStore ?: return Result.success(Unit)
        if (!isOnlineProvider()) return Result.success(Unit)
        return runCatching {
            store.ensureUserProfile(userId, displayName, email, defaults)
        }.getOrElse { Result.success(Unit) }
    }

    override suspend fun updateUserPreferences(
        userId: String,
        preferredLanguage: String?,
        preferredModel: String?,
        darkMode: Boolean?,
        autoSpeakResponses: Boolean?,
        streamResponses: Boolean?,
        speechRate: Double?
    ): Result<Unit> {
        val store = remoteStore ?: return Result.success(Unit)
        if (!isOnlineProvider() || !isCloudSyncEnabledProvider()) {
            return Result.success(Unit)
        }
        return runCatching {
            store.updateUserPreferences(
                userId = userId,
                preferredLanguage = preferredLanguage,
                preferredModel = preferredModel,
                darkMode = darkMode,
                autoSpeakResponses = autoSpeakResponses,
                streamResponses = streamResponses,
                speechRate = speechRate
            )
        }.getOrElse { Result.success(Unit) }
    }

    override fun observeConversations(userId: String): Flow<List<Conversation>> {
        if (userId.isBlank()) return flow { emit(emptyList()) }
        ensureRemoteConversationMirrorStarted(userId)
        return localDb.conversationDao().observeAllForUser(userId).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override fun observeMessages(userId: String, conversationId: String): Flow<List<ChatMessage>> {
        if (userId.isBlank() || conversationId.isBlank()) return flow { emit(emptyList()) }
        ensureRemoteMessageMirrorStarted(userId, conversationId)
        return localDb.messageDao().observeForConversation(userId, conversationId).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override suspend fun createConversation(
        userId: String,
        title: String,
        folder: String,
        modelName: String
    ): Result<String> = runCatching {
        val convId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val isLocalOnly = !isCloudSyncEnabledProvider()
        val entity = ConversationEntity(
            id = convId,
            userId = userId,
            title = protectText(title.trim().ifBlank { "New Chat" }.take(120)),
            folder = folder.trim().ifBlank { "General" }.take(40),
            pinned = false,
            modelName = modelName,
            lastMessagePreview = "",
            messageCount = 0L,
            isLocalOnly = isLocalOnly,
            syncPending = !isLocalOnly,
            createdAtMillis = now,
            updatedAtMillis = now
        )
        localDb.conversationDao().upsert(entity)
        if (shouldSyncWithCloud(isLocalOnly)) {
            if (isOnlineProvider()) {
                repoScope.launch { syncOrQueueConversation(entity) }
            } else {
                syncOrQueueConversation(entity)
            }
        }
        convId
    }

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
        return createHybridConversationAndFirstMessage(
            userId = userId,
            title = title,
            folder = folder,
            modelName = modelName,
            role = role,
            content = content,
            attachmentNames = attachmentNames,
            attachmentTypes = attachmentTypes,
            languageCode = languageCode,
            isLocalOnly = !isCloudSyncEnabledProvider()
        )
    }

    override suspend fun createHybridConversationAndFirstMessage(
        userId: String,
        title: String,
        folder: String,
        modelName: String,
        role: String,
        content: String,
        attachmentNames: List<String>,
        attachmentTypes: List<String>,
        languageCode: String,
        isLocalOnly: Boolean
    ): Result<String> = runCatching {
        require(role == "user" || role == "model") { "Invalid role: $role" }
        val convId = UUID.randomUUID().toString()
        val msgId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val effectiveLocalOnly = isLocalOnly || !isCloudSyncEnabledProvider()
        val cleanTitle = title.trim().ifBlank { "New Chat" }.take(120)
        val cleanPreview = content.take(280)

        val convEntity = ConversationEntity(
            id = convId,
            userId = userId,
            title = protectText(cleanTitle),
            folder = folder.trim().ifBlank { "General" }.take(40),
            pinned = false,
            modelName = modelName,
            lastMessagePreview = protectText(cleanPreview),
            messageCount = 1L,
            isLocalOnly = effectiveLocalOnly,
            syncPending = !effectiveLocalOnly,
            createdAtMillis = now,
            updatedAtMillis = now
        )
        val msgEntity = MessageEntity(
            id = msgId,
            userId = userId,
            conversationId = convId,
            role = role,
            content = protectText(content.take(60000)),
            attachmentNamesJson = JSONArray(attachmentNames.take(5)).toString(),
            attachmentTypesJson = JSONArray(attachmentTypes.take(5)).toString(),
            languageCode = languageCode.trim().ifBlank { "auto" }.take(20),
            engineUsed = "",
            isOfflineGenerated = false,
            edited = false,
            createdAtMillis = now,
            updatedAtMillis = now
        )

        localDb.conversationDao().upsert(convEntity)
        localDb.messageDao().upsert(msgEntity)

        if (shouldSyncWithCloud(effectiveLocalOnly)) {
            if (isOnlineProvider()) {
                repoScope.launch {
                    syncOrQueueConversation(convEntity)
                    syncOrQueueMessage(msgEntity)
                }
            } else {
                syncOrQueueConversation(convEntity)
                syncOrQueueMessage(msgEntity)
            }
        }
        convId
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
    ): Result<Unit> = runCatching {
        val now = System.currentTimeMillis()
        val protectedTitle = title?.trim()?.ifBlank { "New Chat" }?.take(120)?.let { protectText(it) }
        val protectedPreview = lastMessagePreview?.take(300)?.let { protectText(it) }

        localDb.conversationDao().updateMeta(
            userId = userId,
            conversationId = conversationId,
            title = protectedTitle,
            folder = folder?.trim()?.ifBlank { "General" }?.take(40),
            pinned = pinned,
            modelName = modelName,
            lastMessagePreview = protectedPreview,
            messageCount = messageCount?.coerceAtLeast(0L),
            isLocalOnly = null,
            syncPending = null,
            updatedAtMillis = now
        )

        val updated = localDb.conversationDao().getById(userId, conversationId) ?: return@runCatching
        if (shouldSyncWithCloud(updated.isLocalOnly)) {
            if (isOnlineProvider()) {
                repoScope.launch { syncOrQueueConversation(updated) }
            } else {
                syncOrQueueConversation(updated)
            }
        }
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
        return addHybridMessage(
            userId = userId,
            conversationId = conversationId,
            role = role,
            content = content,
            attachmentNames = attachmentNames,
            attachmentTypes = attachmentTypes,
            languageCode = languageCode,
            engineUsed = "",
            isOfflineGenerated = false
        )
    }

    override suspend fun addHybridMessage(
        userId: String,
        conversationId: String,
        role: String,
        content: String,
        attachmentNames: List<String>,
        attachmentTypes: List<String>,
        languageCode: String,
        engineUsed: String,
        isOfflineGenerated: Boolean
    ): Result<String> = runCatching {
        require(conversationId.isNotBlank()) { "Conversation ID cannot be blank" }
        require(role == "user" || role == "model") { "Invalid role: $role" }
        val msgId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()

        val msgEntity = MessageEntity(
            id = msgId,
            userId = userId,
            conversationId = conversationId,
            role = role,
            content = protectText(content.take(60000)),
            attachmentNamesJson = JSONArray(attachmentNames.take(5)).toString(),
            attachmentTypesJson = JSONArray(attachmentTypes.take(5)).toString(),
            languageCode = languageCode.trim().ifBlank { "auto" }.take(20),
            engineUsed = engineUsed.take(80),
            isOfflineGenerated = isOfflineGenerated,
            edited = false,
            createdAtMillis = now,
            updatedAtMillis = now
        )
        localDb.messageDao().upsert(msgEntity)

        val conv = localDb.conversationDao().getById(userId, conversationId)
        if (conv != null && shouldSyncWithCloud(conv.isLocalOnly)) {
            if (isOnlineProvider()) {
                repoScope.launch { syncOrQueueMessage(msgEntity) }
            } else {
                syncOrQueueMessage(msgEntity)
            }
        }
        msgId
    }

    override suspend fun updateMessageContent(
        userId: String,
        conversationId: String,
        messageId: String,
        content: String,
        languageCode: String,
        edited: Boolean
    ): Result<Unit> = runCatching {
        val now = System.currentTimeMillis()
        localDb.messageDao().updateContent(
            userId = userId,
            conversationId = conversationId,
            messageId = messageId,
            content = protectText(content.take(60000)),
            languageCode = languageCode.trim().ifBlank { "auto" }.take(20),
            edited = edited,
            updatedAtMillis = now
        )
        val conv = localDb.conversationDao().getById(userId, conversationId)
        if (conv != null && shouldSyncWithCloud(conv.isLocalOnly)) {
            val entity = localDb.messageDao().getForConversation(userId, conversationId)
                .firstOrNull { it.id == messageId }
            if (entity != null) {
                if (isOnlineProvider()) {
                    repoScope.launch { syncOrQueueMessage(entity) }
                } else {
                    syncOrQueueMessage(entity)
                }
            }
        }
    }

    override suspend fun deleteMessagesByIds(
        userId: String,
        conversationId: String,
        messageIds: List<String>
    ): Result<Unit> = runCatching {
        if (messageIds.isEmpty()) return@runCatching
        localDb.messageDao().deleteByIds(userId, conversationId, messageIds)
        val conv = localDb.conversationDao().getById(userId, conversationId)
        if (conv != null && shouldSyncWithCloud(conv.isLocalOnly)) {
            val fs = firestoreDb
            if (isOnlineProvider() && fs != null) {
                runCatching {
                    val col = fs.collection("users").document(userId)
                        .collection("conversations").document(conversationId)
                        .collection("messages")
                    messageIds.chunked(400).forEach { chunk ->
                        val batch = fs.batch()
                        chunk.forEach { id -> batch.delete(col.document(id)) }
                        withTimeout(8_000L) { batch.commit().await() }
                    }
                }.onFailure {
                    localDb.syncQueueDao().enqueue(
                        SyncQueueEntity(
                            userId = userId,
                            operationType = "DELETE_MSGS",
                            conversationId = conversationId,
                            payloadJson = JSONArray(messageIds).toString()
                        )
                    )
                }
            } else {
                localDb.syncQueueDao().enqueue(
                    SyncQueueEntity(
                        userId = userId,
                        operationType = "DELETE_MSGS",
                        conversationId = conversationId,
                        payloadJson = JSONArray(messageIds).toString()
                    )
                )
            }
        }
    }

    override suspend fun deleteConversation(userId: String, conversationId: String): Result<Unit> = runCatching {
        val existing = localDb.conversationDao().getById(userId, conversationId)
        localDb.messageDao().deleteForConversation(userId, conversationId)
        localDb.conversationDao().deleteById(userId, conversationId)
        localDb.syncQueueDao().deleteForConversation(userId, conversationId)

        if (existing != null && !existing.isLocalOnly && isCloudSyncEnabledProvider() && firestoreDb != null) {
            if (isOnlineProvider()) {
                val ok = runCatching {
                    remoteStore?.deleteConversation(userId, conversationId)
                }.isSuccess
                if (!ok) {
                    localDb.syncQueueDao().enqueue(
                        SyncQueueEntity(
                            userId = userId,
                            operationType = "DELETE_CONV",
                            conversationId = conversationId
                        )
                    )
                }
            } else {
                localDb.syncQueueDao().enqueue(
                    SyncQueueEntity(
                        userId = userId,
                        operationType = "DELETE_CONV",
                        conversationId = conversationId
                    )
                )
            }
        }
    }

    override suspend fun clearAllHistory(userId: String): Result<Unit> = runCatching {
        localDb.messageDao().deleteAllForUser(userId)
        localDb.conversationDao().deleteAllForUser(userId)
        localDb.syncQueueDao().deleteAllForUser(userId)
        val store = remoteStore
        if (isOnlineProvider() && isCloudSyncEnabledProvider() && store != null) {
            runCatching { store.clearAllHistory(userId) }
        } else if (isCloudSyncEnabledProvider() && firestoreDb != null) {
            localDb.syncQueueDao().enqueue(
                SyncQueueEntity(
                    userId = userId,
                    operationType = "CLEAR_ALL",
                    conversationId = ""
                )
            )
        }
    }

    override fun observeMemoryNotes(userId: String): Flow<List<MemoryNote>> {
        if (userId.isBlank()) return flow { emit(emptyList()) }
        return localDb.memoryNoteDao().observeAllForUser(userId).map { list ->
            list.map {
                MemoryNote(
                    id = it.id,
                    userId = it.userId,
                    content = readText(it.content),
                    category = it.category,
                    createdAtMillis = it.createdAtMillis,
                    updatedAtMillis = it.updatedAtMillis
                )
            }
        }
    }

    override suspend fun addMemoryNote(
        userId: String,
        content: String,
        category: String
    ): Result<String> = runCatching {
        val clean = content.trim().take(500)
        require(clean.isNotEmpty()) { "Memory note cannot be empty." }
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        localDb.memoryNoteDao().upsert(
            MemoryNoteEntity(
                id = id,
                userId = userId,
                content = protectText(clean),
                category = category.trim().ifBlank { "Preference" }.take(32),
                createdAtMillis = now,
                updatedAtMillis = now
            )
        )
        id
    }

    override suspend fun deleteMemoryNote(userId: String, noteId: String): Result<Unit> = runCatching {
        localDb.memoryNoteDao().deleteById(userId, noteId)
    }

    override suspend fun clearMemoryNotes(userId: String): Result<Unit> = runCatching {
        localDb.memoryNoteDao().deleteAllForUser(userId)
    }

    override fun observePendingSyncCount(userId: String): Flow<Int> {
        if (userId.isBlank()) return flow { emit(0) }
        return localDb.syncQueueDao().observeCountForUser(userId)
    }

    override fun observeLocalOnlyCount(userId: String): Flow<Int> {
        if (userId.isBlank()) return flow { emit(0) }
        return localDb.conversationDao().observeLocalOnlyCount(userId)
    }

    override suspend fun uploadLocalConversationToCloud(
        userId: String,
        conversationId: String
    ): Result<Unit> = runCatching {
        val conv = localDb.conversationDao().getById(userId, conversationId)
            ?: throw IllegalStateException("Conversation not found.")
        val msgs = localDb.messageDao().getForConversation(userId, conversationId)
        val updatedConv = conv.copy(isLocalOnly = false, syncPending = true)
        localDb.conversationDao().upsert(updatedConv)

        if (isOnlineProvider() && (firestoreDb != null || remoteStore != null)) {
            pushConversationToFirestore(updatedConv)
            msgs.forEach { pushMessageToFirestore(it) }
            localDb.conversationDao().upsert(updatedConv.copy(syncPending = false))
        } else {
            localDb.syncQueueDao().enqueue(
                SyncQueueEntity(
                    userId = userId,
                    operationType = "UPSERT_CONV",
                    conversationId = conversationId
                )
            )
            msgs.forEach { msg ->
                localDb.syncQueueDao().enqueue(
                    SyncQueueEntity(
                        userId = userId,
                        operationType = "UPSERT_MSG",
                        conversationId = conversationId,
                        messageId = msg.id
                    )
                )
            }
        }
    }

    override suspend fun flushPendingSync(userId: String): Result<Int> = runCatching {
        if (userId.isBlank() || !isOnlineProvider() || !isCloudSyncEnabledProvider() || (firestoreDb == null && remoteStore == null)) {
            return@runCatching 0
        }
        val items = localDb.syncQueueDao().getAllForUser(userId)
        if (items.isEmpty()) return@runCatching 0

        var flushed = 0
        for (item in items) {
            when (item.operationType) {
                "UPSERT_CONV" -> {
                    val conv = localDb.conversationDao().getById(userId, item.conversationId)
                    if (conv != null && !conv.isLocalOnly) {
                        pushConversationToFirestore(conv)
                        localDb.conversationDao().upsert(conv.copy(syncPending = false))
                    }
                    localDb.syncQueueDao().deleteByQueueId(item.queueId)
                    flushed++
                }
                "UPSERT_MSG" -> {
                    val conv = localDb.conversationDao().getById(userId, item.conversationId)
                    if (conv != null && !conv.isLocalOnly) {
                        val msg = localDb.messageDao().getForConversation(userId, item.conversationId)
                            .firstOrNull { it.id == item.messageId }
                        if (msg != null) {
                            pushMessageToFirestore(msg)
                        }
                    }
                    localDb.syncQueueDao().deleteByQueueId(item.queueId)
                    flushed++
                }
                "DELETE_MSGS" -> {
                    val arr = runCatching { JSONArray(item.payloadJson) }.getOrNull()
                    if (arr != null && item.conversationId.isNotBlank()) {
                        val ids = (0 until arr.length()).map { arr.getString(it) }
                        val db = firestoreDb
                        if (db != null) {
                            val col = db.collection("users").document(userId)
                                .collection("conversations").document(item.conversationId)
                                .collection("messages")
                            ids.chunked(400).forEach { chunk ->
                                val batch = db.batch()
                                chunk.forEach { id -> batch.delete(col.document(id)) }
                                batch.commit().await()
                            }
                        } else {
                            remoteStore?.deleteMessagesByIds(userId, item.conversationId, ids)
                        }
                    }
                    localDb.syncQueueDao().deleteByQueueId(item.queueId)
                    flushed++
                }
                "DELETE_CONV" -> {
                    if (item.conversationId.isNotBlank()) {
                        remoteStore?.deleteConversation(userId, item.conversationId)
                    }
                    localDb.syncQueueDao().deleteByQueueId(item.queueId)
                    flushed++
                }
                "CLEAR_ALL" -> {
                    remoteStore?.clearAllHistory(userId)
                    localDb.syncQueueDao().deleteByQueueId(item.queueId)
                    flushed++
                }
                else -> localDb.syncQueueDao().deleteByQueueId(item.queueId)
            }
        }
        flushed
    }

    override suspend fun searchMatchingConversationIds(userId: String, query: String): Set<String> {
        val q = query.trim()
        if (q.isEmpty() || userId.isBlank()) return emptySet()
        val allMsgs = localDb.messageDao().getAllForUser(userId)
        return allMsgs.asSequence()
            .filter { readText(it.content).contains(q, ignoreCase = true) }
            .map { it.conversationId }
            .toSet()
    }

    override suspend fun exportConversationText(
        userId: String,
        conversationId: String,
        asMarkdown: Boolean
    ): Result<String> = runCatching {
        val conv = localDb.conversationDao().getById(userId, conversationId)?.toDomain()
            ?: throw IllegalStateException("Conversation not found.")
        val messages = localDb.messageDao().getForConversation(userId, conversationId).map { it.toDomain() }
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

        buildString {
            if (asMarkdown) {
                append("# ${conv.title}\n")
                append("- **Folder:** ${conv.folder}\n")
                append("- **Privacy:** ${if (conv.isLocalOnly) "Local On-Device Only" else "Cloud Synced"}\n")
                append("- **Exported:** ${fmt.format(Date())}\n\n---\n\n")
                messages.forEach { msg ->
                    val speaker = if (msg.role == "user") "You" else "MY AI"
                    val engineTag = if (msg.engineUsed.isNotBlank()) " _(${msg.engineUsed})_" else ""
                    val ts = msg.createdAt?.toDate()?.let { fmt.format(it) }.orEmpty()
                    append("### $speaker$engineTag • $ts\n")
                    append(msg.content).append("\n\n")
                }
            } else {
                append("${conv.title}\n")
                append("=====================================\n")
                messages.forEach { msg ->
                    val speaker = if (msg.role == "user") "You" else "MY AI"
                    val engineTag = if (msg.engineUsed.isNotBlank()) " [${msg.engineUsed}]" else ""
                    append("\n$speaker$engineTag:\n${msg.content}\n")
                }
            }
        }.trim()
    }

    override suspend fun clearLocalOnlyConversations(userId: String): Result<Unit> = runCatching {
        localDb.messageDao().deleteLocalOnlyMessagesForUser(userId)
        localDb.conversationDao().deleteLocalOnlyForUser(userId)
    }

    override suspend fun getLocalStorageSummary(userId: String): LocalStorageSummary {
        if (userId.isBlank()) return LocalStorageSummary()
        val convs = localDb.conversationDao().getAllForUser(userId)
        val msgs = localDb.messageDao().getAllForUser(userId)
        val notes = localDb.memoryNoteDao().getAllForUser(userId)
        val queue = localDb.syncQueueDao().getAllForUser(userId)
        return LocalStorageSummary(
            conversationCount = convs.size,
            localOnlyCount = convs.count { it.isLocalOnly },
            messageCount = msgs.size,
            memoryNoteCount = notes.size,
            pendingSyncCount = queue.size
        )
    }

    private suspend fun syncOrQueueConversation(entity: ConversationEntity) {
        if (entity.isLocalOnly || !isCloudSyncEnabledProvider() || (firestoreDb == null && remoteStore == null)) return
        if (isOnlineProvider()) {
            val pushed = runCatching {
                pushConversationToFirestore(entity)
                localDb.conversationDao().upsert(entity.copy(syncPending = false))
            }.isSuccess
            if (pushed) return
        }
        localDb.syncQueueDao().enqueue(
            SyncQueueEntity(
                userId = entity.userId,
                operationType = "UPSERT_CONV",
                conversationId = entity.id
            )
        )
    }

    private suspend fun syncOrQueueMessage(entity: MessageEntity) {
        val conv = localDb.conversationDao().getById(entity.userId, entity.conversationId)
        if (conv?.isLocalOnly == true || !isCloudSyncEnabledProvider() || (firestoreDb == null && remoteStore == null)) return
        if (isOnlineProvider()) {
            val pushed = runCatching { pushMessageToFirestore(entity) }.isSuccess
            if (pushed) return
        }
        localDb.syncQueueDao().enqueue(
            SyncQueueEntity(
                userId = entity.userId,
                operationType = "UPSERT_MSG",
                conversationId = entity.conversationId,
                messageId = entity.id
            )
        )
    }

    private suspend fun pushConversationToFirestore(entity: ConversationEntity) {
        val domain = entity.toDomain()
        val db = firestoreDb
        if (db == null) {
            remoteStore?.createConversation(
                userId = entity.userId,
                title = domain.title,
                folder = domain.folder,
                modelName = domain.modelName
            )?.getOrThrow()
            return
        }
        val payload = mapOf(
            "userId" to entity.userId,
            "title" to domain.title.take(120),
            "folder" to domain.folder.take(40),
            "pinned" to domain.pinned,
            "modelName" to domain.modelName,
            "lastMessagePreview" to domain.lastMessagePreview.take(300),
            "messageCount" to domain.messageCount,
            "createdAt" to Timestamp(Date(entity.createdAtMillis)),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        withTimeout(10_000L) {
            db.collection("users").document(entity.userId)
                .collection("conversations").document(entity.id)
                .set(payload, SetOptions.merge())
                .await()
        }
    }

    private suspend fun pushMessageToFirestore(entity: MessageEntity) {
        val domain = entity.toDomain()
        val db = firestoreDb
        if (db == null) {
            remoteStore?.addMessage(
                userId = entity.userId,
                conversationId = entity.conversationId,
                role = domain.role,
                content = domain.content,
                attachmentNames = domain.attachmentNames,
                attachmentTypes = domain.attachmentTypes,
                languageCode = domain.languageCode
            )?.getOrThrow()
            return
        }
        val payload = mapOf(
            "userId" to entity.userId,
            "conversationId" to entity.conversationId,
            "role" to domain.role,
            "content" to domain.content.take(60000),
            "attachmentNames" to domain.attachmentNames.take(5),
            "attachmentTypes" to domain.attachmentTypes.take(5),
            "languageCode" to domain.languageCode.take(20),
            "engineUsed" to domain.engineUsed.take(80),
            "isOfflineGenerated" to domain.isOfflineGenerated,
            "edited" to domain.edited,
            "createdAt" to Timestamp(Date(entity.createdAtMillis)),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        withTimeout(10_000L) {
            db.collection("users").document(entity.userId)
                .collection("conversations").document(entity.conversationId)
                .collection("messages").document(entity.id)
                .set(payload, SetOptions.merge())
                .await()
        }
    }

    private fun ensureRemoteConversationMirrorStarted(userId: String) {
        val db = firestoreDb ?: return
        if (!isOnlineProvider() || !isCloudSyncEnabledProvider()) return
        if (activeSyncedUserId == userId && cloudConvSyncJob?.isActive == true) return
        cloudConvSyncJob?.cancel()
        activeSyncedUserId = userId
        cloudConvSyncJob = repoScope.launch {
            runCatching {
                db.collection("users").document(userId).collection("conversations")
                    .orderBy("updatedAt", Query.Direction.DESCENDING)
                    .snapshots()
                    .catch { err -> safeLogW(TAG, "Remote conversation mirror paused: ${err.message}") }
                    .collect { snapshot ->
                        val remoteConvs = snapshot.toObjects(
                            Conversation::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                        val existingMap = localDb.conversationDao().getAllForUser(userId).associateBy { it.id }
                        val toUpsert = remoteConvs.mapNotNull { remote ->
                            val local = existingMap[remote.id]
                            if (local != null && (local.isLocalOnly || local.syncPending)) {
                                null
                            } else {
                                ConversationEntity(
                                    id = remote.id,
                                    userId = userId,
                                    title = protectText(remote.title),
                                    folder = remote.folder,
                                    pinned = remote.pinned,
                                    modelName = remote.modelName,
                                    lastMessagePreview = protectText(remote.lastMessagePreview),
                                    messageCount = remote.messageCount,
                                    isLocalOnly = false,
                                    syncPending = false,
                                    createdAtMillis = remote.createdAt?.toDate()?.time ?: System.currentTimeMillis(),
                                    updatedAtMillis = remote.updatedAt?.toDate()?.time ?: System.currentTimeMillis()
                                )
                            }
                        }
                        if (toUpsert.isNotEmpty()) {
                            localDb.conversationDao().upsertAll(toUpsert)
                        }
                    }
            }
        }
    }

    private fun ensureRemoteMessageMirrorStarted(userId: String, conversationId: String) {
        val db = firestoreDb ?: return
        if (!isOnlineProvider() || !isCloudSyncEnabledProvider()) return
        val key = "$userId::$conversationId"
        if (syncedMsgJobs[key]?.isActive == true) return
        syncedMsgJobs[key] = repoScope.launch {
            val localConv = localDb.conversationDao().getById(userId, conversationId)
            if (localConv?.isLocalOnly == true) return@launch

            runCatching {
                db.collection("users").document(userId)
                    .collection("conversations").document(conversationId)
                    .collection("messages")
                    .orderBy("createdAt", Query.Direction.ASCENDING)
                    .snapshots()
                    .catch { err -> safeLogW(TAG, "Remote message mirror paused: ${err.message}") }
                    .collect { snapshot ->
                        val remoteMsgs = snapshot.toObjects(
                            ChatMessage::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                        val entities = remoteMsgs.map { msg ->
                            MessageEntity(
                                id = msg.id,
                                userId = userId,
                                conversationId = conversationId,
                                role = msg.role,
                                content = protectText(msg.content),
                                attachmentNamesJson = JSONArray(msg.attachmentNames).toString(),
                                attachmentTypesJson = JSONArray(msg.attachmentTypes).toString(),
                                languageCode = msg.languageCode,
                                engineUsed = msg.engineUsed,
                                isOfflineGenerated = msg.isOfflineGenerated,
                                edited = msg.edited,
                                createdAtMillis = msg.createdAt?.toDate()?.time ?: System.currentTimeMillis(),
                                updatedAtMillis = msg.updatedAt?.toDate()?.time ?: System.currentTimeMillis()
                            )
                        }
                        if (entities.isNotEmpty()) {
                            localDb.messageDao().upsertAll(entities)
                        }
                    }
            }
        }
    }

    private fun ConversationEntity.toDomain(): Conversation = Conversation(
        id = id,
        userId = userId,
        title = readText(title),
        folder = folder,
        pinned = pinned,
        modelName = modelName,
        lastMessagePreview = readText(lastMessagePreview),
        messageCount = messageCount,
        isLocalOnly = isLocalOnly,
        syncPending = syncPending,
        createdAt = Timestamp(Date(createdAtMillis)),
        updatedAt = Timestamp(Date(updatedAtMillis))
    )

    private fun MessageEntity.toDomain(): ChatMessage = ChatMessage(
        id = id,
        userId = userId,
        conversationId = conversationId,
        role = role,
        content = readText(content),
        attachmentNames = parseJsonList(attachmentNamesJson),
        attachmentTypes = parseJsonList(attachmentTypesJson),
        languageCode = languageCode,
        engineUsed = engineUsed,
        isOfflineGenerated = isOfflineGenerated,
        edited = edited,
        createdAt = Timestamp(Date(createdAtMillis)),
        updatedAt = Timestamp(Date(updatedAtMillis))
    )

    private fun parseJsonList(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }
        }.getOrDefault(emptyList())
    }
}
