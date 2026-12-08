package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "conversations",
    indices = [Index("userId"), Index("updatedAtMillis")]
)
data class ConversationEntity(
    @PrimaryKey val id: String,
    val userId: String,
    val title: String,
    val folder: String,
    val pinned: Boolean,
    val modelName: String,
    val lastMessagePreview: String,
    val messageCount: Long,
    val isLocalOnly: Boolean,
    val syncPending: Boolean,
    val createdAtMillis: Long,
    val updatedAtMillis: Long
)

@Entity(
    tableName = "messages",
    indices = [Index("conversationId"), Index("userId"), Index("createdAtMillis")]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val userId: String,
    val conversationId: String,
    val role: String,
    val content: String,
    val attachmentNamesJson: String,
    val attachmentTypesJson: String,
    val languageCode: String,
    val engineUsed: String,
    val isOfflineGenerated: Boolean,
    val edited: Boolean,
    val createdAtMillis: Long,
    val updatedAtMillis: Long
)

@Entity(
    tableName = "memory_notes",
    indices = [Index("userId")]
)
data class MemoryNoteEntity(
    @PrimaryKey val id: String,
    val userId: String,
    val content: String,
    val category: String,
    val createdAtMillis: Long,
    val updatedAtMillis: Long
)

@Entity(
    tableName = "sync_queue",
    indices = [Index("userId"), Index("createdAtMillis")]
)
data class SyncQueueEntity(
    @PrimaryKey(autoGenerate = true) val queueId: Long = 0L,
    val userId: String,
    val operationType: String,
    val conversationId: String,
    val messageId: String = "",
    val payloadJson: String = "",
    val createdAtMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "download_tasks",
    indices = [Index("status"), Index("priority")]
)
data class DownloadTaskEntity(
    @PrimaryKey val id: String,
    val kind: String, // "LLM" or "VOICE"
    val modelName: String,
    val downloadUrl: String,
    val destinationPath: String,
    val partPath: String,
    val status: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val eTag: String?,
    val lastModified: String?,
    val sha256: String?,
    val supportsRange: Boolean,
    val priority: Int,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val retryCount: Int,
    val errorMessage: String?,
    val wifiOnly: Boolean,
    val createdAtMillis: Long,
    val updatedAtMillis: Long
)

@Entity(
    tableName = "scheduled_tasks",
    indices = [Index("status"), Index("triggerAtMillis")]
)
data class ScheduledTaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val actionType: String, // OPEN_APP, OPEN_SETTINGS, REMINDER, SOCIAL_POST, DEVICE_ACTION
    val targetPackage: String?,
    val targetLabel: String,
    val payloadJson: String,
    val triggerAtMillis: Long,
    val repeatIntervalMillis: Long,
    val status: String, // PENDING, RUNNING, COMPLETED, FAILED, PAUSED, CANCELLED
    val lastRunAtMillis: Long?,
    val errorMessage: String?,
    val createdAtMillis: Long,
    val updatedAtMillis: Long
)

@Entity(
    tableName = "social_post_tasks",
    indices = [Index("status"), Index("scheduledAtMillis")]
)
data class SocialPostTaskEntity(
    @PrimaryKey val id: String,
    val platform: String, // TIKTOK, INSTAGRAM, FACEBOOK, YOUTUBE
    val videoUriString: String,
    val videoDisplayName: String,
    val title: String,
    val caption: String,
    val description: String,
    val scheduledAtMillis: Long,
    val status: String, // SCHEDULED, AWAITING_CONFIRMATION, LAUNCHED, PUBLISHED, FAILED, CANCELLED
    val platformLimitationNote: String,
    val externalDetail: String?,
    val createdAtMillis: Long,
    val updatedAtMillis: Long
)

@Entity(
    tableName = "task_execution_logs",
    indices = [Index("taskId"), Index("timestampMillis")]
)
data class TaskExecutionLogEntity(
    @PrimaryKey(autoGenerate = true) val logId: Long = 0L,
    val taskId: String,
    val taskType: String,
    val title: String,
    val status: String,
    val detail: String,
    val timestampMillis: Long = System.currentTimeMillis()
)

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations WHERE userId = :userId ORDER BY pinned DESC, updatedAtMillis DESC")
    fun observeAllForUser(userId: String): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE userId = :userId ORDER BY pinned DESC, updatedAtMillis DESC")
    suspend fun getAllForUser(userId: String): List<ConversationEntity>

    @Query("SELECT * FROM conversations WHERE id = :conversationId AND userId = :userId LIMIT 1")
    suspend fun getById(userId: String, conversationId: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ConversationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ConversationEntity>)

    @Query(
        "UPDATE conversations SET " +
            "title = COALESCE(:title, title), " +
            "folder = COALESCE(:folder, folder), " +
            "pinned = COALESCE(:pinned, pinned), " +
            "modelName = COALESCE(:modelName, modelName), " +
            "lastMessagePreview = COALESCE(:lastMessagePreview, lastMessagePreview), " +
            "messageCount = COALESCE(:messageCount, messageCount), " +
            "isLocalOnly = COALESCE(:isLocalOnly, isLocalOnly), " +
            "syncPending = COALESCE(:syncPending, syncPending), " +
            "updatedAtMillis = :updatedAtMillis " +
            "WHERE id = :conversationId AND userId = :userId"
    )
    suspend fun updateMeta(
        userId: String,
        conversationId: String,
        title: String?,
        folder: String?,
        pinned: Boolean?,
        modelName: String?,
        lastMessagePreview: String?,
        messageCount: Long?,
        isLocalOnly: Boolean?,
        syncPending: Boolean?,
        updatedAtMillis: Long
    )

    @Query("DELETE FROM conversations WHERE id = :conversationId AND userId = :userId")
    suspend fun deleteById(userId: String, conversationId: String)

    @Query("DELETE FROM conversations WHERE userId = :userId AND isLocalOnly = 1")
    suspend fun deleteLocalOnlyForUser(userId: String)

    @Query("DELETE FROM conversations WHERE userId = :userId")
    suspend fun deleteAllForUser(userId: String)

    @Query("SELECT COUNT(*) FROM conversations WHERE userId = :userId AND isLocalOnly = 1")
    fun observeLocalOnlyCount(userId: String): Flow<Int>
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE userId = :userId AND conversationId = :conversationId ORDER BY createdAtMillis ASC")
    fun observeForConversation(userId: String, conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE userId = :userId AND conversationId = :conversationId ORDER BY createdAtMillis ASC")
    suspend fun getForConversation(userId: String, conversationId: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE userId = :userId AND conversationId = :conversationId ORDER BY createdAtMillis ASC")
    suspend fun getMessagesSnapshot(userId: String, conversationId: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE userId = :userId")
    suspend fun getAllForUser(userId: String): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<MessageEntity>)

    @Query(
        "UPDATE messages SET content = :content, languageCode = :languageCode, edited = :edited, updatedAtMillis = :updatedAtMillis " +
            "WHERE id = :messageId AND conversationId = :conversationId AND userId = :userId"
    )
    suspend fun updateContent(
        userId: String,
        conversationId: String,
        messageId: String,
        content: String,
        languageCode: String,
        edited: Boolean,
        updatedAtMillis: Long
    )

    @Query("DELETE FROM messages WHERE userId = :userId AND conversationId = :conversationId AND id IN (:messageIds)")
    suspend fun deleteByIds(userId: String, conversationId: String, messageIds: List<String>)

    @Query("DELETE FROM messages WHERE userId = :userId AND conversationId = :conversationId")
    suspend fun deleteForConversation(userId: String, conversationId: String)

    @Query("DELETE FROM messages WHERE userId = :userId AND conversationId IN (SELECT id FROM conversations WHERE userId = :userId AND isLocalOnly = 1)")
    suspend fun deleteLocalOnlyMessagesForUser(userId: String)

    @Query("DELETE FROM messages WHERE userId = :userId")
    suspend fun deleteAllForUser(userId: String)
}

@Dao
interface MemoryNoteDao {
    @Query("SELECT * FROM memory_notes WHERE userId = :userId ORDER BY updatedAtMillis DESC")
    fun observeAllForUser(userId: String): Flow<List<MemoryNoteEntity>>

    @Query("SELECT * FROM memory_notes WHERE userId = :userId ORDER BY updatedAtMillis DESC")
    suspend fun getAllForUser(userId: String): List<MemoryNoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MemoryNoteEntity)

    @Query("DELETE FROM memory_notes WHERE id = :noteId AND userId = :userId")
    suspend fun deleteById(userId: String, noteId: String)

    @Query("DELETE FROM memory_notes WHERE userId = :userId")
    suspend fun deleteAllForUser(userId: String)
}

@Dao
interface SyncQueueDao {
    @Query("SELECT COUNT(*) FROM sync_queue WHERE userId = :userId")
    fun observeCountForUser(userId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM sync_queue WHERE userId = :userId")
    fun observePendingCount(userId: String): Flow<Int>

    @Query("SELECT * FROM sync_queue WHERE userId = :userId ORDER BY queueId ASC")
    suspend fun getAllForUser(userId: String): List<SyncQueueEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueue(item: SyncQueueEntity): Long

    @Query("DELETE FROM sync_queue WHERE queueId = :queueId")
    suspend fun deleteByQueueId(queueId: Long)

    @Query("DELETE FROM sync_queue WHERE userId = :userId AND conversationId = :conversationId")
    suspend fun deleteForConversation(userId: String, conversationId: String)

    @Query("DELETE FROM sync_queue WHERE userId = :userId")
    suspend fun deleteAllForUser(userId: String)
}

@Dao
interface DownloadTaskDao {
    @Query("SELECT * FROM download_tasks ORDER BY priority DESC, createdAtMillis ASC")
    fun observeAll(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks ORDER BY priority DESC, createdAtMillis ASC")
    suspend fun getAll(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE status IN ('DOWNLOADING', 'RESUMING', 'WAITING_FOR_INTERNET', 'NOT_STARTED', 'PAUSED') ORDER BY priority DESC, createdAtMillis ASC")
    suspend fun getRecoverableTasks(): List<DownloadTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadTaskEntity)

    @Query("DELETE FROM download_tasks WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ScheduledTaskDao {
    @Query("SELECT * FROM scheduled_tasks ORDER BY CASE status WHEN 'RUNNING' THEN 0 WHEN 'PENDING' THEN 1 WHEN 'PAUSED' THEN 2 ELSE 3 END, triggerAtMillis ASC")
    fun observeAll(): Flow<List<ScheduledTaskEntity>>

    @Query("SELECT * FROM scheduled_tasks ORDER BY triggerAtMillis ASC")
    suspend fun getAll(): List<ScheduledTaskEntity>

    @Query("SELECT * FROM scheduled_tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ScheduledTaskEntity?

    @Query("SELECT * FROM scheduled_tasks WHERE status = 'PENDING' ORDER BY triggerAtMillis ASC")
    suspend fun getPending(): List<ScheduledTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ScheduledTaskEntity)

    @Query("DELETE FROM scheduled_tasks WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface SocialPostTaskDao {
    @Query("SELECT * FROM social_post_tasks ORDER BY scheduledAtMillis ASC")
    fun observeAll(): Flow<List<SocialPostTaskEntity>>

    @Query("SELECT * FROM social_post_tasks ORDER BY scheduledAtMillis ASC")
    suspend fun getAll(): List<SocialPostTaskEntity>

    @Query("SELECT * FROM social_post_tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SocialPostTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SocialPostTaskEntity)

    @Query("DELETE FROM social_post_tasks WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface TaskExecutionLogDao {
    @Query("SELECT * FROM task_execution_logs ORDER BY timestampMillis DESC LIMIT 100")
    fun observeRecent(): Flow<List<TaskExecutionLogEntity>>

    @Insert
    suspend fun insert(entity: TaskExecutionLogEntity): Long

    @Query("DELETE FROM task_execution_logs")
    suspend fun clearAll()
}

@Database(
    entities = [
        ConversationEntity::class,
        MessageEntity::class,
        MemoryNoteEntity::class,
        SyncQueueEntity::class,
        DownloadTaskEntity::class,
        ScheduledTaskEntity::class,
        SocialPostTaskEntity::class,
        TaskExecutionLogEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class MyAiDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun memoryNoteDao(): MemoryNoteDao
    abstract fun syncQueueDao(): SyncQueueDao
    abstract fun downloadTaskDao(): DownloadTaskDao
    abstract fun scheduledTaskDao(): ScheduledTaskDao
    abstract fun socialPostTaskDao(): SocialPostTaskDao
    abstract fun taskExecutionLogDao(): TaskExecutionLogDao

    companion object {
        @Volatile
        private var INSTANCE: MyAiDatabase? = null

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `download_tasks` (
                        `id` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `modelName` TEXT NOT NULL,
                        `downloadUrl` TEXT NOT NULL,
                        `destinationPath` TEXT NOT NULL,
                        `partPath` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `totalBytes` INTEGER NOT NULL,
                        `downloadedBytes` INTEGER NOT NULL,
                        `eTag` TEXT,
                        `lastModified` TEXT,
                        `sha256` TEXT,
                        `supportsRange` INTEGER NOT NULL,
                        `priority` INTEGER NOT NULL,
                        `speedBytesPerSec` INTEGER NOT NULL,
                        `etaSeconds` INTEGER NOT NULL,
                        `retryCount` INTEGER NOT NULL,
                        `errorMessage` TEXT,
                        `wifiOnly` INTEGER NOT NULL,
                        `createdAtMillis` INTEGER NOT NULL,
                        `updatedAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_tasks_status` ON `download_tasks` (`status`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_tasks_priority` ON `download_tasks` (`priority`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scheduled_tasks` (
                        `id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `actionType` TEXT NOT NULL,
                        `targetPackage` TEXT,
                        `targetLabel` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `triggerAtMillis` INTEGER NOT NULL,
                        `repeatIntervalMillis` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `lastRunAtMillis` INTEGER,
                        `errorMessage` TEXT,
                        `createdAtMillis` INTEGER NOT NULL,
                        `updatedAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_scheduled_tasks_status` ON `scheduled_tasks` (`status`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_scheduled_tasks_triggerAtMillis` ON `scheduled_tasks` (`triggerAtMillis`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `social_post_tasks` (
                        `id` TEXT NOT NULL,
                        `platform` TEXT NOT NULL,
                        `videoUriString` TEXT NOT NULL,
                        `videoDisplayName` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `caption` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `scheduledAtMillis` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `platformLimitationNote` TEXT NOT NULL,
                        `externalDetail` TEXT,
                        `createdAtMillis` INTEGER NOT NULL,
                        `updatedAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_social_post_tasks_status` ON `social_post_tasks` (`status`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_social_post_tasks_scheduledAtMillis` ON `social_post_tasks` (`scheduledAtMillis`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `task_execution_logs` (
                        `logId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `taskId` TEXT NOT NULL,
                        `taskType` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `detail` TEXT NOT NULL,
                        `timestampMillis` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_task_execution_logs_taskId` ON `task_execution_logs` (`taskId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_task_execution_logs_timestampMillis` ON `task_execution_logs` (`timestampMillis`)")
            }
        }

        fun getInstance(context: Context): MyAiDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MyAiDatabase::class.java,
                    "my_ai_hybrid.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
