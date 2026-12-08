package com.example.data

import android.content.Context
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

interface ChatStore {
    fun observeUserProfile(userId: String): Flow<UserProfile?>
    suspend fun ensureUserProfile(
        userId: String,
        displayName: String,
        email: String?,
        defaults: LocalAppPreferences
    ): Result<Unit>
    suspend fun updateUserPreferences(
        userId: String,
        preferredLanguage: String? = null,
        preferredModel: String? = null,
        darkMode: Boolean? = null,
        autoSpeakResponses: Boolean? = null,
        streamResponses: Boolean? = null,
        speechRate: Double? = null
    ): Result<Unit>
    fun observeConversations(userId: String): Flow<List<Conversation>>
    fun observeMessages(userId: String, conversationId: String): Flow<List<ChatMessage>>
    suspend fun createConversation(
        userId: String,
        title: String,
        folder: String = "General",
        modelName: String = AiModelOption.GEMINI_3_5_FLASH_LITE.modelId
    ): Result<String>
    suspend fun createConversationAndFirstMessage(
        userId: String,
        title: String,
        folder: String = "General",
        modelName: String = AiModelOption.GEMINI_3_5_FLASH_LITE.modelId,
        role: String = "user",
        content: String,
        attachmentNames: List<String> = emptyList(),
        attachmentTypes: List<String> = emptyList(),
        languageCode: String = "auto"
    ): Result<String> {
        val convId = createConversation(userId, title, folder, modelName).getOrElse {
            return Result.failure(it)
        }
        addMessage(
            userId = userId,
            conversationId = convId,
            role = role,
            content = content,
            attachmentNames = attachmentNames,
            attachmentTypes = attachmentTypes,
            languageCode = languageCode
        ).getOrElse {
            return Result.failure(it)
        }
        updateConversationMeta(
            userId = userId,
            conversationId = convId,
            modelName = modelName,
            lastMessagePreview = content.take(280),
            messageCount = 1L
        )
        return Result.success(convId)
    }
    suspend fun updateConversationMeta(
        userId: String,
        conversationId: String,
        title: String? = null,
        folder: String? = null,
        pinned: Boolean? = null,
        modelName: String? = null,
        lastMessagePreview: String? = null,
        messageCount: Long? = null
    ): Result<Unit>
    suspend fun addMessage(
        userId: String,
        conversationId: String,
        role: String,
        content: String,
        attachmentNames: List<String> = emptyList(),
        attachmentTypes: List<String> = emptyList(),
        languageCode: String = "auto"
    ): Result<String>
    suspend fun updateMessageContent(
        userId: String,
        conversationId: String,
        messageId: String,
        content: String,
        languageCode: String = "auto",
        edited: Boolean = true
    ): Result<Unit>
    suspend fun deleteMessagesByIds(
        userId: String,
        conversationId: String,
        messageIds: List<String>
    ): Result<Unit>
    suspend fun deleteConversation(userId: String, conversationId: String): Result<Unit>
    suspend fun clearAllHistory(userId: String): Result<Unit>
}

class ChatRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) : ChatStore {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(expectedUserId: String? = null): String {
        val uid = auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
        if (expectedUserId != null) {
            check(uid == expectedUserId) { "Signed-in user changed; refusing cross-user operation." }
        }
        return uid
    }

    override fun observeUserProfile(userId: String): Flow<UserProfile?> = flow {
        if (userId.isBlank()) {
            emit(null)
            return@flow
        }
        val uid = requireUserId(userId)
        val path = "users/$uid"
        emitAll(
            db.collection("users").document(uid)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            UserProfile::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else null
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    override suspend fun ensureUserProfile(
        userId: String,
        displayName: String,
        email: String?,
        defaults: LocalAppPreferences
    ): Result<Unit> {
        var docPath = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            val docRef = db.collection("users").document(uid)
            docPath = docRef.path
            val existing = docRef.get().await()
            if (!existing.exists()) {
                val safeName = displayName.trim().ifBlank { "MY AI User" }.take(100)
                val safeModel = AiModelOption.fromId(defaults.preferredModel).modelId
                val safeLang = defaults.preferredLanguage.trim().ifBlank { "auto" }.take(20)
                val payload = buildMap<String, Any> {
                    put("userId", uid)
                    put("displayName", safeName)
                    if (!email.isNullOrBlank()) {
                        put("email", email.trim().take(200))
                    }
                    put("preferredLanguage", safeLang)
                    put("preferredModel", safeModel)
                    put("darkMode", defaults.darkMode)
                    put("autoSpeakResponses", defaults.autoSpeakResponses)
                    put("streamResponses", defaults.streamResponses)
                    put("speechRate", defaults.speechRate.coerceIn(0.5, 2.0))
                    put("createdAt", FieldValue.serverTimestamp())
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                docRef.set(payload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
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
        var docPath = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            val docRef = db.collection("users").document(uid)
            docPath = docRef.path
            val updates = mutableMapOf<String, Any>(
                "updatedAt" to FieldValue.serverTimestamp()
            )
            preferredLanguage?.let { updates["preferredLanguage"] = it.trim().ifBlank { "auto" }.take(20) }
            preferredModel?.let { updates["preferredModel"] = AiModelOption.fromId(it).modelId }
            darkMode?.let { updates["darkMode"] = it }
            autoSpeakResponses?.let { updates["autoSpeakResponses"] = it }
            streamResponses?.let { updates["streamResponses"] = it }
            speechRate?.let { updates["speechRate"] = it.coerceIn(0.5, 2.0) }
            try {
                docRef.update(updates).await()
            } catch (e: FirebaseFirestoreException) {
                if (e.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                    val safeName = (auth.currentUser?.displayName ?: "MY AI User")
                        .trim().ifBlank { "MY AI User" }.take(100)
                    val payload = buildMap<String, Any> {
                        put("userId", uid)
                        put("displayName", safeName)
                        auth.currentUser?.email?.takeIf { it.isNotBlank() }?.let {
                            put("email", it.trim().take(200))
                        }
                        put("preferredLanguage", (updates["preferredLanguage"] as? String) ?: "auto")
                        put("preferredModel", (updates["preferredModel"] as? String) ?: AiModelOption.GEMINI_3_5_FLASH_LITE.modelId)
                        put("darkMode", (updates["darkMode"] as? Boolean) ?: true)
                        put("autoSpeakResponses", (updates["autoSpeakResponses"] as? Boolean) ?: false)
                        put("streamResponses", (updates["streamResponses"] as? Boolean) ?: true)
                        put("speechRate", (updates["speechRate"] as? Double) ?: 1.0)
                        put("createdAt", FieldValue.serverTimestamp())
                        put("updatedAt", FieldValue.serverTimestamp())
                    }
                    docRef.set(payload).await()
                } else {
                    throw e
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    override fun observeConversations(userId: String): Flow<List<Conversation>> = flow {
        if (userId.isBlank()) {
            emit(emptyList())
            return@flow
        }
        val uid = requireUserId(userId)
        val path = "users/$uid/conversations"
        emitAll(
            db.collection("users").document(uid).collection("conversations")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        Conversation::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    override fun observeMessages(userId: String, conversationId: String): Flow<List<ChatMessage>> = flow {
        if (userId.isBlank() || conversationId.isBlank()) {
            emit(emptyList())
            return@flow
        }
        val uid = requireUserId(userId)
        val path = "users/$uid/conversations/$conversationId/messages"
        emitAll(
            db.collection("users").document(uid)
                .collection("conversations").document(conversationId)
                .collection("messages")
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatMessage::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    override suspend fun createConversation(
        userId: String,
        title: String,
        folder: String,
        modelName: String
    ): Result<String> {
        var docPath = "users/$userId/conversations"
        return try {
            val uid = requireUserId(userId)
            val convRef = db.collection("users").document(uid).collection("conversations").document()
            docPath = convRef.path
            val safeTitle = title.trim().ifBlank { "New Chat" }.take(120)
            val safeFolder = folder.trim().ifBlank { "General" }.take(40)
            val safeModel = AiModelOption.fromId(modelName).modelId
            val payload = mapOf(
                "userId" to uid,
                "title" to safeTitle,
                "folder" to safeFolder,
                "pinned" to false,
                "modelName" to safeModel,
                "lastMessagePreview" to "",
                "messageCount" to 0L,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            convRef.set(payload).await()
            Result.success(convRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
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
        var docPath = "users/$userId/conversations"
        return try {
            val uid = requireUserId(userId)
            require(role == "user" || role == "model") { "Invalid role: $role" }
            val convRef = db.collection("users").document(uid).collection("conversations").document()
            val msgRef = convRef.collection("messages").document()
            docPath = convRef.path

            val safeTitle = title.trim().ifBlank { "New Chat" }.take(120)
            val safeFolder = folder.trim().ifBlank { "General" }.take(40)
            val safeModel = AiModelOption.fromId(modelName).modelId

            val convPayload = mapOf(
                "userId" to uid,
                "title" to safeTitle,
                "folder" to safeFolder,
                "pinned" to false,
                "modelName" to safeModel,
                "lastMessagePreview" to content.take(280),
                "messageCount" to 1L,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val msgPayload = mapOf(
                "userId" to uid,
                "conversationId" to convRef.id,
                "role" to role,
                "content" to content.take(60000),
                "attachmentNames" to attachmentNames.take(5).map { it.take(120) },
                "attachmentTypes" to attachmentTypes.take(5).map { it.take(30) },
                "languageCode" to languageCode.trim().ifBlank { "auto" }.take(20),
                "edited" to false,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val batch = db.batch()
            batch.set(convRef, convPayload)
            batch.set(msgRef, msgPayload)
            batch.commit().await()
            Result.success(convRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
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
        var docPath = "users/$userId/conversations/$conversationId"
        return try {
            val uid = requireUserId(userId)
            require(conversationId.isNotBlank()) { "Conversation ID cannot be blank" }
            val convRef = db.collection("users").document(uid)
                .collection("conversations").document(conversationId)
            docPath = convRef.path
            val updates = mutableMapOf<String, Any>(
                "updatedAt" to FieldValue.serverTimestamp()
            )
            title?.let { updates["title"] = it.trim().ifBlank { "New Chat" }.take(120) }
            folder?.let { updates["folder"] = it.trim().ifBlank { "General" }.take(40) }
            pinned?.let { updates["pinned"] = it }
            modelName?.let { updates["modelName"] = AiModelOption.fromId(it).modelId }
            lastMessagePreview?.let { updates["lastMessagePreview"] = it.take(300) }
            messageCount?.let { updates["messageCount"] = it.coerceAtLeast(0L) }
            convRef.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            if (e.code != FirebaseFirestoreException.Code.NOT_FOUND) {
                handleFirestoreError(e, OperationType.UPDATE, docPath)
            }
            Result.failure(e)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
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
        var docPath = "users/$userId/conversations/$conversationId/messages"
        return try {
            val uid = requireUserId(userId)
            require(conversationId.isNotBlank()) { "Conversation ID cannot be blank" }
            require(role == "user" || role == "model") { "Invalid role: $role" }
            val msgRef = db.collection("users").document(uid)
                .collection("conversations").document(conversationId)
                .collection("messages").document()
            docPath = msgRef.path
            val payload = mapOf(
                "userId" to uid,
                "conversationId" to conversationId,
                "role" to role,
                "content" to content.take(60000),
                "attachmentNames" to attachmentNames.take(5).map { it.take(120) },
                "attachmentTypes" to attachmentTypes.take(5).map { it.take(30) },
                "languageCode" to languageCode.trim().ifBlank { "auto" }.take(20),
                "edited" to false,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            msgRef.set(payload).await()
            Result.success(msgRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun updateMessageContent(
        userId: String,
        conversationId: String,
        messageId: String,
        content: String,
        languageCode: String,
        edited: Boolean
    ): Result<Unit> {
        var docPath = "users/$userId/conversations/$conversationId/messages/$messageId"
        return try {
            val uid = requireUserId(userId)
            require(conversationId.isNotBlank() && messageId.isNotBlank())
            val msgRef = db.collection("users").document(uid)
                .collection("conversations").document(conversationId)
                .collection("messages").document(messageId)
            docPath = msgRef.path
            msgRef.update(
                mapOf(
                    "content" to content.take(60000),
                    "languageCode" to languageCode.trim().ifBlank { "auto" }.take(20),
                    "edited" to edited,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun deleteMessagesByIds(
        userId: String,
        conversationId: String,
        messageIds: List<String>
    ): Result<Unit> {
        val basePath = "users/$userId/conversations/$conversationId/messages"
        return try {
            val uid = requireUserId(userId)
            if (messageIds.isEmpty()) return Result.success(Unit)
            val colRef = db.collection("users").document(uid)
                .collection("conversations").document(conversationId)
                .collection("messages")
            messageIds.chunked(400).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { msgId ->
                    if (msgId.isNotBlank()) {
                        batch.delete(colRef.document(msgId))
                    }
                }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, basePath)
            Result.failure(e)
        }
    }

    override suspend fun deleteConversation(userId: String, conversationId: String): Result<Unit> {
        val convPath = "users/$userId/conversations/$conversationId"
        return try {
            val uid = requireUserId(userId)
            require(conversationId.isNotBlank())
            val convRef = db.collection("users").document(uid)
                .collection("conversations").document(conversationId)
            val messagesSnap = convRef.collection("messages").get().await()
            messagesSnap.documents.chunked(400).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { doc -> batch.delete(doc.reference) }
                batch.commit().await()
            }
            convRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, convPath)
            Result.failure(e)
        }
    }

    override suspend fun clearAllHistory(userId: String): Result<Unit> {
        val basePath = "users/$userId/conversations"
        return try {
            val uid = requireUserId(userId)
            val convSnap = db.collection("users").document(uid)
                .collection("conversations").get().await()
            for (convDoc in convSnap.documents) {
                val msgSnap = convDoc.reference.collection("messages").get().await()
                msgSnap.documents.chunked(400).forEach { chunk ->
                    val batch = db.batch()
                    chunk.forEach { msgDoc -> batch.delete(msgDoc.reference) }
                    batch.commit().await()
                }
                convDoc.reference.delete().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, basePath)
            Result.failure(e)
        }
    }
}
